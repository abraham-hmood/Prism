cmake_minimum_required(VERSION 3.22.1)
project(gguf_bridge)

# RandomX's JIT backends are hand-written .S assembly. Capital-S means
# assembly-with-preprocessor, which clang handles natively once ASM is an enabled language.
# (RandomX's own build script marks these files LANGUAGE C to placate ccache, which under the
# NDK passes -x c and makes clang try to compile assembly as C -- so that trick is not copied.)
enable_language(ASM)

find_library(log-lib log)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ── OPTIMISATION IS NOT OPTIONAL, EVEN IN A DEBUG BUILD ───────────────────────────────────────
#
# Gradle sets CMAKE_BUILD_TYPE=Debug for the debug variant, and the NDK's Debug flags are `-g`
# alone: no -O at all. clang then defaults to -O0, which for ggml is not a mild slowdown, it is a
# different program. The quantised matmul kernels are written to be INLINED and AUTO-VECTORISED --
# ggml_vec_dot_q4_K_q8_K is a loop over blocks whose entire performance comes from the compiler
# unrolling it and emitting SDOT/SMMLA. At -O0 every one of those loops calls a function per block
# and spills to the stack between iterations.
#
# MEASURED, Galaxy S22 (SM-S901U), DeepSeek-R1-Distill-Qwen-1.5B Q5_K_M, CPU backend, 4 threads:
#
#     CMAKE_BUILD_TYPE=Debug, no -O (what shipped)      0.1 tok/s   (7.4 s per token)
#     -O3                                               22-24 tok/s  (see PRISM_ZOMBIE notes)
#
# Two hundred times. Not a tuning difference -- the debug APK was, for local inference, unusable,
# and every "the AI is slow" report from a debug build was this line and nothing else. Optimisation
# is therefore forced on for the Debug configuration across every vendored library (llama, ggml,
# whisper, stable-diffusion), and -g is kept so breakpoints and symbol names still work: -O3 with
# debug info is what a RelWithDebInfo build does, and it debugs fine.
#
# FORCE, AND SET AS CACHE ENTRY: ndk-build's toolchain file assigns CMAKE_C_FLAGS_DEBUG itself, and
# a plain set() before add_subdirectory() would be overwritten when the toolchain is re-read for
# the subprojects. A FORCEd cache entry survives that and propagates to every add_subdirectory
# below, which is required -- ggml is the subproject that matters.
if (CMAKE_BUILD_TYPE STREQUAL "Debug")
    # BOTH the cache entry AND a plain variable. The NDK's android.toolchain.cmake sets these as
    # NORMAL variables, and a normal variable shadows a cache entry of the same name -- so
    # set(... CACHE ... FORCE) on its own changed the cache, left the effective value at "-g", and
    # the build stayed at -O0 while looking fixed in CMakeCache.txt. Setting the plain variable is
    # what actually wins.
    set(CMAKE_C_FLAGS_DEBUG   "-O3 -g" CACHE STRING "" FORCE)
    set(CMAKE_CXX_FLAGS_DEBUG "-O3 -g" CACHE STRING "" FORCE)
    set(CMAKE_ASM_FLAGS_DEBUG "-O3 -g" CACHE STRING "" FORCE)
    set(CMAKE_C_FLAGS_DEBUG   "-O3 -g")
    set(CMAKE_CXX_FLAGS_DEBUG "-O3 -g")
    set(CMAKE_ASM_FLAGS_DEBUG "-O3 -g")
endif()

