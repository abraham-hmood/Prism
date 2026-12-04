// ── PRISM VR: the OpenXR runtime Prism owns ───────────────────────────────────────────────────────
//
// VR_IMPLEMENTATION.md, Phase 2. An OpenXR instance and session, local and stage reference spaces, the
// stereo view configuration, swapchains, and a frame loop on its own thread that waits on the runtime's
// prediction time, renders both eyes and submits them as a projection layer. No engine.
//
// ── WHY THE LOADER IS dlopen'd AND NOT LINKED ─────────────────────────────────────────────────────
//
// OpenXR apps do not link a runtime, they discover one: the Khronos loader (`libopenxr_loader.so`, from
// `org.khronos.openxr:openxr_loader_for_android`) reads the runtime broker that the headset's system
// image provides and forwards every call to whichever runtime is installed. That loader arrives in the
// APK as an AAR's jniLibs, which Gradle packages but does NOT put on CMake's link path -- there is no
// import library to link against at configure time.
//
// So the file is opened by explicit path (nativeLibraryDir, passed in from VrActivity) and the two
// entry points that must exist before an instance does -- xrGetInstanceProcAddr and xrCreateInstance --
// come from dlsym. Every other entry point arrives from xrGetInstanceProcAddr, which is exactly what the
// loader itself does internally. `XR_NO_PROTOTYPES` tells the headers not to declare the functions so
// the compiler cannot silently link the ones we did not resolve.
//
// ── WHY GLES 3.2 AND NOT VULKAN ──────────────────────────────────────────────────────────────────
//
// Phase 2 wants "Vulkan where the runtime has it, GLES 3.2 as a fallback", and this is the fallback
// first, deliberately: XR_KHR_opengl_es_enable is the one graphics binding every OpenXR-on-Android
// runtime offers, the swapchain images arrive as GL textures with no ownership question, and Prism's
// existing 3D code is GLES already (AetherScanRenderer, ZombieKit). Vulkan goes in when the renderer
// has material work worth the descriptor sets, not before.
//
// ── THE SCENE ────────────────────────────────────────────────────────────────────────────────────
//
// Scene 0 is the workshop room, a procedural volume built here (Phase 10's "Workshop" gets its real
// geometry later). Scene 1 is not built here at all any more: it is Aether's city, and `prism_world.cpp`
// draws it from the same CityGen chunks and the same `3dmodels/city` module library the phone's 2D stage
// uses. The placeholder skyline below is only what draws while that library is still uploading (or if
// it is missing), so the stage is never an empty void.

#define XR_NO_PROTOTYPES
#define XR_USE_PLATFORM_ANDROID
#define XR_USE_GRAPHICS_API_OPENGL_ES

#include <jni.h>
#include <mutex>

#include <android/log.h>
#include <dlfcn.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>

#include <atomic>
#include <cmath>
#include <cstring>
#include <string>
#include <thread>
#include <vector>

#include "openxr/openxr.h"
#include "openxr/openxr_platform.h"
#include "prism_world.h"

#define LOG_TAG "PrismXR"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// ── The resolved entry points ────────────────────────────────────────────────────────────────────

PFN_xrCreateInstance pfnCreateInstance = nullptr;
PFN_xrGetInstanceProcAddr pfnGetInstanceProcAddr = nullptr;

PFN_xrDestroyInstance pfnDestroyInstance = nullptr;
PFN_xrGetSystem pfnGetSystem = nullptr;
PFN_xrGetSystemProperties pfnGetSystemProperties = nullptr;
PFN_xrEnumerateViewConfigurations pfnEnumerateViewConfigurations = nullptr;
PFN_xrEnumerateViewConfigurationViews pfnEnumerateViewConfigurationViews = nullptr;
PFN_xrEnumerateEnvironmentBlendModes pfnEnumerateEnvironmentBlendModes = nullptr;
PFN_xrCreateSession pfnCreateSession = nullptr;
PFN_xrDestroySession pfnDestroySession = nullptr;
PFN_xrBeginSession pfnBeginSession = nullptr;
PFN_xrEndSession pfnEndSession = nullptr;
PFN_xrPollEvent pfnPollEvent = nullptr;
PFN_xrCreateReferenceSpace pfnCreateReferenceSpace = nullptr;
PFN_xrDestroySpace pfnDestroySpace = nullptr;
PFN_xrLocateViews pfnLocateViews = nullptr;
PFN_xrEnumerateSwapchainFormats pfnEnumerateSwapchainFormats = nullptr;
PFN_xrCreateSwapchain pfnCreateSwapchain = nullptr;
PFN_xrDestroySwapchain pfnDestroySwapchain = nullptr;
PFN_xrEnumerateSwapchainImages pfnEnumerateSwapchainImages = nullptr;
PFN_xrAcquireSwapchainImage pfnAcquireSwapchainImage = nullptr;
PFN_xrWaitSwapchainImage pfnWaitSwapchainImage = nullptr;
PFN_xrReleaseSwapchainImage pfnReleaseSwapchainImage = nullptr;
PFN_xrWaitFrame pfnWaitFrame = nullptr;
PFN_xrBeginFrame pfnBeginFrame = nullptr;
PFN_xrEndFrame pfnEndFrame = nullptr;
PFN_xrResultToString pfnResultToString = nullptr;
PFN_xrGetOpenGLESGraphicsRequirementsKHR pfnGetOpenGLESGraphicsRequirementsKHR = nullptr;

// ── Controller input for the stereoscopic display ───────────────────────────────────────────────
//
// The headset is the display, its controller is aimed at the far device, and what a press MEANS is
// the user's map (see com.prism.launcher.stereo.Stereoscopy). This file only learns which control
// moved, by how much, and hands the id to Kotlin, where the map, the trust check and the action
// runner already live. Nothing here knows an action's name.
PFN_xrStringToPath pfnStringToPath = nullptr;
PFN_xrCreateActionSet pfnCreateActionSet = nullptr;
PFN_xrCreateAction pfnCreateAction = nullptr;
PFN_xrSuggestInteractionProfileBindings pfnSuggestInteractionProfileBindings = nullptr;
PFN_xrAttachSessionActionSets pfnAttachSessionActionSets = nullptr;
PFN_xrSyncActions pfnSyncActions = nullptr;
PFN_xrGetActionStateBoolean pfnGetActionStateBoolean = nullptr;
PFN_xrGetActionStateFloat pfnGetActionStateFloat = nullptr;
PFN_xrGetActionStateVector2f pfnGetActionStateVector2f = nullptr;

// ── Panels as compositor layers, and where a controller is pointing ─────────────────────────────
//
// Phase 3's sharpest path is `XR_KHR_android_surface_swapchain`: the panel's VirtualDisplay renders
// into a swapchain the runtime hands back as an Android Surface, and the runtime's compositor samples
// it directly, so a page's text is sampled ONCE instead of twice. It is optional -- a runtime without
// it keeps the SurfaceTexture fallback -- so the instance is created with it and again without it if
// the runtime refuses.
PFN_xrCreateSwapchainAndroidSurfaceKHR pfnCreateSwapchainAndroidSurface = nullptr;

// Phase 4 needs the controllers' aim: a pose action per hand, located in stage space every frame, is
// what a ray is made of.
PFN_xrCreateActionSpace pfnCreateActionSpace = nullptr;
PFN_xrLocateSpace pfnLocateSpace = nullptr;
// Phase 4's poke and its palm-up gesture are the hands themselves. Hand tracking is optional (a
// runtime may not have it, a user may not have enabled it), so the extension is requested alongside
// the others and dropped without complaint when the runtime says no.
PFN_xrCreateHandTrackerEXT pfnCreateHandTracker = nullptr;
PFN_xrLocateHandJointsEXT pfnLocateHandJoints = nullptr;

/// One place to turn a call result into a log line, so a failure names the call that failed.
bool ok(XrResult r, const char *what) {
    if (XR_SUCCEEDED(r)) return true;
    char buf[XR_MAX_RESULT_STRING_SIZE] = {0};
    if (pfnResultToString) pfnResultToString(XR_NULL_HANDLE, r, buf);
    LOGE("%s failed: %d (%s)", what, (int) r, buf[0] ? buf : "?");
    return false;
}

// ── Small matrix helpers ─────────────────────────────────────────────────────────────────────────
//
// Column-major, as GL wants them. Only what the renderer needs: a pose's inverse for the view matrix
// and a tangent-FOV frustum for the projection, both straight out of the OpenXR spec's own formulas.

struct Mat4 {
    float m[16];
};

Mat4 projectionFromFov(const XrFovf &fov, float nearZ, float farZ) {
    const float tanL = std::tan(fov.angleLeft);
    const float tanR = std::tan(fov.angleRight);
    const float tanU = std::tan(fov.angleUp);
    const float tanD = std::tan(fov.angleDown);

    Mat4 p{};
    std::memset(&p, 0, sizeof(p));
    p.m[0] = 2.0f / (tanR - tanL);
    p.m[5] = 2.0f / (tanU - tanD);
    p.m[8] = (tanR + tanL) / (tanR - tanL);
    p.m[9] = (tanU + tanD) / (tanU - tanD);
    p.m[10] = -(farZ + nearZ) / (farZ - nearZ);
    p.m[11] = -1.0f;
    p.m[14] = -(2.0f * farZ * nearZ) / (farZ - nearZ);
    return p;
}

/// The inverse of a rigid pose: transpose the rotation, and rotate the negated translation by it.
Mat4 viewFromPose(const XrPosef &pose) {
    const float x = pose.orientation.x, y = pose.orientation.y;
    const float z = pose.orientation.z, w = pose.orientation.w;

    const float r00 = 1.0f - 2.0f * (y * y + z * z);
    const float r01 = 2.0f * (x * y - z * w);
    const float r02 = 2.0f * (x * z + y * w);
    const float r10 = 2.0f * (x * y + z * w);
    const float r11 = 1.0f - 2.0f * (x * x + z * z);
    const float r12 = 2.0f * (y * z - x * w);
    const float r20 = 2.0f * (x * z - y * w);
    const float r21 = 2.0f * (y * z + x * w);
    const float r22 = 1.0f - 2.0f * (x * x + y * y);

    const float tx = pose.position.x, ty = pose.position.y, tz = pose.position.z;

    Mat4 v{};
    std::memset(&v, 0, sizeof(v));
    // Inverse rotation = transpose of the rotation part. The transpose has to be written into the
    // columns, not the rows: the pose above is local-to-stage, and copying it straight in gives the
    // view a rotation of the head instead of its inverse, which turns the room the wrong way as the
    // user turns their head and sweeps the walls through them.
    v.m[0] = r00; v.m[1] = r01; v.m[2] = r02;
    v.m[4] = r10; v.m[5] = r11; v.m[6] = r12;
    v.m[8] = r20; v.m[9] = r21; v.m[10] = r22;
    // -R^T t
    v.m[12] = -(r00 * tx + r10 * ty + r20 * tz);
    v.m[13] = -(r01 * tx + r11 * ty + r21 * tz);
    v.m[14] = -(r02 * tx + r12 * ty + r22 * tz);
    v.m[15] = 1.0f;
    return v;
}

Mat4 multiply(const Mat4 &a, const Mat4 &b) {
    Mat4 out{};
    for (int c = 0; c < 4; ++c) {
        for (int r = 0; r < 4; ++r) {
            float s = 0.0f;
            for (int k = 0; k < 4; ++k) s += a.m[k * 4 + r] * b.m[c * 4 + k];
            out.m[c * 4 + r] = s;
        }
    }
    return out;
}

// ── The procedural scene ────────────────────────────────────────────────────────────────────────

struct Vertex {
    float x, y, z;
    float nx, ny, nz;
    float r, g, b;
};

void addBox(std::vector<Vertex> &out, float cx, float cy, float cz,
            float sx, float sy, float sz, float r, float g, float b) {
    const float hx = sx * 0.5f, hy = sy * 0.5f, hz = sz * 0.5f;
    // Six faces, two triangles each, with a flat normal per face so the shading reads as geometry
    // rather than as a smeared blob.
    struct Face {
        float nx, ny, nz;
        float ax, ay, az, bx, by, bz, cx2, cy2, cz2, dx, dy, dz;
    };
    const Face faces[6] = {
        {0, 0, 1,  -1, -1, 1,   1, -1, 1,   1, 1, 1,   -1, 1, 1},
        {0, 0, -1, -1, -1, -1, -1, 1, -1,   1, 1, -1,   1, -1, -1},
        {1, 0, 0,   1, -1, -1,  1, -1, 1,   1, 1, 1,    1, 1, -1},
        {-1, 0, 0, -1, -1, -1, -1, 1, -1,  -1, 1, 1,   -1, -1, 1},
        {0, 1, 0,  -1, 1, -1,  -1, 1, 1,    1, 1, 1,    1, 1, -1},
        {0, -1, 0, -1, -1, -1,  1, -1, -1,  1, -1, 1,  -1, -1, 1},
    };
    for (const Face &f : faces) {
        const float *quad[4] = {&f.ax, &f.bx, &f.cx2, &f.dx};
        // Slight per-face tint so a face turned away from the light does not read as a hole.
        const float shade = 0.86f + 0.14f * (f.nx + f.ny + f.nz + 1.0f);
        Vertex verts[4];
        for (int i = 0; i < 4; ++i) {
            verts[i].x = quad[i][0] * hx + cx;
            verts[i].y = quad[i][1] * hy + cy;
            verts[i].z = quad[i][2] * hz + cz;
            verts[i].nx = f.nx;
            verts[i].ny = f.ny;
            verts[i].nz = f.nz;
            verts[i].r = r * shade;
            verts[i].g = g * shade;
            verts[i].b = b * shade;
        }
        const int order[6] = {0, 1, 2, 0, 2, 3};
        for (int i : order) out.push_back(verts[i]);
    }
}

/**
 * Scene 1's placeholder: a floor, streets of towers and a low warm haze line, shown for the second or
 * two before her real city is uploaded (prism_world.cpp draws that over the top once it has it). Scene
 * 0 is the workshop room -- a floor, four walls and a workbench, which is what Phase 10 dresses.
 */
std::vector<Vertex> buildScene(int scene) {
    std::vector<Vertex> v;
    if (scene == 1) {
        // Ground: a wide slab rather than a plane, so it has edges to look at.
        addBox(v, 0.0f, -0.05f, 0.0f, 120.0f, 0.1f, 120.0f, 0.06f, 0.07f, 0.09f);

        // Towers on a loose grid, skipping the cross-street so there is a lane straight ahead.
        unsigned seed = 20261125u;
        auto rnd = [&seed]() {
            seed = seed * 1664525u + 1013904223u;
            return (float) ((seed >> 8) & 0xFFFF) / 65535.0f;
        };
        for (int gx = -4; gx <= 4; ++gx) {
            for (int gz = -6; gz <= 2; ++gz) {
                if (gx == 0) continue;                    // the lane
                if (rnd() < 0.18f) continue;              // gaps, so it is not a grid of cubes
                const float w = 2.0f + rnd() * 2.5f;
                const float d = 2.0f + rnd() * 2.5f;
                const float h = 3.0f + rnd() * 22.0f;
                const float x = gx * 6.0f + (rnd() - 0.5f) * 1.6f;
                const float z = -6.0f - gz * 6.0f + (rnd() - 0.5f) * 1.6f;
                const float warm = 0.30f + rnd() * 0.12f;
                addBox(v, x, h * 0.5f, z, w, h, d, warm * 0.55f, warm * 0.62f, warm * 0.95f);
                // A lit crown, which is what makes a skyline read at all in stereo.
                addBox(v, x, h + 0.12f, z, w * 0.92f, 0.24f, d * 0.92f, 1.0f, 0.82f, 0.5f);
            }
        }
    } else {
        // The room: 8m square, 3m high, with a bench and two crates for parallax.
        addBox(v, 0.0f, -0.05f, 0.0f, 8.0f, 0.1f, 8.0f, 0.22f, 0.20f, 0.18f);
        addBox(v, 0.0f, 1.5f, -4.0f, 8.0f, 3.0f, 0.1f, 0.42f, 0.40f, 0.37f);
        addBox(v, 0.0f, 1.5f, 4.0f, 8.0f, 3.0f, 0.1f, 0.42f, 0.40f, 0.37f);
        addBox(v, -4.0f, 1.5f, 0.0f, 0.1f, 3.0f, 8.0f, 0.38f, 0.36f, 0.33f);
        addBox(v, 4.0f, 1.5f, 0.0f, 0.1f, 3.0f, 8.0f, 0.38f, 0.36f, 0.33f);
        addBox(v, 0.0f, 0.45f, -2.2f, 2.6f, 0.9f, 0.9f, 0.55f, 0.38f, 0.24f);
        addBox(v, -3.0f, 0.3f, -2.0f, 0.6f, 0.6f, 0.6f, 0.45f, 0.42f, 0.30f);
        addBox(v, -2.3f, 0.3f, -1.4f, 0.6f, 0.6f, 0.6f, 0.40f, 0.45f, 0.30f);
    }
    return v;
}

// ── Phase 10: the workshop's dressing ──────────────────────────────────────────────────────────
//
// The room scene is phase 2's box; a theme that asks for the workshop gets the window, the daylight
// it throws on the floor and the felt the bench is covered in, drawn as a second batch from the same
// program. Off by default, so every other environment still looks exactly like the room it had.

static bool gRoomWorkshop = false;
static float gRoomDesk[3] = {0.20f, 0.28f, 0.24f};

static GLuint gDressVao = 0;
static GLuint gDressVbo = 0;
static GLsizei gDressCount = 0;

/**
 * Builds the workshop's objects once, on the render thread with the context current.
 *
 * A window is not a light source in this renderer: it is a very bright surface. The shader still
 * multiplies it by the theme's key light, which is why its colour is above 1 -- the pane reads as
 * daylight because it is brighter than the wall it is cut into, not because a second light exists.
 * The felt is the theme's desk role; the daylight patch is the shape of the window projected on the
 * floor, which is what makes the room read as a room rather than as a lit box.
 */
void ensureWorkshopDressing() {
    if (gDressVao != 0) return;
    std::vector<Vertex> v;
    const float frame[3] = {0.72f, 0.67f, 0.58f};
    // The opening on the back wall, at eye height, 2.6 m wide and 1.5 m tall.
    addBox(v, 0.0f, 1.95f, -3.94f, 2.60f, 1.50f, 0.06f, 1.55f, 1.42f, 1.10f);
    // The frame: sill, head and two jambs, then a mullion and a transom.
    addBox(v, 0.0f, 1.16f, -3.90f, 2.80f, 0.10f, 0.12f, frame[0], frame[1], frame[2]);
    addBox(v, 0.0f, 2.74f, -3.90f, 2.80f, 0.10f, 0.12f, frame[0], frame[1], frame[2]);
    addBox(v, -1.38f, 1.95f, -3.90f, 0.10f, 1.60f, 0.12f, frame[0], frame[1], frame[2]);
    addBox(v, 1.38f, 1.95f, -3.90f, 0.10f, 1.60f, 0.12f, frame[0], frame[1], frame[2]);
    addBox(v, 0.0f, 1.95f, -3.88f, 0.06f, 1.50f, 0.08f, frame[0], frame[1], frame[2]);
    addBox(v, 0.0f, 1.95f, -3.88f, 2.60f, 0.06f, 0.08f, frame[0], frame[1], frame[2]);
    // The light on the floor: a quadrilateral of it, starting under the window.
    addBox(v, 0.55f, 0.004f, -2.45f, 2.40f, 0.008f, 2.70f, 0.66f, 0.62f, 0.52f);
    // The bench's felt: the theme's desk role, 3 mm proud of the wooden top.
    addBox(v, 0.0f, 0.925f, -2.2f, 2.52f, 0.05f, 0.84f, gRoomDesk[0], gRoomDesk[1], gRoomDesk[2]);
    // A felt mat under the bench, which is where a maker stands.
    addBox(v, 0.0f, 0.006f, -1.25f, 1.9f, 0.012f, 0.9f, gRoomDesk[0] * 0.85f, gRoomDesk[1] * 0.85f, gRoomDesk[2] * 0.85f);

    gDressCount = (GLsizei) v.size();
    glGenVertexArrays(1, &gDressVao);
    glGenBuffers(1, &gDressVbo);
    glBindVertexArray(gDressVao);
    glBindBuffer(GL_ARRAY_BUFFER, gDressVbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (v.size() * sizeof(Vertex)), v.data(), GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) 0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) (3 * sizeof(float)));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) (6 * sizeof(float)));
    glBindVertexArray(0);
    LOGI("workshop dressing: %d vertices", (int) gDressCount);
}

