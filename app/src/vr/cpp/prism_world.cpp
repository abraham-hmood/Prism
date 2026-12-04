// ── PRISM VR: the world the XR loop draws ─────────────────────────────────────────────────────────
//
// VR_IMPLEMENTATION.md Phase 2 ("render her and her world") and Phase 3 (panels), in one place because
// all three share the same frame, the same GL context and the same depth buffer.
//
// ── HER WORLD IS THE REAL ONE ───────────────────────────────────────────────────────────────────
//
// The city below is not a stand-in. `VrWorld.kt` runs the same `CityGen` the phone's 2D stage runs,
// chunk by chunk, and this file uploads the very geometry it produced: the ground mesh with its
// avenue, cross streets, sidewalks, curbs, crossings and paint, and the instances CityGen placed.
// The modules they instance come from the same `3dmodels/city/modules.bin` the phone draws, with the
// same per-material table (`modules.json`) and the same ETC2 texture sets -- so a stone bay in the
// headset is the bay it is on the phone: same profile, same reveal, same sill, same scanned stone.
//
// What is deliberately not here yet:
//   * normal and roughness maps (colour only), the leaf/car/lamp/room material kinds, and the sun
//     shadow map. Phase 9 is where materials become the theme's; this is the city's own colour pass.
//   * her skin: she is drawn with her scan mesh and one body albedo, not AetherScanRenderer's layered
//     skin/hair/garment shaders (that renderer is 2,000 lines of scan-specific work).
//
// ── THREADS ────────────────────────────────────────────────────────────────────────────────────
//
// Chunk generation is Kotlin's (it must be: CityGen is Kotlin) and runs on a worker; GL is this file's
// and runs on the loop thread. They meet in a queue: `enqueue*` copies and returns, `prepare` uploads.
// The single blocking call is a panel's texture name, because the UI thread cannot build a
// SurfaceTexture until it knows what name to draw into.

#include "prism_world.h"

#include <android/log.h>
// GLES3/gl3.h first: gl2ext.h wants the GL types and the GL_APIENTRY macro, which gl3.h defines.
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "PrismXR"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace prismworld {
namespace {

struct Mat4 {
    float m[16];
};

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

// ── Queues (written by Kotlin's threads, drained by the render thread) ──────────────────────────

struct PendingCity {
    bool ready = false;
    std::vector<float> vertices;
    std::vector<int> indices;
    std::vector<int> lodFlat;      // per module per level: indexOffset, opaque, glass
    std::vector<int> lodCount;     // levels per module
    std::vector<float> matA, matB; // 48 x vec4 each, straight from modules.json
    std::vector<std::vector<unsigned char>> ptx;  // texture sets' colour maps, file bytes
    Env env{};
};

struct PendingChunk {
    int cx = 0, cy = 0;
    std::vector<float> ground;
    std::vector<int> groundIndices;
    std::vector<float> instances;
    std::vector<int> ranges;  // per range: module, level, first instance, count
};

struct PendingAvatar {
    bool ready = false;
    std::vector<float> positions, normals, uvs;
    std::vector<int> indices;
    std::vector<unsigned char> albedo;
    int width = 0, height = 0;
};

std::mutex gQueueMutex;
PendingCity gPendingCity;
bool gCityReset = false;
std::vector<PendingChunk> gPendingChunks;
PendingAvatar gPendingAvatar;

std::atomic<float> gAvatarX{0.0f}, gAvatarY{0.0f}, gAvatarZ{-2.6f}, gAvatarYaw{0.0f};

// ── GL state (render thread only) ───────────────────────────────────────────────────────────────

struct GpuChunk {
    GLuint groundVbo = 0, groundIbo = 0, instanceVbo = 0;
    GLsizei groundCount = 0;
    int instanceCount = 0;
    std::vector<int> ranges;
};

struct City {
    bool ready = false;
    GLuint vbo = 0, ibo = 0, colourArray = 0;
    int moduleCount = 0;
    std::vector<int> lodFlat;
    std::vector<int> lodCount;
    // Where each module's levels start in lodFlat. Modules have one, two or three levels, so the
    // stride is not fixed and the offsets have to be summed once, not assumed.
    std::vector<int> lodStart;
    float matA[192]{};
    float matB[192]{};
    Env env{};
} gCity;

std::map<std::pair<int, int>, GpuChunk> gChunks;

struct Avatar {
    bool ready = false;
    GLuint vbo = 0, ibo = 0, albedo = 0;
    GLsizei indexCount = 0;
} gAvatar;

GLuint gCityProgram = 0, gSkyProgram = 0, gAvatarProgram = 0, gPanelProgram = 0, gSkyVbo = 0;
GLint gCityVP = -1, gCityEye = -1, gCityColour = -1, gCitySunDir = -1, gCitySunGain = -1, gCitySkyGain = -1;
GLint gCityFog = -1, gCityGlass = -1, gCityMatA = -1, gCityMatB = -1;
int gSkyVertexCount = 0;

// ── Panels ──────────────────────────────────────────────────────────────────────────────────────

struct Panel {
    std::string key;
    GLuint texture = 0;
    jobject surfaceTexture = nullptr;
    bool visible = true;
    bool pending = false;      // asked for, texture not made yet
    bool update = false;       // updateTexImage has to run before it can be sampled
    // True when the runtime composites this panel itself (an Android surface swapchain). The eye
    // buffer must then not draw it: the same page would appear twice, one copy in each pipeline.
    bool layerOnly = false;
    float aspect = 0.45f;
    // Phase 5 legibility: the physical size the angular-size maths chose. Zero means the arc's own
    // layout decides, which is what every page panel uses.
    float widthM = 0.0f;
    float heightM = 0.0f;
    // The panel this one hangs under, if any. Prism Writer's keyboard object is placed this way:
    // it belongs to a page rather than to the arc, so it sits where that page's bottom edge is
    // instead of taking a slot of its own.
    std::string anchorKey;
    // Phase 6: a window the user has placed. The arc is the default; `custom` is the user taking the
    // panel over, and the numbers are stage-space metres and radians.
    bool custom = false;
    float centreX = 0.0f, centreY = 1.45f, centreZ = -1.45f;
    float customYaw = 0.0f;
    float stMatrix[16]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
};

std::mutex gPanelMutex;
std::condition_variable gPanelCv;
std::vector<Panel *> gPanels;  // creation order is left-to-right in the arc
std::atomic<float> gCarouselAngle{0.0f};
// Phase 7: a seated user gets a lower arc. One flag, read where the arc's height is decided.
std::atomic<bool> gSeated{false};
// Phase 8: the real room is behind the eye buffer, so the virtual world is not drawn.
std::atomic<bool> gPassthroughActive{false};
// Phase 8: the room's own frame. When the user has set up a desk or a wall, the whole arrangement
// is placed in the anchor's frame instead of the stage's, so it stays over that table after a
// restart and drifts with the room when the runtime re-localises rather than with the guardian's
// origin. Off, this is the identity and every placement is exactly Phase 6's.
struct RoomFrame {
    bool valid = false;
    float x = 0.0f, y = 0.0f, z = 0.0f, yaw = 0.0f;
};
std::mutex gRoomMutex;
RoomFrame gRoom;

RoomFrame roomFrameSnapshot() {
    std::lock_guard<std::mutex> lock(gRoomMutex);
    return gRoom;
}



std::atomic<bool> gRenderThreadAlive{false};
jmethodID gUpdateTexImage = nullptr;
jmethodID gGetTransformMatrix = nullptr;

// ── The remote screen (stereoscopic wireless display) ────────────────────────────────────────────
//
// "Stereoscopic" here means the app on the other device fills the headset: its frame is drawn as one
// large surface in front of the user, from each eye's own projection, so the plane it sits on has
// real parallax and everything else — the room, the city, Prism's own panels — is out of the frame.
// The pixels arrive as decoded RGBA from Kotlin; this file owns the texture and the placement.
struct RemoteScreen {
    GLuint texture = 0;
    int width = 0;
    int height = 0;
    bool active = false;
    bool pending = false;
    std::vector<unsigned char> pixels;
    int pendingWidth = 0;
    int pendingHeight = 0;
};
std::mutex gRemoteMutex;
RemoteScreen gRemote;
GLuint gRemoteProgram = 0;
GLint gRemoteVP = -1;
GLint gRemoteModel = -1;
GLuint gRemoteQuad = 0;

// ── Shaders ─────────────────────────────────────────────────────────────────────────────────────

const char *kCityVertex = R"(#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aMat;
layout(location = 4) in vec4 iA;   // instance position (city space), turn about y
layout(location = 5) in vec4 iB;   // instance scale, random
uniform mat4 uVP;
out vec3 vCity;
out vec3 vNormal;
out vec2 vUv;
out float vMat;
out float vRnd;
void main() {
    // CityGen's own placement formula, from the phone's CITY_VERTEX: scale the module, turn it about
    // up, put it down. Same numbers, so the city is the same city.
    float c = cos(iA.w), s = sin(iA.w);
    vec3 p = aPos * iB.xyz;
    vec3 q = vec3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z) + iA.xyz;
    vec3 n = aNormal / max(iB.xyz, vec3(1e-3));
    vNormal = normalize(vec3(c * n.x + s * n.z, n.y, -s * n.x + c * n.z));
    vCity = q;
    vUv = aUv;
    vMat = aMat;
    vRnd = iB.w;
    gl_Position = uVP * vec4(q, 1.0);
}
)";

const char *kCityFragment = R"(#version 300 es
precision highp float;
precision highp sampler2DArray;
in vec3 vCity;
in vec3 vNormal;
in vec2 vUv;
in float vMat;
in float vRnd;
uniform vec3 uEye;
uniform vec3 uSunDir;
uniform float uSunGain;
uniform float uSkyGain;
uniform sampler2DArray uCityColour;  // the .ptx sets, one layer each
uniform vec4 uMatA[48];     // tint rgb, texture layer (-1 flat)
uniform vec4 uMatB[48];     // metres per tile, roughness, metal, kind
uniform float uFog;
uniform float uGlassPass;
out vec4 outColour;

// Tri-planar, from the phone's shader: the scanned set projected along each axis at its real size,
// blended by the surface's facing, so a bay's stone stays the size it was scanned at.
vec3 tri(vec3 p, vec3 n, float scale, float layer) {
    vec3 w = pow(abs(n), vec3(4.0));
    w /= dot(w, vec3(1.0));
    return texture(uCityColour, vec3(p.zy / scale, layer)).rgb * w.x
         + texture(uCityColour, vec3(p.xz / scale, layer)).rgb * w.y
         + texture(uCityColour, vec3(p.xy / scale, layer)).rgb * w.z;
}

void main() {
    int m = int(vMat + 0.5);
    vec4 A = uMatA[m];
    vec4 B = uMatB[m];
    int kind = int(B.w + 0.5);
    bool glass = kind == 1;
    if (glass != (uGlassPass > 0.5)) discard;

    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing) n = -n;
    vec3 tint = pow(A.rgb, vec3(2.2));
    vec3 albedo = A.w >= 0.0
        ? pow(tri(vCity, n, B.x, A.w), vec3(2.2)) * tint * (0.9 + 0.2 * vRnd)
        : tint;
    // Grime along the first metre of wall, as the phone shades it: what stops a street looking swept.
    float dirt = (1.0 - smoothstep(0.0, 1.4, vCity.y - 0.15)) * 0.35 * (1.0 - abs(n.y));
    albedo *= 1.0 - dirt;

    float ndl = max(dot(n, uSunDir), 0.0);
    vec3 lit = albedo * (uSunGain * ndl + uSkyGain * (0.55 + 0.45 * n.y));
    float dist = length(vCity - uEye);
    float haze = 1.0 - exp(-uFog * dist);
    // The sky the sunlight came through, used as the haze's own colour.
    vec3 horizon = vec3(0.55, 0.62, 0.75) * uSkyGain * 2.2;
    lit = mix(lit, horizon, clamp(haze, 0.0, 1.0));
    outColour = vec4(pow(max(lit, 0.0), vec3(1.0 / 2.2)), glass ? 0.38 : 1.0);
}
)";

