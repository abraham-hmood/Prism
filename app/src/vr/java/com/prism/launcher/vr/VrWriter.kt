package com.prism.launcher.vr

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.widget.EditText
import com.prism.launcher.PrismLogger
import com.prism.launcher.writer.WriterTouchKeyboard

/**
 * Prism Writer in VR: the keyboard object, and what it types into.
 *
 * ## The object
 *
 * VR_IMPLEMENTATION.md's Phase 4 says "when a text field takes focus, the Writer keyboard object
 * appears under the panel". An `InputMethodService` cannot do that here — a page is a window on
 * Prism's own `VirtualDisplay`, and a soft keyboard belongs to a window on the default display — so
 * the object is a panel of Prism's own: [VrToolPanel] hosting [WriterTouchKeyboard], anchored under the
 * page whose field has focus (the renderer does the anchoring, from the page's own model matrix).
 *
 * ## Who may type into it
 *
 * Both input paths work, because the keyboard is a real `View`:
 *
 *  * **Hands.** [VrPointer] turns every fingertip in contact with the panel into its own pointer of a
 *    single `MotionEvent`, so several fingers type at once. The joints come from the runtime's hand
 *    tracking (`XR_EXT_hand_tracking`) — no camera model is trained or shipped, because the headset
 *    already reports five fingertips per hand at frame rate, which is the information an "AI finger
 *    tracker" would be trying to reconstruct.
 *  * **Controllers.** A controller's ray hits the same panel and its trigger is a press, through the
 *    same pointer code that presses any other page.
 *
 * ## The field
 *
 * Typing goes into the focused field's own `Editable`, so a page's `TextWatcher`, its validation, its
 * search-as-you-type and its undo all see ordinary text changes. Nothing about the page is bypassed.
 */