// ── Shaders ─────────────────────────────────────────────────────────────────────────────────────

const char *kVertexShader = R"(#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
uniform mat4 uVP;
out vec3 vNormal;
out vec3 vColor;
out vec3 vPos;
void main() {
    vNormal = aNormal;
    vColor = aColor;
    vPos = aPos;
    gl_Position = uVP * vec4(aPos, 1.0);
}
)";

const char *kFragmentShader = R"(#version 300 es
precision mediump float;
in vec3 vNormal;
in vec3 vColor;
in vec3 vPos;
uniform vec3 uEye;
// Phase 9: the theme's lighting preset. The key light's direction, its strength, the fill's, and
// the colour the room is tempered with, all from the theme's `vr` block rather than baked here.
uniform vec3 uSunDir;
uniform float uSunGain;
uniform float uSkyGain;
uniform vec3 uTint;
out vec4 fragColor;
void main() {
    vec3 n = normalize(vNormal);
    float lit = max(dot(n, normalize(uSunDir)), 0.0);
    float fres = pow(1.0 - max(dot(n, normalize(uEye - vPos)), 0.0), 2.0);
    // The same shape the phase-2 placeholder had (a dominant key over a small ambient), with the
    // two terms now coming from the theme instead of from constants.
    vec3 c = vColor * uTint * (uSkyGain * 0.55 + uSunGain * lit) + vec3(0.10, 0.12, 0.18) * fres;
    fragColor = vec4(c, 1.0);
}
)";

// ── Phase 9: the theme's room ───────────────────────────────────────────────────────────────────
//
// A theme's `vr` block names an environment (the backdrop) and a lighting preset (the light), and
// Kotlin turns both into these numbers so the presets live in one editable table rather than in
// two languages. Defaults are the placeholder's own values, so a theme that says nothing and a
// headset that never calls this look exactly like Phase 2.
static float gRoomSunDir[3] = {0.45f, 0.9f, 0.25f};
static float gRoomSunGain = 0.55f;
static float gRoomSkyGain = 0.45f;
static float gRoomTint[3] = {1.0f, 1.0f, 1.0f};
static float gRoomClear[3] = {0.12f, 0.11f, 0.10f};

GLuint compile(GLenum type, const char *src) {
    const GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &src, nullptr);
    glCompileShader(shader);
    GLint status = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &status);
    if (status == GL_FALSE) {
        char log[1024] = {0};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        LOGE("shader compile failed: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

GLuint buildProgram() {
    const GLuint vs = compile(GL_VERTEX_SHADER, kVertexShader);
    const GLuint fs = compile(GL_FRAGMENT_SHADER, kFragmentShader);
    if (vs == 0 || fs == 0) return 0;
    const GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    GLint status = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &status);
    if (status == GL_FALSE) {
        char log[1024] = {0};
        glGetProgramInfoLog(prog, sizeof(log), nullptr, log);
        LOGE("shader link failed: %s", log);
        glDeleteProgram(prog);
        return 0;
    }
    glDeleteShader(vs);
    glDeleteShader(fs);
    return prog;
}

// ── Session state ───────────────────────────────────────────────────────────────────────────────

/**
 * Everything the loop thread owns. There is exactly one, and it is only ever touched by that thread
 * plus the two atomics the Java side pokes -- which is why the Java entry points take no locks.
 */
struct Runtime {
    JavaVM *vm = nullptr;
    jobject activity = nullptr;      // global ref, released on stop

    XrInstance instance = XR_NULL_HANDLE;
    XrSystemId systemId = XR_NULL_SYSTEM_ID;
    XrSession session = XR_NULL_HANDLE;
    XrSpace localSpace = XR_NULL_HANDLE;
    XrSpace stageSpace = XR_NULL_HANDLE;

    // One action per control the user can map (Stereoscopy.ControllerInput), plus the action set
    // they belong to. Handles stay null until the session reaches READY, because an action set can
    // only be attached to a session that is not running yet.
    XrActionSet actionSet = XR_NULL_HANDLE;
    XrAction stickLeft = XR_NULL_HANDLE;
    XrAction stickRight = XR_NULL_HANDLE;
    XrAction triggerLeft = XR_NULL_HANDLE;
    XrAction triggerRight = XR_NULL_HANDLE;
    XrAction gripLeft = XR_NULL_HANDLE;
    XrAction gripRight = XR_NULL_HANDLE;
    XrAction buttonA = XR_NULL_HANDLE;
    XrAction buttonB = XR_NULL_HANDLE;
    XrAction buttonX = XR_NULL_HANDLE;
    XrAction buttonY = XR_NULL_HANDLE;
    XrAction buttonMenu = XR_NULL_HANDLE;
    // The ray each hand points along. Poses, not buttons: aim is where a controller is aimed, and it
    // keeps tracking while no button is pressed, which is what makes hover possible.
    XrAction aimLeft = XR_NULL_HANDLE;
    XrAction aimRight = XR_NULL_HANDLE;
    XrSpace aimSpace[2] = {XR_NULL_HANDLE, XR_NULL_HANDLE};  // 0 = right, 1 = left
    bool handTracking = false;
    XrHandTrackerEXT handTrackers[2] = {XR_NULL_HANDLE, XR_NULL_HANDLE};  // 0 = right, 1 = left
    bool inputReady = false;
    // Last value emitted per stick, so a held stick does not become a stream of identical actions.
    float lastStickLeft = 0.0f;
    float lastStickRight = 0.0f;
    // The Kotlin entry point, cached once: FindClass does not work on the loop thread.
    jclass inputClass = nullptr;
    jmethodID inputMethod = nullptr;

    XrViewConfigurationView viewConfigViews[2]{};
    uint32_t viewCount = 0;
    XrViewConfigurationType viewConfigType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;

    XrSwapchain colorSwapchains[2]{};
    XrSwapchain depthSwapchains[2]{};
    std::vector<XrSwapchainImageOpenGLESKHR> colorImages[2];
    std::vector<XrSwapchainImageOpenGLESKHR> depthImages[2];
    std::vector<GLuint> fbos[2];
    int64_t colorFormat = 0;
    int64_t depthFormat = 0;

    EGLDisplay eglDisplay = EGL_NO_DISPLAY;
    EGLConfig eglConfig = nullptr;
    EGLContext eglContext = EGL_NO_CONTEXT;
    EGLSurface eglSurface = EGL_NO_SURFACE;

    GLuint program = 0;
    GLuint vao = 0;
    GLuint vbo = 0;
    GLsizei vertexCount = 0;
    GLint uVP = -1;
    GLint uEye = -1;

    XrSessionState sessionState = XR_SESSION_STATE_UNKNOWN;
    bool sessionRunning = false;
    bool exitRequested = false;
    int scene = 0;

    // Frames submitted, for the one number that proves the loop is actually running.
    uint64_t frameCount = 0;
    // Seconds of wall clock the loop has run, so the frame rate can be reported honestly.
    double startedAt = 0.0;
};

Runtime *gRuntime = nullptr;
std::thread gThread;
std::atomic<bool> gRunning{false};
std::atomic<bool> gPaused{false};
std::atomic<bool> gStopRequested{false};
std::atomic<uint64_t> gFrames{0};

/// How many compositor panels can be submitted in one frame. The stage opens five.
constexpr int PANEL_LAYER_MAX = 8;

// ── Panels the runtime composites itself (Phase 3) ──────────────────────────────────────────────
struct PanelLayer {
    std::string key;
    XrSwapchain swapchain = XR_NULL_HANDLE;
    int width = 0;
    int height = 0;
};

std::mutex gLayerMutex;
std::vector<PanelLayer *> gLayers;
std::atomic<bool> gSurfaceSwapchain{false};

// ── Phase 7: the frame budget ───────────────────────────────────────────────────────────────────
//
// Both of these are optional Meta extensions, so every entry point is resolved by name and every use
// is guarded: a runtime without them keeps the previous behaviour (the session's own default refresh
// rate, no foveation) rather than failing to start.
PFN_xrCreateFoveationProfileFB pfnCreateFoveationProfileFB = nullptr;
PFN_xrDestroyFoveationProfileFB pfnDestroyFoveationProfileFB = nullptr;
PFN_xrUpdateSwapchainFB pfnUpdateSwapchainFB = nullptr;
PFN_xrRequestDisplayRefreshRateFB pfnRequestDisplayRefreshRateFB = nullptr;
bool gComfortExtensions = false;
XrFoveationProfileFB gFoveationProfile = XR_NULL_HANDLE;

// ── Phase 8: passthrough ────────────────────────────────────────────────────────────────────────
//
// The real room is the default environment. Meta's passthrough is its own feature and layer rather
// than a blend mode alone: the extension is optional, every entry point is resolved by name, and a
// runtime without it keeps the theme's virtual room instead of failing.
bool gPassthroughSupported = false;
std::atomic<bool> gPassthroughActive{false};
XrPassthroughFB gPassthrough = XR_NULL_HANDLE;
XrPassthroughLayerFB gPassthroughLayer = XR_NULL_HANDLE;
PFN_xrCreatePassthroughFB pfnCreatePassthroughFB = nullptr;
PFN_xrDestroyPassthroughFB pfnDestroyPassthroughFB = nullptr;
PFN_xrPassthroughStartFB pfnPassthroughStartFB = nullptr;
PFN_xrPassthroughPauseFB pfnPassthroughPauseFB = nullptr;
PFN_xrCreatePassthroughLayerFB pfnCreatePassthroughLayerFB = nullptr;
PFN_xrDestroyPassthroughLayerFB pfnDestroyPassthroughLayerFB = nullptr;
PFN_xrPassthroughLayerResumeFB pfnPassthroughLayerResumeFB = nullptr;
PFN_xrPassthroughLayerPauseFB pfnPassthroughLayerPauseFB = nullptr;

// ── Phase 7: eye-tracked foveation ──────────────────────────────────────────────────────────────
//
// The level profile above is a fixed centre; this is the one that moves it to where the user is
// looking. It is Meta's own extension and needs the headset's eye-tracking feature declared in the
// manifest -- without it the runtime silently skips the extension, which is exactly what the first
// attempt logged. Guarded like everything else: no extension, fixed foveation.
PFN_xrGetFoveationEyeTrackedStateMETA pfnGetFoveationEyeTrackedStateMETA = nullptr;
bool gEyeTrackedRequested = false;
bool gEyeTrackedFoveation = false;
bool gEyeTrackedLogged = false;
XrVector2f gGazeCentre[XR_FOVEATION_CENTER_SIZE_META]{};

// ── Phase 8: scene understanding (planes) and spatial anchors ───────────────────────────────────
//
// A Quest's room understanding is exposed as *spatial entities*: a plane is an `XrSpace` with a
// BOUNDED_2D component, a size (`xrGetSpaceBoundingBox2DFB`) and semantic labels ("DESK", "WALL",
// "FLOOR"). Anchors are the same API: an anchor is a space that the runtime can persist, so the desk
// the user picked is the same desk after a restart. Everything here is optional and resolved by name.
struct ScenePlane {
    XrSpace space = XR_NULL_HANDLE;
    float centre[3]{0.0f, 0.0f, 0.0f};
    float orientation[4]{0.0f, 0.0f, 0.0f, 1.0f};
    float halfWidth = 0.0f;   // metres, along the plane's local x
    float halfDepth = 0.0f;   // metres, along the plane's local z (the bounding box's y)
    int kind = 0;             // 0 horizontal (desk, table, floor), 1 vertical (wall)
    char label[32]{};
};
std::mutex gPlaneMutex;
std::vector<ScenePlane> gPlanes;
std::atomic<bool> gPlanesReady{false};

/// No outstanding asynchronous request. OpenXR's own null for this is not in this header revision,
/// and an async request id is an atom (uint64), so zero is the empty value.
// Zero is a perfectly legal request id, and the runtime does hand out async events carrying one; a
// sentinel of 0 would therefore match "no request in flight" and answer events that were never asked
// for. All-ones is never a real id, so the comparisons below are unconditional.
constexpr XrAsyncRequestIdFB kNoRequest = static_cast<XrAsyncRequestIdFB>(~0ull);

std::mutex gAnchorMutex;
XrSpace gRoomAnchorSpace = XR_NULL_HANDLE;
XrUuidEXT gRoomAnchorUuid{};
bool gRoomAnchorUuidValid = false;
bool gRoomAnchorPersisted = false;
bool gRoomFrameValid = false;
float gRoomFramePose[4]{};  // x, y, z, yaw as last located in stage space
XrAsyncRequestIdFB gPlaneQueryRequest = kNoRequest;
XrAsyncRequestIdFB gUuidQueryRequest = kNoRequest;
XrAsyncRequestIdFB gAnchorCreateRequest = kNoRequest;
XrAsyncRequestIdFB gComponentStatusRequest = kNoRequest;
XrAsyncRequestIdFB gSaveRequest = kNoRequest;

bool gSpatialRequested = false;
bool gSpatialSupported = false;
PFN_xrQuerySpacesFB pfnQuerySpacesFB = nullptr;
PFN_xrRetrieveSpaceQueryResultsFB pfnRetrieveSpaceQueryResultsFB = nullptr;
PFN_xrCreateSpatialAnchorFB pfnCreateSpatialAnchorFB = nullptr;
PFN_xrSetSpaceComponentStatusFB pfnSetSpaceComponentStatusFB = nullptr;
PFN_xrGetSpaceUuidFB pfnGetSpaceUuidFB = nullptr;
PFN_xrSaveSpaceFB pfnSaveSpaceFB = nullptr;
PFN_xrGetSpaceBoundingBox2DFB pfnGetSpaceBoundingBox2DFB = nullptr;
PFN_xrGetSpaceSemanticLabelsFB pfnGetSpaceSemanticLabelsFB = nullptr;

// ── Where each controller points (Phase 4) ──────────────────────────────────────────────────────
//
// Written by the render thread from `xrLocateSpace`, read by the pointer thread that turns a hit into
// a touch. Two hands, one ray each; the mutex is held for microseconds on both sides.
struct PointerState {
    bool valid = false;
    float origin[3] = {0.0f, 0.0f, 0.0f};
    float direction[3] = {0.0f, 0.0f, -1.0f};
    // The full aim orientation, for body tracking: a controller strapped to a calf is used for the
    // shin's direction, which the ray alone cannot give once the controller is not pointing forward.
    float orientation[4] = {0.0f, 0.0f, 0.0f, 1.0f};
};
std::mutex gPointerMutex;
PointerState gAim[2];

// The headset pose, in the same space the panels live in. Body tracking needs it as an anchor:
// the torso hangs below it, and every joint the controllers do not touch is placed relative to it.
struct PoseState {
    bool valid = false;
    float position[3] = {0.0f, 0.0f, 0.0f};
    float orientation[4] = {0.0f, 0.0f, 0.0f, 1.0f};
};
std::mutex gHeadMutex;
PoseState gHead;
// ── Hands (Phase 4: poke, and palm-up as back) ──────────────────────────────────────────────────
//
// One fingertip ray and one pinch distance per hand. A poke is the fingertip ray at a panel; a pinch
// (thumb tip to index tip under two centimetres) is a press there; a palm turned up is the back
// gesture. All of it comes from the same joint set the runtime already tracks.
struct HandState {
    bool valid = false;
    float origin[3] = {0.0f, 0.0f, 0.0f};
    float direction[3] = {0.0f, 0.0f, -1.0f};
    float pinch = 1.0f;  // metres between thumb tip and index tip
    bool palmUp = false;
};
std::mutex gHandMutex;
HandState gFingertip[2];

// Every fingertip, not only the index: Prism Writer is typed on with several fingers at once, and a
// keyboard that only understands one poke can only ever be pecked at. Five joints per hand, in stage
// space, refreshed with the rest of the hand state.
struct FingerTips {
    bool valid[5] = {false, false, false, false, false};
    float tip[5][3] = {};
};
std::mutex gFingerMutex;
FingerTips gFingers[2];

}  // namespace

// Defined below the JNI entry points; declared here so the loop thread can call into it.
static void runRuntime(Runtime *rt);