const char *kSkyVertex = R"(#version 300 es
layout(location = 0) in vec3 aDir;
uniform mat4 uVP;
out vec3 vDir;
void main() {
    vDir = aDir;
    gl_Position = uVP * vec4(aDir, 1.0);
}
)";

const char *kSkyFragment = R"(#version 300 es
precision mediump float;
in vec3 vDir;
uniform vec3 uZenith;
uniform vec3 uHorizon;
out vec4 outColour;
void main() {
    vec3 d = normalize(vDir);
    float up = clamp(d.y, -1.0, 1.0);
    vec3 c = up > 0.0 ? mix(uHorizon, uZenith, pow(up, 0.55)) : mix(uHorizon, uHorizon * 0.55, pow(-up, 0.4));
    outColour = vec4(c, 1.0);
}
)";

const char *kAvatarVertex = R"(#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
uniform mat4 uVP;
uniform mat4 uModel;
out vec3 vWorld;
out vec3 vNormal;
out vec2 vUv;
void main() {
    vec4 w = uModel * vec4(aPos, 1.0);
    vWorld = w.xyz;
    // Her scan is authored upright in metres; the placement is a turn about up only, so the normal
    // takes the same turn.
    vNormal = mat3(uModel) * aNormal;
    vUv = aUv;
    gl_Position = uVP * w;
}
)";

const char *kAvatarFragment = R"(#version 300 es
precision highp float;
in vec3 vWorld;
in vec3 vNormal;
in vec2 vUv;
uniform sampler2D uAlbedo;
uniform vec3 uEye;
uniform vec3 uSunDir;
uniform float uSunGain;
uniform float uSkyGain;
out vec4 outColour;
void main() {
    vec4 tex = texture(uAlbedo, vUv);
    if (tex.a < 0.04) discard;
    vec3 n = normalize(vNormal);
    float ndl = max(dot(n, uSunDir), 0.0);
    // A little wrap, so she is not half in shadow on a street where the sky is most of the light.
    float wrap = 0.5 + 0.5 * dot(n, uSunDir);
    vec3 lit = pow(tex.rgb, vec3(2.2)) * (uSunGain * mix(ndl, wrap, 0.35) + uSkyGain * (0.6 + 0.4 * n.y));
    vec3 v = normalize(uEye - vWorld);
    lit += pow(1.0 - max(dot(n, v), 0.0), 3.0) * 0.06;
    outColour = vec4(pow(max(lit, 0.0), vec3(1.0 / 2.2)), 1.0);
}
)";

const char *kPanelVertex = R"(#version 300 es
layout(location = 0) in vec2 aCorner;   // -0.5..0.5 across, -0.5..0.5 up
uniform mat4 uVP;
uniform mat4 uModel;
uniform mat4 uSt;
out vec2 vUv;
void main() {
    vUv = (uSt * vec4(aCorner + vec2(0.5), 0.0, 1.0)).xy;
    gl_Position = uVP * uModel * vec4(aCorner, 0.0, 1.0);
}
)";

const char *kPanelFragment = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uPage;
// 1.0 draws the matte backing behind a page (Phase 5's contrast rule); 0.0 samples the page.
uniform float uSolid;
uniform vec3 uTint;
uniform vec2 uTexel;   // one page pixel, for the sharpening pass
in vec2 vUv;
out vec4 outColour;
void main() {
    if (uSolid > 0.5) {
        outColour = vec4(uTint, 1.0);
        return;
    }
    vec4 c = texture(uPage, vUv);
    // A light unsharp mask. The fallback path samples a page that was rendered at 1.35x and then
    // minified, and one tap of sharpening puts the edges of the letters back where the supersample
    // spent them. The compositor path never reaches this shader, so it costs nothing when the sharp
    // pipeline is available.
    vec4 around = texture(uPage, vUv + vec2(uTexel.x, 0.0)) +
                  texture(uPage, vUv - vec2(uTexel.x, 0.0)) +
                  texture(uPage, vUv + vec2(0.0, uTexel.y)) +
                  texture(uPage, vUv - vec2(0.0, uTexel.y));
    c.rgb += (c.rgb - around.rgb * 0.25) * 0.16;
    // Pages are drawn for a backlit screen; in a street the panel is the brightest thing, so it is
    // taken down a touch rather than left glowing like a lamp.
    outColour = vec4(pow(max(c.rgb, 0.0), vec3(1.0 / 2.2)) * 0.92, 1.0);
}
)";

const char *kRemoteVertex = R"(#version 300 es
layout(location = 0) in vec2 aCorner;
uniform mat4 uVP;
uniform mat4 uModel;
out vec2 vUv;
void main() {
    vUv = aCorner + vec2(0.5);
    gl_Position = uVP * uModel * vec4(aCorner, 0.0, 1.0);
}
)";

const char *kRemoteFragment = R"(#version 300 es
precision mediump float;
uniform sampler2D uScreen;
in vec2 vUv;
out vec4 outColour;
void main() {
    // Straight from the other device's compositor: no tone curve, no tint. This is the app the user
    // asked to see, at the colour it renders itself.
    outColour = vec4(texture(uScreen, vec2(vUv.x, 1.0 - vUv.y)).rgb, 1.0);
}
)";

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

GLuint program(const char *vs, const char *fs, const char *name) {
    const GLuint v = compile(GL_VERTEX_SHADER, vs);
    const GLuint f = compile(GL_FRAGMENT_SHADER, fs);
    if (v == 0 || f == 0) return 0;
    const GLuint p = glCreateProgram();
    glAttachShader(p, v);
    glAttachShader(p, f);
    glLinkProgram(p);
    GLint status = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &status);
    if (status == GL_FALSE) {
        char log[1024] = {0};
        glGetProgramInfoLog(p, sizeof(log), nullptr, log);
        LOGE("%s link failed: %s", name, log);
        glDeleteProgram(p);
        return 0;
    }
    glDeleteShader(v);
    glDeleteShader(f);
    return p;
}

// ── The ETC2 texture array, straight out of the .ptx the city ships ─────────────────────────────
//
// PTX2: "PTX2", width, height, levels, format, then each level's byte count and its ETC2 blocks, all
// LITTLE-endian -- city_tex.py writes them with struct.pack('<...'), and AetherCity.Ptx.read reads
// them with DataInputStream.readInt() reversed to match. Reading them big-endian yields 524288 x
// 524288, which is how a 20 MB set came back as "not a .ptx" and the city was drawn in flat tints.
// One array layer per texture set, so a material's `layer` is its index.

/// The .ptx header's own format enum -> the GL compressed format. Not the GLenum: writing the enum
/// into glTexStorage3D is how a texture array ends up silently empty.
GLenum ptxGlFormat(int format) {
    return format == 1 ? GL_COMPRESSED_RGBA8_ETC2_EAC : GL_COMPRESSED_RGB8_ETC2;
}

bool parsePtx(const std::vector<unsigned char> &bytes, int &w, int &h, int &levels, int &format,
              std::vector<std::pair<int, const unsigned char *>> &out) {
    if (bytes.size() < 20 || std::memcmp(bytes.data(), "PTX2", 4) != 0) return false;
    auto be = [&](size_t at) {
        const unsigned char *p = bytes.data() + at;
        return (int) (p[0] | (p[1] << 8) | (p[2] << 16) | ((unsigned) p[3] << 24));
    };
    w = be(4);
    h = be(8);
    levels = be(12);
    format = be(16);
    size_t at = 20;
    out.clear();
    for (int i = 0; i < levels; ++i) {
        if (at + 4 > bytes.size()) return false;
        const int size = be(at);
        at += 4;
        if (size <= 0 || at + (size_t) size > bytes.size()) return false;
        out.emplace_back(size, bytes.data() + at);
        at += (size_t) size;
    }
    return true;
}

GLuint uploadTextureArray(const std::vector<std::vector<unsigned char>> &sets) {
    if (sets.empty()) return 0;
    int w = 0, h = 0, levels = 0, format = 0;
    std::vector<std::pair<int, const unsigned char *>> first;
    if (!parsePtx(sets[0], w, h, levels, format, first)) {
        LOGE("city textures: not a .ptx");
        return 0;
    }
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D_ARRAY, tex);
    glTexStorage3D(GL_TEXTURE_2D_ARRAY, levels, ptxGlFormat(format), w, h, (GLsizei) sets.size());
    for (size_t layer = 0; layer < sets.size(); ++layer) {
        std::vector<std::pair<int, const unsigned char *>> lvls;
        int lw = 0, lh = 0, ll = 0, lf = 0;
        if (!parsePtx(sets[layer], lw, lh, ll, lf, lvls) || lw != w || lh != h || ll != levels) {
            LOGE("city textures: set %zu does not match the first (size or level count)", layer);
            glDeleteTextures(1, &tex);
            return 0;
        }
        for (int i = 0; i < ll; ++i) {
            glCompressedTexSubImage3D(GL_TEXTURE_2D_ARRAY, i, 0, 0, (GLint) layer,
                                      std::max(1, w >> i), std::max(1, h >> i), 1,
                                      ptxGlFormat(lf), lvls[i].first, lvls[i].second);
        }
    }
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_REPEAT);
    GLenum err = glGetError();
    if (err != GL_NO_ERROR) {
        LOGE("city textures: GL error 0x%x uploading the array", err);
        glDeleteTextures(1, &tex);
        return 0;
    }
    LOGI("city textures: %zu sets, %dx%d, %d levels, format 0x%x", sets.size(), w, h, levels, format);
    return tex;
}

// ── The sky dome ────────────────────────────────────────────────────────────────────────────────

void buildSkyDome() {
    // A dome, not a screen quad: a gradient by elevation is all the sky needs, and a dome needs no
    // inverse projection and no per-pixel ray.
    const int rings = 12, segments = 32;
    const float radius = 400.0f;
    std::vector<float> v;
    for (int r = 0; r < rings; ++r) {
        const float t0 = (float) r / rings, t1 = (float) (r + 1) / rings;
        const float p0 = (t0 - 0.18f) * 1.5707963f, p1 = (t1 - 0.18f) * 1.5707963f;
        for (int sgm = 0; sgm < segments; ++sgm) {
            const float a0 = 2.0f * 3.14159265f * sgm / segments;
            const float a1 = 2.0f * 3.14159265f * (sgm + 1) / segments;
            const float quad[4][2] = {{a0, p0}, {a1, p0}, {a1, p1}, {a0, p1}};
            const int order[6] = {0, 1, 2, 0, 2, 3};
            for (int i : order) {
                v.push_back(std::cos(quad[i][1]) * std::sin(quad[i][0]) * radius);
                v.push_back(std::sin(quad[i][1]) * radius);
                v.push_back(std::cos(quad[i][1]) * std::cos(quad[i][0]) * radius);
            }
        }
    }
    glGenBuffers(1, &gSkyVbo);
    glBindBuffer(GL_ARRAY_BUFFER, gSkyVbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (v.size() * sizeof(float)), v.data(), GL_STATIC_DRAW);
    gSkyVertexCount = (int) (v.size() / 3);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
}

