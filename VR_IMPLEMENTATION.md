# Prism VR — Implementation Plan

Prism on standalone headsets: Meta Quest (Horizon OS), Android XR devices, Pico, HTC Vive Focus / XR Elite and other OpenXR-on-Android headsets. They all run Android, so Prism VR is the Android launcher plus a spatial layer, not a rewrite.

This plan is in phases, like the desktop port. Each phase says what it builds on (the real files in this repository), what it adds, and how to know it is done. Parts A and B build the platform and the skeuomorphic shell. Part C brings every existing feature across, domain by domain. Part D turns ordinary mobile apps into VR apps. Part E is the long horizon after release: a planet-scale mesh universe in the spirit of the OASIS, and full-body tracking from a phone or from controllers strapped to the legs.

> **How the inventory was built.** Every source file in `app/`, `core/` and `desktop/` was swept: 2,477 files, of which about 515,000 lines are Prism's own and the rest vendored engines (llama.cpp/ggml, stable-diffusion, whisper, RandomX, Vulkan/OpenCL headers). Each file's declarations and doc comments were read, which covers every feature and subsystem, but not every line of every file. Where a phase depends on a detail inside a file, it says so and names the file to read first.

---

## Design direction

### The thesis

Most VR interfaces are flat 2D panels floating in a void. That is the "pretending" problem: the panels behave like nothing in the real world, so they never feel like they belong there. Prism VR's built-in default is **skeuomorphic**: interface elements are objects with thickness, material, weight, sound and a place in the room. Users can still pick any theme (xOS, Aurora, Fusion, their own); a flat theme turns into clean floating slates, and nothing is lost.

Skeuomorphism in VR means *physically plausible*, not *ornamental*:

| Do | Don't |
|---|---|
| Give surfaces real depth: a card is 4 mm thick, a button depresses 2 mm, and a drawer slides. | Put wood grain or leather *behind text*. Text sits on matte, even surfaces. |
| Light everything from the room (passthrough estimate or the environment), with soft contact shadows. | Fake glossy highlights that do not move when the head moves. |
| Give each object a sound when touched, dropped or opened (synthesised, like `PaperAudio`). | Add sounds to things you only look at. |
| Map each Prism concept to a real object: drives are drives, the wallet is a wallet, chess is a board. | Make everything a literal object. A settings list is still a list, just on a physical clipboard. |
| Anchor things to real surfaces (desk, wall) in mixed reality. | Lock UI to the head. Only toasts and the hand menu follow you. |

### Two layers

1. **The Room** is the skeuomorphic shell: launcher-level objects such as the desk, the shelf, the pinboard, the bin, the hand menu, notifications that arrive like letters, and drives you can pick up. This layer is new.
2. **The Panels** are every existing Prism page, rendered by the existing Android code onto a physical slate (default theme) or a flat pane (flat themes). This is how the whole feature set arrives on day one without rewriting 220,000 lines of views.

Over time, features that gain from it get **native 3D forms** (Part C): the chess board, the PaperWar tabletop, the protein you can hold, the arcade cabinets, Aether standing in the room, and the drive cabinet. Everything else stays a panel, a good panel.

### Mixed reality first

"Based on reality" points at passthrough. The default environment is the user's own room: Prism's desk snaps to their real desk and its pinboard to a real wall. A fully virtual room is part of the theme, and the built-in one is a calm workshop, for users who want to be elsewhere.

### Comfort rules (non-negotiable, enforced in code)

- Panels default to **1.2 m** away; the usable range is **0.5–3 m**. Reading text is never closer than 0.5 m.
- Text is never smaller than **~1.3° of visual angle** for body copy. Panels choose their dp-per-metre density from distance, never from a fixed pixel size.
- **No head-locked content** except transient toasts and the wrist menu.
- **No artificial locomotion by default.** The world comes to you: summon a panel, rotate the carousel.
- **Frame budget** is the display refresh rate (72/90/120 Hz). A panel that misses it drops to a lower update rate, but head tracking never drops.
- **Seated, standing and one-hand modes** are first-class, chosen at setup.

### Input

Hands (pinch to select, poke to press), controllers (a ray with a trigger), gaze-and-pinch where the runtime offers it (Android XR), physical Bluetooth keyboards (shown through passthrough), and Prism Writer as a keyboard object for poke typing. Every existing long-press menu becomes a pinch-and-hold or grip action. Dictation (`VoiceInputController`) is on every text field.

---

## Part A — Platform

### Phase 1 — Targets, build flavor and manifest

**Goal:** a `vr` build of the Android app that installs on a headset and shows the existing launcher as a 2D panel. No XR yet.