// ── JNI ─────────────────────────────────────────────────────────────────────────────────────────

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrActivity_nativeStart(
        JNIEnv *env, jclass, jstring nativeLibDir, jobject activity, jint scene) {
    if (gRunning.load()) {
        LOGW("nativeStart: already running");
        return JNI_FALSE;
    }
    // A previous start that failed to bring a session up leaves a finished thread behind; assigning
    // over a joinable std::thread would call std::terminate, so it is joined first.
    if (gThread.joinable()) gThread.join();

    const char *dir = env->GetStringUTFChars(nativeLibDir, nullptr);
    std::string loaderPath = std::string(dir ? dir : "") + "/libopenxr_loader.so";
    if (dir) env->ReleaseStringUTFChars(nativeLibDir, dir);

    void *loader = dlopen(loaderPath.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!loader) {
        LOGE("could not open %s: %s", loaderPath.c_str(), dlerror());
        return JNI_FALSE;
    }
    pfnGetInstanceProcAddr = (PFN_xrGetInstanceProcAddr) dlsym(loader, "xrGetInstanceProcAddr");
    pfnCreateInstance = (PFN_xrCreateInstance) dlsym(loader, "xrCreateInstance");
    if (!pfnGetInstanceProcAddr || !pfnCreateInstance) {
        LOGE("libopenxr_loader.so has no xrCreateInstance/xrGetInstanceProcAddr (OpenXR 1.0 needed)");
        return JNI_FALSE;
    }

    // ── The loader has to be told about Android BEFORE an instance exists ─────────────────────
    //
    // XR_KHR_android_create_instance (inside XrInstanceCreateInfo) is for the *runtime*: which VM and
    // which activity the session belongs to. The Khronos *loader* needs its own, earlier answer to a
    // different question -- where the runtime broker is on this Android system -- and without it the
    // loader refuses to load a runtime at all:
    //
    //   RuntimeInterface::LoadRuntime cannot run because xrInitializeLoaderKHR was not successfully
    //   called.  ->  xrCreateInstance: -6 (XR_ERROR_RUNTIME_UNAVAILABLE)
    //
    // It is resolved through xrGetInstanceProcAddr with a NULL instance, which is the only entry
    // point that is legal before an instance exists.
    JavaVM *vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK) {
        LOGE("nativeStart: no JavaVM");
        return JNI_FALSE;
    }
    {
        PFN_xrVoidFunction initFn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(XR_NULL_HANDLE, "xrInitializeLoaderKHR", &initFn)) && initFn) {
            auto initLoader = reinterpret_cast<PFN_xrInitializeLoaderKHR>(initFn);
            // A GLOBAL reference, deliberately leaked for the life of the process: the loader keeps the
            // context and hands it to the runtime, which uses it from its own threads. A local one is
            // only valid during this call's transition frame, and using it from the frame loop is
            // exactly what -Xcheck:jni reports as "jobject is an invalid JNI transition frame
            // reference", which takes the process down.
            jobject context = env->NewGlobalRef(activity);
            XrLoaderInitInfoAndroidKHR info{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
            info.applicationVM = vm;
            info.applicationContext = context;
            if (!ok(initLoader((const XrLoaderInitInfoBaseHeaderKHR *) &info), "xrInitializeLoaderKHR")) {
                return JNI_FALSE;
            }
            LOGI("OpenXR loader initialised for Android");
        } else {
            LOGW("no xrInitializeLoaderKHR: on Android the loader will not find a runtime");
        }
    }

    auto *rt = new Runtime();
    rt->vm = vm;
    rt->activity = env->NewGlobalRef(activity);
    rt->scene = scene;

    gRunning.store(true);
    gPaused.store(false);
    gStopRequested.store(false);
    gFrames.store(0);
    gRuntime = rt;

    // The controller's entry point into Kotlin, cached here because the loop thread cannot call
    // FindClass: it has no Java frame to take a class loader from. The map, the trust check and
    // the action runner all live on that side; this file only reports which control moved.
    if (jclass cls = env->FindClass("com/prism/launcher/vr/VrInput")) {
        rt->inputClass = (jclass) env->NewGlobalRef(cls);
        rt->inputMethod = env->GetStaticMethodID(rt->inputClass, "onInput", "(Ljava/lang/String;F)V");
        env->DeleteLocalRef(cls);
        if (rt->inputMethod == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            LOGW("VrInput.onInput not found: the controller will not reach the map");
        } else {
            LOGI("controller input wired to VrInput.onInput");
        }
    }

    gThread = std::thread([rt]() { runRuntime(rt); });
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrActivity_nativeStop(JNIEnv *env, jclass) {
    gStopRequested.store(true);
    if (gThread.joinable()) gThread.join();
    if (gRuntime) {
        if (gRuntime->activity) env->DeleteGlobalRef(gRuntime->activity);
        delete gRuntime;
        gRuntime = nullptr;
    }
    gRunning.store(false);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrActivity_nativeSetPaused(JNIEnv *, jclass, jboolean paused) {
    gPaused.store(paused == JNI_TRUE);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrActivity_nativeIsRunning(JNIEnv *, jclass) {
    return gRunning.load() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_prism_launcher_vr_VrActivity_nativeFramesSubmitted(JNIEnv *, jclass) {
    return (jlong) gFrames.load();
}

// ── The runtime, from instance to submitted frame ────────────────────────────────────────────────

namespace {

template <typename Fn>
bool grab(XrInstance instance, const char *name, Fn &out) {
    PFN_xrVoidFunction fn = nullptr;
    if (!ok(pfnGetInstanceProcAddr(instance, name, &fn), name) || fn == nullptr) {
        LOGE("missing entry point: %s", name);
        return false;
    }
    out = reinterpret_cast<Fn>(fn);
    return true;
}

/**
 * The graphics binding's entry point, which is the one the session cannot do without.
 *
 * Runtimes disagree on the spelling: Meta's loader answers the plain name and rejects the
 * extension-prefixed one with XR_ERROR_FUNCTION_UNSUPPORTED, while other loaders only answer the
 * prefixed form. Both are tried as two separate calls rather than one `&&` chain -- a chain stops at
 * the first miss and never asks for the second spelling, which turns into a session that dies before
 * its first frame with only "could not bring up an OpenXR instance" to show for it.
 */
bool graphicsBindingEntryPoint(XrInstance instance) {
    if (grab(instance, "xrGetOpenGLESGraphicsRequirementsKHR",
             pfnGetOpenGLESGraphicsRequirementsKHR)) {
        return true;
    }
    return grab(instance, XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME ".xrGetOpenGLESGraphicsRequirementsKHR",
                pfnGetOpenGLESGraphicsRequirementsKHR);
}

bool resolveInstanceFunctions(XrInstance instance) {
    return
        grab(instance, "xrDestroyInstance", pfnDestroyInstance) &&
        grab(instance, "xrGetSystem", pfnGetSystem) &&
        grab(instance, "xrGetSystemProperties", pfnGetSystemProperties) &&
        grab(instance, "xrEnumerateViewConfigurations", pfnEnumerateViewConfigurations) &&
        grab(instance, "xrEnumerateViewConfigurationViews", pfnEnumerateViewConfigurationViews) &&
        grab(instance, "xrEnumerateEnvironmentBlendModes", pfnEnumerateEnvironmentBlendModes) &&
        grab(instance, "xrCreateSession", pfnCreateSession) &&
        grab(instance, "xrDestroySession", pfnDestroySession) &&
        grab(instance, "xrBeginSession", pfnBeginSession) &&
        grab(instance, "xrEndSession", pfnEndSession) &&
        grab(instance, "xrPollEvent", pfnPollEvent) &&
        grab(instance, "xrCreateReferenceSpace", pfnCreateReferenceSpace) &&
        grab(instance, "xrDestroySpace", pfnDestroySpace) &&
        grab(instance, "xrLocateViews", pfnLocateViews) &&
        grab(instance, "xrEnumerateSwapchainFormats", pfnEnumerateSwapchainFormats) &&
        grab(instance, "xrCreateSwapchain", pfnCreateSwapchain) &&
        grab(instance, "xrDestroySwapchain", pfnDestroySwapchain) &&
        grab(instance, "xrEnumerateSwapchainImages", pfnEnumerateSwapchainImages) &&
        grab(instance, "xrAcquireSwapchainImage", pfnAcquireSwapchainImage) &&
        grab(instance, "xrWaitSwapchainImage", pfnWaitSwapchainImage) &&
        grab(instance, "xrReleaseSwapchainImage", pfnReleaseSwapchainImage) &&
        grab(instance, "xrWaitFrame", pfnWaitFrame) &&
        grab(instance, "xrBeginFrame", pfnBeginFrame) &&
        grab(instance, "xrEndFrame", pfnEndFrame) &&
        grab(instance, "xrResultToString", pfnResultToString) &&
        grab(instance, "xrStringToPath", pfnStringToPath) &&
        grab(instance, "xrCreateActionSet", pfnCreateActionSet) &&
        grab(instance, "xrCreateAction", pfnCreateAction) &&
        grab(instance, "xrSuggestInteractionProfileBindings", pfnSuggestInteractionProfileBindings) &&
        grab(instance, "xrAttachSessionActionSets", pfnAttachSessionActionSets) &&
        grab(instance, "xrSyncActions", pfnSyncActions) &&
        grab(instance, "xrGetActionStateBoolean", pfnGetActionStateBoolean) &&
        grab(instance, "xrGetActionStateFloat", pfnGetActionStateFloat) &&
        grab(instance, "xrGetActionStateVector2f", pfnGetActionStateVector2f) &&
        grab(instance, "xrCreateActionSpace", pfnCreateActionSpace) &&
        grab(instance, "xrLocateSpace", pfnLocateSpace) &&
        graphicsBindingEntryPoint(instance);
}

bool createInstance(Runtime *rt) {
    XrInstanceCreateInfoAndroidKHR androidInfo{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
    androidInfo.applicationVM = rt->vm;
    androidInfo.applicationActivity = rt->activity;

    XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
    info.next = &androidInfo;
    std::strncpy(info.applicationInfo.applicationName, "Prism", XR_MAX_APPLICATION_NAME_SIZE - 1);
    info.applicationInfo.applicationVersion = 1;
    std::strncpy(info.applicationInfo.engineName, "Prism", XR_MAX_ENGINE_NAME_SIZE - 1);
    info.applicationInfo.engineVersion = 1;
    info.applicationInfo.apiVersion = XR_API_VERSION_1_0;

    // Two of the four extensions are optional, and a runtime that refuses one fails the whole call
    // with XR_ERROR_EXTENSION_NOT_PRESENT -- so the full list is tried, then each optional one alone,
    // rather than shipping a build that cannot start on a headset that lacks either.
    std::vector<const char *> requested = {
        XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,
        XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME,
    };
    auto attempt = [&](bool surface, bool hands, bool comfort, bool passthrough, bool eye, bool spatial) {
        requested.resize(2);
        if (surface) requested.push_back(XR_KHR_ANDROID_SURFACE_SWAPCHAIN_EXTENSION_NAME);
        if (hands) requested.push_back(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
        if (passthrough) requested.push_back(XR_FB_PASSTHROUGH_EXTENSION_NAME);
        // Phase 8: planes are spatial entities with a 2D bound, so the group is the entity, the query
        // that finds them, the storage that keeps an anchor across a restart, and the scene extension
        // that reads a plane's size and semantic label. They go together because none is useful alone.
        if (spatial) {
            requested.push_back(XR_FB_SPATIAL_ENTITY_EXTENSION_NAME);
            requested.push_back(XR_FB_SPATIAL_ENTITY_QUERY_EXTENSION_NAME);
            requested.push_back(XR_FB_SPATIAL_ENTITY_STORAGE_EXTENSION_NAME);
            requested.push_back(XR_FB_SCENE_EXTENSION_NAME);
        }
        // Phase 7's eye-tracked foveation is its own extension on top of the level profile, and it is
        // Meta's: a runtime may have fixed foveation and not this.
        if (eye) requested.push_back(XR_META_FOVEATION_EYE_TRACKED_EXTENSION_NAME);
        if (comfort) {
            // Foveation and the refresh-rate request are the frame budget of Phase 7. They are
            // dropped as a group if the runtime refuses the whole list.
            // Foveation is defined in terms of swapchain update state and the runtime refuses the
            // whole instance without it ("XR_FB_foveation requires extension
            // XR_FB_swapchain_update_state"), which is exactly how this dependency was found.
            requested.push_back(XR_FB_SWAPCHAIN_UPDATE_STATE_EXTENSION_NAME);
            requested.push_back(XR_FB_FOVEATION_EXTENSION_NAME);
            requested.push_back(XR_FB_FOVEATION_CONFIGURATION_EXTENSION_NAME);
            requested.push_back(XR_FB_DISPLAY_REFRESH_RATE_EXTENSION_NAME);
        }
        info.enabledExtensionCount = (uint32_t) requested.size();
        info.enabledExtensionNames = requested.data();
        return pfnCreateInstance(&info, &rt->instance);
    };

    bool surface = true;
    bool hands = true;
    bool comfort = true;
    bool passthrough = true;
    bool eye = true;
    bool spatial = true;
    XrResult created = attempt(true, true, true, true, true, true);
    if (created != XR_SUCCESS) {
        eye = false;
        created = attempt(true, true, true, true, false, true);
    }
    if (created != XR_SUCCESS) {
        spatial = false;
        created = attempt(true, true, true, true, false, false);
    }
    if (created != XR_SUCCESS) {
        passthrough = false;
        created = attempt(true, true, true, false, false, false);
    }
    if (created != XR_SUCCESS) {
        comfort = false;
        created = attempt(true, true, false, false, false, false);
    }
    if (created != XR_SUCCESS) {
        created = attempt(true, false, false, false, false, false);
        if (XR_SUCCEEDED(created)) {
            hands = false;
        } else {
            created = attempt(false, true, false, false, false, false);
            if (XR_SUCCEEDED(created)) {
                surface = false;
            } else {
                created = attempt(false, false, false, false, false, false);
                surface = false;
                hands = false;
            }
        }
    }
    if (!ok(created, "xrCreateInstance")) return false;
    gSurfaceSwapchain.store(surface);
    rt->handTracking = hands;
    gPassthroughSupported = passthrough;
    gEyeTrackedRequested = eye;
    gSpatialRequested = spatial;
    if (passthrough) {
        PFN_xrVoidFunction fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrCreatePassthroughFB", &fn)) && fn != nullptr)
            pfnCreatePassthroughFB = reinterpret_cast<PFN_xrCreatePassthroughFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrDestroyPassthroughFB", &fn)) && fn != nullptr)
            pfnDestroyPassthroughFB = reinterpret_cast<PFN_xrDestroyPassthroughFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrPassthroughStartFB", &fn)) && fn != nullptr)
            pfnPassthroughStartFB = reinterpret_cast<PFN_xrPassthroughStartFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrPassthroughPauseFB", &fn)) && fn != nullptr)
            pfnPassthroughPauseFB = reinterpret_cast<PFN_xrPassthroughPauseFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrCreatePassthroughLayerFB", &fn)) && fn != nullptr)
            pfnCreatePassthroughLayerFB = reinterpret_cast<PFN_xrCreatePassthroughLayerFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrDestroyPassthroughLayerFB", &fn)) && fn != nullptr)
            pfnDestroyPassthroughLayerFB = reinterpret_cast<PFN_xrDestroyPassthroughLayerFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrPassthroughLayerResumeFB", &fn)) && fn != nullptr)
            pfnPassthroughLayerResumeFB = reinterpret_cast<PFN_xrPassthroughLayerResumeFB>(fn);
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrPassthroughLayerPauseFB", &fn)) && fn != nullptr)
            pfnPassthroughLayerPauseFB = reinterpret_cast<PFN_xrPassthroughLayerPauseFB>(fn);
        gPassthroughSupported = pfnCreatePassthroughFB != nullptr && pfnPassthroughStartFB != nullptr &&
                                pfnCreatePassthroughLayerFB != nullptr && pfnPassthroughLayerResumeFB != nullptr;
        if (gPassthroughSupported) LOGI("passthrough available: the real room is the default");
        else LOGW("passthrough advertised but its entry points are missing");
    }
    if (comfort) {
        PFN_xrVoidFunction fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrCreateFoveationProfileFB", &fn)) &&
            fn != nullptr) {
            pfnCreateFoveationProfileFB = reinterpret_cast<PFN_xrCreateFoveationProfileFB>(fn);
        }
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrUpdateSwapchainFB", &fn)) && fn != nullptr) {
            pfnUpdateSwapchainFB = reinterpret_cast<PFN_xrUpdateSwapchainFB>(fn);
        }
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrDestroyFoveationProfileFB", &fn)) &&
            fn != nullptr) {
            pfnDestroyFoveationProfileFB = reinterpret_cast<PFN_xrDestroyFoveationProfileFB>(fn);
        }
        gComfortExtensions = pfnCreateFoveationProfileFB != nullptr && pfnUpdateSwapchainFB != nullptr;
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrRequestDisplayRefreshRateFB", &fn)) &&
            fn != nullptr) {
            pfnRequestDisplayRefreshRateFB = reinterpret_cast<PFN_xrRequestDisplayRefreshRateFB>(fn);
        }
        if (!gComfortExtensions) LOGW("foveation advertised but its entry points are missing");
        if (gComfortExtensions || pfnRequestDisplayRefreshRateFB != nullptr) {
            LOGI("frame budget: %s%s",
                 gComfortExtensions ? "foveation" : "",
                 pfnRequestDisplayRefreshRateFB != nullptr ? " refresh rate" : "");
        }
        // Phase 7, the half that needs eye tracking: a profile created with the eye-tracked create
        // info is re-centred on the gaze every frame by the runtime. Without the extension the fixed
        // level above is what ships, which is why this is a separate, guarded lookup.
        if (eye) {
            PFN_xrVoidFunction fn = nullptr;
            if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrGetFoveationEyeTrackedStateMETA", &fn)) &&
                fn != nullptr) {
                pfnGetFoveationEyeTrackedStateMETA =
                    reinterpret_cast<PFN_xrGetFoveationEyeTrackedStateMETA>(fn);
            }
            gEyeTrackedFoveation = gComfortExtensions && pfnGetFoveationEyeTrackedStateMETA != nullptr;
            if (gEyeTrackedFoveation) LOGI("foveation: eye-tracked (the centre follows the gaze)");
            else LOGW("no %s: foveation stays centred", XR_META_FOVEATION_EYE_TRACKED_EXTENSION_NAME);
        }
    }
    // Phase 8: scene understanding and anchors. Every entry point is resolved by name and every use
    // is guarded, so a runtime without them keeps Phase 6's stage-space workspace instead of failing.
    if (spatial) {
        struct Lookup {
            const char *name;
            PFN_xrVoidFunction *slot;
        };
        PFN_xrVoidFunction query = nullptr, retrieve = nullptr, anchor = nullptr, status = nullptr,
                             uuid = nullptr, save = nullptr, bbox2d = nullptr, labels = nullptr;
        const Lookup lookups[] = {
            {"xrQuerySpacesFB", &query},
            {"xrRetrieveSpaceQueryResultsFB", &retrieve},
            {"xrCreateSpatialAnchorFB", &anchor},
            {"xrSetSpaceComponentStatusFB", &status},
            {"xrGetSpaceUuidFB", &uuid},
            {"xrSaveSpaceFB", &save},
            {"xrGetSpaceBoundingBox2DFB", &bbox2d},
            {"xrGetSpaceSemanticLabelsFB", &labels},
        };
        for (const Lookup &entry : lookups) {
            pfnGetInstanceProcAddr(rt->instance, entry.name, entry.slot);
        }
        pfnQuerySpacesFB = reinterpret_cast<PFN_xrQuerySpacesFB>(query);
        pfnRetrieveSpaceQueryResultsFB =
            reinterpret_cast<PFN_xrRetrieveSpaceQueryResultsFB>(retrieve);
        pfnCreateSpatialAnchorFB = reinterpret_cast<PFN_xrCreateSpatialAnchorFB>(anchor);
        pfnSetSpaceComponentStatusFB = reinterpret_cast<PFN_xrSetSpaceComponentStatusFB>(status);
        pfnGetSpaceUuidFB = reinterpret_cast<PFN_xrGetSpaceUuidFB>(uuid);
        pfnSaveSpaceFB = reinterpret_cast<PFN_xrSaveSpaceFB>(save);
        pfnGetSpaceBoundingBox2DFB = reinterpret_cast<PFN_xrGetSpaceBoundingBox2DFB>(bbox2d);
        pfnGetSpaceSemanticLabelsFB = reinterpret_cast<PFN_xrGetSpaceSemanticLabelsFB>(labels);
        gSpatialSupported = pfnQuerySpacesFB != nullptr && pfnRetrieveSpaceQueryResultsFB != nullptr &&
                            pfnCreateSpatialAnchorFB != nullptr && pfnSetSpaceComponentStatusFB != nullptr &&
                            pfnGetSpaceUuidFB != nullptr && pfnSaveSpaceFB != nullptr &&
                            pfnGetSpaceBoundingBox2DFB != nullptr && pfnGetSpaceSemanticLabelsFB != nullptr;
        if (gSpatialSupported) LOGI("scene understanding available: planes, labels and anchors");
        else LOGW("scene extensions advertised but their entry points are missing");
    }
    if (!surface) LOGW("no %s: panels are drawn into the eye buffer", XR_KHR_ANDROID_SURFACE_SWAPCHAIN_EXTENSION_NAME);
    if (!hands) LOGW("no %s: no fingertip poke and no palm-up gesture", XR_EXT_HAND_TRACKING_EXTENSION_NAME);

    if (gSurfaceSwapchain.load()) {
        PFN_xrVoidFunction fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrCreateSwapchainAndroidSurfaceKHR", &fn)) &&
            fn != nullptr) {
            pfnCreateSwapchainAndroidSurface =
                reinterpret_cast<PFN_xrCreateSwapchainAndroidSurfaceKHR>(fn);
            LOGI("panels may be composited directly (%s)", XR_KHR_ANDROID_SURFACE_SWAPCHAIN_EXTENSION_NAME);
        } else {
            gSurfaceSwapchain.store(false);
        }
    }

    if (rt->handTracking) {
        PFN_xrVoidFunction fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrCreateHandTrackerEXT", &fn)) && fn != nullptr) {
            pfnCreateHandTracker = reinterpret_cast<PFN_xrCreateHandTrackerEXT>(fn);
        }
        fn = nullptr;
        if (XR_SUCCEEDED(pfnGetInstanceProcAddr(rt->instance, "xrLocateHandJointsEXT", &fn)) && fn != nullptr) {
            pfnLocateHandJoints = reinterpret_cast<PFN_xrLocateHandJointsEXT>(fn);
        }
        if (pfnCreateHandTracker == nullptr || pfnLocateHandJoints == nullptr) {
            rt->handTracking = false;
            LOGW("hand tracking advertised but its entry points are missing");
        } else {
            LOGI("hand tracking available: pinch to press, palm up to go back");
        }
    }
    return true;
}