// ── Uploading what Kotlin queued ────────────────────────────────────────────────────────────────

void uploadCity(const PendingCity &c) {
    if (gCityProgram == 0) {
        gCityProgram = program(kCityVertex, kCityFragment, "city");
        gSkyProgram = program(kSkyVertex, kSkyFragment, "sky");
        if (gCityProgram == 0 || gSkyProgram == 0) return;
        gCityVP = glGetUniformLocation(gCityProgram, "uVP");
        gCityEye = glGetUniformLocation(gCityProgram, "uEye");
        gCityColour = glGetUniformLocation(gCityProgram, "uCityColour");
        gCitySunDir = glGetUniformLocation(gCityProgram, "uSunDir");
        gCitySunGain = glGetUniformLocation(gCityProgram, "uSunGain");
        gCitySkyGain = glGetUniformLocation(gCityProgram, "uSkyGain");
        gCityFog = glGetUniformLocation(gCityProgram, "uFog");
        gCityGlass = glGetUniformLocation(gCityProgram, "uGlassPass");
        gCityMatA = glGetUniformLocation(gCityProgram, "uMatA");
        gCityMatB = glGetUniformLocation(gCityProgram, "uMatB");
        buildSkyDome();
    }
    if (gCity.colourArray == 0) {
        gCity.colourArray = uploadTextureArray(c.ptx);
        if (gCity.colourArray == 0) {
            LOGE("city: no texture array, the city is drawn as flat tints");
        }
    }
    glGenBuffers(1, &gCity.vbo);
    glBindBuffer(GL_ARRAY_BUFFER, gCity.vbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (c.vertices.size() * sizeof(float)), c.vertices.data(), GL_STATIC_DRAW);
    glGenBuffers(1, &gCity.ibo);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gCity.ibo);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr) (c.indices.size() * sizeof(int)), c.indices.data(), GL_STATIC_DRAW);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    gCity.lodFlat = c.lodFlat;
    gCity.lodCount = c.lodCount;
    gCity.moduleCount = (int) c.lodCount.size();
    gCity.lodStart.assign(gCity.moduleCount, 0);
    {
        int at = 0;
        for (int m = 0; m < gCity.moduleCount; ++m) {
            gCity.lodStart[m] = at;
            at += std::max(0, gCity.lodCount[m]);
        }
    }
    std::memcpy(gCity.matA, c.matA.data(), std::min(sizeof(gCity.matA), c.matA.size() * sizeof(float)));
    std::memcpy(gCity.matB, c.matB.data(), std::min(sizeof(gCity.matB), c.matB.size() * sizeof(float)));
    gCity.env = c.env;
    gCity.ready = true;
    LOGI("city: %zu vertices, %zu indices, %d modules, %zu texture sets",
         c.vertices.size() / 9, c.indices.size(), gCity.moduleCount, c.ptx.size());
}

void uploadChunk(const PendingChunk &pc) {
    if (!gCity.ready) return;
    const std::pair<int, int> key(pc.cx, pc.cy);
    auto existing = gChunks.find(key);
    if (existing != gChunks.end()) {
        glDeleteBuffers(1, &existing->second.groundVbo);
        glDeleteBuffers(1, &existing->second.groundIbo);
        glDeleteBuffers(1, &existing->second.instanceVbo);
        gChunks.erase(existing);
    }
    GpuChunk c;
    glGenBuffers(1, &c.groundVbo);
    glBindBuffer(GL_ARRAY_BUFFER, c.groundVbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (pc.ground.size() * sizeof(float)), pc.ground.data(), GL_STATIC_DRAW);
    glGenBuffers(1, &c.groundIbo);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, c.groundIbo);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr) (pc.groundIndices.size() * sizeof(int)),
                 pc.groundIndices.data(), GL_STATIC_DRAW);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    glGenBuffers(1, &c.instanceVbo);
    glBindBuffer(GL_ARRAY_BUFFER, c.instanceVbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (pc.instances.size() * sizeof(float)), pc.instances.data(), GL_STATIC_DRAW);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    c.groundCount = (GLsizei) pc.groundIndices.size();
    c.instanceCount = (int) (pc.instances.size() / 9);
    c.ranges = pc.ranges;
    gChunks[key] = c;
}

void uploadAvatar(const PendingAvatar &a) {
    if (gAvatarProgram == 0) {
        gAvatarProgram = program(kAvatarVertex, kAvatarFragment, "avatar");
        if (gAvatarProgram == 0) return;
    }
    const int n = (int) (a.positions.size() / 3);
    if (n == 0 || a.indices.empty()) return;
    // Interleaved: position, normal, uv -- 8 floats a vertex.
    std::vector<float> interleaved((size_t) n * 8);
    for (int i = 0; i < n; ++i) {
        interleaved[i * 8 + 0] = a.positions[i * 3 + 0];
        interleaved[i * 8 + 1] = a.positions[i * 3 + 1];
        interleaved[i * 8 + 2] = a.positions[i * 3 + 2];
        interleaved[i * 8 + 3] = a.normals[i * 3 + 0];
        interleaved[i * 8 + 4] = a.normals[i * 3 + 1];
        interleaved[i * 8 + 5] = a.normals[i * 3 + 2];
        interleaved[i * 8 + 6] = a.uvs[i * 2 + 0];
        interleaved[i * 8 + 7] = a.uvs[i * 2 + 1];
    }
    glGenBuffers(1, &gAvatar.vbo);
    glBindBuffer(GL_ARRAY_BUFFER, gAvatar.vbo);
    glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr) (interleaved.size() * sizeof(float)), interleaved.data(), GL_STATIC_DRAW);
    glGenBuffers(1, &gAvatar.ibo);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gAvatar.ibo);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr) (a.indices.size() * sizeof(int)), a.indices.data(), GL_STATIC_DRAW);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    if (a.width > 0 && a.height > 0 && !a.albedo.empty()) {
        glGenTextures(1, &gAvatar.albedo);
        glBindTexture(GL_TEXTURE_2D, gAvatar.albedo);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, a.width, a.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, a.albedo.data());
        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
        glBindTexture(GL_TEXTURE_2D, 0);
    }
    gAvatar.indexCount = (GLsizei) a.indices.size();
    gAvatar.ready = true;
    LOGI("avatar: %d vertices, %zu indices, skin %dx%d", n, a.indices.size(), a.width, a.height);
}

// ── Drawing ────────────────────────────────────────────────────────────────────────────────────

void bindCityVertexAttributes(GLuint programId) {
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 36, (const void *) 0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 36, (const void *) 12);
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, 36, (const void *) 24);
    glEnableVertexAttribArray(3);
    glVertexAttribPointer(3, 1, GL_FLOAT, GL_FALSE, 36, (const void *) 32);
    glVertexAttribDivisor(0, 0);
    glVertexAttribDivisor(1, 0);
    glVertexAttribDivisor(2, 0);
    glVertexAttribDivisor(3, 0);
}

void bindInstances(GLuint buffer, int firstInstance) {
    const GLsizeiptr stride = 36;
    const GLsizeiptr base = (GLsizeiptr) firstInstance * stride;
    glBindBuffer(GL_ARRAY_BUFFER, buffer);
    glEnableVertexAttribArray(4);
    glVertexAttribPointer(4, 4, GL_FLOAT, GL_FALSE, stride, (const void *) (base + 4));
    glVertexAttribDivisor(4, 1);
    glEnableVertexAttribArray(5);
    glVertexAttribPointer(5, 4, GL_FLOAT, GL_FALSE, stride, (const void *) (base + 20));
    glVertexAttribDivisor(5, 1);
}

void unbindCityAttributes() {
    for (GLuint i = 0; i < 6; ++i) {
        glVertexAttribDivisor(i, 0);
        glDisableVertexAttribArray(i);
    }
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
}

/// One pass over the city: [glass] picks the windows (blended over the rooms) or everything else.
void drawCityPass(const float *vp, const float *eye, float glass) {
    glUseProgram(gCityProgram);
    glUniformMatrix4fv(gCityVP, 1, GL_FALSE, vp);
    glUniform3fv(gCityEye, 1, eye);
    glUniform3fv(gCitySunDir, 1, gCity.env.sunDir);
    glUniform1f(gCitySunGain, gCity.env.sunGain);
    glUniform1f(gCitySkyGain, gCity.env.skyGain);
    glUniform1f(gCityFog, 0.0035f);
    glUniform1f(gCityGlass, glass);
    glUniform4fv(gCityMatA, 48, gCity.matA);
    glUniform4fv(gCityMatB, 48, gCity.matB);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D_ARRAY, gCity.colourArray);
    glUniform1i(gCityColour, 0);

    // Ground first: it is the same program with a neutral instance.
    for (const auto &entry : gChunks) {
        const GpuChunk &c = entry.second;
        glBindBuffer(GL_ARRAY_BUFFER, c.groundVbo);
        bindCityVertexAttributes(gCityProgram);
        glDisableVertexAttribArray(4);
        glVertexAttrib4f(4, 0.0f, 0.0f, 0.0f, 0.0f);
        glDisableVertexAttribArray(5);
        glVertexAttrib4f(5, 1.0f, 1.0f, 1.0f, 0.5f);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, c.groundIbo);
        glDrawElements(GL_TRIANGLES, c.groundCount, GL_UNSIGNED_INT, (const void *) 0);
        for (GLuint i = 0; i < 4; ++i) glDisableVertexAttribArray(i);
    }

    // Then every (module, level) range of instances, over the library's own vertices.
    glBindBuffer(GL_ARRAY_BUFFER, gCity.vbo);
    bindCityVertexAttributes(gCityProgram);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gCity.ibo);
    for (const auto &entry : gChunks) {
        const GpuChunk &c = entry.second;
        for (size_t r = 0; r + 3 < c.ranges.size(); r += 4) {
            const int module = c.ranges[r];
            const int level = c.ranges[r + 1];
            const int first = c.ranges[r + 2];
            const int count = c.ranges[r + 3];
            if (module < 0 || module >= gCity.moduleCount || count <= 0) continue;
            const int levels = gCity.lodCount[module];
            if (levels <= 0) continue;
            const int l = level < 0 ? 0 : (level >= levels ? levels - 1 : level);
            const int at = (gCity.lodStart[module] + l) * 3;
            if (at < 0 || at + 2 >= (int) gCity.lodFlat.size()) continue;
            const int indexOffset = gCity.lodFlat[at];
            const int opaque = gCity.lodFlat[at + 1];
            const int glassCount = gCity.lodFlat[at + 2];
            const int indices = glass > 0.5f ? glassCount : opaque;
            if (indices <= 0) continue;
            const int start = glass > 0.5f ? indexOffset + opaque : indexOffset;
            bindInstances(c.instanceVbo, first);
            glDrawElementsInstanced(GL_TRIANGLES, indices, GL_UNSIGNED_INT,
                                    (const void *) ((size_t) start * 4), count);
        }
    }
    unbindCityAttributes();
}

