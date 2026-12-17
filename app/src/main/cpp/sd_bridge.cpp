// JNI surface for stable-diffusion.cpp.
//
// ONE BRIDGE, BOTH PLATFORMS. The Android and desktop CMake projects both compile this file
// against the same vendored library, so a model that generates an image on a phone and the same
// model on a laptop go through identical code rather than two near-copies that drift.
//
// THE CONTEXT IS CACHED. Loading a diffusion checkpoint means reading one to several gigabytes and
// building every tensor; VideoCraft asks for hundreds of images from the same model in a row, and
// reloading per frame would make a render take hours instead of minutes. The cache is keyed by
// (model path, thread count) and guarded by a mutex, because the engine renders on a worker thread
// while the UI thread asks [version] and [progress].
//
// PROGRESS IS POLLED, NOT PUSHED. A JNI callback into Kotlin from SD's sampling thread needs the
// thread attached to the JVM and a global reference to the receiver -- both of which outlive their
// usefulness the moment a render is cancelled and the page goes away. Two atomics written by SD's
// own progress callback and read by a poller are simpler and cannot crash the process.

#include <jni.h>
#include <fstream>

// Same file on both platforms, so the one platform-specific header is guarded rather than the
// logging being duplicated per build.
#ifdef __ANDROID__
#include <android/log.h>
#else
#include <cstdio>
#endif

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "ggml-backend.h"
// Internal headers: the Prism Swap pseudo-device needs the buffer-type/device/registry vtables
// (no public-API equivalent) and the CPU backend's struct so it can report OUR device while still
// executing all tensor math with ggml-cpu's own kernels.
#include "ggml-backend-impl.h"
#include "ggml-cpu.h"
#include "stable-diffusion.h"

#define SD_TAG "PrismDiffusion"
#ifdef __ANDROID__
#define SD_LOGI(...) __android_log_print(ANDROID_LOG_INFO, SD_TAG, __VA_ARGS__)
#define SD_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, SD_TAG, __VA_ARGS__)
#else
#define SD_LOGI(...) do { std::fprintf(stdout, "[" SD_TAG "] "); std::fprintf(stdout, __VA_ARGS__); std::fprintf(stdout, "\n"); } while (0)
#define SD_LOGE(...) do { std::fprintf(stderr, "[" SD_TAG "] "); std::fprintf(stderr, __VA_ARGS__); std::fprintf(stderr, "\n"); } while (0)
#endif