bool initEgl(Runtime *rt) {
    rt->eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (rt->eglDisplay == EGL_NO_DISPLAY) {
        LOGE("eglGetDisplay returned no display");
        return false;
    }
    EGLint major = 0, minor = 0;
    if (!eglInitialize(rt->eglDisplay, &major, &minor)) {
        LOGE("eglInitialize failed (0x%x)", eglGetError());
        return false;
    }
    LOGI("EGL %d.%d", (int) major, (int) minor);

    const EGLint configAttribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_NONE,
    };
    EGLint configCount = 0;
    if (!eglChooseConfig(rt->eglDisplay, configAttribs, &rt->eglConfig, 1, &configCount) || configCount < 1) {
        LOGE("no EGL config offers GLES 3 (0x%x)", eglGetError());
        return false;
    }

    // A 16x16 pbuffer exists only to have something current: with a swapchain the app never presents
    // to a window, so there is no native surface in this whole file.
    const EGLint pbufferAttribs[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
    rt->eglSurface = eglCreatePbufferSurface(rt->eglDisplay, rt->eglConfig, pbufferAttribs);
    if (rt->eglSurface == EGL_NO_SURFACE) {
        LOGE("eglCreatePbufferSurface failed (0x%x)", eglGetError());
        return false;
    }

    const EGLint contextAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    rt->eglContext = eglCreateContext(rt->eglDisplay, rt->eglConfig, EGL_NO_CONTEXT, contextAttribs);
    if (rt->eglContext == EGL_NO_CONTEXT) {
        LOGE("eglCreateContext failed (0x%x)", eglGetError());
        return false;
    }
    if (!eglMakeCurrent(rt->eglDisplay, rt->eglSurface, rt->eglSurface, rt->eglContext)) {
        LOGE("eglMakeCurrent failed (0x%x)", eglGetError());
        return false;
    }
    LOGI("GLES: %s | %s", glGetString(GL_VERSION), glGetString(GL_RENDERER));
    return true;
}

bool createSession(Runtime *rt) {
    XrSystemGetInfo systemInfo{XR_TYPE_SYSTEM_GET_INFO};
    systemInfo.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
    if (!ok(pfnGetSystem(rt->instance, &systemInfo, &rt->systemId), "xrGetSystem")) return false;

    XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES};
    if (ok(pfnGetSystemProperties(rt->instance, rt->systemId, &properties), "xrGetSystemProperties")) {
        LOGI("runtime: %s | vendor 0x%x", properties.systemName, (unsigned) properties.vendorId);
    }

   	// Stereo is what this renderer is; a runtime that offers only mono is reported rather than
    	// silently rendered single-eyed, because that is a broken headset not a fallback.
    uint32_t configCount = 0;
    if (!ok(pfnEnumerateViewConfigurations(rt->instance, rt->systemId, 0, &configCount, nullptr),
            "xrEnumerateViewConfigurations")) return false;
    std::vector<XrViewConfigurationType> configs(configCount);
    if (!ok(pfnEnumerateViewConfigurations(rt->instance, rt->systemId, configCount, &configCount,
                                          configs.data()), "xrEnumerateViewConfigurations")) return false;
    rt->viewConfigType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_MONO;
    for (XrViewConfigurationType c : configs) {
        if (c == XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO) { rt->viewConfigType = c; break; }
    }
    LOGI("view configuration: %s",
         rt->viewConfigType == XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO ? "PRIMARY_STEREO" : "PRIMARY_MONO");

    uint32_t viewCount = 0;
    if (!ok(pfnEnumerateViewConfigurationViews(rt->instance, rt->systemId, rt->viewConfigType, 0,
                                              &viewCount, nullptr), "xrEnumerateViewConfigurationViews")) return false;
    if (viewCount == 0 || viewCount > 2) {
        LOGE("unexpected view count %u", viewCount);
        return false;
    }
    rt->viewCount = viewCount;
    for (uint32_t i = 0; i < viewCount; ++i) rt->viewConfigViews[i] = {XR_TYPE_VIEW_CONFIGURATION_VIEW};
    if (!ok(pfnEnumerateViewConfigurationViews(rt->instance, rt->systemId, rt->viewConfigType, viewCount,
                                              &viewCount, rt->viewConfigViews),
            "xrEnumerateViewConfigurationViews")) return false;
    for (uint32_t i = 0; i < viewCount; ++i) {
        LOGI("eye %u: %ux%u", i, rt->viewConfigViews[i].recommendedImageRectWidth,
             rt->viewConfigViews[i].recommendedImageRectHeight);
    }

    XrGraphicsRequirementsOpenGLESKHR requirements{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
    if (!ok(pfnGetOpenGLESGraphicsRequirementsKHR(rt->instance, rt->systemId, &requirements),
            "xrGetOpenGLESGraphicsRequirementsKHR")) return false;

    XrGraphicsBindingOpenGLESAndroidKHR binding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
    binding.display = rt->eglDisplay;
    binding.config = rt->eglConfig;
    binding.context = rt->eglContext;

    XrSessionCreateInfo info{XR_TYPE_SESSION_CREATE_INFO};
    info.next = &binding;
    info.systemId = rt->systemId;
    return ok(pfnCreateSession(rt->instance, &info, &rt->session), "xrCreateSession");
}

bool createSpaces(Runtime *rt) {
    XrReferenceSpaceCreateInfo info{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
    info.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
    info.poseInReferenceSpace.orientation.w = 1.0f;
    if (!ok(pfnCreateReferenceSpace(rt->session, &info, &rt->localSpace), "xrCreateReferenceSpace(LOCAL)"))
        return false;

    // STAGE is the floor-level space and the one the city wants; a runtime without it still gets the
    // LOCAL space above, so this is best-effort rather than fatal (seated-only headsets).
    info.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_STAGE;
    if (!ok(pfnCreateReferenceSpace(rt->session, &info, &rt->stageSpace), "xrCreateReferenceSpace(STAGE)")) {
        rt->stageSpace = XR_NULL_HANDLE;
        LOGW("no STAGE space: falling back to LOCAL, so the floor will be at eye height");
    }
    return true;
}

bool createSwapchains(Runtime *rt) {
    uint32_t formatCount = 0;
    if (!ok(pfnEnumerateSwapchainFormats(rt->session, 0, &formatCount, nullptr),
            "xrEnumerateSwapchainFormats")) return false;
    std::vector<int64_t> formats(formatCount);
    if (!ok(pfnEnumerateSwapchainFormats(rt->session, formatCount, &formatCount, formats.data()),
            "xrEnumerateSwapchainFormats")) return false;

    auto pick = [&formats](std::initializer_list<int64_t> wanted, int64_t fallback) {
        for (int64_t w : wanted) {
            for (int64_t f : formats) if (f == w) return f;
        }
        return formats.empty() ? fallback : formats.front();
    };
    // sRGB first: the scene's colours are authored in sRGB and the compositor samples the texture
    // as given, so an 8-bit linear target would band the gradients and wash the skyline out.
    rt->colorFormat = pick({GL_SRGB8_ALPHA8, GL_RGBA8, GL_RGB8}, GL_RGBA8);
    rt->depthFormat = pick({GL_DEPTH24_STENCIL8, GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT16},
                           GL_DEPTH_COMPONENT16);
    LOGI("swapchain formats: colour 0x%llx, depth 0x%llx", (long long) rt->colorFormat,
         (long long) rt->depthFormat);

    for (uint32_t eye = 0; eye < rt->viewCount; ++eye) {
        const uint32_t w = rt->viewConfigViews[eye].recommendedImageRectWidth;
        const uint32_t h = rt->viewConfigViews[eye].recommendedImageRectHeight;

        XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        info.sampleCount = 1;
        info.width = w;
        info.height = h;
        info.faceCount = 1;
        info.arraySize = 1;
        info.mipCount = 1;

        info.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT;
        info.format = rt->colorFormat;
        if (!ok(pfnCreateSwapchain(rt->session, &info, &rt->colorSwapchains[eye]), "xrCreateSwapchain(colour)"))
            return false;

        info.usageFlags = XR_SWAPCHAIN_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
        info.format = rt->depthFormat;
        if (!ok(pfnCreateSwapchain(rt->session, &info, &rt->depthSwapchains[eye]), "xrCreateSwapchain(depth)"))
            return false;

        uint32_t colorCount = 0;
        if (!ok(pfnEnumerateSwapchainImages(rt->colorSwapchains[eye], 0, &colorCount, nullptr),
                "xrEnumerateSwapchainImages(colour)")) return false;
        rt->colorImages[eye].assign(colorCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
        if (!ok(pfnEnumerateSwapchainImages(rt->colorSwapchains[eye], colorCount, &colorCount,
                                            (XrSwapchainImageBaseHeader *) rt->colorImages[eye].data()),
                "xrEnumerateSwapchainImages(colour)")) return false;

        uint32_t depthCount = 0;
        if (!ok(pfnEnumerateSwapchainImages(rt->depthSwapchains[eye], 0, &depthCount, nullptr),
                "xrEnumerateSwapchainImages(depth)")) return false;
        rt->depthImages[eye].assign(depthCount, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
        if (!ok(pfnEnumerateSwapchainImages(rt->depthSwapchains[eye], depthCount, &depthCount,
                                            (XrSwapchainImageBaseHeader *) rt->depthImages[eye].data()),
                "xrEnumerateSwapchainImages(depth)")) return false;

        // One framebuffer per image: the images are handed out in any order, so a single FBO
        // re-pointed each frame would be re-pointing something the compositor may still be reading.
        rt->fbos[eye].assign(colorCount, 0);
        glGenFramebuffers((GLsizei) colorCount, rt->fbos[eye].data());
        for (uint32_t i = 0; i < colorCount && i < depthCount; ++i) {
            glBindFramebuffer(GL_FRAMEBUFFER, rt->fbos[eye][i]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D,
                                   rt->colorImages[eye][i].image, 0);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D,
                                   rt->depthImages[eye][i].image, 0);
            const GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
            if (status != GL_FRAMEBUFFER_COMPLETE) {
                LOGE("swapchain framebuffer incomplete: 0x%x", status);
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                return false;
            }
        }
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
    return true;
}

bool initScene(Runtime *rt) {
    rt->program = buildProgram();
    if (rt->program == 0) return false;
    rt->uVP = glGetUniformLocation(rt->program, "uVP");
    rt->uEye = glGetUniformLocation(rt->program, "uEye");
    if (rt->uVP < 0 || rt->uEye < 0) {
        LOGE("scene shader lost its uniforms");
        return false;
    }

    const std::vector<Vertex> vertices = buildScene(rt->scene);
    rt->vertexCount = (GLsizei) vertices.size();
    glGenVertexArrays(1, &rt->vao);
    glGenBuffers(1, &rt->vbo);
    glBindVertexArray(rt->vao);
    glBindBuffer(GL_ARRAY_BUFFER, rt->vbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (vertices.size() * sizeof(Vertex)), vertices.data(),
                 GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) 0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) (3 * sizeof(float)));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 3, GL_FLOAT, GL_FALSE, sizeof(Vertex), (const void *) (6 * sizeof(float)));
    glBindVertexArray(0);
    LOGI("scene %d: %d vertices", rt->scene, (int) rt->vertexCount);
    return rt->vertexCount > 0;
}

void renderEye(Runtime *rt, uint32_t eye, uint32_t imageIndex, const Mat4 &viewProjection,
               const XrVector3f &eyePosition) {
    const uint32_t w = rt->viewConfigViews[eye].recommendedImageRectWidth;
    const uint32_t h = rt->viewConfigViews[eye].recommendedImageRectHeight;

    glBindFramebuffer(GL_FRAMEBUFFER, rt->fbos[eye][imageIndex]);
    glViewport(0, 0, (GLsizei) w, (GLsizei) h);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LEQUAL);
    glDisable(GL_CULL_FACE);

    // A stereoscopic wireless display owns the whole frame: the far device's app is the only thing
    // in it, the way a VR game is the only thing in its frame. The room, the city and Prism's own
    // panels are not dimmed behind it, they are simply not drawn.
            const bool remote = prismworld::remoteActive();
    // Phase 8: with passthrough on, the eye buffer is a transparent layer over the cameras, so the
    // sky and the city are not drawn at all — drawing them would paint over the real room.
    const bool realRoom = prismworld::passthroughActive();

    // The sky is the clear colour: a city at dusk, or the room's amber lamp wash.
    if (remote) glClearColor(0.015f, 0.015f, 0.02f, 1.0f);
    else if (rt->scene == 1) glClearColor(0.05f, 0.06f, 0.11f, 1.0f);
    // Phase 9: the virtual room's backdrop is the theme's environment preset. The city keeps its own
    // dusk: a city is a place, and a theme cannot repaint it.
    else glClearColor(gRoomClear[0], gRoomClear[1], gRoomClear[2], 1.0f);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    if (remote) {
        prismworld::drawRemote(viewProjection.m);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        return;
    }

    const float eyePos[3] = {eyePosition.x, eyePosition.y, eyePosition.z};
    if (rt->scene == 1 && !realRoom) {
        // Her world: the real city from CityGen (VR_IMPLEMENTATION.md Phase 2) and her, on the
        // street the pages are in front of (Phase 3). Until the library has uploaded, the
        // placeholder below is what drew this scene, so nothing flickers in the meantime.
        prismworld::drawSky(viewProjection.m, eyePos);
        prismworld::drawWorld(viewProjection.m, eyePos);
    }

    if (!realRoom && (rt->scene != 1 || !prismworld::hasWorld())) {
        glUseProgram(rt->program);
        glUniformMatrix4fv(rt->uVP, 1, GL_FALSE, viewProjection.m);
        glUniform3f(rt->uEye, eyePosition.x, eyePosition.y, eyePosition.z);
        // Phase 9's lighting preset, set per frame so a theme change lands without a rebuild.
        glUniform3f(glGetUniformLocation(rt->program, "uSunDir"), gRoomSunDir[0], gRoomSunDir[1], gRoomSunDir[2]);
        glUniform1f(glGetUniformLocation(rt->program, "uSunGain"), gRoomSunGain);
        glUniform1f(glGetUniformLocation(rt->program, "uSkyGain"), gRoomSkyGain);
        glUniform3f(glGetUniformLocation(rt->program, "uTint"), gRoomTint[0], gRoomTint[1], gRoomTint[2]);
        glBindVertexArray(rt->vao);
        glDrawArrays(GL_TRIANGLES, 0, rt->vertexCount);
        glBindVertexArray(0);
        // Phase 10: the workshop's own objects, in the room scene only and only when the theme's
        // environment asked for them. Same program, same lights, one more batch.
        if (rt->scene == 0 && gRoomWorkshop) {
            ensureWorkshopDressing();
            if (gDressVao != 0) {
                glBindVertexArray(gDressVao);
                glDrawArrays(GL_TRIANGLES, 0, gDressCount);
                glBindVertexArray(0);
            }
        }
        glUseProgram(0);
    }

    // PANELS BELONG TO EVERY SCENE, and they are drawn last because they are the thing in front. A
    // page is Prism's window: the theme's room, her street, and the real room through passthrough --
    // whose eye buffer is alpha-blended over the camera feed, so a page drawn here is a page the user
    // sees. Drawing them only in the city is exactly why Writer's bubble existed there and nowhere
    // else, and drawing them before the room's own geometry let that geometry paint over them.
    prismworld::drawPanels(viewProjection.m, eyePos);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

/**
 * Builds the action set and attaches it.
 *
 * Called the moment a session is READY and before xrBeginSession, which is the only window in which
 * XR permits attaching: a running session rejects the attach and every control would stay dead.
 *
 * The bindings are the Oculus Touch profile, because that is what a Quest reports and the only
 * profile Prism has a headset for. A control with no binding (the system button — the runtime keeps
 * it for itself) is created anyway, so the map has a row for it and the UI can say why it is quiet.
 */