void drawAvatar(const float *vp, const float *eye) {
    if (!gAvatar.ready || gAvatarProgram == 0) return;
    const float yaw = gAvatarYaw.load();
    const float c = std::cos(yaw), s = std::sin(yaw);
    Mat4 model{};
    // Column-major: turn about up, then place. Her scan is in metres, y up, feet at y = 0.
    model.m[0] = c;  model.m[2] = -s;
    model.m[5] = 1.0f;
    model.m[8] = s;  model.m[10] = c;
    model.m[12] = gAvatarX.load();
    model.m[13] = gAvatarY.load();
    model.m[14] = gAvatarZ.load();
    model.m[15] = 1.0f;

    glUseProgram(gAvatarProgram);
    glUniformMatrix4fv(glGetUniformLocation(gAvatarProgram, "uVP"), 1, GL_FALSE, vp);
    glUniformMatrix4fv(glGetUniformLocation(gAvatarProgram, "uModel"), 1, GL_FALSE, model.m);
    glUniform3fv(glGetUniformLocation(gAvatarProgram, "uEye"), 1, eye);
    glUniform3fv(glGetUniformLocation(gAvatarProgram, "uSunDir"), 1, gCity.env.sunDir);
    glUniform1f(glGetUniformLocation(gAvatarProgram, "uSunGain"), gCity.env.sunGain);
    glUniform1f(glGetUniformLocation(gAvatarProgram, "uSkyGain"), gCity.env.skyGain);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, gAvatar.albedo);
    glUniform1i(glGetUniformLocation(gAvatarProgram, "uAlbedo"), 0);
    glBindBuffer(GL_ARRAY_BUFFER, gAvatar.vbo);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 32, (const void *) 0);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 3, GL_FLOAT, GL_FALSE, 32, (const void *) 12);
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 2, GL_FLOAT, GL_FALSE, 32, (const void *) 24);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gAvatar.ibo);
    glDrawElements(GL_TRIANGLES, gAvatar.indexCount, GL_UNSIGNED_INT, (const void *) 0);
    unbindCityAttributes();
}

/**
 * How many panels the arc arranges.
 *
 * Not `gPanels.size()`: a tool panel that has its own place (the Writer bubble) or hangs under a page
 * (the Writer keyboard) is not a slot, and counting it would quietly widen the pages' spacing every
 * time one of them opened. The arc is the set of windows that have neither.
 */
int arcPanelCount() {
    int n = 0;
    for (Panel *panel : gPanels) {
        if (!panel->custom && panel->anchorKey.empty()) ++n;
    }
    return n > 0 ? n : 1;
}

Mat4 arcModel(const Panel *panel, int index, int total) {
    // Phase 6: the user's own place for this panel, when they have moved or resized it. Everything
    // downstream (drawing, ray hits, fingerprints, the compositor) reads this matrix, so a moved
    // window is hit where it is drawn without any second source of truth.
    if (panel->custom) {
        const float aspect = panel->aspect > 0.02f ? panel->aspect : 0.45f;
        const float height = panel->heightM > 0.01f ? panel->heightM : 1.02f;
        const float width = panel->widthM > 0.01f ? panel->widthM : height * aspect;
        // The yaw the rest of Prism stores is a bearing -- `atan2(x, -z)`, as a compass reads --
        // and a panel on bearing `yaw` faces the user when it is turned by `-yaw`, because its own
        // front is its local +Z. Written the other way round the panel is placed on one side and
        // turned to the other, so the outer pages and the Writer bubble are seen nearly edge on.
        const float c = std::cos(panel->customYaw), s = std::sin(panel->customYaw);
        Mat4 placed{};
        placed.m[0] = c * width;
        placed.m[2] = s * width;
        placed.m[5] = height;
        placed.m[8] = -s * height;
        placed.m[10] = c * height;
        placed.m[12] = panel->centreX;
        placed.m[13] = panel->centreY;
        placed.m[14] = panel->centreZ;
        placed.m[15] = 1.0f;
        return placed;
    }
    // An arc in front of the user, at reading distance, ordered left to right in creation order.
    const int n = arcPanelCount();
    // In an anchored room the arc is a desk's width away from its anchor rather than a room's, so
    // the pages sit over the table the user chose instead of a metre and a half beyond it.
    const float radius = (roomFrameSnapshot().valid ? 0.62f : 1.45f) +
                         0.22f * std::abs(index - (n - 1) * 0.5f);
    const float aspect = panel->aspect > 0.02f ? panel->aspect : 0.45f;
    // Phase 5: the panel's physical size comes from the angular-size requirement rather than a
    // hard-coded 1.02 m, so a page's 14 sp line covers at least 1.3 degrees at this radius.
    const float height = panel->heightM > 0.01f ? panel->heightM : 1.02f;
    const float width = panel->widthM > 0.01f ? panel->widthM : height * aspect;
    // A legible panel is wider than the old fixed 19.5-degree step, so the step is derived from the
    // panel's own width plus a gap. Without this, five wide panels overlap at the edges; with it,
    // the outermost of five turns to the side, which is a carousel rather than a pile.
    const float halfAngle = std::atan((width * 0.5f + 0.06f) / std::max(0.6f, radius));
    const float spread = n == 1 ? 0.0f : std::min(0.62f, 2.0f * halfAngle);
    // The carousel: the same arc, rotated by however far the user has swiped. Slot order does not
    // change, so "next page" is the next slot, exactly as it is on the phone's pager.
    const float yaw = (index - (n - 1) * 0.5f) * spread + gCarouselAngle.load();
    // Seated mode lowers the arc rather than tilting the whole world, so the panels stay square on.
    // In an anchored room the height is relative to the anchor (a desk), so the panels float just
    // above the surface the user chose rather than 1.45 m above it.
    const float y = roomFrameSnapshot().valid ? 0.34f : (gSeated.load() ? 1.18f : 1.45f);

    Mat4 out{};
    // Placed on the bearing `yaw`, turned by `-yaw` so the page faces the user: the same convention
    // as a custom placement, and the reason the arc is a fan instead of a row of severed panels.
    const float c = std::cos(yaw), s = std::sin(yaw);
    out.m[0] = c * width;
    out.m[2] = s * width;
    out.m[5] = height;
    out.m[8] = -s * height;
    out.m[10] = c * height;
    out.m[12] = s * radius;
    out.m[13] = y;
    out.m[14] = -c * radius;
    out.m[15] = 1.0f;
    return out;
}

/** A panel's model matrix in the stage's own frame: the arc for a page, or under another panel. */
Mat4 panelModelLocal(const Panel *panel, int index, int total) {
    if (panel->anchorKey.empty()) return arcModel(panel, index, total);

    // Find the anchor in the current list. If it has gone, the panel keeps a sane place of its own
    // rather than disappearing: a keyboard that vanishes while the page it belongs to closes is
    // correct, but one that vanishes because of an ordering race is a bug.
    const Panel *anchor = nullptr;
    for (Panel *candidate : gPanels) {
        if (candidate->key == panel->anchorKey) {
            anchor = candidate;
            break;
        }
    }
    if (anchor == nullptr) return arcModel(panel, index, total);
    const int anchorIndex = (int) (std::find(gPanels.begin(), gPanels.end(), anchor) - gPanels.begin());
    const Mat4 under = arcModel(anchor, anchorIndex, total);

    const float yaw = std::atan2(-under.m[8], under.m[10]);
    const float anchorWidth = std::sqrt(under.m[0] * under.m[0] + under.m[2] * under.m[2]);
    const float anchorHeight = std::sqrt(under.m[4] * under.m[4] + under.m[5] * under.m[5] +
                                          under.m[6] * under.m[6]);
    const float aspect = panel->aspect > 0.02f ? panel->aspect : 4.0f;
    const float width = panel->widthM > 0.01f ? panel->widthM : anchorWidth * 0.92f;
    const float height = panel->heightM > 0.01f ? panel->heightM : width / aspect;

    // Straight below the page's bottom edge, tilted back like a keyboard lying on a desk.
    const float tilt = -0.38f;
    const float cx = under.m[12];
    const float cy = under.m[13] - anchorHeight * 0.5f - height * 0.5f - 0.05f;
    const float cz = under.m[14] + 0.03f;

    const float c = std::cos(yaw), s = std::sin(yaw);
    const float ct = std::cos(tilt), st = std::sin(tilt);
    Mat4 out{};
    // Ry(-yaw) * Rx(tilt), written out: the page's own bearing, then the keyboard's lean towards
    // the user, scaled to its size.
    out.m[0] = c * width;
    out.m[1] = 0.0f;
    out.m[2] = s * width;
    out.m[4] = -s * st * height;
    out.m[5] = ct * height;
    out.m[6] = c * st * height;
    out.m[8] = -s * ct * height;
    out.m[9] = -st * height;
    out.m[10] = c * ct * height;
    out.m[12] = cx;
    out.m[13] = cy;
    out.m[14] = cz;
    out.m[15] = 1.0f;
    return out;
}

/** A rotation matrix's quaternion, for the compositor's placement of a tilted panel. */
/**
 * A panel's model matrix in the room.
 *
 * Phase 8: when the user has said "this is my desk", that anchor is the origin of the whole
 * arrangement, so the same layout comes back over the same table tomorrow. The anchor rotation is a
 * yaw only, because a desk has a direction but not a tilt, and a panel leaning with a table would be
 * unreadable.
 */
Mat4 panelModel(const Panel *panel, int index, int total) {
    const Mat4 local = panelModelLocal(panel, index, total);
    const RoomFrame frame = roomFrameSnapshot();
    if (!frame.valid) return local;
    const float c = std::cos(frame.yaw), s = std::sin(frame.yaw);
    Mat4 anchor{};
    anchor.m[0] = c;
    anchor.m[2] = -s;
    anchor.m[5] = 1.0f;
    anchor.m[8] = s;
    anchor.m[10] = c;
    anchor.m[12] = frame.x;
    anchor.m[13] = frame.y;
    anchor.m[14] = frame.z;
    anchor.m[15] = 1.0f;
    return multiply(anchor, local);
}

void orientationFromModel(const Mat4 &m, float *out) {
    const float x0 = m.m[0], x1 = m.m[1], x2 = m.m[2];
    const float y0 = m.m[4], y1 = m.m[5], y2 = m.m[6];
    const float z0 = m.m[8], z1 = m.m[9], z2 = m.m[10];
    const float lx = std::sqrt(x0 * x0 + x1 * x1 + x2 * x2);
    const float ly = std::sqrt(y0 * y0 + y1 * y1 + y2 * y2);
    const float lz = std::sqrt(z0 * z0 + z1 * z1 + z2 * z2);
    if (lx < 1e-5f || ly < 1e-5f || lz < 1e-5f) {
        out[0] = out[1] = out[2] = 0.0f;
        out[3] = 1.0f;
        return;
    }
    const float r00 = x0 / lx, r10 = x1 / lx, r20 = x2 / lx;
    const float r01 = y0 / ly, r11 = y1 / ly, r21 = y2 / ly;
    const float r02 = z0 / lz, r12 = z1 / lz, r22 = z2 / lz;
    const float trace = r00 + r11 + r22;
    if (trace > 0.0f) {
        const float s = std::sqrt(trace + 1.0f) * 2.0f;
        out[3] = 0.25f * s;
        out[0] = (r21 - r12) / s;
        out[1] = (r02 - r20) / s;
        out[2] = (r10 - r01) / s;
    } else if (r00 > r11 && r00 > r22) {
        const float s = std::sqrt(1.0f + r00 - r11 - r22) * 2.0f;
        out[3] = (r21 - r12) / s;
        out[0] = 0.25f * s;
        out[1] = (r01 + r10) / s;
        out[2] = (r02 + r20) / s;
    } else if (r11 > r22) {
        const float s = std::sqrt(1.0f + r11 - r00 - r22) * 2.0f;
        out[3] = (r02 - r20) / s;
        out[0] = (r01 + r10) / s;
        out[1] = 0.25f * s;
        out[2] = (r12 + r21) / s;
    } else {
        const float s = std::sqrt(1.0f + r22 - r00 - r11) * 2.0f;
        out[3] = (r10 - r01) / s;
        out[0] = (r02 + r20) / s;
        out[1] = (r12 + r21) / s;
        out[2] = 0.25f * s;
    }
}