class VrWriter(
    private val activity: Activity,
    private val panels: VrPanels,
) {
    companion object {
        private const val TAG = "PrismWriter"

        /** The panel key the renderer anchors and the pointer looks for. */
        const val PANEL_KEY = "writer"

        /** Wide and short, like a phone keyboard: four rows across a 2.56:1 slate. */
        const val WIDTH = 1024
        const val HEIGHT = 400

        /** Focus is a person-level event, not a frame-level one; four times a second is plenty. */
        const val POLL_MS = 250L
    }

    private val handler = Handler(Looper.getMainLooper())

    private var tool: VrToolPanel? = null
    private var anchorKey: String? = null
    private var editor: EditText? = null

    /** Set when the user dismissed the keyboard for this page; cleared when focus moves. */
    private var dismissedFor: String? = null

    /** The field that was focused when the keyboard was dismissed. */
    private var dismissedField: EditText? = null

    /** The keyboard view itself, for [VrPointer]'s multi-finger stream. */
    @Volatile
    var keyboard: WriterTouchKeyboard? = null
        private set

    @Volatile
    var visible: Boolean = false
        private set

    /**
     * Set by the Writer bubble: the keyboard stays up even with no page field focused.
     *
     * On a headset that will not let an app change the system keyboard, the bubble is how Prism
     * Writer is reached, so it has to be openable on its own — and it has to type into the next field
     * the user touches, which is why revealing it does not change what it types into.
     */
    @Volatile
    var revealed: Boolean = false
        private set

    /** True once the free-floating placement was applied to the renderer. */
    private var freePlaced = false

    /** The theme revision the keys were last repainted for. */
    private var themeRevision = -1

    /** The bubble was pressed: show the keyboard (or put it away if it is already up). */
    fun toggle() {
        if (revealed) {
            revealed = false
            hide()
        } else {
            revealed = true
            tick()
        }
    }

    fun conceal() {
        revealed = false
        hide()
    }

    val panelKey: String get() = PANEL_KEY
    val widthPx: Int get() = WIDTH
    val heightPx: Int get() = HEIGHT

    private val listener = object : WriterTouchKeyboard.Listener {
        override fun insert(text: String) = this@VrWriter.insert(text)
        override fun backspace() = this@VrWriter.backspace()
        override fun enter() = this@VrWriter.enter()
        override fun dismiss() {
            dismissedFor = anchorKey
            dismissedField = editor
            hide()
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (activity.isFinishing || activity.isDestroyed) return
            runCatching { tick() }
            handler.postDelayed(this, POLL_MS)
        }
    }

    fun start() {
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    fun stop() {
        handler.removeCallbacks(poll)
        close()
    }

    // ── Finding the field ───────────────────────────────────────────────────────────────────────

    /**
     * The page with a focused text field, if there is one.
     *
     * `findFocus()` on the page is the page's own focus, which is what the user sees: a field is
     * focused because they tapped it with the ray, exactly as on a phone.
     */
    private fun focusedField(): Pair<VrPagePanel, EditText>? {
        for (panel in panels.openPanels()) {
            val page = panel.page ?: continue
            val focus = page.findFocus() ?: continue
            if (focus is EditText && focus.isShown) return panel to focus
        }
        return null
    }

    private fun tick() {
        // A theme switch reaches an open keyboard the way it reaches a page: repaint it in the theme
        // the user just picked, rather than waiting for the panel to be rebuilt.
        val revision = com.prism.launcher.theme.PrismThemes.revision
        if (keyboard != null && revision != themeRevision) {
            themeRevision = revision
            keyboard?.postInvalidateOnAnimation()
        }
        // A stereoscopic display owns the frame; a keyboard floating over it would be in the way of
        // the thing the user is looking at.
        if (VrRemoteScreen.active) {
            hide()
            return
        }
        val found = focusedField()
        if (found != null) {
            val (panel, field) = found
            if (dismissedFor == panel.key && dismissedField === field) {
                hide()
                return
            }
            // Tapping a different field is a fresh request for a keyboard, even if the last one was
            // dismissed a moment ago.
            if (dismissedField !== field) {
                dismissedFor = null
                dismissedField = null
            }
            editor = field
            keyboard?.notice = null
            open(panel.key, field)
            return
        }

        dismissedFor = null
        editor = null
        if (!revealed) {
            hide()
            return
        }
        // Revealed by the bubble with nothing focused: the keyboard is up and waits for a field, in
        // front of the user rather than under a page it has not found.
        keyboard?.notice = "Touch a Prism field to type"
        open(null, null)
    }

    private fun open(anchor: String?, field: EditText?) {
        val current = this.tool ?: VrToolPanel(PANEL_KEY, WIDTH, HEIGHT) { context ->
            WriterTouchKeyboard(context).also {
                it.listener = listener
                keyboard = it
            }
        }.also { this.tool = it }

        if (anchorKey != anchor || !visible) {
            current.anchorTo(anchor)
            anchorKey = anchor
            current.start(activity, VrPanels.PANEL_DENSITY)
            visible = true
            freePlaced = false
            PrismLogger.logInfo(
                TAG,
                if (anchor != null) "Writer under $anchor, typing into ${field?.javaClass?.simpleName}"
                else "Writer revealed in front of the user",
            )
        }
        // A panel the renderer has not made yet cannot be placed; this is the retry, one tick later.
        if (anchor == null && current.isOpen && !freePlaced) {
            freePlaced = true
            VrWorld.nativePanelTransform(PANEL_KEY, 0f, 1.03f, -0.96f, 0f, true)
            VrWorld.nativePanelSize(PANEL_KEY, 0.78f, 0.78f * HEIGHT / WIDTH)
        }
    }

    private fun hide() {
        if (!visible) return
        visible = false
        runCatching { tool?.close() }
        tool = null
        keyboard = null
        anchorKey = null
    }

    private fun close() {
        visible = false
        revealed = false
        freePlaced = false
        dismissedFor = null
        anchorKey = null
        editor = null
        runCatching { tool?.close() }
        tool = null
        keyboard = null
    }

    // ── Typing ──────────────────────────────────────────────────────────────────────────────────

    private fun insert(text: String) {
        val field = editor ?: return
        val editable = field.text ?: return
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(0)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        runCatching {
            editable.replace(from, to, text)
            field.setSelection((from + text.length).coerceIn(0, editable.length))
        }.onFailure { PrismLogger.logError(TAG, "could not type into the field", it) }
    }

    private fun backspace() {
        val field = editor ?: return
        val editable = field.text ?: return
        val start = field.selectionStart
        val end = field.selectionEnd
        runCatching {
            if (start != end) {
                val from = minOf(start, end).coerceAtLeast(0)
                val to = maxOf(start, end).coerceAtMost(editable.length)
                editable.delete(from, to)
                field.setSelection(from)
            } else if (start > 0) {
                var from = start - 1
                // A surrogate pair is one character to the person who typed it.
                if (from > 0 && Character.isLowSurrogate(editable[from]) &&
                    Character.isHighSurrogate(editable[from - 1])
                ) {
                    from -= 1
                }
                editable.delete(from, start)
            }
        }
    }

    private fun enter() {
        val field = editor ?: return
        val multiline = field.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        if (multiline) {
            insert("\n")
            return
        }
        // A single-line field means "submit": the field's own key handling is what a phone's Enter
        // key would reach, so it is what is dispatched here.
        val now = SystemClock.uptimeMillis()
        runCatching {
            field.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
            field.dispatchKeyEvent(KeyEvent(now, now + 1, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
        }
    }

}