void ensureInput(Runtime *rt) {
    if (rt->inputReady || rt->session == XR_NULL_HANDLE || rt->instance == XR_NULL_HANDLE) return;
    if (!pfnCreateActionSet || !pfnCreateAction || !pfnStringToPath) return;

    XrPath profile = XR_NULL_PATH;
    if (!ok(pfnStringToPath(rt->instance, "/interaction_profiles/oculus/touch_controller", &profile),
            "xrStringToPath(profile)")) return;

    XrActionSetCreateInfo setInfo{XR_TYPE_ACTION_SET_CREATE_INFO};
    std::strncpy(setInfo.actionSetName, "stereo", XR_MAX_ACTION_SET_NAME_SIZE - 1);
    std::strncpy(setInfo.localizedActionSetName, "Stereoscopic display", XR_MAX_LOCALIZED_ACTION_SET_NAME_SIZE - 1);
    if (!ok(pfnCreateActionSet(rt->instance, &setInfo, &rt->actionSet), "xrCreateActionSet")) return;

    auto make = [&](const char *name, const char *localized, XrActionType type) -> XrAction {
        XrActionCreateInfo info{XR_TYPE_ACTION_CREATE_INFO};
        info.actionType = type;
        std::strncpy(info.actionName, name, XR_MAX_ACTION_NAME_SIZE - 1);
        std::strncpy(info.localizedActionName, localized, XR_MAX_LOCALIZED_ACTION_NAME_SIZE - 1);
        XrAction action = XR_NULL_HANDLE;
        if (!ok(pfnCreateAction(rt->actionSet, &info, &action), name)) return XR_NULL_HANDLE;
        return action;
    };

    rt->stickLeft = make("stick_left", "Left joystick", XR_ACTION_TYPE_VECTOR2F_INPUT);
    rt->stickRight = make("stick_right", "Right joystick", XR_ACTION_TYPE_VECTOR2F_INPUT);
    rt->triggerLeft = make("trigger_left", "Left trigger", XR_ACTION_TYPE_FLOAT_INPUT);
    rt->triggerRight = make("trigger_right", "Right trigger", XR_ACTION_TYPE_FLOAT_INPUT);
    rt->gripLeft = make("grip_left", "Left grip", XR_ACTION_TYPE_FLOAT_INPUT);
    rt->gripRight = make("grip_right", "Right grip", XR_ACTION_TYPE_FLOAT_INPUT);
    rt->buttonA = make("a", "A", XR_ACTION_TYPE_BOOLEAN_INPUT);
    rt->buttonB = make("b", "B", XR_ACTION_TYPE_BOOLEAN_INPUT);
    rt->buttonX = make("x", "X", XR_ACTION_TYPE_BOOLEAN_INPUT);
    rt->buttonY = make("y", "Y", XR_ACTION_TYPE_BOOLEAN_INPUT);
    rt->buttonMenu = make("menu", "Menu", XR_ACTION_TYPE_BOOLEAN_INPUT);
    rt->aimLeft = make("aim_left", "Left aim", XR_ACTION_TYPE_POSE_INPUT);
    rt->aimRight = make("aim_right", "Right aim", XR_ACTION_TYPE_POSE_INPUT);

    struct Suggest { XrAction action; const char *path; };
    const Suggest suggestions[] = {
        {rt->stickLeft, "/user/hand/left/input/thumbstick"},
        {rt->stickRight, "/user/hand/right/input/thumbstick"},
        {rt->triggerLeft, "/user/hand/left/input/trigger/value"},
        {rt->triggerRight, "/user/hand/right/input/trigger/value"},
        {rt->gripLeft, "/user/hand/left/input/squeeze/value"},
        {rt->gripRight, "/user/hand/right/input/squeeze/value"},
        {rt->buttonA, "/user/hand/right/input/a/click"},
        {rt->buttonB, "/user/hand/right/input/b/click"},
        {rt->buttonX, "/user/hand/left/input/x/click"},
        {rt->buttonY, "/user/hand/left/input/y/click"},
        {rt->buttonMenu, "/user/hand/left/input/menu/click"},
        {rt->aimLeft, "/user/hand/left/input/aim/pose"},
        {rt->aimRight, "/user/hand/right/input/aim/pose"},
    };
    XrActionSuggestedBinding bindings[sizeof(suggestions) / sizeof(suggestions[0])];
    uint32_t count = 0;
    for (const Suggest &entry : suggestions) {
        if (entry.action == XR_NULL_HANDLE) continue;
        XrPath path = XR_NULL_PATH;
        if (!ok(pfnStringToPath(rt->instance, entry.path, &path), entry.path)) continue;
        bindings[count++] = {entry.action, path};
    }
    XrInteractionProfileSuggestedBinding suggested{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
    suggested.interactionProfile = profile;
    suggested.countSuggestedBindings = count;
    suggested.suggestedBindings = bindings;
    ok(pfnSuggestInteractionProfileBindings(rt->instance, &suggested), "xrSuggestInteractionProfileBindings");

    XrSessionActionSetsAttachInfo attachInfo{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
    attachInfo.countActionSets = 1;
    attachInfo.actionSets = &rt->actionSet;
    if (!ok(pfnAttachSessionActionSets(rt->session, &attachInfo), "xrAttachSessionActionSets")) return;

    // The aim spaces are what a ray is: asked for after the attach, because an action space belongs to
    // an action set that is already attached to the session.
    XrActionSpaceCreateInfo aimInfo{XR_TYPE_ACTION_SPACE_CREATE_INFO};
    aimInfo.subactionPath = XR_NULL_PATH;
    aimInfo.poseInActionSpace.orientation = {0.0f, 0.0f, 0.0f, 1.0f};
    aimInfo.poseInActionSpace.position = {0.0f, 0.0f, 0.0f};
    const XrAction aims[2] = {rt->aimRight, rt->aimLeft};
    for (int hand = 0; hand < 2; ++hand) {
        aimInfo.action = aims[hand];
        if (aimInfo.action == XR_NULL_HANDLE) continue;
        ok(pfnCreateActionSpace(rt->session, &aimInfo, &rt->aimSpace[hand]), "xrCreateActionSpace(aim)");
    }

    if (rt->handTracking && pfnCreateHandTracker != nullptr) {
        XrHandTrackerCreateInfoEXT handInfo{XR_TYPE_HAND_TRACKER_CREATE_INFO_EXT};
        handInfo.handJointSet = XR_HAND_JOINT_SET_DEFAULT_EXT;
        handInfo.hand = XR_HAND_RIGHT_EXT;
        ok(pfnCreateHandTracker(rt->session, &handInfo, &rt->handTrackers[0]), "xrCreateHandTrackerEXT(right)");
        handInfo.hand = XR_HAND_LEFT_EXT;
        ok(pfnCreateHandTracker(rt->session, &handInfo, &rt->handTrackers[1]), "xrCreateHandTrackerEXT(left)");
    }

    rt->inputReady = true;
    LOGI("controller input attached: %u bindings", count);
}

/** Hands one control movement to Kotlin, which owns the map. */
void emitInput(Runtime *rt, JNIEnv *jni, const char *id, float value) {
    if (!jni || rt->inputClass == nullptr || rt->inputMethod == nullptr) return;
    jstring name = jni->NewStringUTF(id);
    if (name == nullptr) return;
    jni->CallStaticVoidMethod(rt->inputClass, rt->inputMethod, name, value);
    jni->DeleteLocalRef(name);
    // An exception thrown by the map is not going to fix itself on the next frame, and leaving it
    // pending would abort the loop at the next JNI call.
    if (jni->ExceptionCheck()) jni->ExceptionClear();
}

/**
 * Syncs the actions and reports what changed.
 *
 * Only CHANGES are emitted: a held trigger is one press, not sixty a second, and a stick only speaks
 * when it moves past the deadzone. Kotlin turns a change into the mapped action, so the moment a
 * press means something different (the map was edited mid-session) the next press already uses it.
 */
void pollInput(Runtime *rt, XrTime time, JNIEnv *jni) {
    if (!rt->inputReady || !pfnSyncActions) return;
    XrActiveActionSet active{rt->actionSet, XR_NULL_PATH};
    XrActionsSyncInfo syncInfo{XR_TYPE_ACTIONS_SYNC_INFO};
    syncInfo.countActiveActionSets = 1;
    syncInfo.activeActionSets = &active;
    if (!ok(pfnSyncActions(rt->session, &syncInfo), "xrSyncActions")) return;

    auto button = [&](XrAction action, const char *id) {
        if (action == XR_NULL_HANDLE || !pfnGetActionStateBoolean) return;
        XrActionStateGetInfo get{XR_TYPE_ACTION_STATE_GET_INFO};
        get.action = action;
        XrActionStateBoolean state{XR_TYPE_ACTION_STATE_BOOLEAN};
        if (XR_SUCCEEDED(pfnGetActionStateBoolean(rt->session, &get, &state)) &&
            state.isActive && state.changedSinceLastSync) {
            emitInput(rt, jni, id, state.currentState ? 1.0f : 0.0f);
        }
    };
    auto analogue = [&](XrAction action, const char *id) {
        if (action == XR_NULL_HANDLE || !pfnGetActionStateFloat) return;
        XrActionStateGetInfo get{XR_TYPE_ACTION_STATE_GET_INFO};
        get.action = action;
        XrActionStateFloat state{XR_TYPE_ACTION_STATE_FLOAT};
        if (XR_SUCCEEDED(pfnGetActionStateFloat(rt->session, &get, &state)) &&
            state.isActive && state.changedSinceLastSync) {
            emitInput(rt, jni, id, state.currentState);
        }
    };
    auto stick = [&](XrAction action, const char *id, float &last) {
        if (action == XR_NULL_HANDLE || !pfnGetActionStateVector2f) return;
        XrActionStateGetInfo get{XR_TYPE_ACTION_STATE_GET_INFO};
        get.action = action;
        XrActionStateVector2f state{XR_TYPE_ACTION_STATE_VECTOR2F};
        if (!XR_SUCCEEDED(pfnGetActionStateVector2f(rt->session, &get, &state)) || !state.isActive) return;
        const float y = state.currentState.y;
        // A deadzone here as well as in Kotlin: a controller at rest reports a few thousandths of
        // drift, and turning that into actions would scroll the far screen on its own.
        const float value = (y > -0.18f && y < 0.18f) ? 0.0f : y;
        if (std::fabs(value - last) < 0.06f) return;
        last = value;
        emitInput(rt, jni, id, value);
    };

    // Where each hand points, for the panels' pointer. Located in the same space the panels are drawn
    // in (stage, or local when the runtime has no stage), so a hit test needs no conversion.
    {
        const XrSpace base = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
        std::lock_guard<std::mutex> lock(gPointerMutex);
        for (int hand = 0; hand < 2; ++hand) {
            gAim[hand].valid = false;
            if (rt->aimSpace[hand] == XR_NULL_HANDLE || base == XR_NULL_HANDLE) continue;
            XrSpaceLocation location{XR_TYPE_SPACE_LOCATION};
            if (XR_FAILED(pfnLocateSpace(rt->aimSpace[hand], base, time, &location))) continue;
            const XrSpaceLocationFlags flags = location.locationFlags;
            if ((flags & XR_SPACE_LOCATION_POSITION_VALID_BIT) == 0 ||
                (flags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT) == 0) {
                continue;
            }
            const XrQuaternionf q = location.pose.orientation;
            const XrVector3f p = location.pose.position;
            gAim[hand].valid = true;
            gAim[hand].origin[0] = p.x;
            gAim[hand].origin[1] = p.y;
            gAim[hand].origin[2] = p.z;
            gAim[hand].orientation[0] = q.x;
            gAim[hand].orientation[1] = q.y;
            gAim[hand].orientation[2] = q.z;
            gAim[hand].orientation[3] = q.w;
            // The direction a controller is aimed along is its own -z, rotated by its orientation.
            gAim[hand].direction[0] = -2.0f * (q.x * q.z + q.w * q.y);
            gAim[hand].direction[1] = -2.0f * (q.y * q.z - q.w * q.x);
            gAim[hand].direction[2] = -(1.0f - 2.0f * (q.x * q.x + q.y * q.y));
        }
    }

    // The hands, when the runtime is tracking them: the fingertip ray, the pinch distance and whether
    // a palm is turned up. A controller and a hand are two sources for the same gesture, and the
    // pointer takes whichever moved.
    if (rt->handTracking && pfnLocateHandJoints != nullptr) {
        const XrSpace base = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
        XrHandJointLocationEXT joints[XR_HAND_JOINT_COUNT_EXT];
        std::lock_guard<std::mutex> lock(gHandMutex);
        for (int hand = 0; hand < 2; ++hand) {
            gFingertip[hand].valid = false;
            {
                std::lock_guard<std::mutex> fingersLock(gFingerMutex);
                for (int finger = 0; finger < 5; ++finger) gFingers[hand].valid[finger] = false;
            }
            if (rt->handTrackers[hand] == XR_NULL_HANDLE || base == XR_NULL_HANDLE) continue;
            XrHandJointLocationsEXT locations{XR_TYPE_HAND_JOINT_LOCATIONS_EXT};
            locations.jointCount = XR_HAND_JOINT_COUNT_EXT;
            locations.jointLocations = joints;
            XrHandJointsLocateInfoEXT locateInfo{XR_TYPE_HAND_JOINTS_LOCATE_INFO_EXT};
            locateInfo.baseSpace = base;
            locateInfo.time = time;
            if (XR_FAILED(pfnLocateHandJoints(rt->handTrackers[hand], &locateInfo, &locations)) ||
                !locations.isActive) {
                continue;
            }
            const XrHandJointLocationEXT &tip = joints[XR_HAND_JOINT_INDEX_TIP_EXT];
            const XrHandJointLocationEXT &thumb = joints[XR_HAND_JOINT_THUMB_TIP_EXT];
            const XrHandJointLocationEXT &palm = joints[XR_HAND_JOINT_PALM_EXT];
            // Every fingertip first, so Writer keeps working even when the index alone is occluded.
            {
                const XrHandJointEXT fingerJoints[5] = {
                    XR_HAND_JOINT_THUMB_TIP_EXT, XR_HAND_JOINT_INDEX_TIP_EXT,
                    XR_HAND_JOINT_MIDDLE_TIP_EXT, XR_HAND_JOINT_RING_TIP_EXT,
                    XR_HAND_JOINT_LITTLE_TIP_EXT,
                };
                std::lock_guard<std::mutex> fingersLock(gFingerMutex);
                for (int finger = 0; finger < 5; ++finger) {
                    const XrHandJointLocationEXT &joint = joints[fingerJoints[finger]];
                    if ((joint.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) == 0) continue;
                    gFingers[hand].valid[finger] = true;
                    gFingers[hand].tip[finger][0] = joint.pose.position.x;
                    gFingers[hand].tip[finger][1] = joint.pose.position.y;
                    gFingers[hand].tip[finger][2] = joint.pose.position.z;
                }
            }
            if ((tip.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) == 0) continue;

            const float dx = tip.pose.position.x - palm.pose.position.x;
            const float dy = tip.pose.position.y - palm.pose.position.y;
            const float dz = tip.pose.position.z - palm.pose.position.z;
            const float length = std::sqrt(dx * dx + dy * dy + dz * dz);
            gFingertip[hand].valid = length > 1e-4f;
            gFingertip[hand].origin[0] = tip.pose.position.x;
            gFingertip[hand].origin[1] = tip.pose.position.y;
            gFingertip[hand].origin[2] = tip.pose.position.z;
            if (length > 1e-4f) {
                gFingertip[hand].direction[0] = dx / length;
                gFingertip[hand].direction[1] = dy / length;
                gFingertip[hand].direction[2] = dz / length;
            }

            const float tx = tip.pose.position.x - thumb.pose.position.x;
            const float ty = tip.pose.position.y - thumb.pose.position.y;
            const float tz = tip.pose.position.z - thumb.pose.position.z;
            gFingertip[hand].pinch = std::sqrt(tx * tx + ty * ty + tz * tz);

            // A palm's own +y, rotated by its orientation: upright when it faces the ceiling.
            const XrQuaternionf q = palm.pose.orientation;
            gFingertip[hand].palmUp = (1.0f - 2.0f * (q.x * q.x + q.z * q.z)) > 0.55f;
        }
    }

    button(rt->buttonA, "a");
    button(rt->buttonB, "b");
    button(rt->buttonX, "x");
    button(rt->buttonY, "y");
    button(rt->buttonMenu, "menu");
    analogue(rt->triggerLeft, "trigger_left");
    analogue(rt->triggerRight, "trigger_right");
    analogue(rt->gripLeft, "grip_left");
    analogue(rt->gripRight, "grip_right");
    stick(rt->stickLeft, "stick_left", rt->lastStickLeft);
    stick(rt->stickRight, "stick_right", rt->lastStickRight);
}

// ── Phase 8: the room's frame, its planes and the anchor that keeps a desk ──────────────────────

std::atomic<XrTime> gLastFrameTime{0};

float yawFromQuaternion(const XrQuaternionf &q) {
    return std::atan2(2.0f * (q.w * q.y + q.x * q.z), 1.0f - 2.0f * (q.y * q.y + q.z * q.z));
}

/** A UUID as the settings file keeps it: 32 lowercase hex digits, no dashes. */
void uuidToString(const XrUuidEXT &uuid, char *out, size_t size) {
    static const char *digits = "0123456789abcdef";
    size_t at = 0;
    for (int i = 0; i < XR_UUID_SIZE && at + 2 < size; ++i) {
        out[at++] = digits[(uuid.data[i] >> 4) & 0x0F];
        out[at++] = digits[uuid.data[i] & 0x0F];
    }
    out[at] = '\0';
}

bool parseUuid(const char *text, XrUuidEXT *uuid) {
    if (text == nullptr) return false;
    uint8_t bytes[XR_UUID_SIZE]{};
    int count = 0;
    int high = -1;
    for (const char *c = text; *c != '\0' && count < XR_UUID_SIZE; ++c) {
        int value;
        if (*c >= '0' && *c <= '9') value = *c - '0';
        else if (*c >= 'a' && *c <= 'f') value = *c - 'a' + 10;
        else if (*c >= 'A' && *c <= 'F') value = *c - 'A' + 10;
        else continue;  // dashes and anything else
        if (high < 0) {
            high = value;
        } else {
            bytes[count++] = (uint8_t) ((high << 4) | value);
            high = -1;
        }
    }
    if (count != XR_UUID_SIZE) return false;
    std::memcpy(uuid->data, bytes, XR_UUID_SIZE);
    return true;
}

/**
 * Follows the anchor into the stage and hands the result to the panels.
 *
 * This is the whole of "still there the next day": the runtime re-localises the room, the anchor
 * moves with it, and the arrangement moves with the anchor. Not every runtime re-localises during a
 * session, so the common case is a constant pose and a copy each frame.
 */
void updateRoomFrame(Runtime *rt, XrTime time) {
    if (rt->stageSpace == XR_NULL_HANDLE) return;
    bool valid = false;
    float pose[4]{};
    {
        std::lock_guard<std::mutex> lock(gAnchorMutex);
        if (gRoomAnchorSpace != XR_NULL_HANDLE) {
            XrSpaceLocation location{XR_TYPE_SPACE_LOCATION};
            if (XR_SUCCEEDED(pfnLocateSpace(gRoomAnchorSpace, rt->stageSpace, time, &location)) &&
                (location.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) != 0 &&
                (location.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT) != 0) {
                pose[0] = location.pose.position.x;
                pose[1] = location.pose.position.y;
                pose[2] = location.pose.position.z;
                pose[3] = yawFromQuaternion(location.pose.orientation);
                valid = true;
            }
        }
        gRoomFrameValid = valid;
        if (valid) std::memcpy(gRoomFramePose, pose, sizeof(pose));
    }
    prismworld::setRoomFrame(pose[0], pose[1], pose[2], pose[3], valid);
}

/** Asks the runtime for every spatial entity with a 2D bound: the room's planes. */
bool startPlaneQuery(Runtime *rt) {
    if (!gSpatialSupported || rt == nullptr || rt->session == XR_NULL_HANDLE) return false;
    // A LOAD query has to say WHERE it loads from: the runtime rejects a LOAD with no storage
    // location filter as a malformed query (XR_ERROR_VALIDATION_FAILURE), which is why every plane
    // query on the headset came back refused before this chain was added. LOCAL is the on-device
    // scene model -- the room's own planes, not junk downloaded from a shared space.
    XrSpaceStorageLocationFilterInfoFB storage{XR_TYPE_SPACE_STORAGE_LOCATION_FILTER_INFO_FB};
    storage.location = XR_SPACE_STORAGE_LOCATION_LOCAL_FB;
    XrSpaceComponentFilterInfoFB filter{XR_TYPE_SPACE_COMPONENT_FILTER_INFO_FB};
    filter.componentType = XR_SPACE_COMPONENT_TYPE_BOUNDED_2D_FB;
    filter.next = &storage;
    XrSpaceQueryInfoFB info{XR_TYPE_SPACE_QUERY_INFO_FB};
    info.queryAction = XR_SPACE_QUERY_ACTION_LOAD_FB;
    info.maxResultCount = 64;
    info.timeout = 0;
    info.filter = (const XrSpaceFilterInfoBaseHeaderFB *) &filter;
    info.excludeFilter = nullptr;
    const XrResult result = pfnQuerySpacesFB(rt->session, (const XrSpaceQueryInfoBaseHeaderFB *) &info,
                                            &gPlaneQueryRequest);
    if (XR_FAILED(result)) {
        gPlaneQueryRequest = kNoRequest;
        LOGW("xrQuerySpacesFB(planes) refused (%d)", (int) result);
        return false;
    }
    LOGI("looking for the room's planes");
    return true;
}

/** Reads a semantic label (a NUL-separated list) into the plane's own name. */
void readPlaneLabel(Runtime *rt, XrSpace space, ScenePlane *plane) {
    XrSemanticLabelsFB probe{XR_TYPE_SEMANTIC_LABELS_FB};
    probe.bufferCapacityInput = 0;
    probe.bufferCountOutput = 0;
    probe.buffer = nullptr;
    if (XR_FAILED(pfnGetSpaceSemanticLabelsFB(rt->session, space, &probe)) ||
        probe.bufferCountOutput == 0) {
        return;
    }
    std::vector<char> buffer(probe.bufferCountOutput + 1, '\0');
    XrSemanticLabelsFB labels{XR_TYPE_SEMANTIC_LABELS_FB};
    labels.bufferCapacityInput = (uint32_t) buffer.size();
    labels.buffer = buffer.data();
    if (XR_FAILED(pfnGetSpaceSemanticLabelsFB(rt->session, space, &labels))) return;
    std::snprintf(plane->label, sizeof(plane->label), "%s", buffer.data());
}

/** Turns a query's results into planes: size from the box, place from the stage, name from labels. */
void collectPlanes(Runtime *rt, XrAsyncRequestIdFB requestId) {
    XrSpaceQueryResultsFB probe{XR_TYPE_SPACE_QUERY_RESULTS_FB};
    probe.resultCapacityInput = 0;
    probe.resultCountOutput = 0;
    probe.results = nullptr;
    if (XR_FAILED(pfnRetrieveSpaceQueryResultsFB(rt->session, requestId, &probe))) {
        LOGW("xrRetrieveSpaceQueryResultsFB(planes) failed");
        return;
    }
    std::vector<XrSpaceQueryResultFB> results(probe.resultCountOutput);
    if (!results.empty()) {
        XrSpaceQueryResultsFB page{XR_TYPE_SPACE_QUERY_RESULTS_FB};
        page.resultCapacityInput = (uint32_t) results.size();
        page.resultCountOutput = 0;
        page.results = results.data();
        if (XR_FAILED(pfnRetrieveSpaceQueryResultsFB(rt->session, requestId, &page))) return;
        results.resize(page.resultCountOutput);
    }

    const XrTime time = gLastFrameTime.load();
    const XrSpace stage = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
    std::vector<ScenePlane> found;
    found.reserve(results.size());
    for (const XrSpaceQueryResultFB &result : results) {
        XrRect2Df box{};
        if (XR_FAILED(pfnGetSpaceBoundingBox2DFB(rt->session, result.space, &box))) continue;
        XrSpaceLocation location{XR_TYPE_SPACE_LOCATION};
        if (XR_FAILED(pfnLocateSpace(result.space, stage, time, &location))) continue;
        if ((location.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) == 0 ||
            (location.locationFlags & XR_SPACE_LOCATION_ORIENTATION_VALID_BIT) == 0) {
            continue;
        }
        ScenePlane plane;
        plane.space = result.space;
        plane.centre[0] = location.pose.position.x;
        plane.centre[1] = location.pose.position.y;
        plane.centre[2] = location.pose.position.z;
        const XrQuaternionf &q = location.pose.orientation;
        plane.orientation[0] = q.x;
        plane.orientation[1] = q.y;
        plane.orientation[2] = q.z;
        plane.orientation[3] = q.w;
        plane.halfWidth = box.extent.width * 0.5f;
        plane.halfDepth = box.extent.height * 0.5f;
        // A plane's normal is its local +Y. A surface whose normal points up or down is something to
        // put a desk on; one whose normal is sideways is a wall.
        const float ny = 1.0f - 2.0f * (q.x * q.x + q.z * q.z);
        plane.kind = std::fabs(ny) > 0.7f ? 0 : 1;
        readPlaneLabel(rt, result.space, &plane);
        if (plane.label[0] == '\0') {
            std::snprintf(plane.label, sizeof(plane.label), "%s", plane.kind == 0 ? "surface" : "wall");
        }
        found.push_back(plane);
    }

    {
        std::lock_guard<std::mutex> lock(gPlaneMutex);
        for (ScenePlane &old : gPlanes) {
            if (old.space != XR_NULL_HANDLE) pfnDestroySpace(old.space);
        }
        gPlanes = std::move(found);
        gPlanesReady.store(true);
    }
    if (gPlanes.empty()) {
        // Not an error: a room that has never been scanned has no planes, and Prism keeps the
        // stage-space workspace. Saying which of the two it is saves a session of guessing.
        LOGW("no planes in the room yet: this space has not been scanned (Space Setup)");
    } else {
        LOGI("%zu planes in the room", (size_t) gPlanes.size());
    }
}

/** Asks for the anchor's storable component, which is the step before it can be saved. */
void enableAnchorStorage(Runtime *rt) {
    if (rt == nullptr || gRoomAnchorSpace == XR_NULL_HANDLE) return;
    XrSpaceComponentStatusSetInfoFB set{XR_TYPE_SPACE_COMPONENT_STATUS_SET_INFO_FB};
    set.componentType = XR_SPACE_COMPONENT_TYPE_STORABLE_FB;
    set.enabled = XR_TRUE;
    set.timeout = 0;
    const XrResult result = pfnSetSpaceComponentStatusFB(gRoomAnchorSpace, &set, &gComponentStatusRequest);
    if (XR_FAILED(result)) LOGW("the anchor cannot be made storable (%d)", (int) result);
}

/** Persists the anchor locally so the next session can find the same desk. */
void saveAnchor(Runtime *rt) {
    if (rt == nullptr || rt->session == XR_NULL_HANDLE || gRoomAnchorSpace == XR_NULL_HANDLE) return;
    XrSpaceSaveInfoFB info{XR_TYPE_SPACE_SAVE_INFO_FB};
    info.space = gRoomAnchorSpace;
    info.location = XR_SPACE_STORAGE_LOCATION_LOCAL_FB;
    info.persistenceMode = XR_SPACE_PERSISTENCE_MODE_INDEFINITE_FB;
    const XrResult result = pfnSaveSpaceFB(rt->session, &info, &gSaveRequest);
    if (XR_FAILED(result)) LOGW("the anchor could not be saved (%d) — it lasts this session", (int) result);
}

void beginSession(Runtime *rt) {
    XrSessionBeginInfo info{XR_TYPE_SESSION_BEGIN_INFO};
    info.primaryViewConfigurationType = rt->viewConfigType;
    // Before the session runs: the attach is rejected afterwards, and a controller that never
    // worked is indistinguishable from a map that is wrong.
    ensureInput(rt);
    if (ok(pfnBeginSession(rt->session, &info), "xrBeginSession")) {
        rt->sessionRunning = true;
        LOGI("session begun");
    }
}

void endSession(Runtime *rt) {
    if (!rt->sessionRunning) return;
    if (ok(pfnEndSession(rt->session), "xrEndSession")) {
        rt->sessionRunning = false;
        LOGI("session ended");
    }
}

/**
 * Drains the event queue and follows the session state machine: READY begins, STOPPING ends, and an
 * EXITING or LOSS_PENDING event is the runtime telling the app to go away, which is the only clean way
 * back to the runtime's own home.
 */
void pollEvents(Runtime *rt) {
    for (;;) {
        XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
        const XrResult result = pfnPollEvent(rt->instance, &event);
        if (result == XR_EVENT_UNAVAILABLE) return;
        if (XR_FAILED(result)) {
            LOGE("xrPollEvent failed: %d", (int) result);
            return;
        }

        switch (event.type) {
            case XR_TYPE_EVENT_DATA_EVENTS_LOST: {
                auto *lost = (const XrEventDataEventsLost *) &event;
                LOGW("%u events lost", lost->lostEventCount);
                break;
            }
            case XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED: {
                auto *changed = (const XrEventDataSessionStateChanged *) &event;
                rt->sessionState = changed->state;
                LOGI("session state -> %d", (int) changed->state);
                switch (changed->state) {
                    case XR_SESSION_STATE_READY:
                        if (!gPaused.load()) beginSession(rt);
                        break;
                    case XR_SESSION_STATE_STOPPING:
                        endSession(rt);
                        break;
                    case XR_SESSION_STATE_EXITING:
                    case XR_SESSION_STATE_LOSS_PENDING:
                        LOGI("the runtime asked Prism to exit");
                        rt->exitRequested = true;
                        break;
                    default:
                        break;
                }
                break;
            }
            case XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING: {
                LOGI("instance loss pending");
                rt->exitRequested = true;
                break;
            }
            case XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING: {
                auto *space = (const XrEventDataReferenceSpaceChangePending *) &event;
                LOGI("reference space %d change pending, change counter %llu", (int) space->referenceSpaceType,
                     (unsigned long long) space->changeTime);
                break;
            }
            // ── Phase 8: the room's planes ──────────────────────────────────────────────────────
            case XR_TYPE_EVENT_DATA_SPACE_QUERY_RESULTS_AVAILABLE_FB: {
                auto *available = (const XrEventDataSpaceQueryResultsAvailableFB *) &event;
                if (gPlaneQueryRequest != kNoRequest &&
                    available->requestId == gPlaneQueryRequest) {
                    collectPlanes(rt, available->requestId);
                } else if (gUuidQueryRequest != kNoRequest &&
                           available->requestId == gUuidQueryRequest) {
                    // Restoring the desk: the queried entity IS the anchor, so its space is the one
                    // the workspace is placed in. The query is by UUID, so one result is the answer.
                    XrSpaceQueryResultsFB probe{XR_TYPE_SPACE_QUERY_RESULTS_FB};
                    probe.resultCapacityInput = 0;
                    probe.resultCountOutput = 0;
                    probe.results = nullptr;
                    std::vector<XrSpaceQueryResultFB> results(1);
                    if (XR_SUCCEEDED(pfnRetrieveSpaceQueryResultsFB(rt->session, available->requestId, &probe)) &&
                        probe.resultCountOutput > 0) {
                        XrSpaceQueryResultsFB page{XR_TYPE_SPACE_QUERY_RESULTS_FB};
                        page.resultCapacityInput = 1;
                        page.resultCountOutput = 0;
                        page.results = results.data();
                        if (XR_SUCCEEDED(pfnRetrieveSpaceQueryResultsFB(rt->session, available->requestId, &page)) &&
                            page.resultCountOutput > 0) {
                            std::lock_guard<std::mutex> lock(gAnchorMutex);
                            if (gRoomAnchorSpace != XR_NULL_HANDLE) pfnDestroySpace(gRoomAnchorSpace);
                            gRoomAnchorSpace = results[0].space;
                            gRoomAnchorUuid = results[0].uuid;
                            gRoomAnchorUuidValid = true;
                            gRoomAnchorPersisted = true;
                            LOGI("the room's desk is back where it was");
                        }
                    }
                }
                break;
            }
            case XR_TYPE_EVENT_DATA_SPACE_QUERY_COMPLETE_FB: {
                auto *complete = (const XrEventDataSpaceQueryCompleteFB *) &event;
                if (gPlaneQueryRequest != kNoRequest &&
                    complete->requestId == gPlaneQueryRequest) {
                    gPlaneQueryRequest = kNoRequest;
                }
                if (gUuidQueryRequest != kNoRequest &&
                    complete->requestId == gUuidQueryRequest) {
                    gUuidQueryRequest = kNoRequest;
                }
                if (XR_FAILED(complete->result) || complete->result != XR_SUCCESS) {
                    LOGW("a space query finished with %d", (int) complete->result);
                }
                break;
            }
            case XR_TYPE_EVENT_DATA_SPATIAL_ANCHOR_CREATE_COMPLETE_FB: {
                auto *complete = (const XrEventDataSpatialAnchorCreateCompleteFB *) &event;
                if (gAnchorCreateRequest != kNoRequest &&
                    complete->requestId == gAnchorCreateRequest) {
                    gAnchorCreateRequest = kNoRequest;
                    if (XR_SUCCEEDED(complete->result) && complete->space != XR_NULL_HANDLE) {
                        std::lock_guard<std::mutex> lock(gAnchorMutex);
                        if (gRoomAnchorSpace != XR_NULL_HANDLE) pfnDestroySpace(gRoomAnchorSpace);
                        gRoomAnchorSpace = complete->space;
                        gRoomAnchorUuid = complete->uuid;
                        gRoomAnchorUuidValid = true;
                        enableAnchorStorage(rt);
                        LOGI("the room has an anchor");
                    } else {
                        LOGW("the runtime refused the anchor (%d)", (int) complete->result);
                    }
                }
                break;
            }
            case XR_TYPE_EVENT_DATA_SPACE_SET_STATUS_COMPLETE_FB: {
                auto *complete = (const XrEventDataSpaceSetStatusCompleteFB *) &event;
                if (gComponentStatusRequest != kNoRequest &&
                    complete->requestId == gComponentStatusRequest) {
                    gComponentStatusRequest = kNoRequest;
                    if (XR_SUCCEEDED(complete->result) && complete->enabled) saveAnchor(rt);
                    else LOGW("the anchor cannot be stored (%d)", (int) complete->result);
                }
                break;
            }
            case XR_TYPE_EVENT_DATA_SPACE_SAVE_COMPLETE_FB: {
                auto *complete = (const XrEventDataSpaceSaveCompleteFB *) &event;
                if (gSaveRequest != kNoRequest && complete->requestId == gSaveRequest) {
                    gSaveRequest = kNoRequest;
                    if (XR_SUCCEEDED(complete->result)) {
                        std::lock_guard<std::mutex> lock(gAnchorMutex);
                        gRoomAnchorPersisted = true;
                        gRoomAnchorUuid = complete->uuid;
                        gRoomAnchorUuidValid = true;
                        LOGI("the room's anchor is saved; it will be there next time");
                    } else {
                        LOGW("the anchor's save was refused (%d)", (int) complete->result);
                    }
                }
                break;
            }
            default:
                break;
        }
    }
}

void teardown(Runtime *rt) {
    if (rt->session != XR_NULL_HANDLE) {
        endSession(rt);
        for (uint32_t eye = 0; eye < rt->viewCount; ++eye) {
            if (!rt->fbos[eye].empty()) {
                glDeleteFramebuffers((GLsizei) rt->fbos[eye].size(), rt->fbos[eye].data());
                rt->fbos[eye].clear();
            }
            if (rt->colorSwapchains[eye] != XR_NULL_HANDLE) pfnDestroySwapchain(rt->colorSwapchains[eye]);
            if (rt->depthSwapchains[eye] != XR_NULL_HANDLE) pfnDestroySwapchain(rt->depthSwapchains[eye]);
        }
        // Phase 8: the room's spaces, before the session that owns them goes.
        {
            std::lock_guard<std::mutex> lock(gAnchorMutex);
            if (gRoomAnchorSpace != XR_NULL_HANDLE) {
                pfnDestroySpace(gRoomAnchorSpace);
                gRoomAnchorSpace = XR_NULL_HANDLE;
            }
        }
        {
            std::lock_guard<std::mutex> lock(gPlaneMutex);
            for (ScenePlane &plane : gPlanes) {
                if (plane.space != XR_NULL_HANDLE) pfnDestroySpace(plane.space);
            }
            gPlanes.clear();
        }
        if (rt->stageSpace != XR_NULL_HANDLE) pfnDestroySpace(rt->stageSpace);
        if (rt->localSpace != XR_NULL_HANDLE) pfnDestroySpace(rt->localSpace);
        pfnDestroySession(rt->session);
        rt->session = XR_NULL_HANDLE;
    }

    if (rt->vbo) glDeleteBuffers(1, &rt->vbo);
    if (rt->vao) glDeleteVertexArrays(1, &rt->vao);
    if (rt->program) glDeleteProgram(rt->program);

    if (rt->eglDisplay != EGL_NO_DISPLAY) {
        eglMakeCurrent(rt->eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (rt->eglContext != EGL_NO_CONTEXT) eglDestroyContext(rt->eglDisplay, rt->eglContext);
        if (rt->eglSurface != EGL_NO_SURFACE) eglDestroySurface(rt->eglDisplay, rt->eglSurface);
        eglTerminate(rt->eglDisplay);
    }

    if (rt->instance != XR_NULL_HANDLE) {
        pfnDestroyInstance(rt->instance);
        rt->instance = XR_NULL_HANDLE;
    }
}

}  // namespace

static void runRuntime(Runtime *rt) {
    if (!createInstance(rt) || !resolveInstanceFunctions(rt->instance)) {
        LOGE("could not bring up an OpenXR instance; check that a runtime is installed");
        teardown(rt);
        gRunning.store(false);
        return;
    }

    if (!initEgl(rt) || !createSession(rt) || !createSpaces(rt) || !createSwapchains(rt) || !initScene(rt)) {
        LOGE("could not bring up the session");
        teardown(rt);
        gRunning.store(false);
        return;
    }

    LOGI("XR runtime up; entering the frame loop");

    // The render thread needs a JNIEnv for the two things that cross into Java: a panel's
    // SurfaceTexture (updateTexImage) and nothing else. Attached once, detached on the way out.
    JNIEnv *jni = nullptr;
    bool attached = false;
    if (rt->vm) {
        if (rt->vm->GetEnv((void **) &jni, JNI_VERSION_1_6) != JNI_OK) {
            attached = rt->vm->AttachCurrentThread(&jni, nullptr) == JNI_OK;
        }
    }


    XrCompositionLayerProjectionView projectionViews[2]{};
    XrCompositionLayerProjection projectionLayer{XR_TYPE_COMPOSITION_LAYER_PROJECTION};
    std::vector<XrView> views(rt->viewCount, {XR_TYPE_VIEW});

    double lastReport = 0.0;
    uint64_t lastReportFrames = 0;
    using Clock = std::chrono::steady_clock;
    const auto started = Clock::now();

    while (!gStopRequested.load()) {
        pollEvents(rt);
        if (rt->exitRequested) break;

        // The activity's pause/resume is a flag, not a blocking call, so a lifecycle change cannot
        // deadlock against a frame the compositor is waiting on.
        if (gPaused.load()) {
            if (rt->sessionRunning) endSession(rt);
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
            continue;
        }
        if (!rt->sessionRunning) {
            if (rt->sessionState == XR_SESSION_STATE_READY) beginSession(rt);
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
            continue;
        }

        XrFrameWaitInfo waitInfo{XR_TYPE_FRAME_WAIT_INFO};
        XrFrameState frameState{XR_TYPE_FRAME_STATE};
        if (!ok(pfnWaitFrame(rt->session, &waitInfo, &frameState), "xrWaitFrame")) break;

        XrFrameBeginInfo beginInfo{XR_TYPE_FRAME_BEGIN_INFO};
        if (!ok(pfnBeginFrame(rt->session, &beginInfo), "xrBeginFrame")) break;

        // The controller, read before the world is drawn, so a press this frame is an action this
        // frame rather than one frame late.
        pollInput(rt, frameState.predictedDisplayTime, jni);

        // Phase 8: the room's anchor, followed into the stage before anything is placed. A desk that
        // has been re-localised moves the whole arrangement with it, which is the difference between
        // "it came back" and "it came back where the guardian origin happens to be".
        gLastFrameTime.store(frameState.predictedDisplayTime);
        updateRoomFrame(rt, frameState.predictedDisplayTime);

        // Phase 7: where the eyes are looking, when the runtime will say. The profile follows it on
        // its own; reading it is what turns "the extension is on" into a number in the log.
        if (gEyeTrackedFoveation && pfnGetFoveationEyeTrackedStateMETA != nullptr) {
            XrFoveationEyeTrackedStateMETA gaze{XR_TYPE_FOVEATION_EYE_TRACKED_STATE_META};
            if (XR_SUCCEEDED(pfnGetFoveationEyeTrackedStateMETA(rt->session, &gaze)) &&
                (gaze.flags & XR_FOVEATION_EYE_TRACKED_STATE_VALID_BIT_META) != 0) {
                gGazeCentre[0] = gaze.foveationCenter[0];
                gGazeCentre[1] = gaze.foveationCenter[1];
                if (!gEyeTrackedLogged) {
                    gEyeTrackedLogged = true;
                    LOGI("eye-tracked foveation: gaze centre %.2f, %.2f", (double) gGazeCentre[0].x,
                         (double) gGazeCentre[0].y);
                }
            }
        }

        // Uploads whatever the Kotlin side queued since the last frame (the city's library, its chunks,
        // her scan) and latches the pages onto their panel textures.
        if (jni) prismworld::prepare(jni);

        bool rendered = false;
        if (frameState.shouldRender) {
            XrViewLocateInfo locateInfo{XR_TYPE_VIEW_LOCATE_INFO};
            locateInfo.viewConfigurationType = rt->viewConfigType;
            locateInfo.displayTime = frameState.predictedDisplayTime;
            locateInfo.space = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;

            XrViewState viewState{XR_TYPE_VIEW_STATE};
            uint32_t located = 0;
            const XrResult locatedResult = pfnLocateViews(rt->session, &locateInfo, &viewState,
                                                          (uint32_t) views.size(), &located, views.data());
            const bool orientationValid =
                (viewState.viewStateFlags & XR_VIEW_STATE_ORIENTATION_VALID_BIT) != 0;
            const bool positionValid =
                (viewState.viewStateFlags & XR_VIEW_STATE_POSITION_VALID_BIT) != 0;

            if (XR_SUCCEEDED(locatedResult) && located == rt->viewCount && (orientationValid || positionValid)) {
                rendered = true;
                // The head, for body tracking. The midpoint of the eyes is the head's centre and
                // the first view's orientation is its attitude, which is exactly the anchor a
                // skeleton solver wants. Written under its own mutex so a reader never sees half
                // of one frame and half of the next.
                if (rt->viewCount >= 1) {
                    const XrPosef &centre = views[0].pose;
                    float hx = centre.position.x;
                    float hy = centre.position.y;
                    float hz = centre.position.z;
                    if (rt->viewCount >= 2) {
                        hx = (hx + views[1].pose.position.x) * 0.5f;
                        hy = (hy + views[1].pose.position.y) * 0.5f;
                        hz = (hz + views[1].pose.position.z) * 0.5f;
                    }
                    std::lock_guard<std::mutex> lock(gHeadMutex);
                    gHead.valid = true;
                    gHead.position[0] = hx;
                    gHead.position[1] = hy;
                    gHead.position[2] = hz;
                    gHead.orientation[0] = centre.orientation.x;
                    gHead.orientation[1] = centre.orientation.y;
                    gHead.orientation[2] = centre.orientation.z;
                    gHead.orientation[3] = centre.orientation.w;
                }
                for (uint32_t eye = 0; eye < rt->viewCount; ++eye) {
                    const XrView &view = views[eye];
                    const Mat4 projection = projectionFromFov(view.fov, 0.05f, 1200.0f);
                    const Mat4 viewMatrix = viewFromPose(view.pose);
                    const Mat4 viewProjection = multiply(projection, viewMatrix);

                    uint32_t colorIndex = 0;
                    XrSwapchainImageAcquireInfo acquire{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
                    if (!ok(pfnAcquireSwapchainImage(rt->colorSwapchains[eye], &acquire, &colorIndex),
                            "xrAcquireSwapchainImage(colour)")) { rendered = false; break; }
                    XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
                    wait.timeout = XR_INFINITE_DURATION;
                    if (!ok(pfnWaitSwapchainImage(rt->colorSwapchains[eye], &wait),
                            "xrWaitSwapchainImage(colour)")) { rendered = false; break; }

                    uint32_t depthIndex = 0;
                    XrSwapchainImageAcquireInfo acquireDepth{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
                    if (!ok(pfnAcquireSwapchainImage(rt->depthSwapchains[eye], &acquireDepth, &depthIndex),
                            "xrAcquireSwapchainImage(depth)")) { rendered = false; break; }
                    XrSwapchainImageWaitInfo waitDepth{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
                    waitDepth.timeout = XR_INFINITE_DURATION;
                    if (!ok(pfnWaitSwapchainImage(rt->depthSwapchains[eye], &waitDepth),
                            "xrWaitSwapchainImage(depth)")) { rendered = false; break; }

                    if (colorIndex < rt->fbos[eye].size()) {
                        renderEye(rt, eye, colorIndex, viewProjection, view.pose.position);
                    }

                    XrSwapchainImageReleaseInfo release{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
                    pfnReleaseSwapchainImage(rt->depthSwapchains[eye], &release);
                    pfnReleaseSwapchainImage(rt->colorSwapchains[eye], &release);

                    XrCompositionLayerProjectionView &projectionView = projectionViews[eye];
                    projectionView = {XR_TYPE_COMPOSITION_LAYER_PROJECTION_VIEW};
                    projectionView.pose = view.pose;
                    projectionView.fov = view.fov;
                    projectionView.subImage.swapchain = rt->colorSwapchains[eye];
                    projectionView.subImage.imageRect.offset = {0, 0};
                    projectionView.subImage.imageRect.extent = {
                        (int32_t) rt->viewConfigViews[eye].recommendedImageRectWidth,
                        (int32_t) rt->viewConfigViews[eye].recommendedImageRectHeight,
                    };
                }
            } else {
                LOGW("xrLocateViews: %d, %u views, orientation %d position %d", (int) locatedResult,
                     located, (int) orientationValid, (int) positionValid);
            }
        }

        // The projection layer, plus one quad layer per panel the compositor is willing to sample
        // directly. Both are submitted in the same xrEndFrame, so a page and the world behind it
        // reach the display in the same frame no matter which path each panel took.
        XrCompositionLayerPassthroughFB passthroughLayer{XR_TYPE_COMPOSITION_LAYER_PASSTHROUGH_FB};
        XrCompositionLayerQuad quads[PANEL_LAYER_MAX]{};
        std::vector<const XrCompositionLayerBaseHeader *> submitted;
        submitted.reserve(PANEL_LAYER_MAX + 1);
        std::vector<XrSwapchain> releaseAfter;
        releaseAfter.reserve(PANEL_LAYER_MAX);

        // The real room goes underneath everything: the compositor blends the camera feed first, then
        // the eye buffer (transparent where nothing was drawn), then the panels.
        if (gPassthroughActive.load() && gPassthroughLayer != XR_NULL_HANDLE) {
            passthroughLayer.flags = 0;
            passthroughLayer.space = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
            passthroughLayer.layerHandle = gPassthroughLayer;
            submitted.push_back((const XrCompositionLayerBaseHeader *) &passthroughLayer);
        }

        if (rendered) {
            projectionLayer.space = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
            projectionLayer.viewCount = rt->viewCount;
            projectionLayer.views = projectionViews;
            submitted.push_back((const XrCompositionLayerBaseHeader *) &projectionLayer);
        }

        if (gSurfaceSwapchain.load() && !prismworld::remoteActive()) {
            std::lock_guard<std::mutex> lock(gLayerMutex);
            int quadCount = 0;
            for (PanelLayer *layer : gLayers) {
                if (quadCount >= PANEL_LAYER_MAX || layer->swapchain == XR_NULL_HANDLE) continue;
                prismworld::Placement place{};
                if (!prismworld::panelPlacementByKey(layer->key.c_str(), &place)) continue;
                // A minimised page is hidden, not destroyed — and the compositor has to honour that
                // too, because its quad layers bypass the eye-buffer draw where the flag is read.
                if (!prismworld::panelVisibleByKey(layer->key.c_str())) continue;

                uint32_t imageIndex = 0;
                XrSwapchainImageAcquireInfo acquire{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
                if (!ok(pfnAcquireSwapchainImage(layer->swapchain, &acquire, &imageIndex),
                        "xrAcquireSwapchainImage(panel)")) {
                    continue;
                }
                XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
                // The producer is the page itself: this waits for the surface to have an image for
                // the compositor, which a still page already has from its last draw.
                wait.timeout = XR_INFINITE_DURATION;
                if (!ok(pfnWaitSwapchainImage(layer->swapchain, &wait), "xrWaitSwapchainImage(panel)")) {
                    continue;
                }
                releaseAfter.push_back(layer->swapchain);

                XrCompositionLayerQuad &quad = quads[quadCount++];
                quad = {XR_TYPE_COMPOSITION_LAYER_QUAD};
                quad.layerFlags = XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
                quad.space = rt->stageSpace != XR_NULL_HANDLE ? rt->stageSpace : rt->localSpace;
                quad.eyeVisibility = XR_EYE_VISIBILITY_BOTH;
                quad.subImage.swapchain = layer->swapchain;
                quad.subImage.imageRect.offset = {0, 0};
                quad.subImage.imageRect.extent = {layer->width, layer->height};
                quad.subImage.imageArrayIndex = 0;
                quad.pose.orientation = {place.orientation[0], place.orientation[1],
                                         place.orientation[2], place.orientation[3]};
                quad.pose.position = {place.centre[0], place.centre[1], place.centre[2]};
                quad.size = {place.width, place.height};
                submitted.push_back((const XrCompositionLayerBaseHeader *) &quad);
            }
        }

        XrFrameEndInfo endInfo{XR_TYPE_FRAME_END_INFO};
        endInfo.displayTime = frameState.predictedDisplayTime;
        endInfo.environmentBlendMode = gPassthroughActive.load()
            ? XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND
            : XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
        endInfo.layerCount = (uint32_t) submitted.size();
        endInfo.layers = submitted.empty() ? nullptr : submitted.data();
        const XrResult ended = pfnEndFrame(rt->session, &endInfo);
        // Released only now: the compositor holds the image for the frame that was just submitted.
        for (XrSwapchain swapchain : releaseAfter) {
            XrSwapchainImageReleaseInfo release{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
            pfnReleaseSwapchainImage(swapchain, &release);
        }
        if (!ok(ended, "xrEndFrame")) break;

        gFrames.store(++rt->frameCount);

        // One line every two seconds with the measured rate, which is the only honest way to answer
        // "is this running at the panel's refresh rate" without a profiler attached.
        const double elapsed = std::chrono::duration<double>(Clock::now() - started).count();
        if (elapsed - lastReport >= 2.0) {
            const double fps = (double) (rt->frameCount - lastReportFrames) / (elapsed - lastReport);
            LOGI("%.1f fps, %llu frames submitted", fps, (unsigned long long) rt->frameCount);
            lastReport = elapsed;
            lastReportFrames = rt->frameCount;
        }
    }

    LOGI("leaving the frame loop after %llu frames", (unsigned long long) rt->frameCount);
    teardown(rt);
    if (attached && rt->vm) rt->vm->DetachCurrentThread();
    gRunning.store(false);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelCount(JNIEnv *, jclass) {
    return prismworld::panelCount();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelOrder(JNIEnv *env, jclass, jstring key) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    const int order = prismworld::panelOrder(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(key, chars);
    return order;
}

/**
 * A panel's own swapchain, as the Android Surface the VirtualDisplay renders into.
 *
 * Returns null when the runtime has no surface swapchain extension: that is not an error, it is the
 * fallback talking, and the caller builds a SurfaceTexture instead.
 */
extern "C" JNIEXPORT jobject JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelLayerSurface(JNIEnv *env, jclass, jstring key, jint width,
                                                           jint height) {
    if (!gSurfaceSwapchain.load() || pfnCreateSwapchainAndroidSurface == nullptr) return nullptr;
    Runtime *rt = gRuntime;
    if (rt == nullptr || rt->session == XR_NULL_HANDLE || width <= 0 || height <= 0) return nullptr;

    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    std::string name = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(key, chars);

    XrSwapchainCreateInfo info{XR_TYPE_SWAPCHAIN_CREATE_INFO};
    info.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
    info.format = rt->colorFormat;
    info.sampleCount = 1;
    info.width = (uint32_t) width;
    info.height = (uint32_t) height;
    info.faceCount = 1;
    info.arraySize = 1;
    info.mipCount = 1;

    // One call makes both: the swapchain and the Surface the panel renders into. That is the shape of
    // this extension -- the surface IS the swapchain's producer-side handle.
    XrSwapchain swapchain = XR_NULL_HANDLE;
    jobject surface = nullptr;
    if (!ok(pfnCreateSwapchainAndroidSurface(rt->session, &info, &swapchain, &surface),
            "xrCreateSwapchainAndroidSurfaceKHR") || surface == nullptr) {
        if (swapchain != XR_NULL_HANDLE) pfnDestroySwapchain(swapchain);
        return nullptr;
    }

    auto *layer = new PanelLayer();
    layer->key = name;
    layer->swapchain = swapchain;
    layer->width = width;
    layer->height = height;
    {
        std::lock_guard<std::mutex> lock(gLayerMutex);
        gLayers.push_back(layer);
    }
    // The eye buffer must leave this panel alone now: the compositor is drawing it.
    prismworld::setPanelLayer(name.c_str(), true);
    LOGI("panel %s is composited directly (%dx%d)", name.c_str(), (int) width, (int) height);
    return surface;
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelLayerRelease(JNIEnv *env, jclass, jstring key) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    std::string name = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(key, chars);

    PanelLayer *found = nullptr;
    {
        std::lock_guard<std::mutex> lock(gLayerMutex);
        for (size_t i = 0; i < gLayers.size(); ++i) {
            if (gLayers[i]->key == name) {
                found = gLayers[i];
                gLayers.erase(gLayers.begin() + (long) i);
                break;
            }
        }
    }
    if (found == nullptr) return;
    if (pfnDestroySwapchain && found->swapchain != XR_NULL_HANDLE) {
        pfnDestroySwapchain(found->swapchain);
    }
    delete found;
    prismworld::setPanelLayer(name.c_str(), false);
}

/**
 * Where a hand points, in the space the panels are placed in.
 *
 * [out] is six floats: the ray's origin, then its direction. False when that hand's aim has never been
 * valid, which is also every frame before a controller is picked up.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePointer(JNIEnv *env, jclass, jint hand, jfloatArray out) {
    if (hand < 0 || hand > 1 || out == nullptr || env->GetArrayLength(out) < 6) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gPointerMutex);
    const PointerState &state = gAim[hand];
    if (!state.valid) return JNI_FALSE;
    const float values[6] = {state.origin[0], state.origin[1], state.origin[2],
                             state.direction[0], state.direction[1], state.direction[2]};
    env->SetFloatArrayRegion(out, 0, 6, values);
    return JNI_TRUE;
}

/**
 * The headset pose, for body tracking.
 *
 * [out] is seven floats: the head's centre (the midpoint of the eyes) and its orientation as a
 * quaternion in x, y, z, w order. False until a frame has been located, which is also every frame
 * before the runtime has tracking.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeHeadPose(JNIEnv *env, jclass, jfloatArray out) {
    if (out == nullptr || env->GetArrayLength(out) < 7) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gHeadMutex);
    if (!gHead.valid) return JNI_FALSE;
    const float values[7] = {gHead.position[0], gHead.position[1], gHead.position[2],
                             gHead.orientation[0], gHead.orientation[1], gHead.orientation[2],
                             gHead.orientation[3]};
    env->SetFloatArrayRegion(out, 0, 7, values);
    return JNI_TRUE;
}

/**
 * A controller's full pose, for body tracking.
 *
 * [out] is seven floats like [Java_com_prism_launcher_vr_VrWorld_nativeHeadPose]: position then
 * quaternion. The position is the aim origin, a few centimetres along the handle from the grip,
 * which is close enough for a knee and exactly where a strapped controller sits.
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeControllerPose(JNIEnv *env, jclass, jint hand, jfloatArray out) {
    if (hand < 0 || hand > 1 || out == nullptr || env->GetArrayLength(out) < 7) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gPointerMutex);
    const PointerState &state = gAim[hand];
    if (!state.valid) return JNI_FALSE;
    const float values[7] = {state.origin[0], state.origin[1], state.origin[2],
                             state.orientation[0], state.orientation[1], state.orientation[2],
                             state.orientation[3]};
    env->SetFloatArrayRegion(out, 0, 7, values);
    return JNI_TRUE;
}

/**
 * The panel a ray hits, and where on it.
 *
 * Returns the panel's creation order, or -1. [out] is three floats: u, v in the panel's own 0..1 space,
 * and the distance in metres. Kotlin owns everything after this — which page that order is, and what a
 * touch at that point means.
 */
extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelHit(JNIEnv *env, jclass, jfloat ox, jfloat oy, jfloat oz,
                                                  jfloat dx, jfloat dy, jfloat dz, jfloatArray out) {
    const float origin[3] = {ox, oy, oz};
    const float direction[3] = {dx, dy, dz};
    float uv[2] = {0.0f, 0.0f};
    float distance = 0.0f;
    const int hit = prismworld::hitTestPanel(origin, direction, uv, &distance);
    if (hit >= 0 && out != nullptr && env->GetArrayLength(out) >= 3) {
        const float values[3] = {uv[0], uv[1], distance};
        env->SetFloatArrayRegion(out, 0, 3, values);
    }
    return hit;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelLayerAvailable(JNIEnv *, jclass) {
    return gSurfaceSwapchain.load() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeFingertip(JNIEnv *env, jclass, jint hand, jfloatArray out) {
    if (hand < 0 || hand > 1 || out == nullptr || env->GetArrayLength(out) < 6) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gHandMutex);
    const HandState &state = gFingertip[hand];
    if (!state.valid) return JNI_FALSE;
    const float values[6] = {state.origin[0], state.origin[1], state.origin[2],
                             state.direction[0], state.direction[1], state.direction[2]};
    env->SetFloatArrayRegion(out, 0, 6, values);
    return JNI_TRUE;
}

/// The gap between thumb tip and index tip, in metres. A pinch is under about 0.02.
extern "C" JNIEXPORT jfloat JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePinch(JNIEnv *, jclass, jint hand) {
    if (hand < 0 || hand > 1) return 1.0f;
    std::lock_guard<std::mutex> lock(gHandMutex);
    return gFingertip[hand].valid ? gFingertip[hand].pinch : 1.0f;
}

/// True when the palm is turned towards the ceiling: Phase 4's palm-up back gesture.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePalmUp(JNIEnv *, jclass, jint hand) {
    if (hand < 0 || hand > 1) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gHandMutex);
    return (gFingertip[hand].valid && gFingertip[hand].palmUp) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelNearest(JNIEnv *env, jclass, jfloat x, jfloat y, jfloat z,
                                                      jfloatArray out) {
    const float point[3] = {x, y, z};
    float uv[2] = {0.0f, 0.0f};
    float depth = 0.0f;
    const int hit = prismworld::nearestPanel(point, uv, &depth);
    if (env != nullptr && out != nullptr && env->GetArrayLength(out) >= 3) {
        const float values[3] = {uv[0], uv[1], depth};
        env->SetFloatArrayRegion(out, 0, 3, values);
    }
    return hit;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeFinger(JNIEnv *env, jclass, jint hand, jint finger, jfloatArray out) {
    if (env == nullptr || out == nullptr || hand < 0 || hand > 1 || finger < 0 || finger > 4) return JNI_FALSE;
    if (env->GetArrayLength(out) < 3) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(gFingerMutex);
    if (!gFingers[hand].valid[finger]) return JNI_FALSE;
    env->SetFloatArrayRegion(out, 0, 3, gFingers[hand].tip[finger]);
    return JNI_TRUE;
}

// ── Phase 5 and the stereoscopic screen ────────────────────────────────────────────────────────

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelSize(JNIEnv *env, jclass, jstring key, jfloat width, jfloat height) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::setPanelSize(chars ? chars : "", width, height);
    if (chars) env->ReleaseStringUTFChars(key, chars);
}

/**
 * Phase 8: the real room, or the theme's virtual one.
 *
 * Creating the feature is lazy and idempotent: it needs a session, so the stage asks for it after
 * the session exists rather than guessing during instance creation. Off pauses both the feature and
 * its layer and returns the frame to an opaque blend, which is the virtual room.
 */
/**
 * Phase 9: the theme's room, in eleven floats.
 *
 * Sun direction (3), sun gain, sky gain, light tint (3), backdrop (3). Kotlin owns the preset table
 * so a theme can be edited without a native rebuild; this only stores what it is told and the frame
 * applies it. Values are clamped rather than trusted: a 0-sun room is a black room, and a theme
 * should not be able to make the room unreadable by accident.
 */
/**
 * Phase 9: the panel's material, as geometry.
 *
 * Thickness in metres and a linear RGB rim colour, from the theme's surface role. Kotlin resolves
 * the finish and the tint so a theme edit needs no native rebuild; the renderer only remembers what
 * it is told, and the next frame's panels are that thick.
 */
extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelMaterial(JNIEnv *, jclass, jfloat thicknessM,
                                                       jfloat r, jfloat g, jfloat b) {
    prismworld::setPanelMaterial(thicknessM, r, g, b);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomMood(JNIEnv *env, jclass, jfloatArray mood) {
    if (mood == nullptr) return;
    const jsize count = env->GetArrayLength(mood);
    if (count < 11) return;
    // Phase 9's eleven numbers, then Phase 10's workshop flag and desk tint. Older Kotlin sends 11
    // and still works: the dressing simply stays off.
    jfloat values[15] = {0};
    env->GetFloatArrayRegion(mood, 0, count < 15 ? count : 15, values);
    float length = std::sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2]);
    if (length < 1e-3f) length = 1.0f;
    gRoomSunDir[0] = values[0] / length;
    gRoomSunDir[1] = values[1] / length;
    gRoomSunDir[2] = values[2] / length;
    gRoomSunGain = std::fmin(std::fmax(values[3], 0.05f), 2.0f);
    gRoomSkyGain = std::fmin(std::fmax(values[4], 0.05f), 2.0f);
    gRoomTint[0] = std::fmin(std::fmax(values[5], 0.2f), 2.0f);
    gRoomTint[1] = std::fmin(std::fmax(values[6], 0.2f), 2.0f);
    gRoomTint[2] = std::fmin(std::fmax(values[7], 0.2f), 2.0f);
    gRoomClear[0] = std::fmin(std::fmax(values[8], 0.0f), 1.0f);
    gRoomClear[1] = std::fmin(std::fmax(values[9], 0.0f), 1.0f);
    gRoomClear[2] = std::fmin(std::fmax(values[10], 0.0f), 1.0f);
    if (count >= 12) gRoomWorkshop = values[11] > 0.5f;
    if (count >= 15) {
        gRoomDesk[0] = std::fmin(std::fmax(values[12], 0.0f), 1.0f);
        gRoomDesk[1] = std::fmin(std::fmax(values[13], 0.0f), 1.0f);
        gRoomDesk[2] = std::fmin(std::fmax(values[14], 0.0f), 1.0f);
    }
    LOGI("room mood: key %.2f, fill %.2f, backdrop %.2f/%.2f/%.2f, workshop %d",
         gRoomSunGain, gRoomSkyGain, gRoomClear[0], gRoomClear[1], gRoomClear[2],
         gRoomWorkshop ? 1 : 0);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePassthrough(JNIEnv *, jclass, jboolean on) {
    Runtime *rt = gRuntime;
    if (!gPassthroughSupported || rt == nullptr || rt->session == XR_NULL_HANDLE) return JNI_FALSE;
    if (on == JNI_TRUE) {
        if (gPassthrough == XR_NULL_HANDLE) {
            XrPassthroughCreateInfoFB create{XR_TYPE_PASSTHROUGH_CREATE_INFO_FB};
            create.flags = 0;
            const XrResult made = pfnCreatePassthroughFB(rt->session, &create, &gPassthrough);
            if (XR_FAILED(made)) {
                gPassthrough = XR_NULL_HANDLE;
                LOGW("no passthrough feature (%d)", (int) made);
                return JNI_FALSE;
            }
        }
        if (gPassthroughLayer == XR_NULL_HANDLE) {
            XrPassthroughLayerCreateInfoFB layerInfo{XR_TYPE_PASSTHROUGH_LAYER_CREATE_INFO_FB};
            layerInfo.passthrough = gPassthrough;
            layerInfo.flags = 0;
            layerInfo.purpose = XR_PASSTHROUGH_LAYER_PURPOSE_RECONSTRUCTION_FB;
            const XrResult made =
                pfnCreatePassthroughLayerFB(rt->session, &layerInfo, &gPassthroughLayer);
            if (XR_FAILED(made)) {
                gPassthroughLayer = XR_NULL_HANDLE;
                LOGW("no passthrough layer (%d)", (int) made);
                return JNI_FALSE;
            }
        }
        pfnPassthroughLayerResumeFB(gPassthroughLayer);
        pfnPassthroughStartFB(gPassthrough);
        gPassthroughActive.store(true);
        prismworld::setPassthroughActive(true);
        LOGI("passthrough on: the room is real");
        return JNI_TRUE;
    }
    gPassthroughActive.store(false);
    prismworld::setPassthroughActive(false);
    if (gPassthroughLayer != XR_NULL_HANDLE && pfnPassthroughLayerPauseFB != nullptr) {
        pfnPassthroughLayerPauseFB(gPassthroughLayer);
    }
    if (gPassthrough != XR_NULL_HANDLE && pfnPassthroughPauseFB != nullptr) {
        pfnPassthroughPauseFB(gPassthrough);
    }
    LOGI("passthrough off: the theme's room");
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRefreshRate(JNIEnv *, jclass, jfloat hz) {
    Runtime *rt = gRuntime;
    if (rt == nullptr || rt->session == XR_NULL_HANDLE || pfnRequestDisplayRefreshRateFB == nullptr) return;
    if (hz <= 0.0f) return;
    const XrResult result = pfnRequestDisplayRefreshRateFB(rt->session, hz);
    if (XR_FAILED(result)) LOGW("refresh rate %.0f Hz refused (%d)", (double) hz, (int) result);
    else LOGI("display refresh rate: %.0f Hz", (double) hz);
}

/**
 * Phase 7's fixed foveation: a level profile on both eye swapchains.
 *
 * The profile is static, so it is created once per request rather than updated per frame; the level
 * is what changes between a reading room (low) and a game (medium/high).
 */
extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeFoveation(JNIEnv *, jclass, jint level) {
    Runtime *rt = gRuntime;
    if (rt == nullptr || rt->session == XR_NULL_HANDLE || pfnCreateFoveationProfileFB == nullptr ||
        pfnUpdateSwapchainFB == nullptr) return;
    if (gFoveationProfile != XR_NULL_HANDLE && pfnDestroyFoveationProfileFB != nullptr) {
        pfnDestroyFoveationProfileFB(gFoveationProfile);
        gFoveationProfile = XR_NULL_HANDLE;
    }
    XrFoveationLevelProfileCreateInfoFB levelInfo{XR_TYPE_FOVEATION_LEVEL_PROFILE_CREATE_INFO_FB};
    levelInfo.level = (XrFoveationLevelFB) (level < 0 ? 0 : (level > 3 ? 3 : (int) level));
    levelInfo.verticalOffset = 0.0f;
    levelInfo.dynamic = XR_FOVEATION_DYNAMIC_DISABLED_FB;
    // Phase 7: with eye tracking, the profile's centre is the gaze rather than the display's middle.
    // Chained through the level profile, which is where the extension defines it.
    XrFoveationEyeTrackedProfileCreateInfoMETA eyeInfo{XR_TYPE_FOVEATION_EYE_TRACKED_PROFILE_CREATE_INFO_META};
    eyeInfo.flags = 0;
    if (gEyeTrackedFoveation) levelInfo.next = &eyeInfo;
    XrFoveationProfileCreateInfoFB create{XR_TYPE_FOVEATION_PROFILE_CREATE_INFO_FB};
    create.next = &levelInfo;
    const XrResult made = pfnCreateFoveationProfileFB(rt->session, &create, &gFoveationProfile);
    if (XR_FAILED(made)) {
        gFoveationProfile = XR_NULL_HANDLE;
        LOGW("no foveation profile (%d)", (int) made);
        return;
    }
    for (int eye = 0; eye < 2; ++eye) {
        if (rt->colorSwapchains[eye] == XR_NULL_HANDLE) continue;
        XrSwapchainStateFoveationFB state{XR_TYPE_SWAPCHAIN_STATE_FOVEATION_FB};
        state.profile = gFoveationProfile;
        const XrResult applied =
            pfnUpdateSwapchainFB(rt->colorSwapchains[eye], (const XrSwapchainStateBaseHeaderFB *) &state);
        if (XR_FAILED(applied)) LOGW("foveation on eye %d refused (%d)", eye, (int) applied);
    }
    LOGI("foveation level %d", (int) levelInfo.level);
}

/** Phase 7: seated lowers the arc; the height itself lives in prism_world.cpp. */
extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeSeated(JNIEnv *, jclass, jboolean seated) {
    prismworld::setSeated(seated == JNI_TRUE);
}

// ── Phase 8: the room, its planes and its anchor ────────────────────────────────────────────────
//
// These are all called from the UI thread and answer from state the render thread keeps, so none of
// them blocks a frame. A query is asynchronous in OpenXR: the request id is remembered here and the
// results arrive as an event the frame loop handles.

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeSceneAvailable(JNIEnv *, jclass) {
    return gSpatialSupported ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeSceneQuery(JNIEnv *, jclass) {
    return startPlaneQuery(gRuntime) ? JNI_TRUE : JNI_FALSE;
}

/** Ten floats per plane: centre xyz, orientation xyzw, half width, half depth, kind. */
extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeScenePlanes(JNIEnv *env, jclass, jfloatArray out) {
    if (out == nullptr) return 0;
    std::lock_guard<std::mutex> lock(gPlaneMutex);
    const int capacity = (int) (env->GetArrayLength(out) / 10);
    const int count = std::min((int) gPlanes.size(), capacity);
    if (count <= 0) return 0;
    std::vector<float> values((size_t) count * 10, 0.0f);
    for (int i = 0; i < count; ++i) {
        const ScenePlane &plane = gPlanes[i];
        float *v = values.data() + (size_t) i * 10;
        v[0] = plane.centre[0];
        v[1] = plane.centre[1];
        v[2] = plane.centre[2];
        v[3] = plane.orientation[0];
        v[4] = plane.orientation[1];
        v[5] = plane.orientation[2];
        v[6] = plane.orientation[3];
        v[7] = plane.halfWidth;
        v[8] = plane.halfDepth;
        v[9] = (float) plane.kind;
    }
    env->SetFloatArrayRegion(out, 0, (jsize) values.size(), values.data());
    return count;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomAnchorCreate(JNIEnv *, jclass, jfloat x, jfloat y, jfloat z,
                                                           jfloat yaw) {
    Runtime *rt = gRuntime;
    if (!gSpatialSupported || rt == nullptr || rt->session == XR_NULL_HANDLE ||
        rt->stageSpace == XR_NULL_HANDLE) {
        return JNI_FALSE;
    }
    XrSpatialAnchorCreateInfoFB info{XR_TYPE_SPATIAL_ANCHOR_CREATE_INFO_FB};
    info.space = rt->stageSpace;
    info.poseInSpace.position = {x, y, z};
    info.poseInSpace.orientation = {0.0f, std::sin(yaw * 0.5f), 0.0f, std::cos(yaw * 0.5f)};
    info.time = gLastFrameTime.load();
    {
        std::lock_guard<std::mutex> lock(gAnchorMutex);
        if (gRoomAnchorSpace != XR_NULL_HANDLE) {
            pfnDestroySpace(gRoomAnchorSpace);
            gRoomAnchorSpace = XR_NULL_HANDLE;
        }
        gRoomAnchorUuidValid = false;
        gRoomAnchorPersisted = false;
    }
    // Placed at once rather than when the runtime answers: the user pressed "this is my desk" and
    // the room should move under the finger, not a second later.
    prismworld::setRoomFrame(x, y, z, yaw, true);
    const XrResult made = pfnCreateSpatialAnchorFB(rt->session, &info, &gAnchorCreateRequest);
    if (XR_FAILED(made)) {
        gAnchorCreateRequest = kNoRequest;
        LOGW("the runtime refused to create the anchor (%d)", (int) made);
        return JNI_FALSE;
    }
    LOGI("anchoring the room at %.2f, %.2f, %.2f (yaw %.2f)", (double) x, (double) y, (double) z,
         (double) yaw);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomAnchorRestore(JNIEnv *env, jclass, jstring uuidText) {
    Runtime *rt = gRuntime;
    if (!gSpatialSupported || rt == nullptr || rt->session == XR_NULL_HANDLE) return JNI_FALSE;
    const char *chars = uuidText ? env->GetStringUTFChars(uuidText, nullptr) : nullptr;
    XrUuidEXT uuid{};
    const bool parsed = parseUuid(chars, &uuid);
    if (chars) env->ReleaseStringUTFChars(uuidText, chars);
    if (!parsed) {
        LOGW("the saved room anchor is not a UUID; ignoring it");
        return JNI_FALSE;
    }
    XrSpaceUuidFilterInfoFB filter{XR_TYPE_SPACE_UUID_FILTER_INFO_FB};
    filter.uuidCount = 1;
    filter.uuids = &uuid;
    XrSpaceQueryInfoFB info{XR_TYPE_SPACE_QUERY_INFO_FB};
    info.queryAction = XR_SPACE_QUERY_ACTION_LOAD_FB;
    info.maxResultCount = 1;
    info.timeout = 0;
    info.filter = (const XrSpaceFilterInfoBaseHeaderFB *) &filter;
    info.excludeFilter = nullptr;
    const XrResult result = pfnQuerySpacesFB(rt->session, (const XrSpaceQueryInfoBaseHeaderFB *) &info,
                                            &gUuidQueryRequest);
    if (XR_FAILED(result)) {
        gUuidQueryRequest = kNoRequest;
        LOGW("the saved anchor could not be looked up (%d)", (int) result);
        return JNI_FALSE;
    }
    LOGI("looking for the room's saved anchor");
    return JNI_TRUE;
}

/** Four floats: the anchor's place in the stage, x, y, z, yaw. False when nothing is anchored. */
extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomAnchorPose(JNIEnv *env, jclass, jfloatArray out) {
    std::lock_guard<std::mutex> lock(gAnchorMutex);
    if (!gRoomFrameValid || out == nullptr) return JNI_FALSE;
    jfloat values[4] = {gRoomFramePose[0], gRoomFramePose[1], gRoomFramePose[2], gRoomFramePose[3]};
    env->SetFloatArrayRegion(out, 0, 4, values);
    return JNI_TRUE;
}

/** The saved anchor's UUID, or null while it is not yet durable. */
extern "C" JNIEXPORT jstring JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomAnchorUuid(JNIEnv *env, jclass) {
    std::lock_guard<std::mutex> lock(gAnchorMutex);
    if (!gRoomAnchorUuidValid || !gRoomAnchorPersisted) return nullptr;
    char text[XR_UUID_SIZE * 2 + 1]{};
    uuidToString(gRoomAnchorUuid, text, sizeof(text));
    return env->NewStringUTF(text);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRoomAnchorForget(JNIEnv *, jclass) {
    {
        std::lock_guard<std::mutex> lock(gAnchorMutex);
        if (gRoomAnchorSpace != XR_NULL_HANDLE) {
            pfnDestroySpace(gRoomAnchorSpace);
            gRoomAnchorSpace = XR_NULL_HANDLE;
        }
        gRoomAnchorUuidValid = false;
        gRoomAnchorPersisted = false;
        gRoomFrameValid = false;
    }
    prismworld::setRoomFrame(0.0f, 0.0f, 0.0f, 0.0f, false);
    LOGI("the room is forgotten; the arrangement is back in stage space");
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelAnchor(JNIEnv *env, jclass, jstring key, jstring anchor) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    const char *anchorChars = anchor ? env->GetStringUTFChars(anchor, nullptr) : nullptr;
    prismworld::setPanelAnchor(chars ? chars : "", anchorChars ? anchorChars : "");
    if (chars) env->ReleaseStringUTFChars(key, chars);
    if (anchorChars) env->ReleaseStringUTFChars(anchor, anchorChars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelTransform(JNIEnv *env, jclass, jstring key, jfloat x, jfloat y,
                                                        jfloat z, jfloat yaw, jboolean custom) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::setPanelTransform(chars ? chars : "", x, y, z, yaw, custom == JNI_TRUE);
    if (chars) env->ReleaseStringUTFChars(key, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeCarousel(JNIEnv *, jclass, jfloat radians) {
    prismworld::setCarouselAngle(radians);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeCarouselAngle(JNIEnv *, jclass) {
    return prismworld::carouselAngle();
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRemoteActive(JNIEnv *, jclass, jboolean active) {
    prismworld::setRemoteActive(active == JNI_TRUE);
    LOGI("remote screen %s", active == JNI_TRUE ? "on: the far device owns the frame" : "off");
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRemoteFrame(JNIEnv *env, jclass, jbyteArray rgba, jint width, jint height) {
    prismworld::enqueueRemoteFrame(env, rgba, width, height);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeRemoteClear(JNIEnv *, jclass) {
    prismworld::clearRemote();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeHandTracking(JNIEnv *, jclass) {
    Runtime *rt = gRuntime;
    return (rt != nullptr && rt->handTracking) ? JNI_TRUE : JNI_FALSE;
}