// ── JNI plumbing for the panels' SurfaceTexture ────────────────────────────────────────────────

void cacheSurfaceTextureMethods(JNIEnv *env) {
    if (gUpdateTexImage && gGetTransformMatrix) return;
    jclass cls = env->FindClass("android/graphics/SurfaceTexture");
    if (!cls) return;
    gUpdateTexImage = env->GetMethodID(cls, "updateTexImage", "()V");
    gGetTransformMatrix = env->GetMethodID(cls, "getTransformMatrix", "([F)V");
    env->DeleteLocalRef(cls);
}

void makePanelTexture(Panel *panel) {
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
    // No mipmaps and no repeat: this is a window onto a page, sampled once.
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    panel->texture = tex;
    panel->pending = false;
}

}  // namespace

// ── The entry points prism_xr.cpp and Kotlin use ───────────────────────────────────────────────

void enqueueCity(JNIEnv *env, jfloatArray vertices, jintArray indices, jintArray lodFlat, jintArray lodCount,
                 jfloatArray matA, jfloatArray matB, jobjectArray ptxSets, const Env &e) {
    PendingCity c;
    c.ready = true;
    c.env = e;
    auto floats = [&](jfloatArray a, std::vector<float> &out) {
        if (!a) return;
        const jsize n = env->GetArrayLength(a);
        out.resize((size_t) n);
        env->GetFloatArrayRegion(a, 0, n, out.data());
    };
    auto ints = [&](jintArray a, std::vector<int> &out) {
        if (!a) return;
        const jsize n = env->GetArrayLength(a);
        out.resize((size_t) n);
        env->GetIntArrayRegion(a, 0, n, out.data());
    };
    floats(vertices, c.vertices);
    ints(indices, c.indices);
    ints(lodFlat, c.lodFlat);
    ints(lodCount, c.lodCount);
    floats(matA, c.matA);
    floats(matB, c.matB);
    if (ptxSets) {
        const jsize sets = env->GetArrayLength(ptxSets);
        for (jsize i = 0; i < sets; ++i) {
            auto bytes = (jbyteArray) env->GetObjectArrayElement(ptxSets, i);
            if (!bytes) continue;
            const jsize n = env->GetArrayLength(bytes);
            std::vector<unsigned char> buf((size_t) n);
            env->GetByteArrayRegion(bytes, 0, n, (jbyte *) buf.data());
            c.ptx.push_back(std::move(buf));
            env->DeleteLocalRef(bytes);
        }
    }
    std::lock_guard<std::mutex> lock(gQueueMutex);
    gPendingCity = std::move(c);
    gCityReset = true;
}

void enqueueChunk(JNIEnv *env, jint cx, jint cy, jfloatArray ground, jintArray groundIndices,
                  jfloatArray instances, jintArray ranges) {
    PendingChunk c;
    c.cx = cx;
    c.cy = cy;
    auto floats = [&](jfloatArray a, std::vector<float> &out) {
        if (!a) return;
        const jsize n = env->GetArrayLength(a);
        out.resize((size_t) n);
        env->GetFloatArrayRegion(a, 0, n, out.data());
    };
    auto ints = [&](jintArray a, std::vector<int> &out) {
        if (!a) return;
        const jsize n = env->GetArrayLength(a);
        out.resize((size_t) n);
        env->GetIntArrayRegion(a, 0, n, out.data());
    };
    floats(ground, c.ground);
    ints(groundIndices, c.groundIndices);
    floats(instances, c.instances);
    ints(ranges, c.ranges);
    std::lock_guard<std::mutex> lock(gQueueMutex);
    gPendingChunks.push_back(std::move(c));
}

void enqueueCityReset() {
    std::lock_guard<std::mutex> lock(gQueueMutex);
    gCityReset = true;
}

void enqueueAvatar(JNIEnv *env, jfloatArray positions, jfloatArray normals, jfloatArray uvs,
                   jintArray indices, jbyteArray albedo, jint width, jint height) {
    PendingAvatar a;
    a.ready = true;
    a.width = width;
    a.height = height;
    auto floats = [&](jfloatArray arr, std::vector<float> &out) {
        if (!arr) return;
        const jsize n = env->GetArrayLength(arr);
        out.resize((size_t) n);
        env->GetFloatArrayRegion(arr, 0, n, out.data());
    };
    floats(positions, a.positions);
    floats(normals, a.normals);
    floats(uvs, a.uvs);
    if (indices) {
        const jsize n = env->GetArrayLength(indices);
        a.indices.resize((size_t) n);
        env->GetIntArrayRegion(indices, 0, n, a.indices.data());
    }
    if (albedo) {
        const jsize n = env->GetArrayLength(albedo);
        a.albedo.resize((size_t) n);
        env->GetByteArrayRegion(albedo, 0, n, (jbyte *) a.albedo.data());
    }
    std::lock_guard<std::mutex> lock(gQueueMutex);
    gPendingAvatar = std::move(a);
}

void setAvatarPlace(float x, float y, float z, float yaw) {
    gAvatarX.store(x);
    gAvatarY.store(y);
    gAvatarZ.store(z);
    gAvatarYaw.store(yaw);
}

void prepare(JNIEnv *env) {
    gRenderThreadAlive.store(true);
    PendingCity city;
    std::vector<PendingChunk> chunks;
    PendingAvatar avatar;
    bool reset = false;
    bool haveCity = false, haveAvatar = false;
    {
        std::lock_guard<std::mutex> lock(gQueueMutex);
        if (gPendingCity.ready) {
            city = std::move(gPendingCity);
            gPendingCity = PendingCity();
            haveCity = true;
        }
        if (!gPendingChunks.empty()) {
            chunks = std::move(gPendingChunks);
            gPendingChunks.clear();
        }
        if (gPendingAvatar.ready) {
            avatar = std::move(gPendingAvatar);
            gPendingAvatar = PendingAvatar();
            haveAvatar = true;
        }
        reset = gCityReset;
        gCityReset = false;
    }
    if (reset) {
        for (auto &entry : gChunks) {
            glDeleteBuffers(1, &entry.second.groundVbo);
            glDeleteBuffers(1, &entry.second.groundIbo);
            glDeleteBuffers(1, &entry.second.instanceVbo);
        }
        gChunks.clear();
    }
    if (haveCity) uploadCity(city);
    // A couple of chunks a frame while the city fills, so the first frames are not one long upload.
    for (size_t i = 0; i < chunks.size() && i < 2; ++i) uploadChunk(chunks[i]);
    if (chunks.size() > 2) {
        std::lock_guard<std::mutex> lock(gQueueMutex);
        gPendingChunks.insert(gPendingChunks.begin(), chunks.begin() + 2, chunks.end());
    }
    if (haveAvatar) uploadAvatar(avatar);
    cacheSurfaceTextureMethods(env);
    pumpPanelRequests();

    // Latch the pages' newest frames. This is one JNI call per visible panel per frame, and it is the
    // only place the render thread touches a Java object: `updateTexImage` is what makes the
    // SurfaceTexture's buffer available to the external texture this file draws.
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        // Only when the page actually drew: `updateTexImage` on a page that has not would be a
        // wait for a frame that is not coming.
        if (!panel->update) continue;
        panel->update = false;
        if (!panel->visible || !panel->surfaceTexture || !gUpdateTexImage || !gGetTransformMatrix) continue;
        env->CallVoidMethod(panel->surfaceTexture, gUpdateTexImage);
        auto matrix = env->NewFloatArray(16);
        if (matrix) {
            env->CallVoidMethod(panel->surfaceTexture, gGetTransformMatrix, matrix);
            env->GetFloatArrayRegion(matrix, 0, 16, panel->stMatrix);
            env->DeleteLocalRef(matrix);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
    }
}

void drawSky(const float *vp, const float *eye) {
    if (gSkyProgram == 0 || gSkyVbo == 0) return;
    // A dome of geometry centred on the eye rather than a screen quad: a gradient by elevation is all
    // a clear sky needs, and a dome needs no inverse projection and no per-pixel ray.
    Mat4 model{};
    model.m[0] = 1.0f;
    model.m[5] = 1.0f;
    model.m[10] = 1.0f;
    model.m[12] = eye[0];
    model.m[13] = eye[1];
    model.m[14] = eye[2];
    model.m[15] = 1.0f;
    const Mat4 vpMat = *(const Mat4 *) (const void *) vp;
    const Mat4 mvp = multiply(vpMat, model);

    const GLboolean depthWasOn = glIsEnabled(GL_DEPTH_TEST);
    glDisable(GL_DEPTH_TEST);
    glDepthMask(GL_FALSE);
    glUseProgram(gSkyProgram);
    glUniformMatrix4fv(glGetUniformLocation(gSkyProgram, "uVP"), 1, GL_FALSE, mvp.m);
    glUniform3f(glGetUniformLocation(gSkyProgram, "uZenith"), 0.16f, 0.26f, 0.48f);
    glUniform3f(glGetUniformLocation(gSkyProgram, "uHorizon"), 0.72f, 0.68f, 0.60f);
    glBindBuffer(GL_ARRAY_BUFFER, gSkyVbo);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 12, (const void *) 0);
    glDrawArrays(GL_TRIANGLES, 0, gSkyVertexCount);
    glDisableVertexAttribArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glDepthMask(GL_TRUE);
    if (depthWasOn) glEnable(GL_DEPTH_TEST);
}

void drawWorld(const float *vp, const float *eye) {
    if (!gCity.ready) return;
    glEnable(GL_DEPTH_TEST);
    glDepthMask(GL_TRUE);
    // Both passes are drawn with culling off: CityGen's ground quads are wound for the plan's
    // up-axis, and a missing wall is far worse than a doubled fragment here.
    glDisable(GL_CULL_FACE);
    drawCityPass(vp, eye, 0.0f);
    drawAvatar(vp, eye);
    // The windows, blended over the rooms behind them.
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glDepthMask(GL_FALSE);
    drawCityPass(vp, eye, 1.0f);
    glDepthMask(GL_TRUE);
    glDisable(GL_BLEND);
}

// ── Phase 9: the material, as geometry ──────────────────────────────────────────────────────────
//
// A panel is a slab, not a picture pinned to the air. The theme names a thickness per role and tints
// its surface, and those become the rim of a box standing behind the page -- the depth ThemeXml's
// `depth` attribute always meant, and the thing a flat theme simply has less of.

static std::mutex gMaterialMutex;
// Zero means "this theme described no material": the page keeps its neutral matte and no slab rim
// is drawn at all. That is the flat-theme path (Phase 9), not a 0 mm sheet of card stock.
static float gPanelThicknessM = 0.0f;
static float gPanelTint[3] = {0.16f, 0.17f, 0.19f};

