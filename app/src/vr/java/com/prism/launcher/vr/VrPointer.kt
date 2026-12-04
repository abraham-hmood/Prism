package com.prism.launcher.vr

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.prism.launcher.PrismLogger
import com.prism.launcher.stereo.Stereoscopy
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Controllers and hands, operating Prism's pages as if they were touched.
 *
 * VR_IMPLEMENTATION.md, Phase 4. The renderer locates each controller's aim, the world answers which
 * panel that ray hits and where ([VrWorld.nativePanelHit]), and this class turns that into real
 * `MotionEvent`s dispatched into the page's own view hierarchy — in Prism's own process, so no
 * injection permission is involved and the page cannot tell the difference between a controller and a
 * finger. That is the whole trick of the phase: every page that works on the phone works here, because
 * it is the same view handling the same events.
 *
 * ## The three gestures
 *
 *  * **The ray.** A press on the trigger (or a grip) is a DOWN where the ray meets the page, dragging
 *    while held is a MOVE stream, and letting go is UP. A press that does not move is a tap; a press
 *    that stays still is a long press, because the page's own `View.onTouchEvent` schedules one from
 *    the DOWN it received — which is what makes every existing long-press menu work, including the
 *    drive menus (Compress…, Decompress…).
 *  * **The stick** scrolls the page under the ray with `ACTION_SCROLL`, the event a `RecyclerView` and
 *    every scroll container already understand.
 *  * **Both hands on one page** is a two-pointer stream, so pinch-zoom works wherever the page's own
 *    `ScaleGestureDetector` is listening.
 *
 * ## Why a thread
 *
 * Aim is continuous: hover follows the controller before anything is pressed, so the ray has to be read
 * every frame rather than on a button event. Reading it is two JNI calls into state the render thread
 * already computed, so the polling thread costs nothing, and the dispatch is posted to the main thread
 * because a view may only be touched there.
 */
