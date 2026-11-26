// ── PRISM VR: the world the XR loop draws ─────────────────────────────────────────────────────────
//
// VR_IMPLEMENTATION.md, Phase 2's city and Phase 3's panels. prism_xr.cpp owns the session, the
// swapchains and the frame loop; this file owns what is inside the frame: Aether's city, Aether
// herself, and Prism's pages on panels. It is the same split the desktop has between its runtime and
// its scene.
//
// The split matters because of threads. Everything here is asked for on the UI (or a worker) thread
// and drawn on the render thread, so the entry points below *queue* work: `prismworld::enqueue*`
// copies what it needs and returns, and `prismworld::prepare` (render thread, once a frame) does the
// GL calls. The one exception is a panel's texture name, which the UI thread has to know before it
// can build a SurfaceTexture, so that one call blocks for the render thread to make the texture.

#pragma once

#include <jni.h>

namespace prismworld {

/// Aether's city and her avatar, from `3dmodels/city` and `3dmodels/aether_scan` in the APK.
struct Env {
    float sunDir[3];
    float sunGain;
    float skyGain;
};

/// Queues the module library and its materials. Bytes are copied; the arrays are not kept.
void enqueueCity(JNIEnv *env, jfloatArray vertices, jintArray indices, jintArray lodFlat, jintArray lodCount,
                 jfloatArray matA, jfloatArray matB, jobjectArray ptxSets, const Env &e);

/// Queues one chunk of CityGen geometry, already sorted into (module, level) draw ranges.
void enqueueChunk(JNIEnv *env, jint cx, jint cy, jfloatArray ground, jintArray groundIndices,
                  jfloatArray instances, jintArray ranges);

/// Drops every chunk (a new city, or her walking to another seed).
void enqueueCityReset();

/// Queues Aether's scan: positions, normals, uvs, indices, and her skin as RGBA bytes.
void enqueueAvatar(JNIEnv *env, jfloatArray positions, jfloatArray normals, jfloatArray uvs,
                   jintArray indices, jbyteArray albedo, jint width, jint height);

/// Where she stands, in city space (metres, y up, facing +z).
void setAvatarPlace(float x, float y, float z, float yaw);

/// Render thread, once a frame, before drawing: uploads whatever was queued.
void prepare(JNIEnv *env);

/// Render thread: the sky behind everything, as a dome centred on [eye].
void drawSky(const float *vp, const float *eye);

/// Render thread: the city and her. False while nothing has been uploaded yet, so the loop knows to
/// keep drawing its placeholder instead of an empty sky.
bool hasWorld();

/// Render thread: the city and her.
void drawWorld(const float *vp, const float *eye);

/// Render thread: Prism's pages, as panels in front of the user.
void drawPanels(const float *vp, const float *eye);

/// Phase 9: how thick a panel is and what colour its rim is, from the theme's surface role.
/// Metres and linear RGB; safe to call from any thread, and applied from the next frame.
void setPanelMaterial(float thicknessM, float tintR, float tintG, float tintB);

// ── Panels ───────────────────────────────────────────────────────────────────────────────────────
//
// The page is a real Prism page in a `Presentation` on a VirtualDisplay whose surface is a
// SurfaceTexture over this texture name: the view hierarchy lays out, scrolls and animates exactly as
// it does in the pager, and the renderer samples the result (Phase 3's fallback path, and the one
// every OpenXR-on-Android runtime offers).

/// Render thread: makes the texture names the UI thread is waiting for. Called from `prepare`.
void pumpPanelRequests();

/// Blocks the calling (UI) thread until the render thread has made the texture; 0 if none was made
/// (the session is not running, or the loop is paused).
int reservePanel(const char *key);

/// The page drew a frame: latch it on the next `prepare`. Called from the UI thread.
void notifyPanelFrame(const char *key);

/// UI thread: hands over the SurfaceTexture drawing into that texture, and its aspect.
void attachPanel(JNIEnv *env, const char *key, jobject surfaceTexture, float aspect);

void setPanelVisible(const char *key, bool visible);

/// Whether a panel is on screen, by key. The compositor submits quad layers of its own, so it has to
/// ask the same question the eye-buffer path asks: a minimised window must not be composited either.
bool panelVisibleByKey(const char *key);

/// Phase 7: the arc's height for a seated user (the renderer keeps the two numbers).
void setSeated(bool seated);

// ── Phase 8: the real room ──────────────────────────────────────────────────────────────────────
//
// When passthrough is on, the eye buffer is a transparent layer over the cameras: the sky, the city
// and her avatar must not be drawn, because drawing them paints over the room the user is in.

void setPassthroughActive(bool active);
bool passthroughActive();

/// Phase 8: the room's frame — where the user's desk or wall is, in stage space. Every panel is then
/// placed in that frame rather than in the stage's, so the arrangement returns to the same real place
/// after a restart. [valid] false is the identity: Phase 6's placement, exactly as before.
void setRoomFrame(float x, float y, float z, float yaw, bool valid);

void releasePanel(JNIEnv *env, const char *key);

/// Drops every panel (the activity is going away).
void clearPanels(JNIEnv *env);

// ── The compositor's own path, and what points at a panel ───────────────────────────────────────
//
// A panel is in one of two states. Through a SurfaceTexture it is drawn by this file into the eye
// buffer (the fallback every runtime offers). Through an Android surface swapchain the runtime's
// compositor samples it directly and Prism must NOT draw it again -- that is `setPanelLayer`, and it
// is what makes Phase 3's sharpest path possible without the panel appearing twice.

/// Phase 5: the physical size legibility chose for a panel, in metres. Zero clears it.
void setPanelSize(const char *key, float width, float height);

/// Hangs a panel under another one (Prism Writer's keyboard under the page it types into).
void setPanelAnchor(const char *key, const char *anchorKey);

// ── Phase 6: the spatial window manager ─────────────────────────────────────────────────────────
//
// A page is a window in space. Until the user touches it, where it sits is the arc's decision; once
// they have moved or resized it, that is their decision and it is what [custom] records. The
// placement feeds drawing, hit testing, the compositor's placement and the fingertip search alike,
// because all four read the same model matrix.

/// Places a panel itself: centre in metres, a yaw in radians, and whether it is the user's place at
/// all (false hands it back to the arc).
void setPanelTransform(const char *key, float x, float y, float z, float yaw, bool custom);

/// The carousel's rotation, radians, added to every page's arc angle: the phone's pager, around the
/// user, with the slots' order unchanged.
void setCarouselAngle(float radians);
float carouselAngle();

/// UI thread: the panel is composited by the runtime, so the eye buffer must leave it alone.
void setPanelLayer(const char *key, bool layer);

/// True when that panel is composited by the runtime (drawPanels skips it).
bool isPanelLayer(const char *key);

/// Where a panel is in space: centre metres, orientation as a quaternion, and its size in metres.
/// False when there is no such panel. Render or UI thread; both are safe.
struct Placement {
    float centre[3];
    float orientation[4];  // x, y, z, w
    float width;
    float height;
};
bool panelPlacement(int order, Placement *out);

/// Any thread: the first panel a ray hits. Returns its creation order (left to right), or -1.
/// [uv] is the hit in the panel's own 0..1 space, [distance] metres from the ray's origin.
int hitTestPanel(const float *origin, const float *direction, float *uv, float *distance);

/// The panel nearest a point in space (a fingertip), and where on it. -1 when none is close
/// enough. [distance] is metres along the panel's normal, positive on the user's side.
int nearestPanel(const float *point, float *uv, float *distance);

/// How many panels exist, in creation order. Kotlin's order and this one are the same list.
int panelCount();

/// The same placement, asked for by the key Kotlin knows the panel by.
bool panelPlacementByKey(const char *key, Placement *out);

/// A panel's creation order, or -1.
int panelOrder(const char *key);

// ── The remote screen ───────────────────────────────────────────────────────────────────────────
//
// A stereoscopic wireless display's far screen: one large surface in front of the user, drawn per eye
// with the headset's own projection, and the only thing in the frame while it is up.

void setRemoteActive(bool active);
bool remoteActive();

/// UI thread: queues one decoded frame (RGBA, width*height*4 bytes). Copied, never kept.
void enqueueRemoteFrame(JNIEnv *env, jbyteArray rgba, jint width, jint height);

/// Render thread: uploads the newest queued frame and draws it.
void drawRemote(const float *vp);

/// Drops the frame and its texture (the stream ended).
void clearRemote();

}  // namespace prismworld