/** Phase 9: the theme's surface role, in metres and linear RGB. Called when the theme changes. */
void setPanelMaterial(float thicknessM, float tintR, float tintG, float tintB) {
    std::lock_guard<std::mutex> lock(gMaterialMutex);
    gPanelThicknessM = thicknessM < 0.0f ? 0.0f : (thicknessM > 0.05f ? 0.05f : thicknessM);
    gPanelTint[0] = tintR < 0.0f ? 0.0f : tintR;
    gPanelTint[1] = tintG < 0.0f ? 0.0f : tintG;
    gPanelTint[2] = tintB < 0.0f ? 0.0f : tintB;
}

/**
 * Phase 9: the four edges of a panel's slab.
 *
 * The page shader takes a 2D corner and a matrix, so each face is a matrix built from the matte's own
 * basis: the quad's x runs along the edge, its y runs forward along the panel's normal by the theme's
 * thickness, and the third column is unused because the shader feeds the corner's z as zero. The rims
 * sit in the gap between the matte and the page, which is where a slab's edge actually is -- edge-on
 * from the front, a real border from the side.
 */
static void drawSlabRim(const Mat4 &matte, GLint uModel, GLint uSolid, GLint uTint) {
    if (gPanelThicknessM <= 0.0f) return;
    const float depth = 0.02f + gPanelThicknessM;
    const float rx = matte.m[0], ry = matte.m[1], rz = matte.m[2];
    const float ux = matte.m[4], uy = matte.m[5], uz = matte.m[6];
    const float nx = matte.m[8], ny = matte.m[9], nz = matte.m[10];
    const float tx = matte.m[12], ty = matte.m[13], tz = matte.m[14];
    struct Face {
        float ax, ay, az;   // along the edge
        float ox, oy, oz;   // to the edge from the panel's centre
        float shade;        // how much of the key light this face catches
    };
    const Face faces[4] = {
        {ux, uy, uz, -0.5f * rx, -0.5f * ry, -0.5f * rz, 0.82f},   // left
        {ux, uy, uz, 0.5f * rx, 0.5f * ry, 0.5f * rz, 0.82f},      // right
        {rx, ry, rz, -0.5f * ux, -0.5f * uy, -0.5f * uz, 0.62f},   // bottom, in shadow
        {rx, ry, rz, 0.5f * ux, 0.5f * uy, 0.5f * uz, 1.25f},      // top, catching the light
    };
    glUniform1f(uSolid, 1.0f);
    for (int i = 0; i < 4; ++i) {
        const Face &face = faces[i];
        Mat4 box{};
        box.m[0] = face.ax;
        box.m[1] = face.ay;
        box.m[2] = face.az;
        box.m[4] = nx * depth;
        box.m[5] = ny * depth;
        box.m[6] = nz * depth;
        box.m[12] = tx + face.ox + nx * depth * 0.5f;
        box.m[13] = ty + face.oy + ny * depth * 0.5f;
        box.m[14] = tz + face.oz + nz * depth * 0.5f;
        box.m[15] = 1.0f;
        glUniform3f(uTint, gPanelTint[0] * face.shade, gPanelTint[1] * face.shade,
                    gPanelTint[2] * face.shade);
        glUniformMatrix4fv(uModel, 1, GL_FALSE, box.m);
        glDrawArrays(GL_TRIANGLES, 0, 6);
    }
}

/**
 * Phase 11: an opaque box in a panel's own basis.
 *
 * The furniture is built around the same model matrix the object's page uses, so a moved pinboard
 * takes its frame with it and a resized shelf takes its brackets. `sx`, `sy` and `sz` are fractions
 * of the panel's width, height and a metre of depth; the tint is the theme's surface, shaded per
 * face so a flat panel still has a near edge and a far edge.
 */
static void drawSolidFace(
    const Mat4 &face, GLint uModel, GLint uSolid, GLint uTint, GLint uSt,
    float r, float g, float b
) {
    static const float identity[16] = {
        1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1,
    };
    glUniform1f(uSolid, 1.0f);
    glUniform3f(uTint, r, g, b);
    glUniformMatrix4fv(uModel, 1, GL_FALSE, face.m);
    glUniformMatrix4fv(uSt, 1, GL_FALSE, identity);
    glDrawArrays(GL_TRIANGLES, 0, 6);
}

static void drawSolidBox(
    const Mat4 &base, float cx, float cy, float cz,
    float sx, float sy, float sz, float r, float g, float b,
    GLint uModel, GLint uSolid, GLint uTint, GLint uSt
) {
    const float ax[3] = {base.m[0], base.m[1], base.m[2]};
    const float ay[3] = {base.m[4], base.m[5], base.m[6]};
    const float az[3] = {base.m[8], base.m[9], base.m[10]};
    const float tx = base.m[12] + ax[0] * cx + ay[0] * cy + az[0] * cz;
    const float ty = base.m[13] + ax[1] * cx + ay[1] * cy + az[1] * cz;
    const float tz = base.m[14] + ax[2] * cx + ay[2] * cy + az[2] * cz;

    Mat4 face{};
    // Front and back: the page's own width and height, offset along its normal.
    for (int side = 0; side < 2; ++side) {
        const float z = (side == 0 ? 0.5f : -0.5f) * sz;
        face.m[0] = ax[0] * sx; face.m[1] = ax[1] * sx; face.m[2] = ax[2] * sx;
        face.m[4] = ay[0] * sy; face.m[5] = ay[1] * sy; face.m[6] = ay[2] * sy;
        face.m[12] = tx + az[0] * z; face.m[13] = ty + az[1] * z; face.m[14] = tz + az[2] * z;
        face.m[15] = 1.0f;
        const float shade = side == 0 ? 1.0f : 0.46f;
        drawSolidFace(face, uModel, uSolid, uTint, uSt, r * shade, g * shade, b * shade);
    }
    // Top and bottom.
    for (int side = 0; side < 2; ++side) {
        const float y = (side == 0 ? 0.5f : -0.5f) * sy;
        face = Mat4{};
        face.m[0] = ax[0] * sx; face.m[1] = ax[1] * sx; face.m[2] = ax[2] * sx;
        face.m[4] = az[0] * sz; face.m[5] = az[1] * sz; face.m[6] = az[2] * sz;
        face.m[12] = tx + ay[0] * y; face.m[13] = ty + ay[1] * y; face.m[14] = tz + ay[2] * y;
        face.m[15] = 1.0f;
        const float shade = side == 0 ? 1.24f : 0.52f;
        drawSolidFace(face, uModel, uSolid, uTint, uSt, r * shade, g * shade, b * shade);
    }
    // Left and right.
    for (int side = 0; side < 2; ++side) {
        const float x = (side == 0 ? 0.5f : -0.5f) * sx;
        face = Mat4{};
        face.m[0] = az[0] * sz; face.m[1] = az[1] * sz; face.m[2] = az[2] * sz;
        face.m[4] = ay[0] * sy; face.m[5] = ay[1] * sy; face.m[6] = ay[2] * sy;
        face.m[12] = tx + ax[0] * x; face.m[13] = ty + ax[1] * x; face.m[14] = tz + ax[2] * x;
        face.m[15] = 1.0f;
        const float shade = 0.78f;
        drawSolidFace(face, uModel, uSolid, uTint, uSt, r * shade, g * shade, b * shade);
    }
}

/** Phase 11: the physical things the Room's pages stand in. */
static void drawRoomFurniture(const Mat4 &m, const char *kind, GLint uModel, GLint uSolid, GLint uTint, GLint uSt) {
    const float woodR = 0.085f + gPanelTint[0] * 0.45f;
    const float woodG = 0.075f + gPanelTint[1] * 0.45f;
    const float woodB = 0.060f + gPanelTint[2] * 0.45f;
    const std::string k(kind ? kind : "");
    if (k == "room-pinboard") {
        // A backing board, and a rail on each edge: the page is pinned to it, not floating on it.
        drawSolidBox(m, 0, 0, -0.055f, 1.06f, 1.04f, 0.08f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0, 0.515f, 0.015f, 1.08f, 0.030f, 0.06f, woodR * 1.25f, woodG * 1.25f, woodB * 1.25f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0, -0.515f, 0.015f, 1.08f, 0.030f, 0.06f, woodR * 0.75f, woodG * 0.75f, woodB * 0.75f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, -0.515f, 0, 0.015f, 0.030f, 1.04f, 0.06f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0.515f, 0, 0.015f, 0.030f, 1.04f, 0.06f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
    } else if (k == "room-tray") {
        drawSolidBox(m, 0, -0.54f, 0.02f, 1.05f, 0.035f, 0.20f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, -0.46f, -1.85f, 0, 0.030f, 3.45f, 0.10f, woodR * 0.8f, woodG * 0.8f, woodB * 0.8f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0.46f, -1.85f, 0, 0.030f, 3.45f, 0.10f, woodR * 0.8f, woodG * 0.8f, woodB * 0.8f, uModel, uSolid, uTint, uSt);
    } else if (k == "room-shelf") {
        drawSolidBox(m, 0, 0, -0.045f, 1.08f, 1.02f, 0.07f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, -0.49f, 0, 0.02f, 0.030f, 1.02f, 0.07f, woodR * 1.15f, woodG * 1.15f, woodB * 1.15f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0.49f, 0, 0.02f, 0.030f, 1.02f, 0.07f, woodR * 1.15f, woodG * 1.15f, woodB * 1.15f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0, 0.49f, 0.02f, 1.02f, 0.030f, 0.07f, woodR * 1.2f, woodG * 1.2f, woodB * 1.2f, uModel, uSolid, uTint, uSt);
    } else if (k == "room-bin") {
        // The bin stands on the floor rather than hanging in the air.
        drawSolidBox(m, 0, -1.16f, 0, 0.10f, 1.44f, 0.10f, woodR * 0.9f, woodG * 0.9f, woodB * 0.9f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0, -1.88f, 0, 0.55f, 0.06f, 0.32f, woodR, woodG, woodB, uModel, uSolid, uTint, uSt);
    } else if (k == "room-halo") {
        drawSolidBox(m, 0, -0.60f, 0, 0.040f, 0.20f, 0.08f, woodR * 0.8f, woodG * 0.8f, woodB * 0.8f, uModel, uSolid, uTint, uSt);
        drawSolidBox(m, 0, -0.86f, 0, 0.055f, 1.22f, 0.055f, woodR * 0.8f, woodG * 0.8f, woodB * 0.8f, uModel, uSolid, uTint, uSt);
    }
}

void drawPanels(const float *vp, const float *eye) {
    if (gPanelProgram == 0) {
        gPanelProgram = program(kPanelVertex, kPanelFragment, "panel");
        if (gPanelProgram == 0) {
            LOGE("panels: the page shader did not build; pages stay blank");
            return;
        }
    }
    std::lock_guard<std::mutex> lock(gPanelMutex);
    if (gPanels.empty()) return;
    const int total = (int) gPanels.size();
    GLuint quad = 0;
    static GLuint sQuad = 0;
    if (sQuad == 0) {
        const float corners[12] = {-0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f,
                                   -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f};
        glGenBuffers(1, &sQuad);
        glBindBuffer(GL_ARRAY_BUFFER, sQuad);
        glBufferData(GL_ARRAY_BUFFER, sizeof(corners), corners, GL_STATIC_DRAW);
    }
    quad = sQuad;
    glUseProgram(gPanelProgram);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glActiveTexture(GL_TEXTURE0);
    glUniform1i(glGetUniformLocation(gPanelProgram, "uPage"), 0);
    glBindBuffer(GL_ARRAY_BUFFER, quad);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 8, (const void *) 0);
    for (int i = 0; i < total; ++i) {
        Panel *panel = gPanels[i];
        // A panel the runtime composites is sampled by the compositor from its own swapchain; drawing
        // it here as well would put a second copy of the page in front of the user.
        if (!panel->visible || panel->layerOnly || panel->texture == 0) continue;
        const Mat4 model = panelModel(panel, i, total);
        const GLint uModel = glGetUniformLocation(gPanelProgram, "uModel");
        const GLint uSt = glGetUniformLocation(gPanelProgram, "uSt");
        const GLint uSolid = glGetUniformLocation(gPanelProgram, "uSolid");
        const GLint uTint = glGetUniformLocation(gPanelProgram, "uTint");
        const GLint uTexel = glGetUniformLocation(gPanelProgram, "uTexel");
        glUniformMatrix4fv(glGetUniformLocation(gPanelProgram, "uVP"), 1, GL_FALSE, vp);
        glUniform2f(uTexel, 1.0f / 1024.0f, 1.0f / 2048.0f);

        // Phase 5's contrast rule: an opaque matte behind every page, slightly larger than the page
        // and pushed back a centimetre. Text over passthrough is the reason -- a page whose backing
        // is the user's own room is readable for a minute and tiring for an hour.
        Mat4 back = model;
        const float zx = back.m[8], zy = back.m[9], zz = back.m[10];
        for (int k = 0; k < 3; ++k) {
            back.m[k] *= 1.035f;
            back.m[4 + k] *= 1.06f;
        }
        back.m[12] -= zx * 0.02f;
        back.m[13] -= zy * 0.02f;
        back.m[14] -= zz * 0.02f;
        glUniform1f(uSolid, 1.0f);
        glUniform3f(uTint, 0.052f, 0.055f, 0.062f);
        glUniformMatrix4fv(uModel, 1, GL_FALSE, back.m);
        glUniformMatrix4fv(uSt, 1, GL_FALSE, panel->stMatrix);
        glDrawArrays(GL_TRIANGLES, 0, 6);

        // Phase 9: the slab the page is the front of.
        drawSlabRim(back, uModel, uSolid, uTint);

        glUniform1f(uSolid, 0.0f);
        glUniformMatrix4fv(uModel, 1, GL_FALSE, model.m);
        glUniformMatrix4fv(uSt, 1, GL_FALSE, panel->stMatrix);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, panel->texture);
        glDrawArrays(GL_TRIANGLES, 0, 6);
    }

    // Phase 11: the furniture around the Room's pages. Drawn after the pages so its front rails
    // pass in front of the matte, and with depth test still on so a moved object takes its frame
    // with it and occludes correctly.
    glDisable(GL_CULL_FACE);
    const GLint fModel = glGetUniformLocation(gPanelProgram, "uModel");
    const GLint fSolid = glGetUniformLocation(gPanelProgram, "uSolid");
    const GLint fTint = glGetUniformLocation(gPanelProgram, "uTint");
    const GLint fSt = glGetUniformLocation(gPanelProgram, "uSt");
    for (int i = 0; i < total; ++i) {
        Panel *panel = gPanels[i];
        if (!panel->visible) continue;
        const std::string key = panel->key;
        if (key != "room-pinboard" && key != "room-tray" && key != "room-shelf" &&
            key != "room-bin" && key != "room-halo") continue;
        drawRoomFurniture(panelModel(panel, i, total), panel->key.c_str(),
                          fModel, fSolid, fTint, fSt);
    }
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    glDisableVertexAttribArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glDisable(GL_BLEND);
}