# ── Local LLM inference: arm64-v8a only ─────────────────────────────────────
#
# llama.cpp with the OpenCL backend is a large, heavily arch-specific build, and it has only ever
# been built and tested here for arm64-v8a. Prism now ships four ABIs so RandomX can run
# everywhere (see below), and building llama.cpp four times would multiply build time for three
# ABIs that essentially no real device uses -- armeabi-v7a is legacy 32-bit, x86/x86_64 are
# emulators and a handful of Chromebooks.
#
# Failing to load is ALREADY HANDLED: GgufInferenceService.loadLibrary catches the
# UnsatisfiedLinkError and reports local .gguf inference as unavailable rather than crashing. So
# on a non-arm64 device the app runs with cloud/other inference paths and no local GGUF, which is
# an honest degradation rather than a broken install.
if (ANDROID_ABI STREQUAL "arm64-v8a")

    # GGML_MAX_NAME IS 160 FOR THIS WHOLE BUILD, not llama.cpp's default of 64.
    #
    # stable-diffusion.cpp names its tensors after the model's own parameter names --
    # `double_blocks.0.img_attn.qkv.weight` and longer -- and refuses to compile against a ggml
    # whose name field would truncate them (a static_assert in its ggml_extend.h). The field is
    # inside ggml_tensor, so it is an ABI decision: every library that touches ggml in this process
    # has to agree. Setting it here, before llama.cpp is added, means ggml itself, llama, whisper
    # and SD are all built with the same struct layout; the cost is 96 bytes per tensor node.
    # ggml.h only defines the macro if it is not already defined, so this is the supported way in.
    add_compile_definitions(GGML_MAX_NAME=160)

    # Keep the vendored llama.cpp build limited to the core inference library —
    # common/examples/tools/tests are already skipped automatically since
    # LLAMA_STANDALONE is OFF when included via add_subdirectory(), but OpenMP
    # is opted out explicitly: it needs a matched libomp on NDK for no real
    # benefit at the thread counts a phone runs with.
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

    # GPU offload via OpenCL — the same backend OGAM uses for Android GPU acceleration. It
    # needs only these two small vendored Khronos repos, built from source in-tree just like
    # llama.cpp itself. On-device, the loader dlopens the GPU vendor's real libOpenCL.so at
    # runtime — if none exists, model load falls back to CPU (see nativeLoadModel's GPU->CPU
    # retry in gguf_bridge.cpp), so this is safe on any device. That fallback is load-bearing
    # on Samsung hardware, which exposes no OpenCL platform to apps at all; GPU offload there
    # comes from Vulkan instead — see the block below.
    set(OPENCL_ICD_LOADER_HEADERS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/opencl-headers" CACHE PATH "" FORCE)
    set(OPENCL_ICD_LOADER_BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
    add_subdirectory(opencl-icd-loader)

    # Pre-seed the cache vars CMake's bundled FindOpenCL.cmake module searches for, so
    # ggml-opencl's find_package(OpenCL REQUIRED) resolves to our in-tree loader target
    # instead of searching (and failing to find anything on) the cross-compile host.
    set(OpenCL_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/opencl-headers" CACHE PATH "" FORCE)
    set(OpenCL_LIBRARY "OpenCL" CACHE STRING "" FORCE)
    set(GGML_OPENCL ON CACHE BOOL "" FORCE)

    # ggml-opencl's kernel-embedding step shells out to Python at configure time. The Gradle
    # daemon's process environment doesn't reliably inherit an interactive shell's PATH, so
    # point CMake at a known-good interpreter explicitly rather than relying on PATH search.
    find_program(GGUF_BRIDGE_PYTHON3 NAMES python3 python
        PATHS "$ENV{LOCALAPPDATA}/Microsoft/WindowsApps" "$ENV{LOCALAPPDATA}/Programs/Python/Python313"
        NO_CMAKE_FIND_ROOT_PATH)
    if (GGUF_BRIDGE_PYTHON3)
        set(Python3_EXECUTABLE "${GGUF_BRIDGE_PYTHON3}" CACHE FILEPATH "" FORCE)
    endif()

    # Optional NPU backend: llama.cpp's own ggml-hexagon (Qualcomm Hexagon HTP/DSP) — the same
    # backend OGAM uses for NPU acceleration. Unlike OpenCL above, this genuinely requires a full,
    # licensed Qualcomm Hexagon SDK (headers + DSP toolchain), gated behind developer registration —
    # not something that can be silently vendored. When HEXAGON_SDK_ROOT isn't set (the normal case,
    # including this build), this block is a complete no-op and the rest of the build is untouched.
    # When it IS set, mainline ggml's own unmodified ggml-hexagon build logic takes over — see
    # hexagon-htp-prebuilt/README.md for what's been pre-vendored to help a future, lighter-weight
    # path that only needs SDK headers.
    if (NOT DEFINED HEXAGON_SDK_ROOT AND DEFINED ENV{HEXAGON_SDK_ROOT})
        set(HEXAGON_SDK_ROOT "$ENV{HEXAGON_SDK_ROOT}")
    endif()
    if (DEFINED HEXAGON_SDK_ROOT AND IS_DIRECTORY "${HEXAGON_SDK_ROOT}")
        message(STATUS "HEXAGON_SDK_ROOT found (${HEXAGON_SDK_ROOT}) — building with NPU/Hexagon support")
        set(GGML_HEXAGON ON CACHE BOOL "" FORCE)
        set(HEXAGON_SDK_ROOT "${HEXAGON_SDK_ROOT}" CACHE PATH "" FORCE)
        if (NOT DEFINED HEXAGON_TOOLS_ROOT AND DEFINED ENV{HEXAGON_TOOLS_ROOT})
            set(HEXAGON_TOOLS_ROOT "$ENV{HEXAGON_TOOLS_ROOT}" CACHE PATH "" FORCE)
        endif()
    else()
        message(STATUS "HEXAGON_SDK_ROOT not set — building without NPU/Hexagon support (expected/normal; see hexagon-htp-prebuilt/README.md)")
    endif()

    # ── GPU offload via Vulkan: OFF BY DEFAULT, AND WHY ─────────────────────
    #
    # It was built and tried, and on the reference device it cannot work: ggml-vulkan allocates
    # every device buffer through `vkGetBufferDeviceAddress`, which is core Vulkan 1.2, with no
    # fallback. The reference phone (Galaxy S22, Adreno 730, driver 615.0) reports Vulkan 1.1, so
    # that dispatch entry is null and the FIRST buffer allocation jumps to address zero.
    #
    # MEASURED: with backend "Vulkan0" the app process dies in `vk::Device::getBufferAddress`
    # (inside `ggml_vk_create_buffer`) 4 s into checkpoint load. It is worse than a non-starter: a
    # SIGSEGV cannot be caught, so stable-diffusion.cpp's own "this device could not be created,
    # retry on the CPU" fallback never runs -- the whole app goes down. And with Vulkan merely
    # *present* it also happens on an OpenCL render, because sd.cpp's model manager spreads weight
    # blocks across every registered device, so one Vulkan buffer allocation is enough.
    #
    # The accelerator this hardware actually has is OpenCL (the Adreno driver, OpenCL 3.0, reached
    # by NOT packaging our own ICD loader -- see the jniLibs excludes in app/build.gradle.kts).
    #
    # The backend is still buildable for a driver that does expose Vulkan 1.2:
    #     ./gradlew assembleDebug -Pprism.vulkan=true
    #
    # MUST PRECEDE add_subdirectory(llama.cpp): ggml reads these cache variables while its own
    # CMakeLists is being processed, and the backend is created there — not by this file.
    include("${CMAKE_CURRENT_SOURCE_DIR}/vulkan.cmake")
    prism_enable_vulkan_backend()

    # ggml's RPC backend: what makes one model run across several phones.
    #
    # It turns a peer into a DEVICE -- tensors are allocated on it and graphs are dispatched to it
    # over a socket, exactly as they would be to a second GPU. llama.cpp then spreads a model's
    # layers across however many devices it is given, so a model too large for one phone's RAM runs
    # with its later layers living on another phone. Weights are uploaded at load time, which is
    # why a contributing peer never needs the model file.
    #
    # This is upstream ggml code, not something Prism implements: the protocol, the serialisation
    # and the graph dispatch are all already written and tested. What Prism adds is the mesh
    # negotiation that decides which peers take part (see MeshComputeRegistry).
    set(GGML_RPC ON CACHE BOOL "" FORCE)

    # ── CPU feature dispatch, which is worth more than every other option here combined ─────────
    #
    # MEASURED on a Galaxy S22 (Snapdragon 8 Gen 1) with DeepSeek-R1-Distill-Qwen-1.5B Q4_K_M,
    # prompt processing and token generation, tokens/sec:
    #
    #     baseline ARMv8 (what this build produced before)   12.7 pp    7.4 tg
    #     +dotprod +fp16                                     52.3 pp   15.9 tg
    #
    # Four times the prompt speed and better than twice the generation speed, from nothing but
    # telling the compiler which instructions the CPU has.
    #
    # WHY IT WAS SLOW. ggml-cpu picks its ARM architecture flags in ggml/src/ggml-cpu/CMakeLists.txt.
    # GGML_NATIVE is off for a cross-compile -- correctly, since -mcpu=native would describe this
    # build machine -- and with neither GGML_CPU_ARM_ARCH nor GGML_CPU_ALL_VARIANTS set, that leaves
    # ARCH_FLAGS empty. Empty means baseline ARMv8-A: no SDOT, no SMMLA, no fp16 arithmetic. The
    # Q4_K_M kernels then take their generic NEON path, and `llvm-objdump -d libggml-cpu.so | grep
    # sdot` found exactly zero dot-product instructions in the shipped library. cmake said so too:
    # "Performing Test HAVE_DOTPROD - Failed".
    #
    # WHY NOT JUST HARDCODE THE FLAGS. Because -march=armv8.2-a+dotprod compiles SDOT into the
    # binary unconditionally, and dotprod is OPTIONAL in ARMv8.2: Snapdragon 845 and the whole
    # Cortex-A75/A55 generation do not have it. Those phones would take SIGILL on the first matmul.
    # Prism's minSdk is 26, so they are in range, and "fast on a 2022 phone, crashes on a 2018 one"
    # is not a trade worth making.
    #
    # SO: DISPATCH AT RUNTIME. GGML_CPU_ALL_VARIANTS builds one ggml-cpu per feature set -- upstream
    # ships an Android-specific ladder, from android_armv8.0_1 up to android_armv9.2_2 -- and each
    # one carries a ggml_backend_score() that reads the CPU's own HWCAP bits through getauxval and
    # returns zero if this machine cannot run it (ggml-cpu/arch/arm/cpu-feats.cpp). At startup ggml
    # dlopens each and keeps the highest scorer. Every phone gets the best kernels it can execute and
    # no phone gets an instruction it lacks.
    #
    # Two consequences to know about:
    #
    #   - GGML_BACKEND_DL requires BUILD_SHARED_LIBS, so ggml and llama become shared libraries and
    #     each CPU variant is its own lib*.so in the APK. That is a few megabytes per variant; see
    #     the variant list trimming below.
    #   - The backends are found by scanning a DIRECTORY, and ggml's default guesses (the executable's
    #     directory, the working directory) are both wrong inside an Android app -- argv[0] is
    #     /system/bin/app_process64. gguf_bridge.cpp therefore calls
    #     ggml_backend_load_all_from_path(nativeLibraryDir) before touching a backend, and
    #     GgufInferenceService passes that path down. Without that call the registry finds nothing
    #     and inference has no backend at all, so the two changes are a pair.
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)

    add_subdirectory(llama.cpp)

    add_library(gguf_bridge SHARED gguf_bridge.cpp)

    target_include_directories(gguf_bridge PRIVATE
        llama.cpp/include
        llama.cpp/ggml/include
        # ggml-backend-impl.h/ggml-cpu.h -- internal headers, not exported by the ggml/llama targets'
        # own PUBLIC include dirs. Needed only for the Prism Swap pseudo-device (Tier 2 of the RAM/
        # swap fix) -- see gguf_bridge.cpp's "Prism Swap pseudo-device" block for why a custom
        # ggml_backend_device is built from these directly rather than through the public API alone.
        llama.cpp/ggml/src
    )


    target_link_libraries(gguf_bridge
        llama
        ggml
        ${log-lib}
    )

    # whisper.cpp, for local dictation (PHASE 36).
    #
    # INSIDE THIS BLOCK BECAUSE IT NEEDS THE ggml TARGET that add_subdirectory(llama.cpp) above
    # defines. Only whisper's own translation unit is vendored, not its bundled ggml -- two ggml
    # revisions in one process is a crash inside tensor code that names neither library. The same
    # reasoning, and the same three vendored files, as the desktop build; see
    # desktop/src/main/cpp/whisper/CMakeLists.txt.
    #
    # THIS IS WHAT MAKES THE PLAN'S CLAIM TRUE: the same model transcribes identically here and on a
    # desktop, which SpeechRecognizer -- a different implementation on every OEM build -- cannot.
    add_library(whisper_bridge SHARED
        whisper.cpp/src/whisper.cpp
        # Included unconditionally by whisper.cpp, unlike the guarded CoreML/OpenVINO backends. Its
        # body is guarded by __APPLE__ && __aarch64__, so on Android it compiles to stubs -- but the
        # symbols still have to link.
        whisper.cpp/src/aneforge/whisper-aneforge.cpp
        whisper_bridge.cpp
    )

    target_include_directories(whisper_bridge PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}
        whisper.cpp/include
        whisper.cpp/src
    )

    # WHISPER_VERSION is defined by upstream's CMakeLists, which is not vendored. Pinned to the
    # revision actually here, so whisper_version() reports the truth.
    target_compile_definitions(whisper_bridge PRIVATE WHISPER_VERSION="1.9.4")

    target_link_libraries(whisper_bridge
        ggml
        ${log-lib}
    )

    # ── Local image generation: stable-diffusion.cpp ─────────────────────────
    #
    # BEFORE THIS, Prism had no diffusion engine of its own on Android either: image generation
    # went through MediaPipe (which wants a `.task` bundle and cannot do img2img) or through Nora's
    # predictive-coding imagery, which is not a diffusion model and does not produce a photograph.
    # SD-Turbo, SD 1.5 and the SDXL family are all ordinary checkpoints that stable-diffusion.cpp
    # loads directly, and it does text-to-image AND img2img -- the two things VideoCraft needs to
    # make a frame from a prompt and then carry it forward to the next keyframe.
    #
    # Inside the arm64 block for the same reason llama.cpp is: it compiles against the ggml defined
    # above, and that ggml only exists for arm64-v8a. On other ABIs the Kotlin side finds no
    # library and reports local diffusion as unavailable instead of crashing.
    set(PRISM_GGML_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp" CACHE PATH "" FORCE)
    include("${CMAKE_CURRENT_SOURCE_DIR}/sd.cmake")
    prism_add_stable_diffusion(sd_bridge "${CMAKE_CURRENT_SOURCE_DIR}/sd_bridge.cpp")
    target_link_libraries(sd_bridge PRIVATE ${log-lib})

endif()

# Nora's predictive-coding kernels. Deliberately a separate library with no llama.cpp or ggml
# dependency: it is a few hundred lines of plain float arithmetic, and linking it against the
# inference stack would mean a failure to build llama could take Nora's accelerator down with
# it, for nothing gained.
#
# -O3 and NEON, but explicitly NOT -ffast-math. The kernels guarantee bit-identical results to
# the Kotlin implementation, and fast-math permits exactly the reassociation that would void
# that guarantee. Vectorization does not need it here — see the note at the head of the file.
add_library(nora_conv SHARED nora_conv.cpp)

target_compile_options(nora_conv PRIVATE
    -O3
    -fno-fast-math
    -fno-unsafe-math-optimizations
)

if (ANDROID_ABI STREQUAL "arm64-v8a")
    # NEON is mandatory on arm64, so this only asks the vectorizer to use what is already there.
    target_compile_options(nora_conv PRIVATE -ftree-vectorize)
endif()

target_link_libraries(nora_conv ${log-lib})

# ── RandomX ─────────────────────────────────────────────────────────────────
#
# Built for EVERY ABI, which is the point of shipping more than arm64: RandomX is the one mining
# algorithm a CPU is genuinely competitive at, and it is small, self-contained C/C++ with no
# external dependencies -- the opposite of llama.cpp on both counts.
#
# THE SOURCE LIST IS DECLARED HERE rather than pulled in with add_subdirectory. RandomX's own
# CMakeLists also defines three host executables (randomx-tests, randomx-codegen,
# randomx-benchmark) which are meaningless inside an APK, and the Android Gradle plugin builds
# every target CMake declares -- EXCLUDE_FROM_ALL does not stop it. Declaring the library directly
# is a few lines and gives exact control over what ships.
set(RANDOMX_DIR ${CMAKE_CURRENT_SOURCE_DIR}/randomx)

set(randomx_sources
    ${RANDOMX_DIR}/src/aes_hash.cpp
    ${RANDOMX_DIR}/src/argon2_ref.c
    ${RANDOMX_DIR}/src/argon2_ssse3.c
    ${RANDOMX_DIR}/src/argon2_avx2.c
    ${RANDOMX_DIR}/src/bytecode_machine.cpp
    ${RANDOMX_DIR}/src/cpu.cpp
    ${RANDOMX_DIR}/src/dataset.cpp
    ${RANDOMX_DIR}/src/soft_aes.cpp
    ${RANDOMX_DIR}/src/virtual_memory.c
    ${RANDOMX_DIR}/src/vm_interpreted.cpp
    ${RANDOMX_DIR}/src/allocator.cpp
    ${RANDOMX_DIR}/src/assembly_generator_x86.cpp
    ${RANDOMX_DIR}/src/instruction.cpp
    ${RANDOMX_DIR}/src/randomx.cpp
    ${RANDOMX_DIR}/src/superscalar.cpp
    ${RANDOMX_DIR}/src/vm_compiled.cpp
    ${RANDOMX_DIR}/src/vm_interpreted_light.cpp
    ${RANDOMX_DIR}/src/argon2_core.c
    ${RANDOMX_DIR}/src/blake2_generator.cpp
    ${RANDOMX_DIR}/src/instructions_portable.cpp
    ${RANDOMX_DIR}/src/reciprocal.c
    ${RANDOMX_DIR}/src/virtual_machine.cpp
    ${RANDOMX_DIR}/src/vm_compiled_light.cpp
    ${RANDOMX_DIR}/src/blake2/blake2b.c
)

# The JIT is per-architecture, and only two of the four Android ABIs have one. The others fall
# back to RandomX's portable interpreter -- several times slower, but correct and always available.
# This mirrors the arch detection in RandomX's own build script.
if (ANDROID_ABI STREQUAL "arm64-v8a")
    list(APPEND randomx_sources
        ${RANDOMX_DIR}/src/jit_compiler_a64_static.S
        ${RANDOMX_DIR}/src/jit_compiler_a64.cpp)
    # Hardware AES. Mandatory on armv8 with the crypto extension; RandomX falls back to its
    # software AES at runtime on the rare chip without it.
    set(RANDOMX_ARCH_FLAGS -march=armv8-a+crypto)
elseif (ANDROID_ABI STREQUAL "x86_64")
    list(APPEND randomx_sources
        ${RANDOMX_DIR}/src/jit_compiler_x86_static.S
        ${RANDOMX_DIR}/src/jit_compiler_x86.cpp)
    set(RANDOMX_ARCH_FLAGS -maes -mssse3)
    set_source_files_properties(${RANDOMX_DIR}/src/argon2_ssse3.c PROPERTIES COMPILE_FLAGS -mssse3)
    set_source_files_properties(${RANDOMX_DIR}/src/argon2_avx2.c PROPERTIES COMPILE_FLAGS -mavx2)
else()
    # armeabi-v7a and x86: interpreter only, no JIT backend exists for either.
    set(RANDOMX_ARCH_FLAGS "")
endif()

add_library(randomx STATIC ${randomx_sources})

target_include_directories(randomx PUBLIC ${RANDOMX_DIR}/src)

target_compile_options(randomx PRIVATE -O3 ${RANDOMX_ARCH_FLAGS})

set_property(TARGET randomx PROPERTY POSITION_INDEPENDENT_CODE ON)
set_property(TARGET randomx PROPERTY CXX_STANDARD 11)
set_property(TARGET randomx PROPERTY CXX_STANDARD_REQUIRED ON)

add_library(randomx_jni SHARED randomx_jni.cpp)

target_link_libraries(randomx_jni randomx ${log-lib})

# ── Node.js runtime for the editor's extension host ─────────────────────────
#
# NOT HERE, AND NOT A LIBRARY. The editor's Node host is a real `node` binary inside the PRoot
# Ubuntu guest installed by NodeInstaller; NodeRuntime launches it as a child process and talks to
# it over a loopback socket. The old libnode.so/JNI bridge was removed with this change: it was
# never built in this repository, it could only ever start once per process (node::Start does not
# return), and it could not exec a bundled tool from app storage -- which is most of what a Node
# extension host is for. See NodeRuntime's class comment.

# ── PRISM VR: the OpenXR runtime ─────────────────────────────────────────────
#
# The `vr` flavor's renderer (VR_IMPLEMENTATION.md, Phase 2). Off by default, so the `phone` build
# compiles no XR code and packages no XR library; app/build.gradle.kts turns it on with -DPRISM_XR=ON
# inside the `vr` flavor only.
#
# THE OPENXR LOADER IS NOT LINKED. libopenxr_loader.so arrives in the APK from the
# org.khronos.openxr:openxr_loader_for_android AAR, which is jniLibs that Gradle packages and does not
# put on CMake's link path. prism_xr.cpp opens it with dlopen and resolves every entry point through
# xrGetInstanceProcAddr, so this target links only EGL, GLESv3 and log -- all of which the NDK provides.
#
# ARM64 ONLY, for the same reason llama.cpp is: every standalone headset is arm64, and an XR renderer
# built for an emulator would be one that can never create a session.
option(PRISM_XR "Build the OpenXR runtime used by the vr flavor" OFF)
if (PRISM_XR)
    if (ANDROID_ABI STREQUAL "arm64-v8a")
        add_library(prism_xr SHARED
            ${CMAKE_CURRENT_SOURCE_DIR}/../../vr/cpp/prism_xr.cpp
            ${CMAKE_CURRENT_SOURCE_DIR}/../../vr/cpp/prism_world.cpp)
        target_include_directories(prism_xr PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../vr/cpp)
        # OpenXR initialises its structs as `{XR_TYPE_X}` and relies on every other field being zero,
        # so the missing-field-initializer warning is noise from the API's own idiom.
        target_compile_options(prism_xr PRIVATE -Wno-missing-field-initializers)
        target_link_libraries(prism_xr PRIVATE ${log-lib} EGL GLESv3 android)
    else()
        message(STATUS "prism_xr: skipped for ${ANDROID_ABI}, headsets are arm64")
    endif()
endif()