class VrPointer(
    private val activity: Activity,
    private val panels: VrPanels,
) {
    companion object {
        private const val TAG = "PrismPointer"

        /** How long to leave between aim reads. 60 Hz: the same rate the headset draws at. */
        private const val POLL_MS = 16L

        /** Pixels of movement that turn a press into a drag rather than a tap. */
        private const val DRAG_SLOP = 12f

        /** The key the Writer panel is created with; a press on it takes the keyboard path. */
        private const val WRITER_KEY = VrWriter.PANEL_KEY
    }

    private val main = Handler(Looper.getMainLooper())
    private val poller: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "prism-vr-pointer").apply { isDaemon = true }
    }

    private val pose = FloatArray(6)
    private val finger = FloatArray(6)
    private val hitInfo = FloatArray(3)

    /** What counts as a closed pinch: thumb tip and index tip less than two centimetres apart. */
    private val PINCH_CLOSED = 0.022f

    private val wasPressed = BooleanArray(2)
    private val palmHeld = BooleanArray(2)

    /** One hand's gesture state. Guarded by [lock] because two threads touch it. */
    private class Hand {
        var pressed = false
        var down = false
        var key: String? = null
        var downTime = 0L
        var downX = 0f
        var downY = 0f
        var x = 0f
        var y = 0f
        var dragged = false
    }

    private val hands = arrayOf(Hand(), Hand())  // 0 = right, 1 = left
    private val lock = Any()

    // ── Prism Writer: a whole hand, not one finger ───────────────────────────────────────────────
    //
    // The keyboard object is a panel, so a controller reaches it through the ordinary press path.
    // Hands need more: every fingertip in contact becomes its own pointer of ONE MotionEvent, so ten
    // fingers can be on ten keys at once. `writerPointers` is the set that was down last poll, which
    // is what turns a frame's worth of positions into DOWN / MOVE / UP transitions.

    /** Installed by the stage when the Writer keyboard exists. */
    @Volatile
    var writer: VrWriter? = null

    // ── Phase 6: the window controls, the carousel and the Writer bubble ───────────────────────

    /** Grab-bar drags, corner resizes and empty-space carousel turns. */
    private val manipulator = VrManipulator(panels)
    private val manipulating = BooleanArray(2)
    private val carouselDrag = BooleanArray(2)
    /** Phase 11: the hand's in-page touch has been cancelled because the Room took the drag. */
    private val carryTouch = BooleanArray(2)
    /** A drop has been posted to the main thread; do not post it again on the next poll. */
    private val carryDropped = BooleanArray(2)

    /** When each hand's press began, for hold-to-select (Phase 7's tremor mode). */
    private val dwellStart = LongArray(2)

    /** The Writer bubble, which is a panel but not a page. */
    @Volatile
    var bubble: VrWriterBubble? = null

    /** How close a fingertip has to be to the key plane to count as touching it. */
    private val CONTACT_METRES = 0.038f

    private val fingerTips = Array(2) { Array(5) { FloatArray(3) } }
    private val writerLock = Any()
    private var writerPointers = LinkedHashMap<Int, Pair<Float, Float>>()
    private var writerDownTime = 0L

    @Volatile private var running = false
    @Volatile private var hoverKey: String? = null
    @Volatile private var focusedKey: String? = null
    /** The panel order both hands are on when a two-pointer gesture is in progress, else -1. */
    @Volatile private var pinchOrder = -1

    fun start() {
        if (running) return
        running = true
        poller.scheduleWithFixedDelay({ runCatching { poll() } }, 0L, POLL_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        running = false
        poller.shutdownNow()
    }

    // ── Controller events (already de-duplicated and deadzoned by the renderer) ──────────────────

    /**
     * One control change, from [VrInput].
     *
     * The mapping screen's ids are used here too, so there is one vocabulary for "which control" in
     * the whole headset build: a stick is a stick whether it is scrolling a page or mapped to an
     * action on a stereoscopic display.
     */
    fun onController(input: Stereoscopy.ControllerInput, value: Float) {
        when (input) {
            Stereoscopy.ControllerInput.TRIGGER_RIGHT, Stereoscopy.ControllerInput.GRIP_RIGHT ->
                setPressed(0, value > 0.5f)
            Stereoscopy.ControllerInput.TRIGGER_LEFT, Stereoscopy.ControllerInput.GRIP_LEFT ->
                setPressed(1, value > 0.5f)
            Stereoscopy.ControllerInput.A -> if (value > 0.5f) tapFocused()
            Stereoscopy.ControllerInput.B, Stereoscopy.ControllerInput.MENU -> if (value > 0.5f) back()
            Stereoscopy.ControllerInput.STICK_LEFT, Stereoscopy.ControllerInput.STICK_RIGHT ->
                scroll(value)
            else -> Unit
        }
    }

    private fun setPressed(hand: Int, pressed: Boolean) = synchronized(lock) {
        val state = hands[hand]
        if (state.pressed == pressed) return
        state.pressed = pressed
        // Phase 9: the theme says what its material sounds like at each moment. A theme that never
        // described itself is silent here, which is the same rule as its flat slates.
        val moment = if (pressed) com.prism.launcher.theme.VR_SOUND_PRESS else com.prism.launcher.theme.VR_SOUND_RELEASE
        com.prism.launcher.theme.ThemeVrSounds.play(themeVr(), moment, if (pressed) 0.45f else 0.3f)
        // A Room carry is released by the next poll, which is where the ray can say what it is
        // over; releasing the page touch here would end the carry before it could be dropped.
        if (pressed) poll() else if (panels.roomDrag?.active != true) release(hand)
    }

    /** The active theme's physical description, or null when it never wrote one. */
    private fun themeVr(): com.prism.launcher.theme.ThemeVrSpec? =
        runCatching { com.prism.launcher.theme.PrismThemes.stageTheme().vr }.getOrNull()

    /** A quick tap where the ray already points, for A: the same DOWN/UP a trigger press makes. */
    private fun tapFocused() {
        main.post {
            val panel = focused() ?: return@post
            val view = panel.page ?: return@post
            val hit = hitFor(0) ?: return@post
            val now = SystemClock.uptimeMillis()
            dispatch(view, MotionEvent.ACTION_DOWN, hit.first, hit.second, now, now)
            dispatch(view, MotionEvent.ACTION_UP, hit.first, hit.second, now, SystemClock.uptimeMillis())
        }
    }

    /** Back: the focused page first, then Prism's own history through the activity. */
    fun back(): Boolean {
        val panel = focused()
        val view = panel?.page
        if (view != null) {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0)
            val up = KeyEvent(now, now + 1, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)
            val handled = runCatching { view.dispatchKeyEvent(down) or view.dispatchKeyEvent(up) }.getOrDefault(false)
            if (handled) return true
            // Not every page routes BACK through its key handling; the ones that grew a handleBack()
            // for the pager are called the same way the pager calls them.
            val called = runCatching {
                view.javaClass.methods
                    .firstOrNull { it.name == "handleBack" && it.parameterTypes.isEmpty() }
                    ?.invoke(view) as? Boolean ?: false
            }.getOrDefault(false)
            if (called) return true
        }
        // Nothing in the page wanted it: back out of the stage itself, which is what BACK means when
        // the ray is over the world rather than over a page.
        return runCatching {
            @Suppress("DEPRECATION")
            activity.onBackPressed()
            true
        }.getOrDefault(false)
    }

    /**
     * A physical keyboard goes straight into the focused page, which is Phase 4's own sentence.
     *
     * The IME is a different matter: a soft keyboard belongs to a window on the default display, and a
     * page is a window on Prism's virtual display, so the system will not raise one over it. That is
     * what the Writer keyboard object is for (Phase 31) and it is the one part of this phase that is
     * not here.
     */
    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val view = focused()?.page ?: return false
        return runCatching { view.dispatchKeyEvent(event) }.getOrDefault(false)
    }

    // ── The aim loop ────────────────────────────────────────────────────────────────────────────

    /**
     * Reads both controllers and moves their gestures on.
     *
     * Runs on the pointer thread. State is updated here; the events themselves are posted to the main
     * thread, in order, because that is the only thread a view may be dispatched on.
     */
    private fun poll() {
        if (!running) return
        pollWriter()
        for (hand in 0..1) {
            // Phase 7's one-hand mode: the left hand is not a pointer. Typing still sees it.
            if (VrComfort.oneHand && hand == 1) continue
            val controllerPressed = synchronized(lock) { hands[hand].pressed }
            val aimValid = VrWorld.nativePointer(hand, pose)
            val fingerValid = VrWorld.nativeFingertip(hand, finger)
            val pinching = fingerValid && VrWorld.nativePinch(hand) < PINCH_CLOSED
            val pressed = controllerPressed || pinching
            val pressNow = dwellReady(hand, pressed)

            // Phase 6: while a window is being moved or resized the gesture owns the hand, and the
            // page underneath must not also see a drag.
            if (manipulating[hand]) {
                if (pressed && aimValid) {
                    manipulator.drag(pose[0], pose[1], pose[2], pose[3], pose[4], pose[5])
                } else if (!pressed) {
                    manipulating[hand] = false
                    manipulator.end()
                    // Phase 8: whatever was just put down may be resting on a real surface. A stage
                    // with no scanned room has no planes, and this is then a no-op.
                    panels.snapToSurfaces()
                    // A window put down: the theme's drop, which is the heaviest of its five sounds.
                    com.prism.launcher.theme.ThemeVrSounds.play(
                        themeVr(), com.prism.launcher.theme.VR_SOUND_DROP, 0.55f,
                    )
                }
                wasPressed[hand] = pressed
                continue
            }

            // Palm up is back, once per turn: a palm held up is one gesture, not sixty a second.
            val palmUp = fingerValid && VrWorld.nativePalmUp(hand)
            if (palmUp && !palmHeld[hand]) {
                palmHeld[hand] = true
                main.post { back() }
            } else if (!palmUp) {
                palmHeld[hand] = false
            }

            val roomDragging = panels.roomDrag?.active == true
            if (!roomDragging) {
                carryTouch[hand] = false
                carryDropped[hand] = false
            }
            if (!pressed && wasPressed[hand] && !roomDragging) release(hand)
            wasPressed[hand] = pressed
            if (!pressed && !aimValid && !fingerValid) {
                // A carry has no panel to resolve when tracking drops out, but releasing still has
                // to end it. Dropping with no target cancels the carry and leaves the card where it
                // was, which is the safe answer.
                val lost = panels.roomDrag
                if (lost != null && lost.active && !carryDropped[hand]) {
                    cancelCarriedTouch(hand)
                    carryDropped[hand] = true
                    main.post { lost.drop(null, 0f, 0f) }
                }
                clearHover(hand)
                continue
            }

            // Two sources, one target: the nearest hit wins. A controller's ray reaches across the
            // arc, a fingertip only pokes what it is next to, and a person using both should not have
            // to think about which one the stage decided to believe.
            var order = -1
            var best = Float.MAX_VALUE
            var hx = 0f
            var hy = 0f
            if (aimValid) {
                val hit = VrWorld.nativePanelHit(pose[0], pose[1], pose[2], pose[3], pose[4], pose[5], hitInfo)
                if (hit >= 0 && hitInfo[2] < best) {
                    order = hit
                    best = hitInfo[2]
                    hx = hitInfo[0]
                    hy = hitInfo[1]
                }
            }
            if (fingerValid) {
                val hit = VrWorld.nativePanelHit(finger[0], finger[1], finger[2], finger[3], finger[4], finger[5], hitInfo)
                if (hit >= 0 && hitInfo[2] < best) {
                    order = hit
                    best = hitInfo[2]
                    hx = hitInfo[0]
                    hy = hitInfo[1]
                }
            }
            // Phase 11: a Room carry owns the hand until it is dropped. The hit is still resolved
            // above, so the bin can light up and the board can take the card back.
            val roomDrag = panels.roomDrag
            if (roomDrag != null && roomDrag.active) {
                val target = if (order >= 0) panels.panelFor(order) else null
                if (!carryTouch[hand]) {
                    cancelCarriedTouch(hand)
                    carryTouch[hand] = true
                }
                if (pressed) {
                    main.post { roomDrag.moveTo(target?.key, hx, hy) }
                } else if (!carryDropped[hand]) {
                    // The drop writes the store and touches the board, so it belongs on the main
                    // thread. The flag keeps the next poll from posting the same drop again while
                    // the posted one is still queued.
                    carryDropped[hand] = true
                    main.post { roomDrag.drop(target?.key, hx, hy) }
                    synchronized(lock) {
                        hands[hand].down = false
                        hands[hand].key = null
                        hands[hand].dragged = false
                    }
                    wasPressed[hand] = false
                }
                clearHover(hand)
                continue
            }

            // The Writer bubble is a panel and not a page: a press on it is the way into Prism Writer,
            // and it never reaches a page's hit test.
            val bub = bubble
            if (bub != null && bub.visible && order >= 0 &&
                order == VrWorld.nativePanelOrder(bub.panelKey)
            ) {
                clearHover(hand)
                bub.onTouch(pressed)
                continue
            }
            if (order < 0) {
                clearHover(hand)
                // Empty space is the carousel: press and drag to turn the arc, which is the phone's
                // "swipe to the next page" with the slots' own order kept.
                if (pressed && aimValid) {
                    if (!carouselDrag[hand]) {
                        carouselDrag[hand] = true
                        manipulator.beginCarousel(pose[3], pose[5])
                    } else {
                        manipulator.carouselBy(pose[3], pose[5])
                    }
                } else if (!pressed && carouselDrag[hand]) {
                    carouselDrag[hand] = false
                    manipulator.cancel()
                    // Reduced motion settles the carousel on a slot instead of leaving it askew.
                    if (VrComfort.reducedMotion) panels.snapCarousel()
                    panels.remember()
                }
                continue
            }

            // The Writer keyboard is a panel but not one of the pages: a controller press on it is a
            // key, so it takes the keyboard path rather than looking for a slot that does not exist.
            val keyboard = writer
            if (keyboard != null && keyboard.visible && order >= 0 &&
                order == VrWorld.nativePanelOrder(keyboard.panelKey)
            ) {
                clearHover(hand)
                writerTouch(hand, hx, hy, pressed)
                continue
            }

            val panel = if (order >= 0) panels.panelFor(order) else null
            if (panel == null) {
                clearHover(hand)
                continue
            }
            val x = hx * panel.widthPx
            val y = hy * panel.heightPx
            lastHitX[hand] = x
            lastHitY[hand] = y
            if (pressNow) press(hand, panel, x, y, best) else hover(hand, panel, x, y)
        }
    }

    private val lastHitX = FloatArray(2)
    private val lastHitY = FloatArray(2)

    private fun hitFor(hand: Int): Pair<Float, Float>? {
        if (!VrWorld.nativePointer(hand, pose)) return null
        val order = VrWorld.nativePanelHit(pose[0], pose[1], pose[2], pose[3], pose[4], pose[5], hitInfo)
        if (order < 0) return null
        val panel = panels.panelFor(order) ?: return null
        return (hitInfo[0] * panel.widthPx) to (hitInfo[1] * panel.heightPx)
    }

    private fun press(hand: Int, panel: VrPagePanel, x: Float, y: Float, hitDistance: Float) {
        val view = panel.page ?: return
        val state = synchronized(lock) { hands[hand] }
        val now = SystemClock.uptimeMillis()
        if (!synchronized(lock) { state.down }) {
            // Phase 6's window controls: the top strip moves, the bottom-right corner resizes. A press
            // there is swallowed, so the page never sees a touch it did not ask for.
            val u = (x / panel.widthPx).coerceIn(0f, 1f)
            val v = (y / panel.heightPx).coerceIn(0f, 1f)
            val zone = manipulator.zoneFor(u, v)
            if (zone != VrManipulator.NONE && VrWorld.nativePointer(hand, pose)) {
                manipulator.begin(
                    panel, zone, u, v,
                    pose[0], pose[1], pose[2], pose[3], pose[4], pose[5], hitDistance,
                )
                manipulating[hand] = true
                focusedKey = panel.key
                return
            }
            // One DOWN per press: the polling thread and the controller's own events can both arrive
            // for the same gesture, and two DOWNs would read as two taps.
            val both = synchronized(lock) {
                state.down = true
                state.key = panel.key
                state.downTime = now
                state.downX = x
                state.downY = y
                state.x = x
                state.y = y
                state.dragged = false
                val other = 1 - hand
                hands[other].down && hands[other].key == panel.key
            }
            focusedKey = panel.key
            panel.press(true)
            main.post {
                if (both) {
                    pinchOrder = VrWorld.nativePanelOrder(panel.key)
                    pointerDown(view, hand, x, y, now)
                } else {
                    dispatch(view, MotionEvent.ACTION_DOWN, x, y, now, now)
                }
            }
            return
        }
        if (state.key != panel.key) return
        val moved = Math.hypot((x - state.downX).toDouble(), (y - state.downY).toDouble())
        if (!state.dragged && moved > DRAG_SLOP) state.dragged = true
        state.x = x
        state.y = y
        main.post {
            if (pinchOrder >= 0 && hands[0].down && hands[1].down) {
                pointersMove(view, now)
            } else {
                dispatch(view, MotionEvent.ACTION_MOVE, x, y, state.downTime, now)
            }
        }
    }

    /**
     * Phase 7's hold-to-select: a page press has to last [VrComfort.HOLD_MS] before it starts.
     *
     * Only the page path waits. A keyboard key, a window bar and the Writer bubble answer at once:
     * making typing require a hold would be a worse accessibility decision than the tremor it fixes.
     */
    private fun dwellReady(hand: Int, pressed: Boolean): Boolean {
        if (!VrComfort.holdToSelect) return pressed
        if (!pressed) {
            dwellStart[hand] = 0L
            return false
        }
        if (dwellStart[hand] == 0L) dwellStart[hand] = SystemClock.uptimeMillis()
        return SystemClock.uptimeMillis() - dwellStart[hand] >= VrComfort.HOLD_MS
    }

    /** Cancels the page's touch once, when a Room carry takes the gesture away from it. */
    private fun cancelCarriedTouch(hand: Int) {
        val state = synchronized(lock) { hands[hand] }
        if (!state.down) return
        val panel = panels.openPanels().firstOrNull { it.key == state.key }
        val view = panel?.page
        val x = state.x
        val y = state.y
        val down = state.downTime
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            state.down = false
            state.key = null
            state.dragged = false
        }
        panel?.press(false)
        if (view != null) main.post { dispatch(view, MotionEvent.ACTION_CANCEL, x, y, down, now) }
    }

    private fun release(hand: Int) {
        if (panels.roomDrag?.active == true) return
        dwellStart[hand] = 0L
        val state = synchronized(lock) { hands[hand] }
        if (manipulating[hand]) {
            manipulating[hand] = false
            manipulator.end()
        }
        if (!state.down) return
        if (state.key == WRITER_KEY) {
            val keyboard = writer?.keyboard
            val now = SystemClock.uptimeMillis()
            val upX = state.x
            val upY = state.y
            val wasDown = state.downTime
            synchronized(lock) {
                state.down = false
                state.dragged = false
            }
            if (keyboard != null) {
                main.post { dispatch(keyboard, MotionEvent.ACTION_UP, upX, upY, wasDown, now) }
            }
            return
        }
        val panel = panels.openPanels().firstOrNull { it.key == state.key }
        panel?.press(false)
        val view = panel?.page
        val now = SystemClock.uptimeMillis()
        val upX = state.x
        val upY = state.y
        val wasDown = state.downTime
        val pinching = pinchOrder >= 0
        synchronized(lock) {
            state.down = false
            state.dragged = false
        }
        if (view != null) {
            main.post {
                if (pinching) {
                    pointerUp(view, hand, upX, upY, wasDown, now)
                    synchronized(lock) {
                        if (!hands[0].down && !hands[1].down) pinchOrder = -1
                    }
                } else {
                    dispatch(view, MotionEvent.ACTION_UP, upX, upY, wasDown, now)
                }
            }
        }
    }

    // ── Prism Writer's multi-finger stream ──────────────────────────────────────────────────────

    /**
     * Every fingertip within [CONTACT_METRES] of the Writer panel, as one multi-pointer event.
     *
     * The joints come from the runtime (Phase 4's hand tracking), the panel is found by the point
     * each fingertip is at rather than by a ray, and the event carries one pointer per finger. That
     * is the whole of "multi-finger typing": a physical keyboard accepts ten keys at once and so
     * does this one.
     */
    private fun pollWriter() {
        val keyboard = writer
        if (keyboard == null || !keyboard.visible) {
            clearWriterPointers()
            return
        }
        val order = VrWorld.nativePanelOrder(keyboard.panelKey)
        if (order < 0) {
            clearWriterPointers()
            return
        }
        val next = LinkedHashMap<Int, Pair<Float, Float>>()
        for (hand in 0..1) {
            for (finger in 0..4) {
                if (!VrWorld.nativeFinger(hand, finger, fingerTips[hand][finger])) continue
                val tip = fingerTips[hand][finger]
                val hit = VrWorld.nativePanelNearest(tip[0], tip[1], tip[2], hitInfo)
                if (hit != order) continue
                val depth = hitInfo[2]
                // In front of the keys and close enough to be touching them. Behind the panel is a
                // hand that has passed through it, which is not a press.
                if (depth < 0f || depth > CONTACT_METRES) continue
                val x = hitInfo[0].coerceIn(0f, 1f) * keyboard.widthPx
                val y = hitInfo[1].coerceIn(0f, 1f) * keyboard.heightPx
                next[hand * 5 + finger + 1] = x to y
            }
        }
        dispatchWriterPointers(next)
    }

    private fun dispatchWriterPointers(next: LinkedHashMap<Int, Pair<Float, Float>>) {
        val view = writer?.keyboard ?: return
        synchronized(writerLock) {
            val current = writerPointers
            if (current == next) return
            val added = next.keys.filter { it !in current }
            val removed = current.keys.filter { it !in next }
            writerPointers = LinkedHashMap(next)
            val now = SystemClock.uptimeMillis()

            if (current.isEmpty()) {
                if (next.isEmpty()) return
                writerDownTime = now
                // A hand put down between two polls is several fingers at once, and one event can
                // only be the DOWN of its first pointer: the rest arrive as POINTER_DOWNs, or their
                // keys would never fire. The posts are FIFO, so they reach the view in this order.
                val ids = next.keys.toList()
                val first = linkedMapOf(ids.first() to next.getValue(ids.first()))
                main.post { emitWriter(view, MotionEvent.ACTION_DOWN, 0, first, writerDownTime, now) }
                val live = LinkedHashMap(first)
                for (id in ids.drop(1)) {
                    live[id] = next.getValue(id)
                    val index = live.keys.indexOf(id)
                    val action = MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    val snapshot = LinkedHashMap(live)
                    main.post { emitWriter(view, action, index, snapshot, writerDownTime, now) }
                }
                return
            }

            val live = LinkedHashMap(current)
            for (id in added) {
                live[id] = next.getValue(id)
                val index = live.keys.indexOf(id)
                val action = MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                val snapshot = LinkedHashMap(live)
                main.post { emitWriter(view, action, index, snapshot, writerDownTime, now) }
            }
            var lastUp: Pair<Int, Pair<Float, Float>>? = null
            for (id in removed) {
                val index = live.keys.indexOf(id)
                if (index < 0) continue
                lastUp = id to live.getValue(id)
                val action = MotionEvent.ACTION_POINTER_UP or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                val snapshot = LinkedHashMap(live)
                main.post { emitWriter(view, action, index, snapshot, writerDownTime, now) }
                live.remove(id)
            }
            if (live.isNotEmpty()) {
                val snapshot = LinkedHashMap(live)
                main.post { emitWriter(view, MotionEvent.ACTION_MOVE, 0, snapshot, writerDownTime, now) }
            } else if (lastUp != null) {
                // The last finger leaving is a plain UP, with that finger as the only pointer.
                val single = linkedMapOf(lastUp.first to lastUp.second)
                main.post { emitWriter(view, MotionEvent.ACTION_UP, 0, single, writerDownTime, now) }
            }
        }
    }

    private fun clearWriterPointers() {
        synchronized(writerLock) {
            if (writerPointers.isEmpty()) return
            val view = writer?.keyboard
            val last = writerPointers
            writerPointers = LinkedHashMap()
            if (view != null && last.isNotEmpty()) {
                val now = SystemClock.uptimeMillis()
                val single = linkedMapOf(last.keys.first() to last.getValue(last.keys.first()))
                main.post { emitWriter(view, MotionEvent.ACTION_UP, 0, single, writerDownTime, now) }
            }
        }
    }

    private fun emitWriter(
        view: View,
        action: Int,
        index: Int,
        points: Map<Int, Pair<Float, Float>>,
        downTime: Long,
        eventTime: Long,
    ) {
        if (points.isEmpty()) return
        val ids = points.keys.toList()
        val props = Array(ids.size) { pointerProps(ids[it]) }
        val coords = Array(ids.size) { pointerCoords(points.getValue(ids[it]).first, points.getValue(ids[it]).second) }
        send(view, downTime, eventTime, action, props, coords)
    }

    /** A controller's ray on the Writer panel: the same DOWN/MOVE/UP a page gets. */
    private fun writerTouch(hand: Int, u: Float, v: Float, pressed: Boolean) {
        val keyboard = writer ?: return
        val view = keyboard.keyboard ?: return
        val x = u * keyboard.widthPx
        val y = v * keyboard.heightPx
        val now = SystemClock.uptimeMillis()
        val state = synchronized(lock) { hands[hand] }
        if (!pressed) {
            if (state.down) release(hand)
            return
        }
        if (!synchronized(lock) { state.down }) {
            synchronized(lock) {
                state.down = true
                state.dragged = false
                state.key = WRITER_KEY
                state.downTime = now
                state.downX = x
                state.downY = y
                state.x = x
                state.y = y
            }
            main.post { dispatch(view, MotionEvent.ACTION_DOWN, x, y, now, now) }
        } else {
            synchronized(lock) {
                state.x = x
                state.y = y
            }
            main.post { dispatch(view, MotionEvent.ACTION_MOVE, x, y, state.downTime, now) }
        }
    }

    private fun hover(hand: Int, panel: VrPagePanel, x: Float, y: Float) {
        if (hand != 0) return  // one ray hovers: two would light up two pages at once
        val view = panel.page ?: return
        val changed = hoverKey != panel.key
        hoverKey = panel.key
        val now = SystemClock.uptimeMillis()
        main.post {
            val action = if (changed) MotionEvent.ACTION_HOVER_ENTER else MotionEvent.ACTION_HOVER_MOVE
            dispatch(view, action, x, y, now, now, mouse = true)
        }
    }

    private fun clearHover(hand: Int) {
        if (hand != 0) return
        val leaving = hoverKey ?: return
        hoverKey = null
        val view = panels.openPanels().firstOrNull { it.key == leaving }?.page ?: return
        val now = SystemClock.uptimeMillis()
        main.post { dispatch(view, MotionEvent.ACTION_HOVER_EXIT, lastHitX[0], lastHitY[0], now, now, mouse = true) }
    }

    private fun focused(): VrPagePanel? {
        val key = focusedKey ?: hoverKey ?: return null
        return panels.openPanels().firstOrNull { it.key == key }
    }

    // ── Events ──────────────────────────────────────────────────────────────────────────────────

    private fun dispatch(
        view: View,
        action: Int,
        x: Float,
        y: Float,
        downTime: Long,
        eventTime: Long,
        mouse: Boolean = false,
    ) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        if (mouse) event.source = InputDevice.SOURCE_MOUSE
        runCatching { view.dispatchTouchEvent(event) }
        event.recycle()
    }

    /**
     * The second hand arriving on a page both hands are on: a real two-pointer stream, which is what a
     * `ScaleGestureDetector` inside the page needs to see a pinch.
     */
    private fun pointerDown(view: View, hand: Int, x: Float, y: Float, downTime: Long) {
        val other = 1 - hand
        val a = synchronized(lock) { hands[other].let { it.x to it.y } }
        val props = arrayOf(pointerProps(0), pointerProps(1))
        val coords = arrayOf(pointerCoords(a.first, a.second), pointerCoords(x, y))
        send(view, downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), props, coords)
    }

    private fun pointersMove(view: View, eventTime: Long) {
        val downTime = synchronized(lock) { maxOf(hands[0].downTime, hands[1].downTime) }
        val first = synchronized(lock) { hands[0].let { it.x to it.y } }
        val second = synchronized(lock) { hands[1].let { it.x to it.y } }
        val props = arrayOf(pointerProps(0), pointerProps(1))
        val coords = arrayOf(pointerCoords(first.first, first.second), pointerCoords(second.first, second.second))
        send(view, downTime, eventTime, MotionEvent.ACTION_MOVE, props, coords)
    }

    private fun pointerUp(view: View, hand: Int, x: Float, y: Float, downTime: Long, eventTime: Long) {
        val other = 1 - hand
        val a = synchronized(lock) { hands[other].let { it.x to it.y } }
        val props = arrayOf(pointerProps(0), pointerProps(1))
        val coords = arrayOf(pointerCoords(a.first, a.second), pointerCoords(x, y))
        send(view, downTime, eventTime, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), props, coords)
        send(view, downTime, eventTime + 1, MotionEvent.ACTION_UP, arrayOf(pointerProps(0)), arrayOf(pointerCoords(a.first, a.second)))
    }

    private fun pointerProps(id: Int) = MotionEvent.PointerProperties().apply {
        this.id = id
        toolType = MotionEvent.TOOL_TYPE_FINGER
    }

    private fun pointerCoords(x: Float, y: Float) = MotionEvent.PointerCoords().apply {
        this.x = x
        this.y = y
        pressure = 1f
        size = 1f
    }

    private fun send(
        view: View,
        downTime: Long,
        eventTime: Long,
        action: Int,
        props: Array<MotionEvent.PointerProperties>,
        coords: Array<MotionEvent.PointerCoords>,
    ) {
        val event = MotionEvent.obtain(
            downTime, eventTime, action, props.size, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        runCatching { view.dispatchTouchEvent(event) }
        event.recycle()
    }

    /**
     * A stick push scrolls the page under the ray.
     *
     * `ACTION_SCROLL` is the event Android itself sends for a wheel, so a `RecyclerView`, a `WebView`
     * and every scroll container in the app respond without a line of new code. The magnitude is the
     * stick's, in screen-fractions, so a small push is a small scroll.
     */
    private fun scroll(value: Float) {
        if (Math.abs(value) < 0.18f) return
        val panel = focused() ?: return
        val view = panel.page ?: return
        // A swipe, not ACTION_SCROLL: the axis value that event carries can only be set through a
        // hidden API, and a finger's own gesture is what every scroll container in the app is already
        // written against -- RecyclerView, the browser, the drawer, and every custom list among them.
        val travel = -value * panel.heightPx * 0.30f
        val x = lastHitX[0].takeIf { it > 0f } ?: (panel.widthPx / 2f)
        val y = (lastHitY[0].takeIf { it > 0f } ?: (panel.heightPx / 2f))
            .coerceIn(panel.heightPx * 0.25f, panel.heightPx * 0.75f)
        val start = SystemClock.uptimeMillis()
        main.post { dispatch(view, MotionEvent.ACTION_DOWN, x, y, start, start) }
        for (step in 1..4) {
            val offset = travel * step / 4f
            main.postDelayed({
                dispatch(view, MotionEvent.ACTION_MOVE, x, y + offset, start, SystemClock.uptimeMillis())
            }, 16L * step)
        }
        main.postDelayed({
            dispatch(view, MotionEvent.ACTION_UP, x, y + travel, start, SystemClock.uptimeMillis())
        }, 16L * 5)
    }

    /** For the stage: what the ray is on, so the UI can say so. */
    fun hoveredPanelKey(): String? = hoverKey

    fun logState() {
        PrismLogger.logInfo(TAG, "panels ${panels.openPanels().size}, hover ${hoverKey ?: "-"}, focused ${focusedKey ?: "-"}")
    }
}