/** Phase 5: the physical size the legibility maths asked for, in metres. */
void setPanelSize(const char *key, float width, float height) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) {
            panel->widthM = width;
            panel->heightM = height;
        }
    }
}

/** Phase 6: the user's own place for a panel, or (`custom` false) the arc's. */
void setPanelTransform(const char *key, float x, float y, float z, float yaw, bool custom) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) {
            panel->custom = custom;
            panel->centreX = x;
            panel->centreY = y;
            panel->centreZ = z;
            panel->customYaw = yaw;
        }
    }
}

void setSeated(bool seated) {
    gSeated.store(seated);
}

void setRoomFrame(float x, float y, float z, float yaw, bool valid) {
    std::lock_guard<std::mutex> lock(gRoomMutex);
    gRoom.valid = valid;
    gRoom.x = x;
    gRoom.y = y;
    gRoom.z = z;
    gRoom.yaw = yaw;
}

void setPassthroughActive(bool active) {
    gPassthroughActive.store(active);
}

bool passthroughActive() {
    return gPassthroughActive.load();
}

bool panelVisibleByKey(const char *key) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) return panel->visible;
    }
    return false;
}

void setCarouselAngle(float radians) {
    gCarouselAngle.store(radians);
}

float carouselAngle() {
    return gCarouselAngle.load();
}

/**
 * Hangs a panel under another one. Prism Writer's keyboard is the reason: it is an object belonging
 * to the page being typed into, not a sixth slot in the arc.
 */
void setPanelAnchor(const char *key, const char *anchorKey) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) {
            panel->anchorKey = anchorKey ? anchorKey : "";
        }
    }
}

// ── The remote screen ───────────────────────────────────────────────────────────────────────────

void setRemoteActive(bool active) {
    std::lock_guard<std::mutex> lock(gRemoteMutex);
    gRemote.active = active;
}

bool remoteActive() {
    std::lock_guard<std::mutex> lock(gRemoteMutex);
    return gRemote.active;
}

void enqueueRemoteFrame(JNIEnv *env, jbyteArray rgba, jint width, jint height) {
    if (env == nullptr || rgba == nullptr || width <= 0 || height <= 0) return;
    const jsize size = env->GetArrayLength(rgba);
    if (size < width * height * 4) return;
    std::vector<unsigned char> copy((size_t) size);
    env->GetByteArrayRegion(rgba, 0, size, reinterpret_cast<jbyte *>(copy.data()));
    std::lock_guard<std::mutex> lock(gRemoteMutex);
    gRemote.pixels.swap(copy);
    gRemote.pendingWidth = width;
    gRemote.pendingHeight = height;
    gRemote.pending = true;
}

void clearRemote() {
    std::lock_guard<std::mutex> lock(gRemoteMutex);
    gRemote.pending = false;
    gRemote.pixels.clear();
    gRemote.width = 0;
    gRemote.height = 0;
    if (gRemote.texture != 0) {
        glDeleteTextures(1, &gRemote.texture);
        gRemote.texture = 0;
    }
}

/**
 * Render thread: the far device's screen, as a large surface in front of the user.
 *
 * Each eye draws the same surface through its own view-projection, so the screen is one plane at a
 * fixed distance rather than two copies pasted side by side: the parallax is the headset's, and the
 * surface stops moving with the head when the head moves, which is what makes it read as an object
 * in the world instead of a texture glued to the eye.
 */
void drawRemote(const float *vp) {
    if (vp == nullptr) return;
    std::lock_guard<std::mutex> lock(gRemoteMutex);
    if (!gRemote.active) return;
    if (gRemote.pending && !gRemote.pixels.empty()) {
        if (gRemote.texture == 0) {
            glGenTextures(1, &gRemote.texture);
        }
        glBindTexture(GL_TEXTURE_2D, gRemote.texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, gRemote.pendingWidth, gRemote.pendingHeight, 0, GL_RGBA,
                     GL_UNSIGNED_BYTE, gRemote.pixels.data());
        gRemote.width = gRemote.pendingWidth;
        gRemote.height = gRemote.pendingHeight;
        gRemote.pending = false;
        gRemote.pixels.clear();
    }
    if (gRemote.texture == 0 || gRemote.width <= 0 || gRemote.height <= 0) return;

    if (gRemoteProgram == 0) {
        gRemoteProgram = program(kRemoteVertex, kRemoteFragment, "remote");
        gRemoteVP = glGetUniformLocation(gRemoteProgram, "uVP");
        gRemoteModel = glGetUniformLocation(gRemoteProgram, "uModel");
        if (gRemoteProgram == 0) return;
    }
    if (gRemoteQuad == 0) {
        const float corners[12] = {-0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f,
                                   -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f};
        glGenBuffers(1, &gRemoteQuad);
        glBindBuffer(GL_ARRAY_BUFFER, gRemoteQuad);
        glBufferData(GL_ARRAY_BUFFER, sizeof(corners), corners, GL_STATIC_DRAW);
    }

    // Two metres away, and as large as both the horizontal and the vertical field of view allow.
    // 52 and 48 degrees are half-angles, so the result is a ~104x96 degree window with a little
    // margin at the edges of a Quest's optics rather than black bands at the sides.
    const float distance = 2.0f;
    const float pi = 3.14159265f;
    const float maxWidth = 2.0f * distance * std::tan(52.0f * pi / 180.0f);
    const float maxHeight = 2.0f * distance * std::tan(48.0f * pi / 180.0f);
    const float aspect = (float) gRemote.width / (float) gRemote.height;
    float width = maxWidth;
    float height = width / aspect;
    if (height > maxHeight) {
        height = maxHeight;
        width = height * aspect;
    }

    Mat4 model{};
    model.m[0] = width;
    model.m[5] = height;
    model.m[10] = height;
    model.m[12] = 0.0f;
    model.m[13] = 0.0f;
    model.m[14] = -distance;
    model.m[15] = 1.0f;

    glUseProgram(gRemoteProgram);
    glDisable(GL_BLEND);
    glDisable(GL_DEPTH_TEST);
    glUniformMatrix4fv(gRemoteVP, 1, GL_FALSE, vp);
    glUniformMatrix4fv(gRemoteModel, 1, GL_FALSE, model.m);
    glActiveTexture(GL_TEXTURE0);
    glUniform1i(glGetUniformLocation(gRemoteProgram, "uScreen"), 0);
    glBindTexture(GL_TEXTURE_2D, gRemote.texture);
    glBindBuffer(GL_ARRAY_BUFFER, gRemoteQuad);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 8, (const void *) 0);
    glDrawArrays(GL_TRIANGLES, 0, 6);
    glDisableVertexAttribArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindTexture(GL_TEXTURE_2D, 0);
    glUseProgram(0);
    glEnable(GL_DEPTH_TEST);
}

void setPanelLayer(const char *key, bool layer) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) panel->layerOnly = layer;
    }
}

bool isPanelLayer(const char *key) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) return panel->layerOnly;
    }
    return false;
}

int panelCount() {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    return (int) gPanels.size();
}

bool panelPlacement(int order, Placement *out) {
    if (out == nullptr) return false;
    std::lock_guard<std::mutex> lock(gPanelMutex);
    const int total = (int) gPanels.size();
    if (order < 0 || order >= total) return false;
    Panel *panel = gPanels[order];
    const Mat4 model = panelModel(panel, order, total);
    // panelModel is a yaw rotation scaled by width and height, with the centre in the translation
    // column, so the placement is read off it rather than recomputed: one layout, two consumers.
    const float width = std::sqrt(model.m[0] * model.m[0] + model.m[1] * model.m[1] + model.m[2] * model.m[2]);
    const float height = std::sqrt(model.m[4] * model.m[4] + model.m[5] * model.m[5] + model.m[6] * model.m[6]);
    out->centre[0] = model.m[12];
    out->centre[1] = model.m[13];
    out->centre[2] = model.m[14];
    // A tilted panel (the Writer keyboard) is not a yaw any more, so the orientation is read from
    // the matrix's own basis rather than reconstructed from one angle.
    orientationFromModel(model, out->orientation);
    out->width = width;
    out->height = height;
    return true;
}