**Builds on:** `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, [LauncherActivity.kt](app/src/main/java/com/prism/launcher/LauncherActivity.kt).

**Work:**
- ✅ Add a `form` flavor dimension with `phone` (today's app, unchanged) and `vr`. VR-only code goes in `app/src/vr/`, so it reuses all of `app/src/main` and `:core` with no copy.
  - Done in `app/build.gradle.kts`. The `phone` flavor is intentionally empty; `app/src/vr/` is wired for the manifest now and for `java/` and `cpp/` as the later phases add them. The APK guards that matched `packageDebug`/`packageRelease` by name now match by pattern, since the task names became `packagePhoneDebug`/`packageVrDebug`.
- ✅ In the VR manifest, declare the OpenXR loader (`org.khronos.openxr.OPENXR_RUNTIME_BROKER` query) and the immersive intent categories: `org.khronos.openxr.intent.category.IMMERSIVE_HMD`, Meta's `com.oculus.intent.category.VR`, and Android XR's `android.software.xr.api.openxr` feature. Also declare `android.hardware.vr.headtracking` (required=false so one APK can still run on phones), hand-tracking permissions, and passthrough/scene permissions per runtime.
  - Done in `app/src/vr/AndroidManifest.xml`: broker providers plus both broker permissions and the two runtime-service intents, `headtracking`/`xr.api.openxr`/hand-tracking/GLES 3.2 features, and the Android XR and Meta hand-tracking and scene/anchor permissions.
  - One deliberate difference: the two **immersive categories sit on an `activity-alias` that is disabled by default** (`-Pprism.vr.immersive=true` turns it on). Meta's own manifest documentation says an activity declaring `com.oculus.intent.category.VR` is launched *immersive rather than as a panel*, so declaring them on the launcher today would replace this phase's 2D panel with a black screen. Phase 2 enables the alias once `VrActivity` can present a frame.
- ✅ Strip what a headset cannot use from the `vr` manifest: telephony roles (`PrismInCallService`), SMS receivers (`SmsRelayReceiver`), call recording (`CallRecordingAccess`), and the home-screen role where the runtime forbids replacing its launcher.
  - Done with `tools:node="remove"` on the three components and on the launcher's `HOME` intent-filter, which is re-declared as a plain `LAUNCHER` entry. Verified in the merged manifest: all four are absent, and every other Prism component survives.
- 🟡 A device matrix in CI: Quest 3/3S, an Android XR device, Pico 4 Ultra, and a phone (to prove the `phone` flavor is untouched).
  - `.github/workflows/vr-devices.yml` exists: a `manifests` job that merges both flavors' manifests and asserts the vr side is spatial and the phone side untouched, plus one device job per headset (Quest 3, Quest 3S, Android XR, Pico 4 Ultra) and a phone control job, each installing and launching the APK and failing on a crash.
  - The **Quest 3S row has now run against real hardware** (`panther`, Android 14 / SDK 34, 3664×1920), by hand but step for step: install, launch, crash scan and foreground check all pass. Doing it caught two bugs the job would have shipped with, both fixed: Horizon OS never prints a display-wide `mResumedActivity` (it reports `topResumedActivity` per task), so the foreground assertion failed on a Quest with Prism plainly running; and `logcat`'s threadtime format is `MM-DD HH:mm:ss.mmm PID TID L TAG: msg`, so filtering on the pid in column 2 compared the timestamp instead and the crash scan could never fail. It now filters column 3, and was checked against a live 421-line Prism buffer.
  - **Still not proven:** the repository had no CI at all before this file, and the remaining rows need self-hosted runners, one per physical device, labelled `quest3`/`android-xr`/`pico4ultra`/`phone`. No Quest 3, Android XR device, Pico 4 Ultra or phone was attached, so only the Quest 3S row has ever executed.
  - Re-checked when Phase 2 was built: the Quest 3S had dropped off adb again (`adb connect` is refused and `adb devices` lists nothing) and the phone on the network refuses port 36491, so **no row could be re-run** and no fresh build of either APK could be installed. The `manifests` job's assertions were re-run locally against the post-Phase-2 merged output instead, and still pass (the XR categories and permissions are present on the new `VrActivity`, all four phone-only components are still stripped, and the `phone` merged manifest is still byte-identical at `604c5380a598635d7e36243472a11a45`).

**Done when:** `assembleVrDebug` installs on a Quest and the launcher appears as a standard 2D Android panel. `assemblePhoneDebug` is byte-for-byte the current app.

- ✅ `assembleVrDebug` builds: `BUILD SUCCESSFUL in 1h 18m`, `app/build/outputs/apk/vr/debug/app-vr-debug.apk` (360 MB, arm64). The **packaged** manifest carries the OpenXR permissions, `IMMERSIVE_HMD`/`com.oculus.intent.category.VR`, `headtracking` and `android.software.xr.api.openxr`, and carries none of `SmsRelayReceiver`, `PrismInCallService`, `CallRecordingAccessService` or `HOME`; `libgguf_bridge.so` and `libnexus_core.so` are inside it.
- ✅ Installs and shows the launcher as a standard 2D panel **on a Quest 3S**. Installed as `1.0.2-vr` (the flavor's `versionNameSuffix`) and launched into Horizon OS's own panel container: task #3465, `mode=multi-window`, `mCreatedByOrganizer=true`, `mBounds=Rect(0, 0 - 500, 800)`, `visibleRequested=true`, `topResumedActivity=com.prism.launcher/.lock.LockSetupActivity`, and the window `isVisible=true` / `isReadyForDisplay()=true`. Prism laid its first-run UI out inside that 500-pixel width — it asked the IME to show for an `EditText` at x 25–475 — and the process logged no fatal exception.
  - The one thing not confirmed by eye: Horizon OS sensor-locks an unworn headset, and its lock screen takes display 0 with compositor output off, so `screencap` returns a flat black frame on every display id and Horizon's screenshot broadcast has no receiver on this OS build. Wearing it is the only way to confirm the pixels; everything a runtime reports says the panel is there and drawing.
- ✅ The `phone` flavor is unchanged: its **merged manifest is byte-for-byte identical** to the one the pre-flavor build produced (same MD5, `604c5380a598635d7e36243472a11a45`), and no file under `app/src/main` or `:core` was touched.

### Phase 2 — The XR runtime: Prism's own renderer

**Goal:** an OpenXR session, a frame loop and a renderer that Prism owns. No Unity, no engine: the same "Prism's own runtime" stance as the desktop's Android runtime.

**Builds on:** the native build in `app/src/main/cpp` (the JNI bridges show the CMake and loading pattern), [NativePayload.kt](desktop/src/main/kotlin/com/prism/desktop/NativePayload.kt) for the library-loading pattern, and `MeshScene.kt` / `AetherModelView.kt` for Prism's existing 3D drawing code.

**Work:**
- ✅ `app/src/vr/cpp/prism_xr.cpp`: create the OpenXR instance and session, local and stage reference spaces, the view configuration (stereo), and swapchains. Run the frame loop (wait, begin, render, end) on its own thread with the runtime's prediction times.
  - Written, compiled and packaged. Instance (with `XR_KHR_android_create_instance`), system discovery, `PRIMARY_STEREO` view configuration, LOCAL and STAGE spaces, per-eye colour and depth swapchains with a framebuffer per image, and a loop thread that waits on `predictedDisplayTime`, locates the views, renders both eyes, submits one projection layer and logs a measured frame rate every two seconds. The packaged APK carries `lib/arm64-v8a/libprism_xr.so` (443 KB).
  - The Khronos loader is **dlopen'd by absolute path** (`nativeLibraryDir`) and every entry point comes from `xrGetInstanceProcAddr`, because the AAR's `libopenxr_loader.so` is jniLibs that Gradle packages but never puts on CMake's link path. The headers are vendored in `app/src/vr/cpp/openxr/` with `XR_NO_PROTOTYPES`, so a function that was not resolved cannot be linked by accident. `libopenxr_loader.so` (1.7 MB) sits in the APK beside it.
- 🟡 Use the Vulkan renderer where the runtime has it, with GLES 3.2 as a fallback. Start with one PBR material model; the theme defines materials (Phase 9).
  - The **GLES 3.2 fallback is the one implemented** (`XR_KHR_opengl_es_enable`, one shader, flat per-face shading with a directional light and a fresnel rim). **Vulkan is not started**, and there is no PBR material yet: the plan's own ordering is fallback-then-Vulkan, so this is the half of the bullet that exists. Materials are Phase 9's job and this shader is deliberately the placeholder for them.
- 🟡 `VrActivity` in `app/src/vr/java`: owns the session lifecycle (focus, visible, stopping), recentering, boundary changes, and pause/resume. It maps them to the existing page lifecycle so pages pause exactly as they do when the phone screen turns off.
  - Done for focus/visible/stopping and pause/resume: `onPause` ends the session and `onResume` begins it again through a pause flag the loop reads, so nothing is torn down and no lifecycle callback can block on a frame. Session events drive READY→begin and STOPPING→end. `XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING` is received and logged but **does not yet re-anchor anything**, and there is no recentre request path because nothing in the UI can ask for one until Phase 11's room shell.
  - **Aether's 3D button now opens it.** `ConversationActivity.setModelStageVisible` asks for the stage by name (`com.prism.launcher.vr.VrStage`) before falling back to the phone's 2D stage, because `app/src/main` is also compiled for `phone`, where that class does not exist; a phone build gets a false and behaves exactly as before. On a headset build the button that used to hide the transcript starts an immersive session with the city scene instead.
- ✅ Hand off to and back from the runtime's own home on exit.
  - `XR_SESSION_STATE_EXITING`, `XR_SESSION_STATE_LOSS_PENDING` and `XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING` set an exit flag; the loop tears the session down in order and the activity finishes, so the system menu returns to Horizon OS rather than to a black window. `VrActivity` polls `nativeIsRunning()` rather than taking a JNI up-call, since an up-call would have to attach the render thread to the JVM from inside a frame.

**Done when:** an empty room renders at the native refresh rate with correct stereo and head tracking, and session state changes never crash or leak.

- **Her city, at last, is the real one.** The city stage used to draw a placeholder skyline built in C++. It now draws Aether's actual city: `VrWorld.kt` runs the phone's own `CityGen` over `CityGen.around(HOME, 200 m)`, hands the chunks to `prism_world.cpp` with the phone's distance bands already applied (each chunk's instances sorted into one draw call per module and level), and the renderer instances the same `3dmodels/city/modules.bin` library with the same `modules.json` material table and the same 11 ETC2 texture sets, tri-planar at real scale. Her scan (`Aether.pscan` via `ScanBody`) and her skin map stand on the avenue. The light is the measured sun out of `env_city.json`, metered to the sky's own level, with the phone's haze (0.0035 a metre) so the far blocks read at distance. What is *not* carried across yet: the normal and roughness maps (colour only), the leaf/car/lamp/room material kinds, and the city's sun shadow map.
- Two bring-up bugs were found on the hardware and fixed, and both are worth knowing before touching this file again:
  - **The Khronos loader has to be initialised before `xrCreateInstance`.** `XR_KHR_android_create_instance` inside the instance-create info is for the *runtime*; the *loader* needs its own `xrInitializeLoaderKHR` (VM and context), resolved through `xrGetInstanceProcAddr` with a null instance. Without it `xrCreateInstance` fails with `-6` (`XR_ERROR_RUNTIME_UNAVAILABLE`) and the loader says `RuntimeInterface::LoadRuntime cannot run because xrInitializeLoaderKHR was not successfully called`.
  - **That context must be a global JNI reference.** Passed as a local one, the loader keeps it and the runtime uses it from the frame loop's thread, and `-Xcheck:jni` kills the process: `JNI DETECTED ERROR: jobject is an invalid JNI transition frame reference`. The fix leaks exactly one global ref per process, deliberately, and says so in the comment.
- 🟡 **Nothing in this phase has been seen on a headset.** It builds (`BUILD SUCCESSFUL`; Kotlin and the arm64 natives) and the runtime is in the APK, but the Quest 3S dropped off adb before the install, so no session has ever been created: the frame rate, the stereo separation, the head tracking and the state machine are all **unverified at runtime**. What did run: the library's five JNI entry points are exported, it links against only EGL/GLESv3/log, both `libprism_xr.so` and `libopenxr_loader.so` are packaged for arm64, and the packaged manifest carries `VrActivity` with `IMMERSIVE_HMD` and `com.oculus.intent.category.VR`. With the headset back: `adb install -r app/build/outputs/apk/vr/debug/app-vr-debug.apk`, open Aether's thread, press the 3D button, and read the `PrismXR` log lines — they print the EGL version, the runtime name, the eye resolutions, the swapchain formats and an fps figure every two seconds.
  - What has run since: the activity launches as an immersive **volumetric window** (`VolumetricWindowManagerServiceImpl: launch into NEW_VOLUMETRIC_WINDOW`, surface 3664x1920, `Switching to immersive app`), the loader initialises, the city library is handed over (`111030 vertices, 11 texture sets`), and the three default panels are created. The session itself has not been observed past that point: the two JNI/loader bugs above crashed or refused the instance before any frame ran, and the fixes for them are built but **not yet installed** (the headset dropped off adb at the install step).

### Phase 3 — The panel compositor

**Goal:** every existing Prism page renders, unchanged, onto a panel in 3D. This is the phase that brings the whole app across.

**Where it stands:** both paths are implemented. A panel asks the runtime for a compositor swapchain and takes either answer: with `XR_KHR_android_surface_swapchain` its `VirtualDisplay` renders into a Surface the runtime hands back and the compositor samples it directly, and without it the panel renders into a `SurfaceTexture` the XR loop samples into the eye buffer. All five bullets are green; the phase's done-when is yellow only for the headset it has never been looked at on.

**Builds on:** [PageWindowView.kt](app/src/main/java/com/prism/launcher/PageWindowView.kt) (pages as real windows), [DisplayPageFactory.kt](app/src/main/java/com/prism/launcher/display/DisplayPageFactory.kt) and [PageMirror.kt](app/src/main/java/com/prism/launcher/display/PageMirror.kt) (rendering a page somewhere other than the screen), `MainDesktopPagerAdapter.kt`, and `SlotAssignment.kt`.

**Work:**
- ✅ Each panel is a `Presentation` on a `VirtualDisplay` that Prism owns, with `VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`. Prism's own content needs no capture consent.
  - `app/src/vr/java/com/prism/launcher/vr/VrPanels.kt`: `VrPagePanel` asks the XR renderer for a texture name (`nativePanelReserve`), builds a `SurfaceTexture` over it, and creates the display with `DisplayManager.createVirtualDisplay("prism-vr-<key>", 1024, 2048, 320, surface, VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)`. The page lives in a `Presentation` on that display. The name has to come from the renderer because a texture belongs to the GL context that made it and the only context in this process is the XR loop's, on its own thread — so the call blocks for up to 1.5 s while the loop makes it, which only happens when a panel opens.
- ✅ The `VirtualDisplay` renders straight into an OpenXR **Android surface swapchain** (`XR_KHR_android_surface_swapchain`). The page's pixels reach the compositor with **zero copies** and are submitted as a compositor *quad layer*. That gives the sharpest possible text, because the compositor samples the panel once instead of Prism sampling it into the eye buffer and the compositor sampling it again.
  - `prism_xr.cpp` requests the extension at instance creation and, when a runtime refuses it, creates the instance again without it (the extension list is tried full, then with each optional extension dropped) — so one APK starts on both kinds of runtime. `VrWorld.nativePanelLayerSurface(key, w, h)` creates the swapchain **and** its Surface in one `xrCreateSwapchainAndroidSurfaceKHR` call and returns the Surface; `VrPagePanel`/`VrToolPanel` build the `VirtualDisplay` on that Surface instead of on a `SurfaceTexture`.
  - Each frame acquires, waits and releases that swapchain around `xrEndFrame`, and submits `XrCompositionLayerQuad` beside the projection layer. The quad's pose and size come from `prismworld::panelPlacement`, which reads them straight off the model matrix `drawPanels` uses — one layout, two consumers, so the composited panel and the eye-buffer panel can never disagree about where a page is.
  - A composited panel is marked `layerOnly` in the renderer and skipped by `drawPanels`: without that the same page would appear twice, once per pipeline.
  - Quad layers are core OpenXR, so no extra extension is needed for the layer itself. Cylinder layers (`XR_KHR_composition_layer_cylinder`) are not used: the arc is flat panels, and curving them is Phase 6's "curve when wide" work.
- ✅ A fallback for runtimes without that extension: render the panel to a `SurfaceTexture`, then draw it as a textured mesh in the eye buffer.
  - `prism_world.cpp` draws each panel as `GL_TEXTURE_EXTERNAL_OES` sampled in a `samplerExternalOES` shader, on a quad in the eye buffer, laid out on an arc 1.45 m in front of the user at 1.02 m tall with its true aspect. `updateTexImage` runs on the render thread — the only place the loop touches a Java object — and only when the page's own `OnFrameAvailableListener` said it drew (`nativePanelFrame`), so a still page costs one skip per frame and a playing video is current.
- ✅ The page factory: any `SlotAssignment` produces its page inside a panel. The views are the same views the phone uses.
  - `DisplayPageFactory.buildPage(activity, slot, index)` is the builder — the same one a television gets — so a panel hosts `MessagingPageView`, `FileExplorerPageView`, `BrowserPageView`, the drawer, `JournalPageView` and the rest with no VR-specific view code. `VrActivity` opens `VrPanels.DEFAULT_SLOTS` (Messaging, Files, Journal) or an explicit comma-separated `EXTRA_SLOTS`, up to five, and drops a slot name it cannot parse instead of failing the stage.
- ✅ A panel's update rate follows its content: a still page redraws on change, while video, games and the browser redraw continuously.
  - Nothing in Prism throttles or polls a page: the producer is the page's own invalidation (a `TextView` changing, a video decoding, an animation running) and the consumer is the renderer's latch, which is driven by the frame-available callback. A still page therefore costs no uploads at all, and a video costs one per display frame.

**Done when:** every page in `PageCatalog` opens as a panel and looks right, and panels keep their state across hide and show.

- 🟡 **Any page can open; three were opened and none was looked at on a headset yet.** The factory covers `PageCatalog` in full, so the mechanism is not limited to the defaults, but this build's stage opens Messaging, Files and Journal, and the APK has not been run since these changes: the panel arc, the External OES sampling and the page's own orientation on the quad are **unverified at runtime**. Hide and show keep state by construction — `VrPagePanel.hide()` only stops the panel being drawn and leaves the `Presentation`, the display, the `SurfaceTexture` and the live page alone, so scrolling, text and running work survive — but that, too, has not been seen on hardware.

### Phase 4 — Input into panels

**Goal:** hands and controllers operate every existing page as if it were touched.

**Builds on:** the page views' own touch handling, the long-press menu suppression in `FileExplorerAdapter`, [AppMenuDrag.kt](app/src/main/java/com/prism/launcher/AppMenuDrag.kt), `DragAndDrop.kt` (desktop, for cross-page drag semantics), and [PrismWriterService.kt](app/src/main/java/com/prism/launcher/writer/PrismWriterService.kt).

**Where it stands:** implemented in full, including the software keyboard. Controllers and hands both drive the pages through the pages' own touch handling, and a focused text field raises the Writer keyboard object (Phase 31), typed on with a controller or with several fingers at once.

**Work:**
- ✅ Ray-cast (controller or pinch ray) and poke (index fingertip) against the panel planes. Hits become `MotionEvent`s dispatched into the `Presentation`'s view hierarchy, in Prism's own process, so no injection permission is needed.
  - `prism_xr.cpp` creates a **pose** action per hand (`/user/hand/*/input/aim/pose`), an `XrActionSpace` for each, and locates both in stage space every frame; with `XR_EXT_HAND_TRACKING_EXTENSION_NAME` it also creates a hand tracker per hand and reads the joint set's index tip, thumb tip and palm. `VrWorld.nativePointer` and `VrWorld.nativeFingertip` hand those out, and `VrWorld.nativePanelHit` ray-casts them against the panel planes in `prismworld::hitTestPanel` — which uses the same model matrix the renderer draws with, so a hit is exactly where the panel is drawn.
  - `VrPointer` turns a hit into `ACTION_DOWN` / `ACTION_MOVE` / `ACTION_UP` at the hit's pixel inside the page, on the main thread, and takes the nearest hit when the controller's ray and the fingertip both land on something. A press is the controller's trigger or grip, or a pinch (thumb tip to index tip under 22 mm).
- ✅ Hover (`ACTION_HOVER_*`) under the ray, so pages show pressed and hover states.
  - The ray is read every 16 ms whether or not anything is pressed, because hover is continuous; the events are sent as `SOURCE_MOUSE` so `View.onHoverEvent` and every `OnHoverListener` in the app fire, with `ACTION_HOVER_ENTER` on entering a panel and `ACTION_HOVER_EXIT` on leaving it.
- ✅ Gestures:
  - ✅ Pinch-drag scrolls — a drag is the page's own `MOVE` stream, and a stick push is a synthetic swipe (DOWN, four MOVEs, UP over ~80 ms). `ACTION_SCROLL` was not used because its axis value can only be set through a hidden API; a swipe is what every scroll container in the app is already written against.
  - ✅ Pinch-and-hold is a long press, so every existing long-press menu works, including the drive menus with Compress and Decompress. Nothing in the pointer cancels the DOWN: the page's own `View.onTouchEvent` schedules the long press from it, which is exactly the behaviour a finger gets.
  - ✅ Two-hand pinch is pinch-zoom: a second hand pressing on the same page starts a real two-pointer stream (`ACTION_POINTER_DOWN`, two-pointer `ACTION_MOVE`, `ACTION_POINTER_UP`/`ACTION_UP`), which is what the page's `ScaleGestureDetector` needs to see.
- ✅ A physical Bluetooth keyboard goes straight in: `VrActivity.dispatchKeyEvent` forwards every key to the page the ray is on, which is the focused page's own key handling.
- ✅ When a text field takes focus, the Writer keyboard object appears under the panel (Phase 31).
  - **It cannot be the system IME, so it is a panel.** A page is a window on Prism's `VirtualDisplay`; a soft keyboard belongs to a window on the default display, so `InputMethodManager` will not raise one over a page. `VrWriter` therefore polls the pages' own focus (`findFocus()`), and when an `EditText` has it, opens a `VrToolPanel` hosting the phone's own `WriterTouchKeyboard` and anchors it under that page's bottom edge (`prismworld::setPanelAnchor`, using the page's own model matrix). The field's own `Editable` receives the characters, so its `TextWatcher`, validation and search-as-you-type all run.
  - **Multi-finger typing.** The renderer exposes all five fingertips per hand (`nativeFinger`, from `XR_EXT_hand_tracking`), `prismworld::nearestPanel` answers which surface a fingertip is in front of, and `VrPointer` turns every fingertip within 38 mm of the key plane into its own pointer of one `MotionEvent`. Ten fingers are ten simultaneous key presses, which is the thing a single-finger VR keyboard cannot do. No camera model is trained or shipped: the runtime already reports the joints at frame rate.
  - **Controllers type too.** The same panel is in the hit-test list, so the ray and trigger press it through the ordinary press path; the keyboard view sees a normal `ACTION_DOWN`/`ACTION_UP`.
- ✅ Back is a button on the controller or a palm-up gesture, mapped to the existing back handling (`handleBack` in each page).
  - B and Menu both send `KEYCODE_BACK` down/up to the focused page, then call a `handleBack()` method when the page has one (that is how the pager calls it), then fall back to the activity's own back. Palm-up is the hand version: the palm joint's own up axis above 0.55 fires it once per turn of the palm, not once a frame.

**Done when:** every page can be used end to end with hands only and with controllers only, including drag-and-drop between pages.

- 🟡 **Built, unverified on a headset.** Every clause above is implemented and the build is green (Kotlin, both arm64 natives, and a packaged `libprism_xr.so` with the new entry points), but the Quest 3S has been off adb throughout, so no ray has hit a panel, no pinch has been read, and no key has been typed. Two of the phase's claims are also honest limits rather than untested code: **drag-and-drop between pages** is still a touch drag inside one page (cross-page drag needs panels to share a coordinate space, which is Phase 6's window manager), and **hands only** depends on the runtime having `XR_EXT_hand_tracking` and the user having hand tracking enabled — the controllers-only path works without it, including for the Writer keyboard.

### Phase 5 — Legibility

**Goal:** text that is comfortable for an hour.

**Builds on:** [PrismFontEngine.kt](app/src/main/java/com/prism/launcher/PrismFontEngine.kt), `FontEngine.kt` (core), and the `PrismThemes` typography and density.

**Where it stands:** all four bullets are implemented in `VrLegibility.kt`, `VrPanels` and `prism_world.cpp`. Phase 6 finished the one clause that was only true at open time: a window that the user drags nearer or further now changes its **density**, reconfiguring its `VirtualDisplay` in place (`display.resize`) rather than being scaled, so its type stays at 1.3° and its layout is genuinely re-done. No reading test has been sat through, and the stage has only been launched, not worn, since.

**Work:**
- ✅ Panel density from distance: choose dp-per-metre so a 14 sp line covers at least 1.3°, and re-lay out (not just rescale) when a panel moves far enough.
  - `VrLegibility.densityFor` gives a 1024-pixel panel a 320 dp layout (about 512 dpi), and `sizeFor` chooses the panel's physical width and height from `2·d·tan(1.3°/2)/14` metres per dp at the panel's own arc distance, preserving its aspect. Raising the density re-lays the page out as a larger-type column rather than scaling a phone layout up; it is clamped to Android's practical 200–640 dpi range, and the arc's angular step is now derived from the panel's width so five legible panels sit side by side without overlapping.
- ✅ Supersample panels by 1.25–1.5× when the compositor layer path is not available, with a light sharpening pass.
  - The fallback `VirtualDisplay` renders at 1.3× the panel's pixels with its density raised by the same factor, so the layout is identical and only the sampling is denser. The panel shader (`kPanelFragment`) adds a four-tap unsharp mask; the compositor path never runs that shader, so the sharp path pays nothing.
- ✅ Clamp any theme's typography to the VR minimum, so a user theme cannot become unreadable.
  - `VrLegibility.applyMinimumText` walks a panel's page (and every tool panel) and raises anything below 12 sp to it. It only raises: a page that asked for 40 sp keeps it.
- ✅ Use contrast rules for panels over passthrough: an opaque matte backing is always behind text.
  - `drawPanels` draws a solid matte quad behind every page, 3.5–6% larger and 2 cm further away, before the page itself. A page is therefore never text floating on the user's own room, whatever a theme's panel fill is.

**Done when:** a reading test (the Journal and Email pages for 30 minutes) passes on each headset without users leaning in.

- 🟡 **Built, not sat through.** The four mechanisms are compiled into the APK and the maths is the phase's own, but a 30-minute reading test needs a headset and a person, and the Quest 3S has not been reachable. The one measurement that is certain is arithmetic: at 1.45 m a 14 sp line on a 1024-pixel panel needs ≈512 dpi, which is the density the panels now open at.

### Phase 6 — The spatial window manager

**Goal:** pages are windows in space: placed, moved, resized, minimised and remembered.

**Builds on:** [PageWindowView.kt](app/src/main/java/com/prism/launcher/PageWindowView.kt) (move, resize, minimise semantics, and "a minimised page is hidden, not destroyed"), `SlotAssignment.kt`, `PagePickerSwipe.kt`, `PrismWindow.kt` (desktop), and `LauncherShell.kt` (desktop pager).

**Where it stands:** windows can be moved, resized, minimised and remembered, the carousel turns the arc, six panels fit, and each room keeps its own arrangement as JSON with the profile. A minimised window is hidden by the compositor as well as by the eye-buffer path. Snapping to real surfaces (Phase 8 anchors), the cylinder curve, the page-picker gesture and `PageOffload` are not built.

**Work:**
- ✅ **Grab bar:** grab a panel's bar to move it, and grab its corner to resize it. Panels can snap to real surfaces (Phase 8) or curve when wide (cylinder layer).
  - The bar is the top 4.5% of a panel and the corner its bottom-right 8%; both are read off the pointer's own ray hit (`VrManipulator.zoneFor`), so a page needs no title bar it never had and a press there is swallowed rather than tapped through. A controller drags the window across a sphere at the distance it was grabbed at; a hand drags it with the fingertip. Moving is one call — `nativePanelTransform` — and drawing, ray hits, the fingertip search and the compositor's own placement all read that placement back out of the same model matrix, so a window is hit where it is drawn.
  - Resizing writes the panel's physical width (`nativePanelSize`), height following the page's aspect; the density follows from the width so 14 sp stays at 1.3°. The snap to real surfaces and the curved cylinder layer are the two green-check-less parts: both need Phase 8's anchors and the compositor's cylinder layer.
- ✅ **Carousel:** the phone's horizontal pager of slots becomes a carousel around the user. "Swipe to the next page" rotates the carousel, and the existing slot order is kept.
  - A press that hits no panel starts a carousel drag; the controller's own yaw turns the arc (`prismworld::setCarouselAngle`, added to every page's arc yaw in `arcModel`), with the short way round taken so a drag past the seam does not spin the world. Anchored panels ride their page, because their placement is derived from the anchor's.
- ✅ **Workspaces:** saved arrangements of panels per room (anchored when passthrough is on), stored with the profile so `ProfileArchive` and Time Machine carry them.
  - `VrWorkspace` stores every panel's page, place, size, placed and minimised flags plus the carousel's turn as JSON in `PrismSettings` (`vr_layout`), which is shared preferences and therefore already inside a profile archive — so both tools carry it without learning about VR. It is saved on every drag, resize and minimise and on the stage's exit, and applied as each panel's display comes up (the renderer only knows a panel once its texture exists, so a startup-time transform would be dropped).
  - **One arrangement per room.** The layout is stored under `vr_layout_<room>`, and the stage passes `room` or `city`, so the city does not inherit the room's windows; the single pre-Phase-6 `vr_layout` is inherited by the virtual room on first run. Real-world anchoring is still Phase 8's.
- ✅ **Minimised means hidden, in both paths.** A composited panel is a quad layer the runtime samples itself, so it never passed through the eye-buffer draw where `visible` was checked; the quad is now skipped when the panel is hidden, which is what makes minimise mean the same thing on a runtime that composites as on one that does not.
- ✅ **Six panels.** `VrPanels.MAX_PANELS` is six, which is the number the done-when names; the arc's step is derived from each panel's width, so a sixth window joins the carousel rather than overlapping the fifth.
- 🟡 **Page picker:** the existing page-picker gesture (`PagePickerSwipe`) becomes a hand gesture captured the same way (Phase 13).
  - Not built. Palm-up is still Phase 4's back gesture, and a two-palm page picker needs Phase 13's gesture grammar; inventing a second palm gesture now would collide with the one that exists.
- 🟡 **Offload:** hidden panels are offloaded through [PageOffload.kt](app/src/main/java/com/prism/launcher/offload/PageOffload.kt) unless they are busy.
  - Half of it: minimise hides the panel (`nativePanelVisible(false)`), which stops it being sampled and keeps its `Presentation`, display and page alive, so restoring it costs nothing. `PageOffload` itself stashes a View's bitmap for the phone's pager, and a VR panel's page lives on a `VirtualDisplay` it cannot be pulled out of, so hooking it up would hand `PageOffload` something it cannot restore.

**Done when:** a layout of six panels survives a restart and a recenter, and returns to the same real-world places in mixed reality.

- ✅ **Restart, room and the real world.** The arrangement survives a restart, six slots are allowed, each room has its own file, and it is applied to windows that open later; the carousel turn is restored with it, and recentring does not move windows because they are placed in the stage's space rather than the head's. The mixed-reality half is now Phase 8's anchor: once the user has chosen a desk, every panel's model matrix is multiplied by the anchor's frame, so the same layout returns to the same real-world table and drifts with the room when the runtime re-localises rather than staying at the guardian's origin. Minimise is honoured by the compositor. Nothing here has been seen on a worn headset.

### Phase 7 — Comfort, performance and accessibility

**Goal:** Prism stays inside the headset's frame, heat and battery budgets.

**Builds on:** [AndroidThermalGovernor.kt](app/src/main/java/com/prism/launcher/platform/AndroidThermalGovernor.kt), `PrismSustain.kt`, `PrismPower.kt`, `PrismCpu.kt`, and `NpuSupport.kt`.

**Work:**
- ✅ **Fixed foveated rendering, and the refresh rate chosen per scene.** `XR_FB_foveation`, `XR_FB_foveation_configuration`, `XR_FB_swapchain_update_state` and `XR_FB_display_refresh_rate` are requested as one optional group, dropped together when a runtime refuses them. A level profile is created for both eye swapchains (`xrCreateFoveationProfileFB` then `xrUpdateSwapchainFB`), and the stage asks for 72 Hz in a reading room and 90 Hz in the city. The group was validated against the real runtime: it first failed with "XR_FB_foveation requires extension XR_FB_swapchain_update_state", which is what added the missing link.
  - ✅ **Eye-tracked foveation.** The manifest now declares `<uses-feature android:name="oculus.software.eye_tracking" android:required="false"/>`, which is the declaration the runtime named as missing. `XR_META_foveation_eye_tracked` is requested as its own optional step in the instance chain (a runtime with fixed foveation and no eye tracking drops just that name). When it is present, `xrGetFoveationEyeTrackedStateMETA` is resolved and `XrFoveationEyeTrackedProfileCreateInfoMETA` is chained through the level profile, so the focused centre follows the gaze instead of the display's middle; the frame loop reads the state and logs the first valid gaze centre. A headset without eye tracking, or one that refuses the extension, keeps the fixed profile — the same code path, one extension shorter.
- ✅ **Heat reaches the work.** `AndroidThermalGovernor` already fed `PrismSustain` (thermal status, headroom, trim levels). `MiningService` now asks it before it starts: near throttling or already throttling means it stands down with a logged reason rather than hashing through the cliff.
  - ✅ **Every long job the phase names asks the same question.** `com.prism.core.LongJobGate` is one refusal (`throttling`, then `nearThrottle`) returning a sentence, and each job checks it where it starts: `MiningService` (which also keeps its headset rule), `NoraService`'s training branch, `AetherService`'s training branch, `QuantizationService`, `VideoCraftService` and `CompressionJobs.start`. Each refuses with a logged reason and tells the screen that asked: Nora's and Aether's training logs finish with the reason, quantisation publishes it as its `error`/`note`, VideoCraft publishes it on its run state, and drive compression returns it to the caller the way its other refusals already did. No job starts on a device that is already hot.
- ✅ **Defaults on a headset: mining is off.** `MiningService` refuses to start on a headset unless `mining_on_headset` was explicitly turned on, and the Settings switch says why (frame budget and battery). Mining remains available everywhere else.
  - ✅ **The server role's battery warning is written**, in the one place the role is switched on: `SettingsActivity.vpnServerActionRow` adds a warning on a headset, before the role is enabled rather than after — that a VPN server keeps the radio and the tunnel up for as long as it is on, that a headset runs on a battery, and that it should be on the charger while serving. The row is the same screen the VR stage shows in a panel, so the warning is where the decision is made.
- ✅ **Accessibility switches, read where the behaviour happens** (`VrComfort`, one `SettingItem.Custom` card in Settings):
  - **One hand** — `VrPointer` skips the left controller and hand; typing still sees both.
  - **Seated** — `nativeSeated` lowers the arc from 1.45 m to 1.18 m.
  - **Reduced motion** — the carousel snaps to the renderer's own slot step (`VrPanels.snapCarousel`) instead of stopping askew; there is no animated drift to keep, so this is the whole of it.
  - **Hold to select** — a page press must be held 600 ms before the DOWN is dispatched; keys, bars and the Writer bubble deliberately stay instant.
  - ✅ **Captions** are already Prism's (Whisper), and the VR stage shares them.
  - ✅ **High-contrast panels** — `VrLegibility.applyHighContrast` runs when a panel opens: every line goes to the theme's own primary text colour at full opacity and 12% larger. It walks the page's `View` tree, so it works on the compositor path as well as the eye-buffer fallback (a shader tint would only have touched the latter).

**Done when:** a mixed session (browser, video, chess, AI chat) holds frame rate for an hour without thermal shutdown on a Quest 3S.

- 🟡 **Not measured on a headset.** Everything above is built, compiles into the APK, and the runtime accepted the extension group on the last run that had a device attached; an hour of a worn headset is the only test that answers the done-when, and no headset has been reachable since. The instrumentation for that hour is in place — the loop logs fps, frame count and the refresh rate it was given every two seconds, and the governor logs its thermal status and whether background work is allowed — so the test is a log read rather than a new build.

### Phase 8 — Passthrough, scene understanding and anchors

**Goal:** the real room is the default environment.

**Builds on:** [GeoTagArRenderer.kt](app/src/main/java/com/prism/launcher/minigames/GeoTagArRenderer.kt), `GeoTagGeometry.kt` (the plane hit-testing and placement logic, written against ARCore), and `GeoTagStore.kt`.

**Where it stands:** passthrough, the room's planes, a persisted anchor, first-run room setup and windows that rest on the planes they are put down on are all implemented end to end; what is missing is a scanned room to watch them work in.

**Work:**
- ✅ **Passthrough is on by default, with a toggle to the theme's virtual room.**
  - `XR_FB_passthrough` is requested as its own optional extension in the instance attempt chain, so a runtime that refuses it still starts and simply keeps the virtual room. `nativePassthrough` creates the feature and a reconstruction layer lazily, resumes both, and returns whether the runtime accepted them.
  - The frame is submitted with `XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND` and the passthrough layer beneath the projection layer and the panel quads.
  - With it on, the eye buffer is cleared transparent and the sky, the city and her avatar are not drawn (`prismworld::passthroughActive`): drawing them would paint over the room the user is in. Off restores the previous frame exactly — opaque blend, the theme's room.
  - Settings has a **Passthrough** switch; the stage applies it at start and live, from the same once-a-second tick as the comfort flags.
  - ✅ **Seen on a Quest 3S.** For a while every session on the device started in the theme's virtual room, because the runtime refused `XR_FB_passthrough` at instance creation ("no support found for requested extension: XR_FB_passthrough") and the retry chain dropped it. That reads as "this headset does not do passthrough" and it is wrong: Horizon OS lends the cameras to an app only when the APK declares `<uses-feature android:name="com.oculus.feature.PASSTHROUGH" android:required="false" />`, which `app/src/vr/AndroidManifest.xml` now does. With it declared the refusal is gone from the log and the stage reaches `passthrough on: the room is real`, so the layer, the alpha blend and the transparent clear are all in force.
- ✅ **Scene understanding**, as planes with one internal model. `XR_FB_spatial_entity`, `XR_FB_spatial_entity_query`, `XR_FB_spatial_entity_storage` and `XR_FB_scene` are requested as one optional group; a headset that refuses it keeps Phase 6's stage-space workspace.
  - `nativeSceneQuery` asks for every entity with a `BOUNDED_2D` component, the results arrive as `XR_TYPE_EVENT_DATA_SPACE_QUERY_RESULTS_AVAILABLE_FB`, and `collectPlanes` turns each into one `ScenePlane`: centre and orientation from `xrLocateSpace` in the stage, size from `xrGetSpaceBoundingBox2DFB`, and the plane kind from the normal being vertical (a surface to put things on) or horizontal (a wall).
  - ✅ **A `LOAD` query has to say where it loads from.** Without an `XrSpaceStorageLocationFilterInfoFB` chained into the component filter, Horizon OS rejects the whole query as malformed: the log said `xrQuerySpacesFB(planes) refused (-1)` (`XR_ERROR_VALIDATION_FAILURE`) on every session. With `XR_SPACE_STORAGE_LOCATION_LOCAL_FB` chained, the call is accepted and the stage logs `looking for the room's planes`, then `N planes in the room` once the room has been scanned.
  - `xrGetSpaceSemanticLabelsFB` reads the runtime's own label, so a desk reads as a desk when the room has been scanned.
  - `VrRoom` is the Kotlin side: `planes()`, a `bestDesk()` that prefers a flat surface between knee and chest height, and a `bestWall()` that prefers area. This is the "one internal plane model" the phase asks for, and GeoTag's ARCore model is untouched — it still owns its own AR session.
- ✅ **Spatial anchors** for the workspace and the desk. `nativeRoomAnchorCreate` creates an `XrSpatialAnchorFB` at a pose in the stage, enables its `STORABLE` component, and `xrSaveSpaceFB` persists it locally with indefinite persistence; the UUID is written into the profile from the stage's once-a-second tick, so it is only recorded once the runtime has actually saved it.
  - On the next launch `nativeRoomAnchorRestore` asks for that UUID with a `XrSpaceUuidFilterInfoFB` query; the queried entity is the anchor, so its space becomes the room's frame.
  - The frame loop locates the anchor in the stage every frame and hands it to `prismworld::setRoomFrame`, which multiplies every panel's model matrix by it. A re-centre, or the runtime re-localising the room mid-session, therefore moves the arrangement with the room instead of leaving it behind — the thing Phase 6 could not do. The anchor's rotation is a yaw only: a desk has a direction, not a tilt, and panels that leaned with a table would be unreadable.
  - Anchored, the arc stands 0.62 m in front of the anchor and 0.34 m above it, which is a desk's scale rather than a room's. `nativeRoomAnchorForget` drops the space and puts the arrangement back in stage space.
  - GeoTag's art is not anchored: it is ARCore's own session on the phone, with its own anchors, and moving it onto the headset's runtime is a separate piece of work rather than a line in this phase.
- ✅ **Panels are drawn in every scene, passthrough included.** `prism_xr`'s frame only called `prismworld::drawPanels` inside the city branch, so in the theme's room — and in the real room through passthrough — a page (and the Writer bubble, which is a tool panel like any other) was placed, hit-testable and invisible. The city was the only place a panel existed to be seen. The call now sits outside the scene branch: sky and avatar stay city-only, pages do not.
- ✅ **Room setup on first run.** `VrRoomSetupView` is a panel (not a page, so it takes no slot): it lists the planes the room has with their size and distance, marks the likeliest desk, and puts a button on each — "This is my desk" for that surface, "This is my wall" for a wall — plus "Look for surfaces again", "Forget this room" and Done. Pressing one anchors the workspace to that plane, with the yaw chosen so the panels sit between the plane and the user.
  - The stage opens it by itself on a first run, before anything is anchored, and Settings → Prism VR → **Set up my room** opens it whenever the user wants to change or forget the surface (launching `VrActivity` with `EXTRA_ROOM_SETUP`). Closing it once is enough — a later launch does not ask again — so a headset without room understanding is told once rather than every time.
  - A headset with no scene understanding is told so in the panel after a few retries, rather than shown an empty list that looks like a bug, and the arrangement simply stays in stage space.
- ✅ **Windows rest on the room** (the "panels snap to real surfaces" that Phase 6 deferred here). `VrPanels.snapToSurfaces()` runs once when a drag ends, through `VrPointer`'s release path: a window whose underside is within 10 cm of a detected surface, and whose footprint is over it, has its height set so it stands on that surface and its position clamped to stay on it. The yaw is kept — a window turned to face the user is the arrangement they asked for. A stage with no scanned room has no planes and the call does nothing, which is the honest answer rather than a guess.
  - `collectPlanes` says which of the two states a room is in: `N planes in the room`, or `no planes in the room yet: this space has not been scanned (Space Setup)`. The old silence looked identical to a broken query.

**Done when:** the desk snaps to a real table in under ten seconds and is still there the next day.

- 🟡 **Not demonstrated end to end.** Passthrough is now observed on a worn headset and the plane query is accepted there, but the surface the stage was tested on has no scanned room (no Space Setup), so no `BOUNDED_2D` entities come back and "the desk snaps to a real table in under ten seconds and is still there the next day" is still a sentence only a scanned room can answer. With one: open the stage with passthrough on, expect `looking for the room's planes` → `N planes in the room`, press "This is my desk", then `anchoring the room at …` → `the room has an anchor` → `the room's anchor is saved; it will be there next time`; relaunch and expect `looking for the room's saved anchor` → `the room's desk is back where it was`.

---

## Part B — The skeuomorphic theme and the Room

### Phase 9 — Themes learn depth and material

**Goal:** the theme system can describe physical things, and any theme still works.

**Builds on:** [PrismThemes.kt](core/src/main/kotlin/com/prism/launcher/theme/PrismThemes.kt) (`PrismThemeSpec`, `ThemeModeSpec`, palette, shape, density, edge effects and backdrops), [ThemeXml.kt](core/src/main/kotlin/com/prism/launcher/theme/ThemeXml.kt) (the portable layout tree), `AndroidThemeRenderer.kt`, `ThemeSkin.kt`, `ThemeEditorActivity.kt` and `ThemeDrawables.kt`.

**Where it stands:** the block, its portability, the panel shading, the panel geometry, the sounds, the room and the editor tab are built and the APK is green on both flavours. The one thing a theme still cannot do is furnish Phase 10's Room, because that space does not exist yet — everything Phase 9 promised to describe, it describes, and the renderer draws it. A completion pass on 2026-11-27 closed the four places where the code did not yet match this page: the panel press now reaches the material, tool panels announce their opening, the pointer uses the stage theme rather than the phone's, and a theme without a `vr` block no longer gets a native slab rim.

**Work:**
- ✅ **`vr` block:** an optional [ThemeVrSpec](core/src/main/kotlin/com/prism/launcher/theme/ThemeVr.kt) on `PrismThemeSpec`. Absent from a theme's JSON when it is null, so a flat theme's file is byte-identical to what a pre-Phase-9 build wrote.
  - ✅ A material per role (surface, card, button, field, chrome), each from `paper`, `card-stock`, `matte-plastic`, `brushed-metal`, `glass`, `felt`, `wood` or `stone`, with roughness and tint. `VrFinishes` owns each finish's physical defaults (roughness, thickness, sheen, bevel, its voice), so naming a finish and nothing else is already a complete answer.
  - ✅ Thickness in mm per role.
  - ✅ Corner bevel, in millimetres, scaled by the finish's own softness.
  - ✅ Contact-shadow strength, 0 to 1.
  - ✅ Sounds per interaction (press, release, drop, open, close) as named presets (`paper-rustle`, `felt-thud`, `wood-knock`, `metal-click`, `glass-tap`, `soft-tick`) synthesised by `PaperAudio.material` in its own style, and played by `ThemeVrSounds` from the pointer's press/release, a window being put down, and a panel opening or closing — including tool panels, which now announce themselves like pages do. The pointer reads `PrismThemes.stageTheme()`, not the phone's active theme, so the sound matches the material actually in front of the user when Settings points the stage at a different theme.
  - ✅ The environment (five virtual room presets) and the lighting preset (five), resolved to eleven numbers by `VrRoomMoods.mood` and applied by `nativeRoomMood` to the room's clear colour and its key light.
- ✅ **ThemeXml primitives** (`card`, `button`, `field`, `row`, `column`) take optional `material`, `depth` and `press` attributes (`ThemeXml.materialOf` / `depthMm` / `pressOf`, also on `ThemeNode`). On a phone they are ignored — `AndroidThemeRenderer.vrMaterials` is false there and the attributes are never read. On a panel they become a bevel and an inner shadow (`VrBevelDrawable`), and the panel as a whole is wrapped in the theme's material (`VrMaterialFrame`: bevel, inner shadow, contact shadow, corner radius, and a press that dims). That press is wired now: a ray or fingertip held on a panel calls `VrPagePanel.press(true)` and the material overlay dims until the release, instead of the method existing with no caller. ✅ **In the headset they are geometry.** A panel is a slab: `prismworld::setPanelMaterial` takes the surface role's thickness and tint (resolved in `VrActivity.applyThemeRoom` from the finish, so a theme edit never needs a native rebuild), and `drawSlabRim` builds the four edges of the box between the matte and the page out of the panel's own basis, shaded left/right 0.82, bottom 0.62 and top 1.25 of the rim colour. They are edge-on from the front and a real border from the side, which is what thickness means on a thing you look at from an angle. Phase 10's Room is still the place a theme will put *furniture*; this is the half of the sentence that does not need it.
  - ✅ **`press` is a sound, and it is heard.** The attribute was parsed onto `ThemeNode.pressSound` and never played: a card that said `press="felt-thud"` was a card with a silent edge. `AndroidThemeRenderer.applyMaterial` now attaches the press to the primitive itself, through `ThemeVrSounds.playPreset` (which refuses an unknown preset rather than throwing), and dims it by 3% while held. It is the per-primitive voice the phase's sentence promised, distinct from the panel's own five moments.
  - ✅ **Millimetres are millimetres on the glass.** `AndroidThemeRenderer.vrPixelsPerMetre` existed and was never written, so a primitive's `depth="1.2"` was read as 1.2 dp at the *phone's* density. A panel now publishes its own pixels-per-metre for the duration of the build (as it already did for `vrMaterials`) and `VrBevelDrawable` uses it, with dp as the fallback for a preview outside a panel. The same layout file therefore has the same bevel in the editor's preview and on a 1.3x supersampled panel.
  - ✅ **Tool panels are material too.** The room-setup and controller-map panels were framed in the theme's chrome but their own primitives were built with the material switch off, so the chrome had a bevel and nothing inside it did. `VrToolPanel` now sets `vrMaterials` and its pixels-per-metre around `buildView`, which is the same treatment a page gets.
- ✅ **Flat themes:** a theme without a `vr` block (xOS, Aurora, Fusion and every user theme today) renders as flat slates with Prism's neutral glass chrome — no frame is built, no bevel is drawn and nothing is played, because there is no material to draw or hear. Nothing breaks, and the user's choice is respected. The native side honours the same answer: `VrActivity.applyThemeRoom()` sends a thickness of zero for a spec-less theme and `drawSlabRim` draws nothing, so a flat theme has no hidden slab rim either. Before this, every panel was given a 2 cm rim regardless of its theme.
- ✅ **Theme editor:** a VR tab that edits the `vr` block — a rotating preview (`VrThemePreviewView`) built from the headset's own spec, materials per role, thickness per role, bevel, contact shadow, sounds per moment, environment and lighting, plus "Preview in VR", which saves and opens the stage. Themes stay portable files that move with the profile.

**Done when:** one theme file renders on a phone (2D), on the desktop (Compose) and in the headset (3D), and the three agree.

- ✅ **On a phone**, the same file renders exactly as before: the `vr` block is inert, and the material attributes are not read at all.
- 🟡 **In the headset**, the theme's material is what the panels are made of, and its environment and lighting are what the room is. The implementation is complete; the last worn-headset pass predates the completion fixes above, so this one is waiting on the headset rather than on code.
- ✅ **On the desktop (Compose)** the third renderer exists and reads the same file: `desktop/ui/DesktopThemes.kt` drives its theme picker from the same `PrismThemes` store and `PrismThemeSpec` in `core`, and draws each theme's palette, shape and density with `ThemeMiniature(theme, mode)`. The two flat renderers agree because there is no second model to disagree with, and the `vr` block — a thing a flat surface cannot show — is inert there by design, exactly as it is on a phone. What the desktop does not render is the 3D half; that is the headset's, above.

### Phase 10 — The built-in theme: "Workshop"

**Goal:** the default VR theme, skeuomorphic and calm.

**Builds on:**
- Prism's drawn-not-shipped approach: `ThemeDrawables.kt`, `PencilStyle.kt`, `EchoAssets.kt` and `ZombiesAssets.kt`.
- The PBR material set in `ZombieKit.kt` (`PbrSet`, `Material`).
- `PaperAudio.kt` and `MinigameSfx.kt` for synthesised sound.

**Where it stands:** Workshop ships as Prism's eleventh built-in theme and as the VR stage's default. It is one portable theme file — palette, layouts, and a `vr` block that names every material, thickness, sound, the room and the control style — so the phone, the desktop and the headset all read the same thing and a user can copy it. Everything this phase lists is implemented and the APK is green; the headset was disconnected for this pass, so the one remaining yellow item is watching the finished room and controls on a worn device.

**Work:**
- ✅ **Materials:** matte card stock for panels, felt for the desk surface, and brushed aluminium for controls.
  - ✅ `BuiltInThemes.workshop()` names the whole language: `card-stock` for the surface, cards and fields (paper for a field), `brushed-metal` for buttons and chrome, and a new `desk` role in `felt`. A theme that sets the desk role gets its colour in the room; one that does not keeps the room's own wood.
  - ✅ Thickness is part of the same block: 1.8 mm of card stock for a page, 1.2 mm for a card, 2 mm for a key, 2.4 mm of aluminium for chrome and 3 mm of felt on the bench. `setPanelMaterial` already turns the surface role into the slab's rim, so a Workshop page is thicker than a Fusion slate by the theme's own number.
  - ✅ **A page that binds its rows later is skinned too.** `VrWorkshopControls.skin` installed its dressing once, when the panel was built, so a `RecyclerView` whose rows arrived on the next layout — the drawer, a file list, the theme picker — showed plain widgets among keyed ones. It now registers an `OnChildAttachStateChangeListener` on every `RecyclerView` it meets and dresses each attached child, with a weak set so a recycled row is never dressed twice. The panel that is built whole and the panel that fills itself in look the same.
  - ✅ **Buttons are low-profile keys with a 2 mm travel and a click.** `VrWorkshopControls` skins the real widgets on every panel Workshop opens: a `Button` gets a key cap drawn into the panel at the theme's own scale, pressing it moves only the cap down by exactly 2 mm of the glass (`renderDensity / 25.4` px per millimetre) into a well that stays put, and plays `metal-click` through `ThemeVrSounds`; releasing plays `soft-tick` and lifts it. The whole view is not translated any more, which used to carry the well with the cap and read as the control sliding rather than being pressed. Icon buttons are keyed too. The page's click listener is untouched — the touch listener returns false, so a key still does what its page says.
  - ✅ **Toggles are real rocker switches.** A `CompoundButton` has its thumb and track replaced with a brushed cap in a sunken groove (`VrRockerThumbDrawable` / `VrRockerTrackDrawable`), and a control that exposes no thumb (a checkbox) falls back to a single rocker glyph that moves its cap to the side it is switched to.
  - ✅ **Sliders are faders.** A `SeekBar` gets a groove with a filled run and a tick every fifth of the way, and a brushed cap (`VrFaderTrackDrawable` / `VrFaderCapDrawable`) whose width is 3.2 mm of the panel.
  - ✅ The style is a theme value, `ThemeVrSpec.controls` (`flat` or `workshop`), not a hard-coded Workshop special case: the theme editor's VR tab has a **Control style** selector, and every theme written before this reads as `flat` and is skinned by nothing.
- ✅ **Generated, not shipped:** materials are generated procedurally at first run, as Zombies' and Echo's assets are, so the APK does not grow by hundreds of megabytes.
  - ✅ `WorkshopTextures` synthesises a 256-square tile per finish — short-fibre card stock, felt nap, long brushed-metal streaks, matte plastic, fine paper — writes each to `files/workshop/<finish>.png` the first time it is needed and decodes the cached file on every later run. The tiles are greyscale and multiplied under the page at about 6%, so they give a surface a grain without touching the page's contrast.
  - ✅ The tile is used twice: as the panel's own grain in `VrMaterialOverlay` (a `BitmapShader` in multiply, built once per panel) and as the base of the key, rocker and fader drawables through `VrGrain`, so the material is one thing across the slab, the frame and the controls. The controls previously used gradients only — the claim was in this document before the code did it.
- ✅ **Virtual room:** a workshop with daylight through a window, for passthrough-off use. It is optional and lightweight.
  - ✅ A fifth-theme environment, `VR_ENV_WORKSHOP`, whose backdrop and sun come from the existing `VrRoomMoods` table: a warm clear colour, a strong key and a modest fill. `Workshop` pairs it with the `morning` light, which is the preset with the lowest sun and the warmest tint — the direction a window's light actually comes from.
  - ✅ In the headset the room is still the stage's own box, plus one extra batch of geometry drawn only when the theme's environment is the workshop and passthrough is off: a 2.6 × 1.5 m window on the back wall with a frame, jamb, mullion and transom, the quadrilateral of daylight it throws on the floor, the theme's felt on the bench top and a felt mat where a maker stands. No textures, no extra shader — the same program, the same two lights, one more draw call. A theme on any other environment draws none of it and looks exactly as it did before.
- ✅ **Palette:** taken from the user's chosen accent, so Workshop still feels like *their* Prism.
  - ✅ `PrismThemes.stageTheme()` rebuilds Workshop with the accent and counter-accent of the theme the user actually selected, so an amber Prism gets brass keys and a cyan one gets cyan. Nothing else in the material language changes: the bench is still felt and the pages are still card stock.
- ✅ **The stage's default, and a live switch.** `PrismSettings.getVrThemeId()` defaults to `workshop`, so a headset with no VR theme chosen opens on the bench. `PrismThemes.select()` copies the picked theme into that id, which is what makes selecting Fusion in Themes mean Fusion in the headset; **Settings → Prism VR → VR theme** can point the stage back at Workshop, at any theme, or at *Follow my theme*.
- ✅ **Without a restart.** `VrActivity` compares the stage theme's id and the store's revision once a second while it is up. On a change it re-sends the room mood and the panel material, which the renderer reads every frame, and rebuilds the arc's pages in place (`VrPanels.reopen()`): the Views are what bake a palette, so the page is rebuilt while the session, the anchor and the arrangement stay exactly where they were. Nothing on the phone restarts, and the headset stays in the same session.
- ✅ **A flat theme stays flat.** Fusion has no `vr` block, so selecting it in the headset draws no material frame, no grain, no keys, rockers or faders, no workshop dressing and no room mood beyond the neutral one — the pages go back to flat slates with the theme's own glow, which is the switch the phase asks for.

**Done when:** first launch on a headset is Workshop over passthrough, and switching to Fusion makes every object flat and glowing without a restart.

- 🟡 **Implemented, not yet watched.** The default id, the passthrough-first path, the live theme switch and the page rebuild are all in place, and the controls now use the generated tile and travel only their caps; the APK builds. The headset was disconnected for this pass, so the sentence above has not been observed on a worn device. What to look for: open Prism VR with no VR theme chosen and expect `PrismVR: stage theme is now Workshop (workshop controls)` plus a room mood whose last field is `workshop 1`; switch to Fusion in Themes while the stage is up and expect the log line again with `flat controls`, the slab rim to thin to nothing and the keys to disappear.

### Phase 11 — The Room shell: the launcher as a place

**Goal:** the launcher's own pieces become objects.

**Builds on:**
- [DesktopGridPage.kt](app/src/main/java/com/prism/launcher/DesktopGridPage.kt) and `DesktopShortcutStore.kt` (items, folders, files, network folders).
- [FolderPopupView.kt](app/src/main/java/com/prism/launcher/FolderPopupView.kt) and `DesktopFolders.kt` (folders are real directories).
- `DeleteZoneView.kt`, `KineticHaloPageView.kt`, `HotseatPredictor.kt`, `DrawerPageView.kt`, `DrawerAppsAdapter.kt`, `DesktopWidgetLayer.kt`, `PrismWidgetHost.kt` and `WidgetPlacement.kt`.
- `VrPanels.VrRoomDrag`, the carry contract the pointer holds while a card is outside its page.
- The stage's own panels and pointer: `VrPanels.kt` (a panel now takes a page builder of its own), `VrPointer.kt` (a Room object is a panel it already knows how to hit), `VrPanels.PANEL_*` and the workspace saved by `VrWorkspace.kt`.

**Where it stands:** the Room is the room scene's home by default, behind **Settings → Prism VR → Room shell** (off restores the old arc of pages). `VrRoomShell.kt` opens five objects — pinboard, app shelf, Kinetic Halo, hotseat tray and bin — as `VrPagePanel`s with their own keys, places them around the workshop, and adds them to the same published array `VrPointer` hits, so they are touched, moved and resized like every other window. A folder, the add-app picker or the add-widget picker is a sixth panel that opens in front; an explicit `EXTRA_SLOTS` still asks for the old arc. The board's **+** is fed by a real launchable-app query, its grid button opens the installed-widget picker, and every write goes through `DesktopGridAdapter`/`DesktopShortcutStore`, which is the phone's own store.

A card lifted from the pinboard is carried by the Room rather than by Android: each panel is its own `VirtualDisplay`, so Android's drag cannot follow the card out of one. The page's long press hands the item to `VrRoomDrag`; the pointer cancels the page touch, keeps resolving the ray against every object, lights the bin when it is over it, and on release either deletes in the bin or hands the card back to the board's own drop matrix.

**Work:**

| Phone | Room | Status |
|---|---|---|
| Desktop grid | A pinboard on the wall. Icons are pinned cards, and files and directories are paper tags. | ✅ A real `DesktopGridPage` on a wall panel, same `DesktopShortcutStore`. |
| Folders | Real folders you open on the desk. They are still real directories underneath. | ✅ A real `FolderPopupView`, with its own nested navigation. |
| Hotseat (`HotseatPredictor`) | A tray at the front of the desk, ordered by time of day as now. | ✅ Real predictions, real icons, real launch. |
| App drawer | A shelf or cabinet: alphabetic drawers, and search on the drawer front. | ✅ The real `DrawerPageView` and search. |
| Kinetic Halo | A ring around the wrist, flicked to spin. Its physics are already written. | ✅ The real `KineticHaloPageView` and its physics. |
| Widgets | Objects on the desk (clock, weather card). They are rendered as panels until a widget has a native form. | ✅ The board's own `DesktopWidgetLayer` draws them; the tray's grid button opens a real installed-widget picker. |
| Delete zone | A bin beside the desk: throw something in it to delete it, with the same confirmations. | ✅ A real bin panel, lit while a Room carry is over it; dropping deletes through the board's own store path. |

Drag and drop is in 3D: pick up an app card and drop it on the pinboard, into a folder or in the bin, using the same `DesktopShortcutStore` operations. Within the pinboard that is the phone's own drag path, unchanged, so a card moves, a card dropped on a card makes a folder, and a card dropped on the board's delete zone is removed. Across objects, the Room carry does the same three things — board to board, board to folder card, board to bin — without asking Android to carry a clip between two displays.

**Done when:** every launcher operation the phone has (add, move, folder, delete, widget) can be done in the Room, and the data is the same data the phone syncs.

- ✅ **Add:** the tray's **+** opens an app list and pins the chosen app to the first free cell (`DesktopGridPage.addApp`).
- ✅ **Move:** long-press drag inside the pinboard uses the phone's `DesktopGridAdapter.move`.
- ✅ **Folder:** dropping one card on another combines them; tapping a folder opens the real folder panel.
- ✅ **Delete:** dropping a card on the board's delete zone removes it through the same adapter/store path.
- ✅ **Data:** every object reads and writes `DesktopShortcutStore`; the phone sees the same grid.
- ✅ **Add a widget:** the tray's grid button opens every installed provider; choosing one runs the same `WidgetPlacement` bind/configure state machine as the phone, and `VrActivity.onActivityResult` finishes it. The board then rebuilds its widget layer.
- ✅ **Cross-object drag:** long-press a card, carry it with the ray, and release over the bin to delete or over the board to move/combine. `VrRoomDrag` owns the gesture while it is outside its page; the bin lights when the ray is over it.
- ✅ **Native furniture:** `prism_world.cpp` draws a framed pinboard, tray ledge and legs, shelf frame, floor-standing bin and Halo stand around the pages, all in each panel's own model basis, so moving an object takes its furniture with it.
- 🟡 **Not looked at on a headset:** the Room's layout, the carry gesture, the pickers and the new furniture are built and packaged, but no session has run since they were written.

### Phase 12 — The hand menu, notifications and system UI

**Goal:** the things a phone keeps in its status bar and shade.

**Builds on:**
- `PrismNotificationListener.kt`, `NotificationHistory.kt` and [NotificationsPageView.kt](app/src/main/java/com/prism/launcher/notifications/NotificationsPageView.kt).
- `LockGate.kt`, `PrismLockActivity.kt`, `PatternView.kt`, `DuressResponder.kt`, `PrismLockScope.kt` and `MedicalRecord.kt`.

**Work:**
- **Wrist menu** (look at your palm): the clock, battery, mesh state, wallet balance, quick toggles, the carousel, and recenter.
- **Notifications** arrive as small cards (letters, in Workshop) that slide onto the desk edge, with an optional spatial chime. Persistent progress notifications become small objects with a progress bar:
  - drive compression (`DriveCompressionService`)
  - downloads
  - VideoCraft and ImageCraft renders
  - quantisation
  - Nora and Aether training
  - mining

  They are touchable and have their Stop buttons.
- **Lock screen:**
  - The pattern is drawn in the air on a 3×3 grid.
  - The duress credential behaves exactly as on the phone.
  - The headset's own presence sensor triggers the lock gate, like screen-off.
  - Entry is hidden in any cast or recording, because a headset can be mirrored.
- **Medical card:** it is a phone feature. On a headset, show it only from the lock screen's emergency button.

**Done when:** a notification from a trusted phone (SMS relay, clipboard, call) reaches the headset and can be acted on without opening a page.

### Phase 13 — Onboarding in VR

**Builds on:**
- [OnboardingContent.kt](app/src/main/java/com/prism/launcher/onboarding/OnboardingContent.kt) ("everything Prism does, written down once"), `OnboardingOverlay.kt`, `OnboardingTour.kt` and `DesktopTour.kt`.
- `SwipeTriggerSetupView.kt`, `WalletSetupView.kt` and `LykeAccountSetupView.kt`.

**Work:**
- The tour's steps play out in the Room. Each step points at the real object it describes.
- Gesture capture: the page-picker swipe becomes a hand gesture recorded with the same three-sample capture.
- Wallet creation and restore, with the recovery phrase shown on a physical card. Warn that a phrase on screen can be captured by a cast; when restoring, offer phone pairing so the phrase is typed on the phone instead.
- Comfort setup (seated or standing, handedness, IPD check) and room setup (Phase 8).

**Done when:** a new user goes from first launch to a paired phone and a placed desk without reading anything off-headset.

---

## Part C — Every feature, in VR

Each phase lists the features in a domain. Everything works as a panel from Phase 3; these phases add what VR does better, and name what a headset cannot do.

### Phase 14 — Browser, DNS and privacy

**Builds on:**
- [BrowserPageView.kt](app/src/main/java/com/prism/launcher/browser/BrowserPageView.kt) and `BrowserTabsAdapter.kt`.
- `PrismWebViewClient.kt`, `PrismWebCache.kt`, `PrismWebHost.kt`, `P2pDnsManager.kt`, `PrismMirrorManager.kt` and `PrismDownloadsSheet.kt`.
- `WebAppBuilder.kt`, `WebShortcuts.kt`, `HostBlocklist.kt`, `PrivateDnsVpnService.kt`, `BlockedIpv4RouteTable.kt`, `PrismTunnelEngine.kt` and `VpnBridge.kt` (desktop).

**Work:**
- Tabs are a fan of slates you can spread out across the room: open four sites side by side.
- Each tab keeps its per-tab VPN, private mode, blocklist, and P2P DNS for mesh sites (`.p2p`, mesh names from `MeshDns`).
- "Install as app" (`WebAppBuilder`) produces a VR panel app the Room can pin.
- **WebXR:** Android WebView does not do immersive WebXR. Phase 14b evaluates bundling Chromium (the desktop already runs CEF via `CefRuntime.kt`) only for `immersive-vr` sessions. This is a separate decision.
- Video goes full-screen into the cinema environment (Phase 25).

**Done when:** browsing, downloads, hosting a site to the mesh and the per-tab VPN all work from the headset.

### Phase 15 — Messaging, Sam, characters and agents

**Builds on:**
- [MessagingPageView.kt](app/src/main/java/com/prism/launcher/messaging/MessagingPageView.kt), `ConversationActivity.kt`, `LinkedChatActivity.kt`, `MessagingBridgesView.kt`, `MessagingApi.kt`, `RcsChat.kt` and `TrustedMessages.kt`.
- `SmsRelay.kt`.
- `SamConversation.kt`, `ChatContext.kt`, `SamCompaction.kt`, `AiManager.kt` and `GgufInferenceService.kt`.
- `CharacterConversationActivity.kt`, `CharacterStore.kt` and `CharacterPrompt.kt`.
- `CakeChat*`, `AgenticEngine.kt` and `AgenticBuiltinTools.kt`.

**Work:**
- Threads become a notebook on the desk; open one to read it at a comfortable size.
- **Texts:** a headset has no radio. Texts arrive through the paired phone (SMS relay, trusted messages and Prism RCS). Prism RCS and the messaging-network bridges already go through APIs and the mesh, so they work unchanged.
- Sam gets a presence: a soft light on the desk that pulses while thinking (`ThinkingTextAnimator`'s states). Call mode (`CallModeActivity`) is a natural fit, a conversation by voice while doing something else.
- **Characters:** a user character's backdrop becomes the environment for the conversation. A character with an image or 3D asset (AssetCraft, Phase 23) stands in it.
- Agentic tools are unchanged, with the headset's own permission prompts.

**Done when:** a Sam conversation with tools, a character chat and a relayed SMS reply all work hands-only.

### Phase 16 — Nora and Aether

**Builds on:**
- [NoraBrainView.kt](app/src/main/java/com/prism/launcher/nora/NoraBrainView.kt) and `NoraTelemetry.kt`.
- `AetherBrainView.kt` and `AetherTelemetry.kt`.
- [AetherModelView.kt](app/src/main/java/com/prism/launcher/aether/AetherModelView.kt) and `AetherSkinnedModel.kt` (Aether is already a skinned, animated 3D body, from `assets/3dmodels/Aether.pskn`).
- `NoraService.kt`, `AetherService.kt` and the training activities.

**Work:**
- **Brains in volume:** the connectome views become volumetric. The regions sit in a translucent 3D brain, and the pathways light up between them from the same lock-free telemetry. You can walk around Nora's cortex while she trains.
- **Aether, physically present:** she stands in the room at human scale, with her existing arrival and idle animations and gaze toward the user. Her chat panel floats beside her.
- **Training on the headset:** training pauses on thermal pressure (Phase 7). It can be offloaded to a trusted phone or desktop through the existing mesh and background-job paths (`NoraBackgroundJobs.kt` on the desktop).

**Done when:** Aether stands in a passthrough room and holds a spoken conversation, and Nora's training is visible in 3D.

### Phase 17 — Calls

**Builds on:**
- [MeshCalls.kt](core/src/main/kotlin/com/prism/launcher/calls/MeshCalls.kt), `MeshGroupCalls.kt`, `MeshVideo.kt` and `MeshGreeting.kt`.
- `CallActivity.kt`, `GroupCallActivity.kt`, `VideoCallActivity.kt`, `CallTranscriber.kt`, `CallTranscriptOverlay.kt` and `MeshCallRecorder.kt`.
- `MeshvoicePageView.kt`, `CallRinger.kt` and `CallDevices.kt`.

**Work:**
- **Spatial audio:** each participant's voice comes from their tile's position, which makes group calls understandable.
- **Video tiles:** they become portrait frames standing on the desk. The headset's camera is not available as a "selfie" camera. Video out sends the user's avatar card (Phase 17b can add a stylised avatar driven by face and hand tracking), and video in is full.
- **The dialer:** a physical keypad (`DialKeyView`'s iOS layout, with keys that depress).
- **Carrier calls:** a headset has no telephony. They are answered by handing off to the paired phone, or relayed from it as audio where the phone allows it. `PrismInCallService` and carrier call recording stay phone-only.
- **Ringtones:** these come from the direction of the phone's tile, or the wrist.

**Done when:** a four-person mesh group call works with spatial audio and live transcription.

### Phase 18 — Files, drives, compression and storage

**Builds on:**
- [FileExplorerPageView.kt](app/src/main/java/com/prism/launcher/files/FileExplorerPageView.kt), `StorageSheets.kt`, `StorageVolumes.kt`, `UsbDrives.kt` and `UsbMassStorage.kt`.
- `PhoneDrives.kt` and `TrustedDrives.kt`.
- [DriveCompression.kt](core/src/main/kotlin/com/prism/launcher/storage/compress/DriveCompression.kt), `CompressionJobs.kt`, `CompressedFile.kt` and `DriveCompressionService.kt`.
- `HostedStorageServer.kt`, `TrustedStorageBridge.kt`, `NetworkStorage.kt`, the drive file systems (`Ntfs`/`Ext4`/`ExFat`/`Fat` `FileSystem.kt`), `IsoImage.kt` and `StorageAdmin.kt`.

**Work:**
- **A filing cabinet.** Each drive is a drawer: internal storage, a USB-C stick plugged into the headset, an SD card, and the drives of every trusted device. Your desktop's C: and F: are drawers labelled with the PC's name.
- **The drive menu** (Compress drive…, Decompress drive) opens on grabbing a drawer's handle. Compression runs in the background exactly as now, and its progress object sits on the cabinet (Phase 12).
- **Previews:** files open by being pulled out onto the desk. Images and PDFs are flat sheets, and 3D files open in AssetCraft's viewer.
- **Physical USB drives:** a stick plugged into the headset appears as a new drawer within a second (the attach receiver already exists). Format and burn need the same privileges as on a phone, and are hidden where unavailable.

**Done when:** browsing the desktop's drives from the headset is as fast as on the phone (the cached drive list from the last fix), and a compression started on the headset shows progress there and on the phone.

### Phase 19 — Trusted devices, displays, mouse and clipboard

**Builds on:**
- [TrustedDevices.kt](core/src/main/kotlin/com/prism/launcher/trusted/TrustedDevices.kt), `DeviceKeys.kt`, `TrustedSeal.kt`, `PairingCode.kt` and `PairLink.kt`.
- `TrustedLocations.kt`, `ClipboardHistory.kt` and `TrustedFileTransfer.kt`.
- [WirelessDisplay.kt](core/src/main/kotlin/com/prism/launcher/display/WirelessDisplay.kt), `MirrorStream.kt`, `DisplayReceiverActivity.kt`, `PageMirror.kt` and `DesktopMirror.kt`.
- `RemotePointer.kt`, `MousePageView.kt` and `DesktopPointer.kt`.

**Work:**
- **Pairing:** the code is shown on a card you can read from the other device, or typed on the keypad. Per-device keys mean the headset gets its own key pair sealed by its own wallet, with nothing new to design.
- **The headset as a display: the big win.** A trusted PC or phone can *extend* or *mirror* to the headset (`WirelessDisplay`'s Show and Mirror). Each extended page or mirrored screen becomes a panel, which gives virtual monitors for the desktop with no extra software on it.
- **The mouse page** becomes a trackpad on the desk that drives the PC's pointer (`RemotePointer`), for controlling the mirrored desktop.
- **Clipboard:** a clipboard tray on the desk, with history shared across devices as now.
- **Locations:** trusted devices' locations on the tabletop map (Phase 28).

**Done when:** a Windows desktop shows two extended Prism pages and its mirrored screen as three panels in the headset, driven by the desk trackpad.

### Phase 20 — Meshnet, VPN, server roles and the access point

**Builds on:**
- [MeshCore.kt](core/src/main/kotlin/com/prism/core/MeshCore.kt), `MeshMembership.kt`, `MeshTransport.kt`, `MeshDns.kt`, `MeshTls.kt` and `PrismMeshService.kt`.
- `VpnPageView.kt`, `VpnRoute.kt`, `WireguardController.kt`, `WireguardServerEngine.kt`, `VpnMultiplexer.kt` and `L2tpEngine.kt`.
- `ServerDirectory.kt`, `DirectoryServer.kt`, `HolePunch.kt`, `PhonePunching.kt`, `FleetBridge.kt`, `PrismProxyServer.kt` and the access point package.

**Work:**
- **A mesh globe** on the desk: peers as lights, routes as arcs. The data comes from `MeshComputeRegistry` and the peer list.
- **VPN country picking** on the globe (`VpnRoute`).
- **Server role:** allowed, with a battery and heat warning. Headsets are almost always on Wi-Fi, so hole punching rarely applies; the existing mobile-data-only rule already covers this.
- **Verify on each runtime:**
  - whether `VpnService` is permitted (Horizon OS and Android XR policies differ)
  - whether Wi-Fi Direct and LocalOnlyHotspot exist for the access point

  Hide what is not there.

**Done when:** the headset joins the mesh, resolves mesh names, uses a VPN route and serves as a mesh node where the OS allows it.

### Phase 21 — Wallet, PrismCoin, markets and payments

**Builds on:**
- [WalletPageView.kt](app/src/main/java/com/prism/launcher/wallet/WalletPageView.kt), `WalletVault.kt` and `WalletKeystoreCipher.kt`.
- `PrismCoin*` (psc), `WalletNetwork.kt`, `CoinConvertDialog.kt` and `MiningService.kt`.
- `ComputeMarketView.kt`, `ComputeDebtLedger.kt`, `PayLaterPolicy.kt`, `ModelShopView.kt`, `ModelCheckoutActivity.kt`, `ModelPayments.kt`, `ModelRefunds.kt` and the helper package (bills).

**Work:**
- **The wallet object:** a wallet on the desk. Opening it shows coins as stacks sized by balance, and receive-QR cards. Sending needs a confirm gesture (pinch and hold), plus the wallet unlock.
- **Mining:** off by default on headsets (Phase 7). Pay-later and the compute market are unchanged.
- **The phrase:** never displayed while a cast or recording is active (Phase 13).

**Done when:** receiving, sending, converting and paying for a mesh model all work with the same ledgers as the phone.

### Phase 22 — Models and on-device AI infrastructure

**Builds on:**
- [ModelsPageView.kt](app/src/main/java/com/prism/launcher/ModelsPageView.kt), `ModelStoreView.kt`, `ModelDownloadManager.kt`, `QuantPickerDialog.kt`, `QuantizationService.kt`, `PrismQuantizer.kt` and `SafetensorQuantizer.kt`.
- `GgufInferenceService.kt` and the vendored llama.cpp.
- `NpuSupport.kt`, `AndroidNpuReporter.kt` and `PrismSwap.kt`.
- `MeshInference.kt`, `MeshAiHost.kt`, `P2pModelRegistry.kt` and `OllamaDiscoveryService.kt`.

**Work:**
- **NPU support:** XR2-class chips are Snapdragon with a Hexagon NPU. `NpuSupport` gains their profiles, and the vendored ggml Hexagon backend applies.
- **Memory:** headsets have less spare RAM than phones while rendering. `PrismSwap` and `InferenceMode` choose smaller defaults, and mesh offload to a trusted desktop is suggested first.
- **The Models page:** becomes a shelf of model "cartridges" (Workshop) with size and speed labels.

**Done when:** a 1–3 B GGUF runs on-headset at an acceptable speed, and larger models offload transparently to a trusted desktop.

### Phase 23 — The creative suites

**Builds on:**
- [AssetCraft.kt](core/src/main/kotlin/com/prism/launcher/assetcraft/AssetCraft.kt), `MeshScene.kt` (meshes, bounds, animation, nodes, camera), `GameCraft.kt`, `GameBuild.kt` and `GameCode.kt`.
- `ImageCraft.kt`, the videocraft package, `AudioCraft.kt`, `DatasetCraft.kt`, `ModelCraft.kt` and `ModelCraftPageView.kt`.
- The photopix package and `PhotoPixView.kt`.
- `PhotosPageView.kt` and `PhotoBackup.kt`.
- `EditorPageView.kt` and `TimeMachine.kt`.

**Work:**
- **AssetCraft and GameCraft:** generated or imported meshes stand in the room at true scale, and you can walk around them, grab them and scale them. This is the most natural VR fit in Prism. GameCraft games built for a flat screen play on a panel. Phase 38's stereo techniques can apply to them because Prism owns their renderer.
- **VideoCraft:** films play in the cinema environment (Phase 25), and the storyboard is cards on the desk.
- **PhotoPix:** layers explode into depth so you can see the stack, while editing stays on the panel.
- **Photos:** a spatial gallery. Spatial (stereo) photos, from depth estimation (Phase 37) or from stereo captures where the headset can take them.
- **ModelCraft and DatasetCraft:** training graphs (`VoiceTrainingGraphView`) as panels, and datasets as folders on the desk.
- **The code editor:** multi-panel. The file tree, editor and terminal become three slates, with the Writer keyboard or a physical keyboard.

**Done when:** a mesh generated in AssetCraft can be placed on the real floor, and a VideoCraft film plays in the cinema.

### Phase 24 — Speech

**Builds on:**
- [PrismSpeaker.kt](core/src/main/kotlin/com/prism/launcher/speech/PrismSpeaker.kt), `KokoroEngine.kt` and the clone engines (`OpenVoice`, `KnnVc`, `FreeVc`, `SeedVc`, `PocketTts`).
- `Dictation.kt`, `WhisperEngine.kt` and `VoiceInputController.kt`.
- `KokoroMeshShare.kt` and `SpeechMeshServer.kt`.

**Work:**
- **Spatialised TTS:** speech comes from whoever is speaking (Aether, a character, a tutor), not from everywhere.
- **Dictation:** a mic button on every field plus a push-to-talk wrist gesture.
- **Heavy voice conversion:** offloaded over the mesh as now.

**Done when:** every TTS surface is spatial and every text field takes dictation.

### Phase 25 — Social, media and learning

**Builds on:**
- [LykeView.kt](app/src/main/java/com/prism/launcher/social/LykeView.kt), `LykeStore.kt` and `LykePipActivity.kt`.
- `NebulaSocialPageView.kt` and `NebulaEngine.kt`.
- The Stremio packages (`TorrentStreamer.kt`, `DebridClient.kt`, `StremioPlayback.kt`).
- The language packages (`LessonRunner.kt`, `ScenarioBank.kt`, `TutorPortrait.kt`, `TutorFace.kt`, `LearningPathView.kt`).
- `JournalPageView.kt`.

**Work:**
- **The cinema environment:** a dimmable theatre (or a darkened passthrough room) for Stremio and long-form video, with a big curved screen and spatial audio.
- **Lyke:** a vertical video wall you swipe up through. PiP (picture-in-picture) becomes a small screen you can leave on a shelf.
- **The language tutor:** the tutor's portrait becomes a 3D tutor at the table. Conversation lessons happen inside their `ScenarioBank` situation (a café, a station) as a light environment, which turns rehearsal into immersion. The learning path is a winding trail on the tabletop.
- **Journal:** a physical notebook, written by voice or keyboard.

**Done when:** a conversation lesson runs inside its scenario with the tutor present.

### Phase 26 — Games

**Builds on:**
- [Arcade.kt](core/src/main/kotlin/com/prism/launcher/minigames/Arcade.kt) and `ArcadeExpansion.kt`.
- `Chess.kt` and `ChessReview.kt`, `Pong.kt`, `Pinball.kt` and `Minesweeper.kt`.
- PaperWar: `PaperBase.kt`, `WorldMap.kt`, `Battle.kt` and `PaperWarView.kt`.
- [Fps.kt](core/src/main/kotlin/com/prism/launcher/minigames/Fps.kt) (the shared first-person floor), `Doom.kt`, `Zombies.kt` and `ZombieNet.kt`.
- `EchoChamber.kt` and `EchoAssets.kt`.
- `GeoTagStore.kt`, `GeoTagNet.kt` and `MinigameMesh.kt`.

**Work:**

| Game | VR form |
|---|---|
| Arcade (13 + 6 games) | Real arcade cabinets in a corner of the room. The game renders on the cabinet screen and you play with the stick and buttons. |
| Chess | A real board on your desk. Pieces are picked up by hand, and the review is spoken by the coach. |
| Pong, Pinball | Physical tables, with your paddle on your hand. Pinball's segment table becomes geometry with real flippers on the triggers. |
| Minesweeper | Pencil tiles on a paper sheet on the desk. |
| PaperWar | A tabletop strategy game. The pencil-drawn world map unrolls across your real desk, bases are paper cut-outs, and battles play out on the table. It is the purest skeuomorph in Prism. |
| Echo Chamber | Full immersion. The maze becomes a room-scale or seated stereo world. The hunter hears you through the real microphone, as it already does. |
| Zombies, DOOM | True stereo first-person: `Fps.kt`'s renderer gains two eye cameras and head-look. Multiplayer is unchanged through `ZombieNet`. |
| GeoTag | Mixed-reality art on real surfaces. Its ARCore placement logic moves to the OpenXR planes of Phase 8, and mesh multiplayer is unchanged. |

**Done when:** chess, PaperWar, Echo Chamber and Zombies are native VR, and the arcade cabinets work.

### Phase 27 — Science

**Builds on:**
- [ProteinPanel.kt](app/src/main/java/com/prism/launcher/science/ProteinPanel.kt), `StructureView.kt` and the protein package (`FoldingModel.kt`, `ProteinChemistry.kt`).
- `MeshFolding.kt` and `ProteinHost.kt`.
- `CosmicRayPanel.kt`, `RfSurveyPanel.kt`, `ClinicalPanel.kt`, `Instruments.kt` and `LabNotebook.kt`.

**Work:**
- **Proteins:** a predicted structure becomes a molecule you hold and rotate, with confidence as colour along the backbone.
- **The RF survey:** samples placed in real space where they were measured, which is a natural VR heat map.
- **Audiometry** (`Instruments.Audiometry`): a headset has calibrated, sealed audio close to the ear, so this suits it. Its calibration needs re-validation per headset model.
- **Spirometry:** uses the headset microphone, with validation needed.
- **The cosmic-ray detector** needs camera frames:
  - Meta's Passthrough Camera API (with permission, on newer Horizon OS) might supply them.
  - Elsewhere it is unavailable, so it is hidden.
- **The lab notebook:** as is, on a physical notebook.

**Done when:** a structure can be folded on the mesh and held in the hand.

### Phase 28 — Maps, mail, system tools and settings

**Builds on:**
- [MapsPageView.kt](app/src/main/java/com/prism/launcher/maps/MapsPageView.kt), `OsmMapView.kt`, `MapTiles.kt` and `MapServices.kt`.
- The email packages (`EmailServer.kt`, `EmailClient.kt`).
- `TaskManager.kt`, `SystemHealth.kt`, `DiagnosticsActivity.kt`, `PrismLogger.kt`, `UpdateCenter.kt` and `UpdateSandbox.kt`.
- `Pdb.kt` and `PdbTerminalActivity.kt`.
- [SettingsActivity.kt](app/src/main/java/com/prism/launcher/SettingsActivity.kt) and `SettingsCatalog.kt` (every setting, declared once).

**Work:**
- **Maps:** a tabletop map of OSM tiles. Pinch to zoom, and you can see routes and trusted devices' locations. The headset has no GPS, so its own position comes the way the desktop's does (`DesktopGeolocation.kt`'s Wi-Fi estimate) or from the paired phone.
- **Settings:** a control panel generated from `SettingsCatalog`, so every setting appears automatically, with toggles as rocker switches and choices as dials (Workshop). VR adds its own section: comfort, input, passthrough, room and stereo profiles.
- **The update center:** quarantines VR APKs the same way, and its repositories gain a VR asset.
- **The PDB terminal and diagnostics:** panels. The task manager also shows XR runtime stats.
- **The mail client and server:** unchanged as panels.

**Done when:** every setting in `SettingsCatalog` is reachable in VR, including the new VR section.

### Phase 29 — Cloud storage and cloud gaming

**Builds on:** [CloudGaming.kt](app/src/main/java/com/prism/launcher/cloud/CloudGaming.kt), `CloudGamingActivity.kt`, `CloudStorage.kt`, `CloudHost.kt`, `CloudVault.kt`, `CloudManifest.kt`, and on the desktop `GameHost.kt`, `SteamLibrary.kt` and `GameSandbox.kt`.

**Work:**
- **Cloud gaming:** a Steam game running on a mesh PC streams to a huge curved screen, with controllers as a gamepad. This is "PC games in a headset" over the mesh, using what already exists.
- **Cloud storage:** a drawer in the cabinet.

**Done when:** a Steam game hosted by a trusted desktop is played on the headset with controllers.

### Phase 30 — Virtualization: guest OSes, Windows programs and Android apps

**Builds on:**
- [VmController.kt](app/src/main/java/com/prism/launcher/virtualization/VmController.kt) and `VncSurfaceRenderer.kt`.
- [NineRuntime.kt](app/src/main/java/com/prism/launcher/virtualization/NineRuntime.kt), `WineContainer.kt` and `WineSession.kt`.
- [VirtualAppHostService.kt](app/src/main/java/com/prism/launcher/virtualapp/VirtualAppHostService.kt), `VirtualAppEmbedder.kt`, `VirtualAppRunner.kt`, `VirtualPackage.kt`, `VirtualContext.kt`, `SystemServiceHook.kt` and `VaultService.kt`.
- The core virtualapp package (`DalvikInterpreter.kt`, `AndroidSurface.kt`).

**Work:**
- **Guest OS displays:** a guest OS's VNC display renders into a panel, which makes a virtual monitor for PrismOS or an ISO.
- **Windows and Linux programs** run through NINE (x86-64 → AArch64, and XR2 is AArch64). Each window is a panel. `third_party/nine` is never edited; only Prism's side changes.
- **Android app virtualization:** the `SurfaceControlViewHost` path already hands Prism a `SurfacePackage` and an input channel for each virtualized app. In VR that surface is placed on a panel, and touches arrive through the same channel. This is the foundation of Part D.

**Done when:** a virtualized Android app, a Wine program and a VM each show as a panel and take input.

### Phase 31 — Prism Writer as a keyboard object

**Builds on:** [PrismKeyboardView.kt](app/src/main/java/com/prism/launcher/writer/PrismKeyboardView.kt), `KeyboardLayout.kt`, `SwipeDecoder.kt`, `Autocorrect.kt`, `WriterSuggestions.kt`, `WriterEmojiPanel.kt`, `WriterGifPanel.kt` and `WriterKeyboard.kt` (desktop).

**Where it stands:** the keyboard object exists in the headset and is typed on by controllers and by several fingers at once. Glide, suggestions and the physical-keyboard passthrough are not built.

**Work:**
- ✅ **The keyboard object, in the headset.** It is the mobile keyboard's own view, `WriterTouchKeyboard`, on a `VrToolPanel`: the same four letter rows, the same shift, comma, space, period, return, backspace, `123` and dismiss keys, the same digits-and-punctuation layer, with no divergence in layout or buttons. Every colour is the theme selected in Themes — tray `card`, keys `raised`, pressed keys `accent`, labels `text` — and the keys repaint when that theme or the Keyboard Theme setting changes. `VrWriter` hangs it under the page whose field has focus and types into that field's own `Editable`. It is the object Phase 4 needed, because an `InputMethodService` cannot be raised over a page's `VirtualDisplay`.
- ✅ **"Enable Prism Writer" is this keyboard, in VR.** On a headset the Settings switch turns `PrismSettings.getWriterBubble()` on and off rather than running `ime enable`/`ime set`: the system IME it used to select opens on the flat display and can never appear over a page, so the switch now means the Writer panel and its bubble, and `WriterIme.enable`/`disable` short-circuit to the same flag. The switch on a phone still selects the system IME.
- 🟡 **Poke typing:** a physical keyboard laid on the desk, built from `KeyboardLayout`'s key grid. Keys depress, and audio and haptics confirm each press.
  - A key lights while a finger is on it and fires on press. The layout is `WriterTouchKeyboard`'s own (four letter rows plus a symbols layer, no long-press accents), not `KeyboardLayout`'s grid, and there is no key-click audio or haptic yet.
- ✅ **More than one finger.** Every fingertip within 38 mm of the key plane becomes its own pointer of a single `MotionEvent`, so a hand can hold several keys at once. This is the multi-finger typing a one-poke keyboard cannot do; the joints are the runtime's own hand tracking.
- 🟡 **Ray glide:** drawing across the keys with a ray uses `SwipeDecoder` unchanged. Not built: the ray types by pressing keys, not by gliding over them.
- 🟡 **Suggestions:** the strip floats above the keys. Emoji and GIF panels are trays. Not built in the headset; the phone's Writer has them.
- ✅ **Physical keyboards:** a Bluetooth keyboard is detected and shown in passthrough, and the virtual keyboard steps aside.
  - Half of it: `VrActivity.dispatchKeyEvent` sends every key to the page the ray is on, which is the focused field. The keyboard is not drawn in passthrough, and the Writer panel does not yet hide when one is paired.

**Done when:** a paragraph can be typed by poke or glide at a usable speed, with autocorrect and suggestions.

### Phase 32 — Desktop and phone interop

**Builds on:** [DesktopDisplay.kt](desktop/src/main/kotlin/com/prism/desktop/DesktopDisplay.kt), `DesktopMirror.kt`, `DesktopPageMirror.kt`, `AdbBridge.kt`, `PdbAdb.kt`, `ProfileArchive.kt` and `TimeMachine.kt`.

**Work:**
- **Pages to the headset:** the desktop app gains "Send this page to the headset" (the EXTEND path) and "Mirror this screen to the headset".
- **Debugging:** the headset shows up in the desktop's `adb` through PDB, exactly as phones do, which makes development of Prism VR itself easier.
- **Profiles:** move between phone, desktop and headset, and VR workspaces travel with them.

**Done when:** a desktop page is extended to the headset with one click, and the headset is debuggable through PDB.

### Phase 33 — Plugins, dynamic pages and the theme creator

**Builds on:** [PrismPlugin.kt](core/src/main/kotlin/com/prism/launcher/plugins/PrismPlugin.kt) (a node-tree contract), `PluginPages.kt`, `DynamicPageLoader.kt`, `PluginRenderer.kt` (desktop), `ThemeEditorActivity.kt` and `ThemeDragCanvas.kt`.

**Work:**
- **Plugins:** they already describe their UI as a node tree. A VR renderer for that tree lets plugins appear as panels or simple 3D objects without any plugin changes.
- **The theme creator in VR:** drag primitives in 3D and set materials (Phase 9) with a live preview.

**Done when:** an existing plugin page renders in VR without being rebuilt.

---

## Part D — Turning mobile apps into VR apps

The goal is to take ordinary Android apps and present them as VR apps. At minimum, the app's UI is shown to *both eyes* so it reads as a real object in 3D space. At best, it has real depth, head-tracked control and controller input.

Two things define the approach:

1. **The correct stereo picture of a 2D app is not two identical images side by side.** The app's single image is placed on a surface *in 3D space*, and each eye sees that surface from its own position. That is "the same UI in both eyes" done right: the brain fuses it as a solid screen at a real depth. Identical side-by-side halves are only correct for phone-in-a-viewer headsets, which Phase 35 also covers.
2. **Prism hosts the apps itself.** Android does not let one app launch another app's activities onto a private virtual display. Prism's own runtime, `:virtualapp` with `SurfaceControlViewHost` (Phase 30), is how an app's pixels and input reach Prism, and it is why Prism can go further than any launcher: the app's code runs inside a process Prism controls. This matches Prism's rule of using its own runtime and never an emulator.

### Phase 34 — The app library in VR

**Builds on:**
- [VirtualizedAppLauncher.kt](app/src/main/java/com/prism/launcher/virtualization/VirtualizedAppLauncher.kt), `VirtualizedAppVault.kt`, `VirtualAppProbe.kt` and `VirtualAppCheckService.kt`.
- `AndroidAppCatalog.kt`, `TrustedAppTransfer.kt`, `TrustedApps.kt` and `AppStoreCatalog.kt`.

**Work:**
- **Every installed app:** shown on the drawer shelf. Each one carries a verdict from `VirtualAppProbe` ("would this run inside Prism?"): runs in Prism, runs natively only, or won't run.
- **"Open in VR"** runs the app in Prism's virtualization and places its surface on a panel (Phase 30). Apps that cannot be virtualized open as the runtime's own 2D panel, which Prism launches and cannot alter.
- **Apps from the phone:** move them from a trusted phone with `TrustedAppTransfer`, which already exists for virtualization.
- **Per-app VR profiles:** screen size, distance, curvature, stereo mode, depth strength, input mapping and refresh. Stored with the vault, and shareable over the mesh (Phase 39).

**Done when:** ten popular apps open in VR panels from the shelf, each with a remembered profile.

### Phase 35 — Stereo presentation modes

**Where it stands:** Mode A is implemented for a stereoscopic wireless display — a linked device's screen becomes the whole headset frame, drawn per eye, with everything else out of it. Nothing has been seen on a headset yet, and Modes B and C are not started.

**Work:**
- ✅ **Mode A, the screen in space (default).** The app's surface is a quad or cylinder compositor layer at the profile's distance and size. Both eyes see it with correct parallax, so it is solid, sharp and comfortable. A 2D app needs nothing more to look like it belongs in VR.
- 🟡 **Mode B, theatre.** The same surface very large and curved, in the cinema environment, for video and games.
  - The stereoscopic wireless display is already large: `drawRemote` sizes the surface to 52° horizontally and 48° vertically at 2 m, which is the full field of a Quest. It is flat, and there is no cinema environment around it — that is what is missing.
- 🟡 **Mode C, viewer split for phone headsets** (Cardboard-style viewers, where the phone *is* the display):
  - Prism splits its own screen into two eye viewports.
  - Both halves show the same app surface, each rendered from its eye's position (the Mode A picture computed on the phone).
  - Lens correction: barrel distortion and chromatic-aberration correction per viewer profile (QR viewer parameters).
  - IPD: adjustable.
  - Head tracking: the phone's rotation-vector sensor, rendered with low-persistence timing.

  This makes the phone flavor a VR device too.
- 🟡 **Recentering and comfort:** apply to all three, and the panel never follows the head.
  - The remote screen is placed in the stage space, so it never follows the head; there is no recentre gesture for it yet (Phase 6/11 own that).

**Done when:** one app shows correctly in all three modes, and Mode C works in a standard viewer on a phone.

- 🟡 **Mode A is built; the rest is not.** What is implemented, end to end: `PrismApp` hands a mirror marked `stereo` to `StereoViewer` instead of opening the flat receiver; `VrRemoteScreen` connects `MirrorStreamClient`, decodes each JPEG and queues RGBA; `VrWorld.nativeRemoteActive(true)` makes `renderEye` skip the room, the city and the panels entirely and clear to near-black; and `drawRemote` draws the far screen once per eye through that eye's own view-projection, so the plane has real parallax instead of two pasted copies. Prism's own panels are hidden for the duration, which is what stops the "split page with the launcher still visible" the old flat receiver produced. Not verified on hardware, and Modes B and C are untouched.

### Phase 36 — Input translation

**Builds on:**
- [SystemServiceHook.kt](app/src/main/java/com/prism/launcher/virtualapp/SystemServiceHook.kt) and `VirtualContext.kt`: the virtualized app's system services already pass through Prism.
- `AndroidSurface.kt` (core): the framework surface an app's startup touches.

**Work:**
- **Touch:** the ray and poke of Phase 4 become multi-touch on the app's surface: one hand per pointer, with two-hand pinch-zoom.
- **Gamepad:** controllers present as a standard Android gamepad (`InputDevice.SOURCE_GAMEPAD`) to apps that take one. Apps that only take touch get **touch mapping profiles**: buttons mapped to screen regions, and sticks to virtual joysticks, as on handheld emulators.
- **Head pose as the phone's sensors.** The virtualized app's `SensorManager` is served by Prism:
  - the rotation vector, gyroscope, accelerometer and magnetometer come from the headset's head pose
  - "gyro aim" in games becomes head-look
  - AR-style apps that turn with the phone turn with your head
  - each app profile chooses which axes are mapped, and with what sensitivity and recentering

  This is the single biggest step from "a 2D app in VR" to "a VR app".
- **Orientation:** apps that lock to portrait or landscape get a panel of the matching shape. Rotation requests resize the panel, not the world.

**Done when:** a gyro-aimed mobile shooter is played with head aim and controller buttons, and a touch-only game is played through a mapping profile.

### Phase 37 — Depth for 2D apps

Depth makes a flat app look three-dimensional on its panel. There are two sources.

**A. Depth from the view hierarchy (apps Prism hosts).** A virtualized app's views live in a process Prism controls. `VirtualAppRunner` can read the window's view tree, each view's bounds, elevation and translation Z, and its drawing order. Each layer is rendered to its own surface and offset in depth by its elevation and nesting:
- cards float above the list
- dialogs float above the screen
- the FAB floats above everything

This is real stereo parallax from the app's own structure, with no guessing. It works for most standard-widget apps, and is off for apps that draw everything into one canvas.

**B. Depth from pixels (anything).** A monocular depth model (a small Depth-Anything or MiDaS-class network, run through the existing ONNX path, `OnnxAccelerators`/NNAPI, or the Hexagon NPU) estimates depth per frame. Each eye's image is then synthesised by depth-image-based rendering:
- disocclusion inpainting
- temporal smoothing to stop shimmer
- a comfort clamp on maximum disparity

This applies to games, video and photos (it also gives spatial photos in Phase 23). It is expensive, so it is used per app profile, with frame-rate and thermal guards, and can be offloaded to a trusted desktop over the mesh as `MeshInference` already does for models.

ModelCraft could train a depth model ("Depth" as a ModelCraft kind is a natural follow-up), but the first version should use a proven pretrained network.

**Done when:** a standard-widget app shows layered depth, a video shows estimated depth without shimmer, and both respect the comfort clamp.

### Phase 38 — True stereo for 3D games

For games that render real 3D scenes with OpenGL ES or Vulkan, Prism can produce *true* stereo. That is possible because the game's code runs inside Prism's virtualization process, where Prism controls which graphics libraries it loads.

**Work:**
- **Interception:** Prism provides its own `libEGL`/`libGLESv3` and Vulkan layer shims to the virtualized process. It never patches the game's files, and never runs in an emulator.
- **Mode 1, depth reprojection.** Capture each frame's colour and depth buffer at `eglSwapBuffers` / `vkQueuePresentKHR`. Reproject that frame into the second eye using the depth buffer (or both eyes from a centre view). This is cheap, works for most games, and has small disocclusion artefacts.
- **Mode 2, geometry stereo.** Identify the game's projection and view matrices as they are uploaded (`glUniformMatrix4fv`, uniform buffers, push constants) by per-game profile or heuristics. Render each frame twice with per-eye offsets, so both eyes see true geometry. Head-tracked camera injection makes the game's camera follow the head where the profile maps it. This is the most convincing mode, and the most per-game work.
- **Budgets:** both modes keep the panel (Mode A) as the fallback, and drop to it automatically if the game misses frame budget twice in a row.
- **Per-game profiles:** which mode to use, matrix locations, depth range, convergence and separation, and UI-layer handling (HUD at screen depth). They are shared through Phase 39.

**Online games:** anti-cheat systems can treat graphics interception as tampering. Profiles must mark online games, and Mode 2 should be refused for games that forbid it. Prism's interception only ever runs in its own sandboxed process, on games the user chose.

**Done when:** an offline 3D mobile game plays in true stereo with head-look, and falls back gracefully when it cannot keep up.

### Phase 39 — Profiles, sharing and the VR app shelf

**Builds on:** [AppStoreCatalog.kt](core/src/main/kotlin/com/prism/launcher/appstore/AppStoreCatalog.kt), `AppStoreInstaller.kt`, `PublisherStore.kt`, `AppFingerprint.kt` and `SocialMeshSync.kt` (mesh sharing patterns).

**Work:**
- **App profiles** (Phases 34–38) are small signed documents keyed by `AppFingerprint`. They are shared across the mesh and rated, so one person's work getting a game into true stereo helps everyone.
- **Comfort ratings** per profile (comfortable, moderate, intense) are shown before launch.
- **App Store category:** a "Works in VR" category in the App Store catalogue, with the probe verdict and the best profile.

**Done when:** a profile made on one headset is found and applied on another.

### Phase 40 — Hardening and release

**Work:**
- **Device QA matrix:** Quest 3/3S, an Android XR device, Pico 4 Ultra, Vive XR Elite, and a phone in a viewer (Mode C).
- **Performance certification** against each store's requirements: Meta's VRC frame and comfort rules and Android XR's quality guidelines. Keep a clear account of what a launcher-replacement may do on each OS.
- **Store policies:** Prism virtualizes other apps and intercepts graphics. Before submitting, review each store's rules on code loading and app hosting. Sideloading and Prism's own update channel (`UpdateCenter`) remain the reliable route.
- **Docs:** the README gains a VR section, and the onboarding content gains the VR tour.

**Done when:** the VR flavor ships through Prism's update channel and passes its performance targets on every device in the matrix.

---

## Part E — The long horizon

These two phases are deliberately beyond the shipping plan. They reuse the stage, the mesh and Aether rather than
adding a second product, and each is written so it can ship in slices.

### Phase 41 — The OASIS: a planet-scale mesh universe

**Goal:** the stage stops being a room and becomes a world. Every Prism that joins a meshnet gets a planet of its
own; every mesh server is a star system; the server directories the mesh already phones home to become the map that
lets people find each other, travel, and publish the games they make. Ready Player One's OASIS is the reference, not
the specification: the point is one persistent, shared, user-authored place that a headset can enter.

**Builds on:** [AetherCity.kt](app/src/main/java/com/prism/launcher/aether/AetherCity.kt), [CityGen.kt](core/src/main/kotlin/com/prism/launcher/aether/look/CityGen.kt)
and the `aether/look` catalogue (the infinite city already streams in chunks with LOD, PBR materials and a day/night
sky); the MeshCraft engine (`core/src/main/kotlin/com/prism/launcher/meshcraft/`) for mesh, texture and shader
upscaling; `MeshTransport` / `PrismMeshService` for discovery and links; the mesh directories and P2P DNS
(Phase 20); `GameCraft`, `GameHost`, `PluginPages` and the page catalogue for user games; and Phases 5–10 for the
stage, panels and materials.

**Where it stands:** not started. The pieces it needs are in the tree — Aether's city generator, MeshCraft's three
upscalers, mesh discovery, the game host — but nothing joins them into a world, a scale model or a directory of
systems.

**Work:**

- **Upscaling is on by default, for everything that enters the world.** The engine already has the three
  upscalers and the procedural guarantees; this phase adds the model-backed variants and makes the whole
  pipeline the world's import path rather than a page the user has to visit.
  - Every mesh, texture set and shader that a place, an avatar or a user game brings in goes through
    `MeshCraft`'s pipeline on first load: model-backed mesh refinement, model-backed texture upcycling, and
    shader-family detection with a generated portable variant (the model writes the variant where one is
    installed; the existing generator is the fallback). The procedural path stays the guaranteed fallback when no
    model is installed or the device is over budget. Tab 2's arithmetic path stays as it is; the world path is
    the one that prefers the AI models, and the models ship with Prism rather than being an optional download the
    world waits for.
  - Budgets are part of the contract, not a later optimisation: 1.2 M triangles per place, 4096 px textures per
    set (8192 px for a hero asset), a hard shader-variant cap, and a decimated copy for anything the stage draws at
    distance. A world asset that exceeds budget is reduced deterministically, so two clients see the same thing.
  - Results are content-addressed and cached on disk and on the mesh, keyed by source hash plus upscaler version.
    One client upscaling a tree is what every other client in that system downloads; a client without the model
    produces the procedural result and marks it as such rather than looking broken.
- **Planet scale.** Aether's city generator is lifted from a city to a planet.
  - **One unit is one metre at the player.** The world uses a floating origin: the render origin rebases to the
    player's cell, and every transform is stored relative to that origin, so 6,371 km of planet does not cost
    float precision where the user is standing.
  - **Quadtree cells, not a single mesh.** The city's chunk streamer becomes a planet quadtree: a cube-sphere of
    cells, each subdivided by distance and refined to the same LOD rules, with biome, climate, coastline and
    population fields derived from the cell's coordinates. The existing city modules are the near-field detail
    layer; procedural massing handles everything past the horizon.
  - **Sky, atmosphere and water.** The photographed sky becomes an atmosphere model with a sun, a moon and a star
    field; oceans get a real surface at sea level; weather is a per-cell field, not a global switch. The stage's
    comfort rules still win: no forced locomotion, and the horizon is drawn at a scale that does not make people
    sick.
- **The mesh is the map.** The topology is the world model, and it is the whole trick.
  - **A client is a planet.** Any Prism connected to a meshnet — client, server, bridge or relay — contributes its
    own planet. Its seed comes from its identity key, so the planet is the same for everyone who visits and can be
    regenerated from the key alone; the owner's mesh presence is what makes it reachable.
  - **A server is a star system.** A device that takes the server role hosts a system: a star, its planets, and the
    orbits and links between them. Clients attached to it appear as worlds in that system; a client that moves to
    another server moves to another system, with its planet and its published places intact.
  - **Directories are the phonebook.** The server directory a Prism already announces to (the endpoint that lets
    headset, phone and desktop find servers without manual addresses) becomes the discovery service. Records are
    signed and contain the system id, public key, endpoints, planet list, capacity, protocol version and a
    heartbeat. A directory can be run by anyone; one **Freebuff-hosted directory is baked into the APK** as the
    default, so a fresh install can find public systems with no configuration, and Settings offers a private
    directory instead. P2P DNS and cached records keep discovery working when the directory is unreachable.
  - **Trust is per system.** A system's key signs its record and its handoff tickets; a client shows the key
    fingerprint before a first visit, and a visited system is remembered. A relay or bridge can carry the link but
    cannot impersonate a system it does not hold the key for.
- **Travel.** A star map built from the directory: the current system, its planets, and the systems this device
  has visited or been invited to.
  - Selecting a world opens a signed handoff: the destination issues a ticket, the client presents it, and the
    stage rebuilds its world at the destination while keeping the session, the panels and the avatar.
  - What travels is explicit: avatar and appearance, inventory the user chooses to carry, the active place, and
    chat presence. Wallet keys, local files and camera/microphone streams never travel without a separate, visible
    consent; a system cannot pull them.
  - Systems are sharded by interest: the stage subscribes only to players, places and events within its cell and
    its neighbours, and a busy system runs several instances behind one directory record.
- **People make the games.** A world is only an OASIS if its inhabitants can build in it.
  - `GameCraft` projects and `PluginPages` become **places**: a planet owner (or a system operator) publishes a
    place with a name, a spawn point, an asset budget and permissions (private, friends, system, public). The
    existing game host and virtualization work is the runtime; no new native loader is added for this.
  - A place's assets go through the same upscaling and budget pipeline as the world, and a place that fails its
    budget is refused at publish time with the numbers, rather than at visit time.
  - Publishing is signed by the author, versioned, and reviewable: the directory can label a place, a system can
    delist one, and a client can always see who authored what. Scripts and tools stay inside the existing
    sandbox and agentic permission model.
- **Presence.** Aether's avatar, nameplates, spatial voice and the full-body rig from Phase 42 are what other
  people see; a client without full-body tracking sends an inferred pose rather than a T-pose. Friends, party and
  invites ride the existing social and mesh presence rather than a second account system.

**Done when:** two Prism installs on one meshnet each see their own planet and the other's; a third device takes the
server role and its system appears in the baked-in directory without anyone typing an address; a user travels from
their planet to that system's planet, and back, without restarting the stage; a `GameCraft` place published on one
planet is visited and played by a second person; and every asset in that trip was upscaled by default, with the
procedural fallback visibly used on a device where the upscaler model cannot run.

### Phase 42 — Full-body tracking from a phone, or from controllers on the legs

**Goal:** the avatar has legs the user did not have to buy trackers for. If a phone with Prism on it is on the same
meshnet, it can watch the user and send the lower body to the headset. If there is no phone, or the user does not
want a camera pointed at them, two controllers strapped near the knees or upper calves — plus hand tracking — are
enough to approximate the same rig.

**Builds on:** `VrActivity` and `VrPointer` (stage input and pose), `AetherSenseCapture` and `AetherPerception`
(camera and microphone frames already stream into Aether's live senses), `MeshTransport` / `PrismMeshService` (the
mesh link and its sealed channel), the existing on-device pose model path (MediaPipe Pose, verified per runtime as
Appendix A requires), and the OpenXR body-tracking extensions where the runtime offers them.

**Where it stands:** not started. Hand tracking, controller poses and the stage's head pose exist; nothing fuses
them into a body, and no phone sends pose data.

**Work:**

- **The phone as a tracker.** A dedicated mode in Prism, started from the headset, with a setup flow rather than a
  settings page.
  - **Placement.** The phone stands vertically 1–2.5 m away, rear camera facing the user, with feet and head in
    frame. The headset shows the phone's own preview (streamed low-resolution over the mesh) so the user can frame
    themselves without taking the headset off, and the flow refuses to continue until the whole body and the floor
    line are visible.
  - **What it computes.** A 2D/3D pose pass (shoulders, hips, knees, ankles, feet, hands, head), camera intrinsics
    from the phone's own calibration, a ground plane from foot contacts, and a facing direction from hip and
    shoulder axes. From those it solves the user's pelvis, joint rotations and foot poses in the phone's frame, with
    a confidence per joint. Nothing leaves the phone except the skeleton.
  - **One frame for two devices.** The phone and headset do not share a tracker, so the transform between them is
    estimated, not assumed: the user stands still and looks forward once, and the stage combines the phone's pelvis
    estimate with the headset's head pose and an anthropometric model for the initial yaw and offset. The first
    thirty seconds of walking refine it by fitting the two motion trajectories (Umeyama), and foot contacts plus the
    headset's IMU keep it from drifting afterwards. A re-centre or a moved phone re-runs the fit in a few seconds.
  - **Transport.** A compact packet per frame — joint positions and rotations, confidence, sequence number and both
    clocks — over the sealed mesh channel at 60 Hz. The headset interpolates, extrapolates at most one frame, and
    falls back to the last confident pose for a lost packet rather than snapping. A paired device is required; an
    unpaired one cannot send pose data.
  - **Privacy is a feature, not a footnote.** Frames are processed on the phone and dropped, never recorded, never
    sent to the headset or the mesh. The headset shows a camera-in-use indicator for as long as the mode runs, and
    stopping it stops the camera immediately.
- **Controllers on the legs.** The no-camera path.
  - **Placement and calibration.** The user straps each controller near a knee or upper calf (the flow says which
    and warns about the strap), enters their height, and stands in an A-pose. Left and right are identified by grip
    and pose, limb lengths are solved from the calibration pose, and the profile is stored per user. The flow
    detects a controller that is on the wrong leg or loose enough to slide.
  - **What the headset infers.** Controller pose plus the leg model gives the knee; a two-bone solve gives hip and
    ankle; shin orientation plus a foot-plant test gives the foot; the headset and the hips give the torso. Hand
    tracking supplies the arms while the controllers are on the legs, and the wrists fall back to an inferred pose
    when hands are not tracked.
  - **Fusion and failure.** Each joint has a source and a weight: phone > runtime body tracking > controllers >
    inferred. Occlusion, a dead controller battery, or a phone that loses the feet drops that joint to the next
    source with a short blend instead of a pop. Foot plant detection anchors the model to the floor, so walking in
    place does not slide the avatar.
- **The runtime's own body tracking, when it exists.** If the headset offers `XR_EXT_body_tracking` (or a vendor
  equivalent), its joints are a third source, preferred for the joints it reports and blended with the other two
  for the rest. A runtime without it loses nothing; the phone and controller paths are the baseline.
- **The avatar contract.** One humanoid rig, one joint set, one packet format, whether the pose came from a phone,
  two controllers or the runtime. The stage, the mirror and other players consume the same stream, so a place does
  not need to know how a person is tracked.

**Done when:** with a phone on the mesh, ten minutes of walking, crouching and turning keeps the avatar's feet on
the floor without visible drift, and the phone-to-headset latency stays under one frame at 60 Hz; with two
controllers strapped to the legs and no phone, walking in place, squatting and kicking are recognisably reproduced;
switching between the two mid-session, or covering the phone's view, blends to the remaining source without the
avatar popping; and no camera frame ever leaves the phone.

---

## Appendix A — What a headset cannot do

| Feature | Reason | What happens instead |
|---|---|---|
| Carrier calls, SMS and the phone plan (`PrismInCallService`, `SmsRelayReceiver`, `CallRecorder`, `CarrierVoicemail`, `PrismPhonePlan`) | No telephony radio or SIM. | Handled by the paired phone: relayed SMS, call handoff, and visual voicemail through the phone. |
| GPS | No GNSS receiver. | A Wi-Fi estimate (`DesktopGeolocation`'s method) or the paired phone's fix. |
| ARCore (GeoTag) | Not on Quest or Pico. | OpenXR planes and anchors (Phase 8). |
| Camera frames (cosmic-ray detector, selfie video, photo capture) | Restricted. Some runtimes expose a permissioned passthrough camera API. | Used where permitted, hidden elsewhere. Video calls send an avatar. |
| Google Play services | Absent on Quest and Pico. | Prism already avoids depending on them for core features. Each MediaPipe path must be verified. |
| Replacing the system launcher | Often not allowed. | Prism is an immersive app the user starts. The Room is Prism's home inside it. |
| Mining by default | Heat and battery. | Off; an explicit override is needed (Phase 7). |
| `VpnService`, Wi-Fi Direct, hotspot | These vary by OS policy. | Checked at runtime, and hidden when unavailable (Phase 20). |

## Appendix B — Feature coverage

Every feature area in the codebase, and the phase that brings it to VR:

| Area (packages) | Phase |
|---|---|
| Launcher shell, pages, slots, picker, grid, folders, halo, widgets, drawer (`launcher/*`, `widgets`, `SlotAssignment`) | 3, 6, 11 |
| Theming, theme creator, fonts (`theme`, `PrismThemes`, `ThemeXml`, `PrismFontEngine`) | 5, 9, 10, 33 |
| Onboarding, lock, duress, medical (`onboarding`, `lock`) | 12, 13 |
| Notifications, history, diagnostics, logger, health (`notifications`, `history`, `health`, `PrismDiagnostics`) | 12, 28 |
| Browser, P2P DNS, web hosting and cache, blocklist, downloads, install as app (`browser`, `webapp`, `search`) | 14 |
| Messaging, Sam, AI backends, characters, CakeChat, agentic tools, SMS relay, RCS (`messaging`, `characters`, `cakechat`, `agentic`) | 15 |
| Nora, Aether (`nora`, `aether`) | 16 |
| Mesh and carrier calls, video, group, voicemail, greetings, recording (`calls`) | 17 |
| Files, drives, USB, compression, hosted and bridged storage, format and burn (`files`, `storage/*`) | 18 |
| Trusted devices, keys, clipboard, locations, app transfer, displays, mirroring, remote pointer, mouse (`trusted`, `clipboard`, `display`, `mouse`) | 19 |
| Meshnet, VPN protocols, server roles, directories, hole punching, proxy, access point (`core/*`, `mesh`, `vpn`, `accesspoint`) | 20 |
| Wallet, PrismCoin, coins, mining, compute market, model shop, payments and refunds, helper bills (`wallet`, `mesh`, `helper`) | 21 |
| Models, model store, quantisation, NPU, swap, GGUF, mesh inference, Ollama (`messaging`, `quant`, `platform`) | 22 |
| ImageCraft, VideoCraft, AudioCraft, AssetCraft, GameCraft, DatasetCraft, ModelCraft, PhotoPix, Photos, editor, Time Machine | 23 |
| Speech: Kokoro, voice cloning, dictation, Whisper, speech mesh (`speech`, `voice`) | 24 |
| Nebula, Lyke, Stremio and torrents, language tutor, journal (`social`, `stremio`, `language`, `journal`) | 25 |
| Minigames: arcade, chess, pong, pinball, minesweeper, PaperWar, Echo Chamber, DOOM, Zombies, GeoTag (`minigames`) | 26 |
| Science: proteins, folding on the mesh, cosmic rays, RF survey, clinical instruments, lab notebook (`science`, `protein`) | 27 |
| Maps, email client and server, task manager, settings, update center, PDB (`maps`, `email`, `taskmanager`, `update`, `pdb`) | 28 |
| Cloud storage and cloud gaming (`cloud`, desktop `games`) | 29 |
| VMs, Wine and NINE, Android app virtualization and vault (`virtualization`, `virtualapp`, `nine`) | 30, 34–38 |
| Prism Writer keyboard (`writer`) | 31 |
| Desktop interop: display, mirror, ADB bridge, profiles (desktop) | 32 |
| Plugins and dynamic pages (`plugins`, `PluginPages`) | 33 |
| Background services and notifications (VideoCraft, ImageCraft, quantisation, compression, mining, training) | 7, 12 |
| Aether city, planet scale, star systems, directories, travel, user-authored places (`aether`, `aether/look`, `meshcraft`, `gamecraft`, `mesh`) | 41 |
| Full-body tracking: phone camera tracker, controller-on-leg IK, runtime body tracking (`vr`, `aether` senses, `mesh`) | 42 |