namespace {

std::mutex g_mutex;
sd_ctx_t *g_ctx = nullptr;
std::string g_ctx_path;
int g_ctx_threads = 0;

/// The device the context was built on, so switching accelerators rebuilds it. Empty means "let SD
/// choose", which is the auto-fit path: the fastest device it can find, or CPU when there is
/// none. A name comes from `sd_list_devices` ("Vulkan0", "CPU", ...) and is stored by the setting
/// the user picked, so a phone whose GPU driver misbehaves can be put back on the CPU without a
/// code change.
std::string g_ctx_backend;

/// The context a cancel request may be aimed at. Written only while [g_mutex] is held during
/// generation setup, read by [nativeCancel] without the lock -- SD's cancellation API exists to be
/// called from another thread, and waiting for the generation mutex here would block until the
/// render finished, which is the one thing the caller is trying to avoid.
std::atomic<sd_ctx_t *> g_active{nullptr};

std::atomic<int> g_step{0};
std::atomic<int> g_steps{0};

/// Turns on SD's informational logging. Off by default: SD narrates every tensor it loads, which
/// floods a phone's log ring and hides the warnings. On, it is the only way to see which stage a
/// checkpoint that fails to load got to.
std::atomic<bool> g_verbose{false};

// ── Prism Swap for video inference ─────────────────────────────────────────────────────────────
//
// A CPU-compute backend whose buffers come from Kotlin's Prism Swap mapping instead of anonymous
// RAM. The same pattern gguf_bridge.cpp uses for text models: every byte of tensor math is still
// ggml-cpu's own code; only the storage is different. This is separate from gguf_bridge's device
// (a different name and registry) because its arena is empty during a video render -- and because
// sd.cpp must resolve a device whose buffer type is the video arena, not Sam's.

struct PrismVideoSwapArena {
    uint8_t* base = nullptr;
    size_t capacity = 0;
    size_t used = 0;
};

PrismVideoSwapArena g_video_swap_arena;

// The context cache remembers where its buffers live. A different arena means a different context.
void* g_ctx_swap_base = nullptr;
size_t g_ctx_swap_capacity = 0;

// The arena the next context should be built on, set by nativeSetSwapBuffer before a render.
// Separate from g_ctx_swap_* because the latter describes the context that EXISTS; this describes
// the one the caller is asking for. Null means ordinary RAM.
void* g_pending_swap_base = nullptr;
size_t g_pending_swap_capacity = 0;

ggml_backend_dev_t prism_real_cpu_device();

/// Logged once per process: a phone that fell back has already lost the memory saving, and
/// repeating the line for every buffer would bury the reason.
bool g_video_swap_fallback_logged = false;

/**
 * A buffer for [size] bytes, in the arena when it fits and in ordinary RAM when it does not.
 *
 * NEVER RETURNS NULL, AND THAT IS THE CRASH FIX. ggml's graph allocator treats a null buffer as a
 * programming error rather than a failed request: it aborts the process. This allocator was allowed
 * to answer null when the bump pointer ran out, so a Wan 1.3B whose compute buffers came to more
 * than the 1.9 GB mapping could stop the app dead the moment the first clip built its context --
 * with no exception, no log line the caller could act on, and nothing to retry. The render now
 * falls back to a real CPU buffer, which is exactly the allocation it would have made with Prism
 * Swap switched off. Less memory is saved; the process survives to say so.
 */
ggml_backend_buffer_t prism_video_swap_alloc_buffer(ggml_backend_buffer_type_t buft, size_t size) {
    if (g_video_swap_arena.base != nullptr) {
        // 64-byte alignment matches ggml's own GGML_MEM_ALIGN/SIMD load-width expectations.
        const size_t start = (g_video_swap_arena.used + 63) & ~static_cast<size_t>(63);
        if (size <= g_video_swap_arena.capacity && start + size <= g_video_swap_arena.capacity) {
            g_video_swap_arena.used = start + size;
            ggml_backend_buffer_t buf =
                ggml_backend_cpu_buffer_from_ptr(g_video_swap_arena.base + start, size);
            // Re-tag so ggml_backend_buft_name()/is_host() report Prism Swap; the buffer's
            // get/set/clear implementation remains ggml-cpu's own.
            if (buf) buf->buft = buft;
            return buf;
        }
        if (!g_video_swap_fallback_logged) {
            const size_t used = g_video_swap_arena.used;
            SD_LOGE(
                "Video swap arena full: wanted %zu MB, %zu MB of %zu MB already used. "
                "Allocating this buffer from ordinary RAM instead.",
                size / (1024 * 1024),
                used / (1024 * 1024),
                g_video_swap_arena.capacity / (1024 * 1024));
            g_video_swap_fallback_logged = true;
        }
    }

    ggml_backend_dev_t cpu = prism_real_cpu_device();
    if (cpu == nullptr) {
        SD_LOGE("No CPU device for a %zu MB fallback buffer", size / (1024 * 1024));
        return nullptr;
    }
    ggml_backend_buffer_type_t cpuBuft = ggml_backend_dev_buffer_type(cpu);
    if (cpuBuft == nullptr) return nullptr;
    return ggml_backend_buft_alloc_buffer(cpuBuft, size);
}

const char* prism_video_swap_buft_name(ggml_backend_buffer_type_t) { return "Prism Video Swap"; }
size_t prism_video_swap_alignment(ggml_backend_buffer_type_t) { return 64; }
bool prism_video_swap_is_host(ggml_backend_buffer_type_t) { return true; }

ggml_backend_buffer_type_i g_prism_video_swap_buft_iface = {
    /* .get_name       = */ prism_video_swap_buft_name,
    /* .alloc_buffer   = */ prism_video_swap_alloc_buffer,
    /* .get_alignment  = */ prism_video_swap_alignment,
    /* .get_max_size   = */ nullptr,
    /* .get_alloc_size = */ nullptr,
    /* .is_host        = */ prism_video_swap_is_host,
};

ggml_backend_buffer_type g_prism_video_swap_buft = { g_prism_video_swap_buft_iface, nullptr, nullptr };

const char* prism_video_swap_dev_name(ggml_backend_dev_t) { return "PrismVideoSwap"; }
const char* prism_video_swap_dev_description(ggml_backend_dev_t) {
    return "CPU compute, Prism Swap-backed inference buffers";
}

void prism_video_swap_memory(ggml_backend_dev_t, size_t* free, size_t* total) {
    *free = g_video_swap_arena.capacity > g_video_swap_arena.used
        ? g_video_swap_arena.capacity - g_video_swap_arena.used : 0;
    *total = g_video_swap_arena.capacity;
}

enum ggml_backend_dev_type prism_video_swap_dev_type(ggml_backend_dev_t) {
    return GGML_BACKEND_DEVICE_TYPE_CPU;
}

void prism_video_swap_get_props(ggml_backend_dev_t dev, ggml_backend_dev_props* props) {
    props->name = prism_video_swap_dev_name(dev);
    props->description = prism_video_swap_dev_description(dev);
    prism_video_swap_memory(dev, &props->memory_free, &props->memory_total);
    props->type = GGML_BACKEND_DEVICE_TYPE_CPU;
    props->device_id = nullptr;
    props->caps = { /* async */ false, /* host_buffer */ false, /* buffer_from_host_ptr */ true, /* events */ false };
}

// Defined below; the backend initializer needs its address to re-tag the CPU backend.
ggml_backend_device g_prism_video_swap_device_storage;

/**
 * ggml-cpu's own device, found through the registry instead of by calling ggml_backend_cpu_init.
 *
 * WHY THE INDIRECTION. With GGML_BACKEND_DL the CPU backends are separate shared libraries that
 * ggml dlopens and scores at startup (one per ARM feature set), so ggml_backend_cpu_init is not a
 * symbol this library links against -- calling it fails to link with "undefined symbol". The
 * registry also returns the variant scored for this phone's actual instruction set.
 *
 * LOOKED UP BY NAME, NOT BY TYPE. This file registers a pseudo-device that also reports
 * GGML_BACKEND_DEVICE_TYPE_CPU, so a by-type lookup could hand back the swap device itself and
 * recurse. `gguf_bridge.cpp` resolves the CPU backend the same way for text models.
 */
ggml_backend_dev_t prism_real_cpu_device() {
    ggml_backend_reg_t cpu = ggml_backend_reg_by_name("CPU");
    if (cpu == nullptr || ggml_backend_reg_dev_count(cpu) == 0) return nullptr;
    return ggml_backend_reg_dev_get(cpu, 0);
}

ggml_backend_t prism_video_swap_init_backend(ggml_backend_dev_t, const char*) {
    ggml_backend_dev_t cpu = prism_real_cpu_device();
    if (cpu == nullptr) {
        SD_LOGE("No CPU device in the ggml registry; video inference cannot use Prism Swap");
        return nullptr;
    }
    ggml_backend_t backend = ggml_backend_dev_init(cpu, nullptr);
    if (backend != nullptr) {
        // THE IMPORTANT LINE: compute is ggml-cpu, but the backend reports THIS device so
        // ggml_backend_get_default_buffer_type() (and therefore the scheduler's allocator) uses
        // the Prism Swap buffer type below instead of anonymous CPU memory.
        backend->device = &g_prism_video_swap_device_storage;
    }
    return backend;
}

ggml_backend_buffer_type_t prism_video_swap_get_buffer_type(ggml_backend_dev_t) {
    return &g_prism_video_swap_buft;
}

bool prism_video_swap_supports_op(ggml_backend_dev_t, const ggml_tensor*) { return true; }

bool prism_video_swap_supports_buft(ggml_backend_dev_t, ggml_backend_buffer_type_t buft) {
    if (buft == &g_prism_video_swap_buft) return true;
    // Checkpoints are mmap'd and arrive as a HOST buffer carrying ggml-cpu's own buffer type (see
    // prism_video_swap_buffer_from_host_ptr below). Compute is ggml-cpu, so those are usable as
    // they are; refusing them would make the scheduler copy gigabytes of weights into the arena,
    // which is the one thing it must not do.
    return ggml_backend_buft_is_host(buft);
}

/**
 * Wraps a file mapping as a buffer without copying it into the swap arena.
 *
 * SD loads the transformer with `enable_mmap`, which asks the device to describe a buffer over
 * the mapped file. Returning null here would make it fall back to allocating the weights from
 * the arena -- several gigabytes into a 1.5 GB reservation -- and a 14B model would fail to load
 * for exactly the reason the arena exists. Delegate to the real CPU device's host-pointer buffer:
 * the bytes stay file-backed and evictable, while the arena is left for the transient tensors it
 * was sized for.
 */
ggml_backend_buffer_t prism_video_swap_buffer_from_host_ptr(
    ggml_backend_dev_t, void* ptr, size_t size, size_t max_tensor_size) {
    ggml_backend_dev_t cpu = prism_real_cpu_device();
    if (cpu == nullptr) return nullptr;
    return ggml_backend_dev_buffer_from_host_ptr(cpu, ptr, size, max_tensor_size);
}

ggml_backend_device_i g_prism_video_swap_dev_iface = {
    /* .get_name             = */ prism_video_swap_dev_name,
    /* .get_description      = */ prism_video_swap_dev_description,
    /* .get_memory           = */ prism_video_swap_memory,
    /* .get_type             = */ prism_video_swap_dev_type,
    /* .get_props            = */ prism_video_swap_get_props,
    /* .init_backend         = */ prism_video_swap_init_backend,
    /* .get_buffer_type      = */ prism_video_swap_get_buffer_type,
    /* .get_host_buffer_type = */ nullptr,
    /* .buffer_from_host_ptr = */ prism_video_swap_buffer_from_host_ptr,
    /* .supports_op          = */ prism_video_swap_supports_op,
    /* .supports_buft        = */ prism_video_swap_supports_buft,
    /* .offload_op           = */ nullptr,
    /* .event_new            = */ nullptr,
    /* .event_free           = */ nullptr,
    /* .event_synchronize    = */ nullptr,
};

const char* prism_video_swap_reg_name(ggml_backend_reg_t) { return "PrismVideoSwap"; }
size_t prism_video_swap_reg_device_count(ggml_backend_reg_t) { return 1; }

ggml_backend_dev_t prism_video_swap_reg_get_device(ggml_backend_reg_t, size_t) {
    return &g_prism_video_swap_device_storage;
}

ggml_backend_reg_i g_prism_video_swap_reg_iface = {
    /* .get_name         = */ prism_video_swap_reg_name,
    /* .get_device_count = */ prism_video_swap_reg_device_count,
    /* .get_device       = */ prism_video_swap_reg_get_device,
    /* .get_proc_address = */ nullptr,
};

ggml_backend_reg g_prism_video_swap_reg;
bool g_prism_video_swap_registered = false;

void ensure_prism_video_swap_registered() {
    if (g_prism_video_swap_registered) return;
    g_prism_video_swap_reg.api_version = GGML_BACKEND_API_VERSION;
    g_prism_video_swap_reg.iface = g_prism_video_swap_reg_iface;
    g_prism_video_swap_reg.context = nullptr;

    g_prism_video_swap_device_storage.iface = g_prism_video_swap_dev_iface;
    g_prism_video_swap_device_storage.reg = &g_prism_video_swap_reg;
    g_prism_video_swap_device_storage.context = nullptr;

    ggml_backend_register(&g_prism_video_swap_reg);
    g_prism_video_swap_registered = true;
    SD_LOGI("Prism Swap video device registered");
}

void progressCallback(int step, int steps, float /*time*/, void * /*data*/) {
    g_step.store(step);
    g_steps.store(steps);
}

void logCallback(sd_log_level_t level, const char *text, void * /*data*/) {
    if (level >= SD_LOG_WARN || g_verbose.load()) {
        SD_LOGE("%s", text ? text : "");
    }
}

void freeContextLocked() {
    if (g_ctx != nullptr) {
        free_sd_ctx(g_ctx);
        g_ctx = nullptr;
        g_ctx_path.clear();
        g_ctx_threads = 0;
        g_ctx_swap_base = nullptr;
        g_ctx_swap_capacity = 0;
        g_video_swap_arena = {};
    }
}
/// Loads (or reuses) the context for [path]. Caller holds [g_mutex].
sd_ctx_t *contextLocked(const std::string &path, int threads) {
    const bool useSwap = g_pending_swap_base != nullptr && g_pending_swap_capacity > 0;
    if (g_ctx != nullptr && g_ctx_path == path && g_ctx_threads == threads &&
        g_ctx_swap_base == g_pending_swap_base &&
        g_ctx_swap_capacity == g_pending_swap_capacity) {
        return g_ctx;
    }
    freeContextLocked();

    sd_ctx_params_t params;
    sd_ctx_params_init(&params);
    params.model_path = path.c_str();
    params.n_threads = threads > 0 ? threads : (int) std::thread::hardware_concurrency();
    // The checkpoint is read once and then kept; mmap keeps the initial read from doubling the
    // resident size, which on a phone with 8 GB is the difference between loading and being killed.
    params.enable_mmap = true;
    if (useSwap) {
        // THE MEMORY RESCUE OUTRANKS THE ACCELERATOR. Mixing a swap-backed arena with GPU offload
        // is the combination that ran out of memory, and the point of the arena is to keep the
        // render alive rather than to make it fast.
        ensure_prism_video_swap_registered();
        g_video_swap_arena.base = static_cast<uint8_t*>(g_pending_swap_base);
        g_video_swap_arena.capacity = g_pending_swap_capacity;
        g_video_swap_arena.used = 0;
        params.backend = "PrismVideoSwap";
    } else if (!g_ctx_backend.empty()) {
        // The accelerator, when one was asked for. Null means auto-fit, which is both the default
        // and what a device that just lost its GPU device (a driver reset) will fall back to on the
        // next load rather than being stuck on a name that no longer resolves.
        params.backend = g_ctx_backend.c_str();
    }

    SD_LOGI(
        "Loading %s (%d threads, backend %s)",
        path.c_str(), params.n_threads,
        useSwap ? "Prism Swap" : (g_ctx_backend.empty() ? "auto" : g_ctx_backend.c_str()));
    g_ctx = new_sd_ctx(&params);
    if (g_ctx == nullptr && useSwap) {
        // A failed arena load must not lose the picture. Retry on ordinary RAM and say so; the
        // caller still gets an image, just without the memory saving.
        SD_LOGE("Prism Swap image load failed; retrying with ordinary CPU/RAM");
        g_video_swap_arena = {};
        g_pending_swap_base = nullptr;
        g_pending_swap_capacity = 0;
        params.backend = g_ctx_backend.empty() ? nullptr : g_ctx_backend.c_str();
        g_ctx = new_sd_ctx(&params);
    }
    if (g_ctx == nullptr) {
        // A backend that cannot be created is not a reason to lose the render: clear it and load
        // again the way auto-fit would.
        if (!g_ctx_backend.empty()) {
            SD_LOGE("Backend '%s' could not be used; retrying with auto-fit", g_ctx_backend.c_str());
            g_ctx_backend.clear();
            params.backend = nullptr;
            g_ctx = new_sd_ctx(&params);
        }
    }
    if (g_ctx == nullptr) {
        SD_LOGE("Could not load %s", path.c_str());
        return nullptr;
    }
    if (!sd_ctx_supports_image_generation(g_ctx)) {
        SD_LOGE("%s loaded but cannot generate images", path.c_str());
        freeContextLocked();
        return nullptr;
    }
    g_ctx_path = path;
    g_ctx_threads = threads;
    g_ctx_swap_base = useSwap ? g_pending_swap_base : nullptr;
    g_ctx_swap_capacity = useSwap ? g_pending_swap_capacity : 0;
    SD_LOGI("Loaded %s (%s)", path.c_str(), sd_get_model_version_name(g_ctx));
    return g_ctx;
}

/// Copies an ARGB jint array into the RGB byte buffer SD's img2img expects.
std::vector<uint8_t> argbToRgb(const jint *src, int width, int height) {
    std::vector<uint8_t> rgb((size_t) width * height * 3);
    for (int i = 0, n = width * height; i < n; ++i) {
        uint32_t px = (uint32_t) src[i];
        rgb[i * 3 + 0] = (uint8_t) ((px >> 16) & 0xFF);
        rgb[i * 3 + 1] = (uint8_t) ((px >> 8) & 0xFF);
        rgb[i * 3 + 2] = (uint8_t) (px & 0xFF);
    }
    return rgb;
}

std::string jstringToUtf8(JNIEnv *env, jstring value) {
    if (value == nullptr) return {};
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeInit(JNIEnv * /*env*/, jclass /*clazz*/) {
    sd_set_log_callback(logCallback, nullptr);
    // Only the sampler's step/steps pair may drive the UI. The generic callback also receives VAE
    // tiling counts (196 tiles for a 256x256 image), which made a four-step render read 196/196.
    sd_set_sample_progress_callback(progressCallback, nullptr);
    SD_LOGI("stable-diffusion.cpp ready: %s", sd_get_system_info());
    // Said out loud once at startup, because "is the GPU even in this build" is otherwise a question
    // that can only be answered by reading a CMake file.
    size_t needed = sd_list_devices(nullptr, 0);
    std::vector<char> devices(needed + 1, '\0');
    if (needed > 0) sd_list_devices(devices.data(), devices.size());
    SD_LOGI("Diffusion devices:\n%s", devices.data());
    return JNI_TRUE;
}

/** The list of devices the diffusion engine can be pointed at, one `name<TAB>description` per line. */
JNIEXPORT jstring JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeDevices(JNIEnv *env, jclass /*clazz*/) {
    size_t needed = sd_list_devices(nullptr, 0);
    std::vector<char> devices(needed + 1, '\0');
    if (needed > 0) sd_list_devices(devices.data(), devices.size());
    return env->NewStringUTF(devices.data());
}

/**
 * Chooses the accelerator: a device name from [nativeDevices], or empty for auto-fit.
 *
 * The loaded context is dropped, because the device is chosen while it is built -- a cached
 * context would otherwise keep rendering on the old one.
 */
JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeSetBackend(
    JNIEnv *env, jclass /*clazz*/, jstring name) {
    std::lock_guard<std::mutex> lock(g_mutex);
    std::string next = jstringToUtf8(env, name);
    if (next == g_ctx_backend) return;
    g_ctx_backend = next;
    freeContextLocked();
}

/**
 * Chooses the arena the next image context allocates its inference buffers from.
 *
 * A direct ByteBuffer is Kotlin's mapping of Prism Swap's inference file. Native keeps pointers
 * into it in the cached context, so the mapping must outlive the context -- SwapRegion owns it for
 * the process, which is why the buffer is not freed after the JNI call. Passing null returns to
 * ordinary RAM and drops any context built on the old arena.
 */
JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeSetSwapBuffer(
    JNIEnv *env, jclass /*clazz*/, jobject buffer) {
    void* base = nullptr;
    size_t capacity = 0;
    if (buffer != nullptr) {
        base = env->GetDirectBufferAddress(buffer);
        const jlong reported = env->GetDirectBufferCapacity(buffer);
        if (base != nullptr && reported > 0) {
            capacity = static_cast<size_t>(reported);
        } else {
            SD_LOGE("Image swap buffer invalid (GetDirectBufferAddress failed) -- using RAM");
            base = nullptr;
        }
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    if (base == g_pending_swap_base && capacity == g_pending_swap_capacity) return;
    g_pending_swap_base = base;
    g_pending_swap_capacity = capacity;
    freeContextLocked();
    if (base != nullptr) {
        SD_LOGI("Image inference buffers routed to Prism Swap (%zu MB)", capacity / (1024 * 1024));
    } else {
        SD_LOGI("Image inference buffers routed to ordinary RAM");
    }
}

JNIEXPORT jstring JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeVersion(JNIEnv *env, jclass /*clazz*/) {
    return env->NewStringUTF(sd_get_system_info());
}

JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeSetVerbose(
    JNIEnv * /*env*/, jclass /*clazz*/, jboolean on) {
    g_verbose.store(on == JNI_TRUE);
}

/**
 * Tells ggml where the separately-compiled CPU kernels live.
 *
 * ANDROID BUILDS ggml AS SEVERAL SHARED OBJECTS, one per ARM feature set, and discovers them by
 * scanning a directory -- the executable's own directory and the working directory are both wrong
 * inside an app, so nothing is found until somebody says where to look. Without this the backend
 * registry is empty and SD fails at model load with "No devices found!", which reads like a broken
 * checkpoint rather than a missing search path. gguf_bridge does the same thing for llama.cpp; SD
 * cannot rely on that having run, so it does it itself.
 */
JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeSetBackendDir(
    JNIEnv *env, jclass /*clazz*/, jstring dir) {
    const std::string path = jstringToUtf8(env, dir);
    if (!path.empty()) {
        ggml_backend_load_all_from_path(path.c_str());
        SD_LOGI("Loaded ggml backends from %s", path.c_str());
    }
}

JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeLoad(
    JNIEnv *env, jclass /*clazz*/, jstring modelPath, jint threads) {
    const std::string path = jstringToUtf8(env, modelPath);
    if (path.empty()) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_mutex);
    return contextLocked(path, threads) != nullptr ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeUnload(JNIEnv * /*env*/, jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    freeContextLocked();
}

/**
 * Renders one image and hands back ARGB pixels, or null.
 *
 * [initPixels] is the previous frame for an img2img pass and `strength` is how far to move away
 * from it (VideoCraft's denoise). A null init image is a plain text-to-image render. The caller
 * already knows the output size, so the array carries pixels only -- no header, no PNG encode, and
 * no round trip through the file system for a frame that may only live for milliseconds.
 */
JNIEXPORT jintArray JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeGenerate(
    JNIEnv *env,
    jclass /*clazz*/,
    jstring modelPath,
    jstring prompt,
    jstring negativePrompt,
    jint width,
    jint height,
    jint steps,
    jfloat cfg,
    jlong seed,
    jfloat strength,
    jintArray initPixels,
    jint initWidth,
    jint initHeight,
    jint threads) {

    const std::string path = jstringToUtf8(env, modelPath);
    const std::string positive = jstringToUtf8(env, prompt);
    const std::string negative = jstringToUtf8(env, negativePrompt);
    if (path.empty() || positive.empty()) return nullptr;

    // The init image is copied before the lock: holding the context mutex while walking a Java
    // array would block a cancel request behind work that has not started yet.
    std::vector<uint8_t> initRgb;
    if (initPixels != nullptr && initWidth > 0 && initHeight > 0) {
        jint *pixels = env->GetIntArrayElements(initPixels, nullptr);
        if (pixels != nullptr) {
            initRgb = argbToRgb(pixels, initWidth, initHeight);
            env->ReleaseIntArrayElements(initPixels, pixels, JNI_ABORT);
        }
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    sd_ctx_t *ctx = contextLocked(path, threads);
    if (ctx == nullptr) return nullptr;

    sd_img_gen_params_t params;
    sd_img_gen_params_init(&params);
    params.prompt = positive.c_str();
    params.negative_prompt = negative.c_str();
    params.width = width;
    params.height = height;
    const std::string adapter = path + ".lcm.safetensors";
    const bool useLcm = width == 768 && height == 1152 && initRgb.empty() &&
                        steps >= 2 && steps <= 8 && std::ifstream(adapter, std::ios::binary).good();
    // Decode overlapping strips of the original 96x144 latent. A single
    // portrait VAE graph requires >6 GiB; automatic retry creates nine tiles.
    if (width == 768 && height == 1152) {
        auto &tiles = params.vae_tiling_params;
        tiles.enabled = true;
        const bool cuda = g_ctx_backend.rfind("CUDA", 0) == 0 && !g_ctx_swap_base;
        tiles.tile_size_w = cuda ? width : 384;
        // Merged LoRA weights can remain in VRAM through VAE decoding.
        tiles.tile_size_h = cuda ? (useLcm ? 448 : 640) : 384;
        tiles.target_overlap = useLcm && cuda ? 0.18f : 0.2f;
    }
    params.seed = (int64_t) seed;
    params.batch_count = 1;
    params.strength = strength <= 0.f ? 0.8f : strength;
    params.sample_params.sample_steps = steps > 0 ? steps : 20;
    // SD-Turbo and other distilled models are trained for cfg 1 and one to four steps; a cfg of 0
    // means "use the model's own guidance", which is what the caller sends when it has no opinion.
    params.sample_params.guidance.txt_cfg = cfg > 0.f ? cfg : 7.f;

    // Opt in per checkpoint by installing the SD 1.5 LCM adapter alongside
    // its weights. Never apply this schedule to ordinary long or img2img runs.
    sd_lora_t lcm{false, 1.f, adapter.c_str()};
    if (useLcm) {
        params.loras = &lcm;
        params.lora_count = 1;
        params.sample_params.sample_method = LCM_SAMPLE_METHOD;
        params.sample_params.scheduler = LCM_SCHEDULER;
        params.sample_params.guidance.txt_cfg = 1.f;
        SD_LOGI("Using local LCM adapter %s", adapter.c_str());
    }

    if (!initRgb.empty()) {
        params.init_image.width = (uint32_t) initWidth;
        params.init_image.height = (uint32_t) initHeight;
        params.init_image.channel = 3;
        params.init_image.data = initRgb.data();
    }

    SD_LOGI(
        "Generating %dx%d, %d steps, cfg %.2f, seed %lld, strength %.2f%s",
        width, height, params.sample_params.sample_steps, params.sample_params.guidance.txt_cfg,
        (long long) seed, params.strength, initRgb.empty() ? " (text2img)" : " (img2img)");

    g_step.store(0);
    g_steps.store(0);
    g_active.store(ctx);

    // TIMED, because "image generation is slow" is only actionable with numbers attached, and the
    // numbers that matter are ms per image and ms per step. The first render after a model load
    // includes the backend's own warm-up (shader module compilation, mostly), which is why the
    // step time is what to compare between accelerators and the total is not.
    const auto started = std::chrono::steady_clock::now();
    sd_image_generation_result_t *result = nullptr;
    const bool ok = generate_image(ctx, &params, &result);
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                             std::chrono::steady_clock::now() - started)
                             .count();
    g_active.store(nullptr);

    const int steps_done = params.sample_params.sample_steps;
    SD_LOGI(
        "Rendered %dx%d in %lld ms (%d steps, %lld ms/step)",
        width, height, (long long) elapsed, steps_done,
        steps_done > 0 ? (long long) elapsed / steps_done : (long long) elapsed);

    if (!ok || result == nullptr || result->count <= 0 || result->items == nullptr) {
        if (result != nullptr) free_sd_image_generation_result(result);
        return nullptr;
    }

    const sd_image_t &image = result->items[0].image;
    const int outW = (int) image.width;
    const int outH = (int) image.height;
    // SAID OUT LOUD, because the caller indexes the returned array with the size it asked for. A
    // frame of a different size is not a frame this bridge can hand back honestly: the receiver
    // would slice it at the wrong stride and the picture would come out sheared. Kotlin rejects the
    // buffer on a size mismatch; this line is what makes the reason findable afterwards.
    if (outW != width || outH != height) {
        SD_LOGE("engine returned %dx%d for a %dx%d request", outW, outH, width, height);
    }
    const int channels = image.channel > 0 ? (int) image.channel : 3;
    jintArray pixels = env->NewIntArray((jsize) (outW * outH));
    if (pixels == nullptr || image.data == nullptr) {
        if (pixels != nullptr) env->DeleteLocalRef(pixels);
        free_sd_image_generation_result(result);
        return nullptr;
    }

    std::vector<jint> argb((size_t) outW * outH);
    for (int i = 0, n = outW * outH; i < n; ++i) {
        const uint8_t *px = image.data + (size_t) i * channels;
        argb[i] = (jint) (0xFF000000u | ((uint32_t) px[0] << 16) | ((uint32_t) px[1] << 8) | px[2]);
    }
    env->SetIntArrayRegion(pixels, 0, (jsize) argb.size(), argb.data());
    free_sd_image_generation_result(result);
    return pixels;
}

/**
 * A whole video clip from a video model (Wan, HunyuanVideo, LingBot, AnimateDiff).
 *
 * A VIDEO MODEL IS SEVERAL FILES, not one checkpoint: the diffusion transformer, its VAE, a text
 * encoder, sometimes a second (high-noise) transformer or a CLIP-vision encoder. They arrive as
 * "role=path" strings; the joined list is the context's cache key, so a second clip from the same
 * model reuses the loaded weights exactly like a second picture does.
 *
 * Answers [frameCount, width, height, ARGB pixels of every frame...], or null.
 */
JNIEXPORT jobject JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeGenerateVideo(
    JNIEnv *env,
    jclass /*clazz*/,
    jobjectArray components,
    jstring prompt,
    jstring negativePrompt,
    jint width,
    jint height,
    jint frames,
    jint fps,
    jint steps,
    jfloat cfg,
    jfloat flowShift,
    jint highNoiseSteps,
    jlong seed,
    jintArray initPixels,
    jint initWidth,
    jint initHeight,
    jint threads,
    jobject swapBuffer) {

    const std::string positive = jstringToUtf8(env, prompt);
    const std::string negative = jstringToUtf8(env, negativePrompt);
    if (positive.empty() || components == nullptr) return nullptr;

    std::string model, diffusion, highNoise, vae, t5xxl, llm, clipVision, motion, key;
    const jsize count = env->GetArrayLength(components);
    for (jsize i = 0; i < count; ++i) {
        auto item = (jstring) env->GetObjectArrayElement(components, i);
        const std::string entry = jstringToUtf8(env, item);
        env->DeleteLocalRef(item);
        const size_t eq = entry.find('=');
        if (eq == std::string::npos) continue;
        const std::string role = entry.substr(0, eq), value = entry.substr(eq + 1);
        if (role == "model") model = value;
        else if (role == "diffusion") diffusion = value;
        else if (role == "high_noise") highNoise = value;
        else if (role == "vae") vae = value;
        else if (role == "t5xxl") t5xxl = value;
        else if (role == "llm") llm = value;
        else if (role == "clip_vision") clipVision = value;
        else if (role == "motion") motion = value;
        else continue;
        key += entry + "\n";
    }
    if (diffusion.empty() && model.empty()) return nullptr;

    std::vector<uint8_t> initRgb;
    if (initPixels != nullptr && initWidth > 0 && initHeight > 0) {
        jint *pixels = env->GetIntArrayElements(initPixels, nullptr);
        if (pixels != nullptr) {
            initRgb = argbToRgb(pixels, initWidth, initHeight);
            env->ReleaseIntArrayElements(initPixels, pixels, JNI_ABORT);
        }
    }

    // The direct ByteBuffer is Kotlin's mapping of Prism Swap's video file. It stays reachable for
    // the whole synchronous call, and the mapping itself outlives it in SwapRegion, so native may
    // keep pointers into it in the cached context.
    void* swapBase = nullptr;
    size_t swapCapacity = 0;
    if (swapBuffer != nullptr) {
        void* base = env->GetDirectBufferAddress(swapBuffer);
        const jlong capacity = env->GetDirectBufferCapacity(swapBuffer);
        if (base != nullptr && capacity > 0) {
            swapBase = base;
            swapCapacity = static_cast<size_t>(capacity);
        } else {
            SD_LOGE("Video swap buffer invalid (GetDirectBufferAddress failed) -- using RAM");
        }
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ctx == nullptr || g_ctx_path != key || g_ctx_threads != threads ||
        g_ctx_swap_base != swapBase || g_ctx_swap_capacity != swapCapacity) {
        freeContextLocked();
        bool useSwap = swapBase != nullptr;
        if (useSwap) {
            ensure_prism_video_swap_registered();
            g_video_swap_arena.base = static_cast<uint8_t*>(swapBase);
            g_video_swap_arena.capacity = swapCapacity;
            g_video_swap_arena.used = 0;
        }
        sd_ctx_params_t params;
        sd_ctx_params_init(&params);
        auto set = [](const std::string &s) { return s.empty() ? nullptr : s.c_str(); };
        params.model_path = set(model);
        params.diffusion_model_path = set(diffusion);
        params.high_noise_diffusion_model_path = set(highNoise);
        params.vae_path = set(vae);
        params.t5xxl_path = set(t5xxl);
        params.llm_path = set(llm);
        params.clip_vision_path = set(clipVision);
        params.motion_module_path = set(motion);
        params.n_threads = threads > 0 ? threads : (int) std::thread::hardware_concurrency();
        // A 14B transformer is many gigabytes; mmap lets the kernel page it instead of copying it.
        params.enable_mmap = true;
        if (useSwap) {
            // Takes priority over the user's accelerator choice: this is the memory rescue, and
            // mixing it with GPU offload is the combination that just OOMed.
            params.backend = "PrismVideoSwap";
        } else if (!g_ctx_backend.empty()) {
            params.backend = g_ctx_backend.c_str();
        }
        SD_LOGI("Loading video model %s%s%s", diffusion.empty() ? model.c_str() : diffusion.c_str(),
                highNoise.empty() ? "" : " (+ high-noise expert)",
                useSwap ? " via Prism Swap" : "");
        g_ctx = new_sd_ctx(&params);
        if (g_ctx == nullptr && useSwap) {
            SD_LOGE("Prism Swap video load failed; retrying with ordinary CPU/RAM");
            useSwap = false;
            g_video_swap_arena = {};
            params.backend = g_ctx_backend.empty() ? nullptr : g_ctx_backend.c_str();
            g_ctx = new_sd_ctx(&params);
        }
        if (g_ctx == nullptr && !g_ctx_backend.empty()) {
            g_ctx_backend.clear();
            params.backend = nullptr;
            g_ctx = new_sd_ctx(&params);
        }
        if (g_ctx == nullptr) {
            SD_LOGE("Could not load the video model");
            return nullptr;
        }
        if (!sd_ctx_supports_video_generation(g_ctx)) {
            SD_LOGE("The model loaded but cannot generate video");
            freeContextLocked();
            return nullptr;
        }
        g_ctx_swap_base = useSwap ? swapBase : nullptr;
        g_ctx_swap_capacity = useSwap ? swapCapacity : 0;
        g_ctx_path = key;
        g_ctx_threads = threads;
    }
    sd_ctx_t *ctx = g_ctx;

    sd_vid_gen_params_t params;
    sd_vid_gen_params_init(&params);
    params.prompt = positive.c_str();
    params.negative_prompt = negative.c_str();
    params.width = width;
    params.height = height;
    params.seed = (int64_t) seed;
    params.video_frames = frames > 0 ? frames : 33;
    if (fps > 0) params.fps = fps;
    params.sample_params.sample_method = EULER_SAMPLE_METHOD;
    params.sample_params.sample_steps = steps > 0 ? steps : 20;
    if (cfg > 0.f) params.sample_params.guidance.txt_cfg = cfg;
    if (flowShift > 0.f) params.sample_params.flow_shift = flowShift;
    if (!highNoise.empty()) {
        params.high_noise_sample_params.sample_method = EULER_SAMPLE_METHOD;
        params.high_noise_sample_params.sample_steps = highNoiseSteps > 0 ? highNoiseSteps : params.sample_params.sample_steps;
        if (cfg > 0.f) params.high_noise_sample_params.guidance.txt_cfg = cfg;
        if (flowShift > 0.f) params.high_noise_sample_params.flow_shift = flowShift;
    }
    if (!initRgb.empty()) {
        params.init_image.width = (uint32_t) initWidth;
        params.init_image.height = (uint32_t) initHeight;
        params.init_image.channel = 3;
        params.init_image.data = initRgb.data();
    }

    SD_LOGI("Generating video %dx%d, %d frames, %d steps%s", width, height, params.video_frames,
            params.sample_params.sample_steps, initRgb.empty() ? "" : " (from a picture)");
    g_step.store(0);
    g_steps.store(0);
    g_active.store(ctx);
    sd_video_generation_result_t *result = nullptr;
    const bool ok = generate_video(ctx, &params, &result);
    g_active.store(nullptr);

    if (!ok || result == nullptr || result->frame_count <= 0 || result->frames == nullptr) {
        if (result != nullptr) free_sd_video_generation_result(result);
        return nullptr;
    }
    const int n = result->frame_count;
    const int outW = (int) result->frames[0].width;
    const int outH = (int) result->frames[0].height;
    const size_t plane = (size_t) outW * outH;

    // A DIRECT BUFFER, NOT A JINT ARRAY. The old code allocated an int[] of every frame on the Java
    // heap, and Kotlin then copied each frame out of it into another int[] -- for a 1280x704,
    // 33-frame clip that is two ~120 MB heap allocations alive at the same time, enough to kill an
    // Android process before the render reaches the frame sink. Native memory is not subject to
    // the managed-heap ceiling; the Kotlin side decodes ONE frame at a time and frees this buffer
    // in a finally block. Header: three native-endian int32 values (n, width, height), followed by
    // n frames of native-endian ARGB ints.
    const size_t headerBytes = 3 * sizeof(int32_t);
    const size_t frameBytes = plane * 4;
    const size_t total = headerBytes + frameBytes * (size_t) n;
    void* memory = std::malloc(total);
    if (memory == nullptr) {
        SD_LOGE("Could not allocate %zu bytes for %d video frames", total, n);
        free_sd_video_generation_result(result);
        return nullptr;
    }
    int32_t* head = static_cast<int32_t*>(memory);
    head[0] = n;
    head[1] = outW;
    head[2] = outH;
    uint8_t* dst = static_cast<uint8_t*>(memory) + headerBytes;
    std::vector<jint> argb(plane);
    for (int f = 0; f < n; ++f) {
        const sd_image_t &image = result->frames[f];
        const int channels = image.channel > 0 ? (int) image.channel : 3;
        if (image.data == nullptr || (int) image.width != outW || (int) image.height != outH) {
            std::fill(argb.begin(), argb.end(), (jint) 0xFF000000u);
        } else {
            for (size_t i = 0; i < plane; ++i) {
                const uint8_t *px = image.data + i * channels;
                argb[i] = (jint) (0xFF000000u | ((uint32_t) px[0] << 16) | ((uint32_t) px[1] << 8) | px[2]);
            }
        }
        std::memcpy(dst + (size_t) f * frameBytes, argb.data(), frameBytes);
    }
    free_sd_video_generation_result(result);

    jobject direct = env->NewDirectByteBuffer(memory, (jlong) total);
    if (direct == nullptr) {
        SD_LOGE("NewDirectByteBuffer failed for %zu bytes", total);
        std::free(memory);
    }
    return direct;
}

/** Frees the native memory behind a buffer returned by nativeGenerateVideo. */
JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeFreeVideoBuffer(
    JNIEnv *env, jclass /*clazz*/, jobject buffer) {
    if (buffer == nullptr) return;
    void* base = env->GetDirectBufferAddress(buffer);
    if (base != nullptr) std::free(base);
}

/** The sampling step the current render is on, and its total. Zero before sampling starts. */
JNIEXPORT jintArray JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeProgress(JNIEnv *env, jclass /*clazz*/) {
    jint values[2] = {g_step.load(), g_steps.load()};
    jintArray out = env->NewIntArray(2);
    if (out != nullptr) env->SetIntArrayRegion(out, 0, 2, values);
    return out;
}

/** Asks SD to stop the render in flight. Safe to call from any thread, including none running one. */
JNIEXPORT void JNICALL
Java_com_prism_launcher_diffusion_StableDiffusion_nativeCancel(JNIEnv * /*env*/, jclass /*clazz*/) {
    sd_ctx_t *ctx = g_active.load();
    if (ctx != nullptr) sd_cancel_generation(ctx, SD_CANCEL_ALL);
}

}  // extern "C"