int panelOrder(const char *key) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (size_t i = 0; i < gPanels.size(); ++i) {
        if (gPanels[i]->key == (key ? key : "")) return (int) i;
    }
    return -1;
}

bool panelPlacementByKey(const char *key, Placement *out) {
    const int order = panelOrder(key);
    if (order < 0) return false;
    return panelPlacement(order, out);
}

int hitTestPanel(const float *origin, const float *direction, float *uv, float *distance) {
    if (origin == nullptr || direction == nullptr) return -1;
    std::lock_guard<std::mutex> lock(gPanelMutex);
    const int total = (int) gPanels.size();
    int best = -1;
    float bestT = 0.0f;
    for (int i = 0; i < total; ++i) {
        Panel *panel = gPanels[i];
        if (!panel->visible) continue;
        const Mat4 model = panelModel(panel, i, total);
        // The panel's own axes, straight from its model matrix: column 0 is its width axis, column 1
        // its height axis, column 2 the direction it faces, column 3 where it is.
        const float ex[3] = {model.m[0], model.m[1], model.m[2]};
        const float ey[3] = {model.m[4], model.m[5], model.m[6]};
        const float ez[3] = {model.m[8], model.m[9], model.m[10]};
        const float c[3] = {model.m[12], model.m[13], model.m[14]};
        const float denom = direction[0] * ez[0] + direction[1] * ez[1] + direction[2] * ez[2];
        if (std::fabs(denom) < 1e-6f) continue;
        const float t = ((c[0] - origin[0]) * ez[0] + (c[1] - origin[1]) * ez[1] +
                         (c[2] - origin[2]) * ez[2]) / denom;
        // Behind the controller, or through the back of the panel: not a hit. A ray that comes from
        // behind a page is somebody pointing at the back of a window, and pages are not two-sided.
        if (t <= 0.02f) continue;
        if (denom > 0.0f) continue;
        const float p[3] = {origin[0] + direction[0] * t, origin[1] + direction[1] * t,
                            origin[2] + direction[2] * t};
        const float dx = p[0] - c[0], dy = p[1] - c[1], dz = p[2] - c[2];
        const float exLen2 = ex[0] * ex[0] + ex[1] * ex[1] + ex[2] * ex[2];
        const float eyLen2 = ey[0] * ey[0] + ey[1] * ey[1] + ey[2] * ey[2];
        if (exLen2 < 1e-9f || eyLen2 < 1e-9f) continue;
        const float lx = (dx * ex[0] + dy * ex[1] + dz * ex[2]) / exLen2;
        const float ly = (dx * ey[0] + dy * ey[1] + dz * ey[2]) / eyLen2;
        if (std::fabs(lx) > 0.5f || std::fabs(ly) > 0.5f) continue;
        if (best < 0 || t < bestT) {
            best = i;
            bestT = t;
            if (uv != nullptr) {
                uv[0] = lx + 0.5f;
                uv[1] = 0.5f - ly;  // image space: y grows down the page
            }
        }
    }
    if (best >= 0 && distance != nullptr) *distance = bestT;
    return best;
}

/**
 * The panel nearest a POINT rather than a ray.
 *
 * A fingertip is a position, not a direction: casting a ray from it needs an orientation the joints
 * do not give for every finger, and a wrong direction is a key press on the wrong panel. This is the
 * question typing actually asks — "is this fingertip in front of a page, and where?" — and it is
 * answered in the panel's own space, so it works for the tilted Writer keyboard as well as for pages.
 *
 * [distance] is metres along the panel's normal, positive on the user's side. [uv] is the point in
 * the panel's 0..1 space, y down.
 */
int nearestPanel(const float *point, float *uv, float *distance) {
    if (point == nullptr) return -1;
    std::lock_guard<std::mutex> lock(gPanelMutex);
    const int total = (int) gPanels.size();
    int best = -1;
    float bestDepth = 1e9f;
    for (int i = 0; i < total; ++i) {
        Panel *panel = gPanels[i];
        if (!panel->visible) continue;
        const Mat4 model = panelModel(panel, i, total);
        const float ex[3] = {model.m[0], model.m[1], model.m[2]};
        const float ey[3] = {model.m[4], model.m[5], model.m[6]};
        const float ez[3] = {model.m[8], model.m[9], model.m[10]};
        const float c[3] = {model.m[12], model.m[13], model.m[14]};
        const float exLen2 = ex[0] * ex[0] + ex[1] * ex[1] + ex[2] * ex[2];
        const float eyLen2 = ey[0] * ey[0] + ey[1] * ey[1] + ey[2] * ey[2];
        const float ezLen = std::sqrt(ez[0] * ez[0] + ez[1] * ez[1] + ez[2] * ez[2]);
        if (exLen2 < 1e-9f || eyLen2 < 1e-9f || ezLen < 1e-6f) continue;

        const float dx = point[0] - c[0], dy = point[1] - c[1], dz = point[2] - c[2];
        const float depth = (dx * ez[0] + dy * ez[1] + dz * ez[2]) / ezLen;
        // A little slack around the edge: a fingertip on the very last millimetre of a key still
        // belongs to the keyboard, and half a centimetre of overshoot is not another panel.
        const float lx = (dx * ex[0] + dy * ex[1] + dz * ex[2]) / exLen2;
        const float ly = (dx * ey[0] + dy * ey[1] + dz * ey[2]) / eyLen2;
        if (std::fabs(lx) > 0.54f || std::fabs(ly) > 0.54f) continue;
        if (std::fabs(depth) < std::fabs(bestDepth)) {
            bestDepth = depth;
            best = i;
            if (uv != nullptr) {
                uv[0] = lx + 0.5f;
                uv[1] = 0.5f - ly;
            }
        }
    }
    if (best >= 0 && distance != nullptr) *distance = bestDepth;
    return best;
}

void pumpPanelRequests() {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    bool made = false;
    for (Panel *panel : gPanels) {
        if (panel->pending && panel->texture == 0) {
            makePanelTexture(panel);
            made = true;
        }
    }
    if (made) gPanelCv.notify_all();
}

int reservePanel(const char *key) {
    std::unique_lock<std::mutex> lock(gPanelMutex);
    Panel *panel = nullptr;
    for (Panel *existing : gPanels) {
        if (existing->key == (key ? key : "")) panel = existing;
    }
    if (!panel) {
        panel = new Panel();
        panel->key = key ? key : "";
        panel->pending = true;
        gPanels.push_back(panel);
    }
    if (panel->texture != 0) return (int) panel->texture;
    // Short on purpose: the caller is the UI thread, and the caller's own retry is what waits for the
    // session to come up. 600 ms is many frames of a running loop (the texture is made on the very
    // next one) and short enough that three panels opened in onCreate cannot add up to an ANR.
    gPanelCv.wait_for(lock, std::chrono::milliseconds(600), [panel] { return panel->texture != 0; });
    return (int) panel->texture;
}

void notifyPanelFrame(const char *key) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) panel->update = true;
    }
}

void attachPanel(JNIEnv *env, const char *key, jobject surfaceTexture, float aspect) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key != (key ? key : "")) continue;
        panel->surfaceTexture = surfaceTexture ? env->NewGlobalRef(surfaceTexture) : nullptr;
        panel->aspect = aspect;
        panel->update = surfaceTexture != nullptr;
        return;
    }
    LOGW("attachPanel: no panel reserved for %s", key ? key : "");
}

void setPanelVisible(const char *key, bool visible) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->key == (key ? key : "")) panel->visible = visible;
    }
}

void releasePanel(JNIEnv *env, const char *key) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (size_t i = 0; i < gPanels.size(); ++i) {
        Panel *panel = gPanels[i];
        if (panel->key != (key ? key : "")) continue;
        if (panel->surfaceTexture) env->DeleteGlobalRef(panel->surfaceTexture);
        gPanels.erase(gPanels.begin() + (long) i);
        delete panel;
        return;
    }
}

void clearPanels(JNIEnv *env) {
    std::lock_guard<std::mutex> lock(gPanelMutex);
    for (Panel *panel : gPanels) {
        if (panel->surfaceTexture) env->DeleteGlobalRef(panel->surfaceTexture);
        delete panel;
    }
    gPanels.clear();
    gRenderThreadAlive.store(false);
}

bool hasWorld() {
    return gCity.ready;
}

}  // namespace prismworld

// ── JNI: the calls VrWorld.kt makes ────────────────────────────────────────────────────────────
//
// All of them copy and return, except reservePanel, which waits for the render thread to make a
// texture name (the UI thread needs that name to build the SurfaceTexture before it can create the
// panel's VirtualDisplay).

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeCity(
        JNIEnv *env, jclass, jfloatArray vertices, jintArray indices, jintArray lodFlat,
        jintArray lodCount, jfloatArray matA, jfloatArray matB, jobjectArray ptxSets, jfloatArray envArray) {
    prismworld::Env e{};
    e.sunDir[0] = 0.3f;
    e.sunDir[1] = 0.85f;
    e.sunDir[2] = 0.42f;
    e.sunGain = 3.2f;
    e.skyGain = 1.0f;
    if (envArray && env->GetArrayLength(envArray) >= 5) {
        jfloat v[5] = {0, 0, 0, 0, 0};
        env->GetFloatArrayRegion(envArray, 0, 5, v);
        e.sunDir[0] = v[0];
        e.sunDir[1] = v[1];
        e.sunDir[2] = v[2];
        e.sunGain = v[3];
        e.skyGain = v[4];
    }
    prismworld::enqueueCity(env, vertices, indices, lodFlat, lodCount, matA, matB, ptxSets, e);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeCityReset(JNIEnv *, jclass) {
    prismworld::enqueueCityReset();
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeChunk(
        JNIEnv *env, jclass, jint cx, jint cy, jfloatArray ground, jintArray groundIndices,
        jfloatArray instances, jintArray ranges) {
    prismworld::enqueueChunk(env, cx, cy, ground, groundIndices, instances, ranges);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeAvatar(
        JNIEnv *env, jclass, jfloatArray positions, jfloatArray normals, jfloatArray uvs,
        jintArray indices, jbyteArray albedo, jint width, jint height) {
    prismworld::enqueueAvatar(env, positions, normals, uvs, indices, albedo, width, height);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativeAvatarPlace(JNIEnv *, jclass, jfloat x, jfloat y, jfloat z, jfloat yaw) {
    prismworld::setAvatarPlace(x, y, z, yaw);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelReserve(JNIEnv *env, jclass, jstring key) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    const int texture = prismworld::reservePanel(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(key, chars);
    return texture;
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelFrame(JNIEnv *env, jclass, jstring key) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::notifyPanelFrame(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(key, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelAttach(
        JNIEnv *env, jclass, jstring key, jobject texture, jfloat aspect) {
    if (!texture) return;
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::attachPanel(env, chars ? chars : "", texture, aspect);
    if (chars) env->ReleaseStringUTFChars(key, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelVisible(JNIEnv *env, jclass, jstring key, jboolean visible) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::setPanelVisible(chars ? chars : "", visible == JNI_TRUE);
    if (chars) env->ReleaseStringUTFChars(key, chars);
}

extern "C" JNIEXPORT void JNICALL
Java_com_prism_launcher_vr_VrWorld_nativePanelRelease(JNIEnv *env, jclass, jstring key) {
    const char *chars = key ? env->GetStringUTFChars(key, nullptr) : nullptr;
    prismworld::releasePanel(env, chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(key, chars);
}
