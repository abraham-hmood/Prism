package com.prism.launcher.vr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.prism.launcher.PrismLogger
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes

/**
 * Prism Writer's bubble: the way in when the headset will not give Prism the keyboard.
 *
 * ## Why a bubble
 *
 * On Android only the system selects an input method. A sideloaded Prism is not granted
 * `WRITE_SECURE_SETTINGS` and the `ime` command only obeys the `shell` user, so on a stock Quest
 * *no* app-side route can make Prism Writer the default keyboard — the settings screen can open
 * Android's own picker, and the user still has to choose. That is fine for a keyboard, and useless
 * for "Enable Prism Writer" meaning *use it now*.
 *
 * So the switch also puts this in the room: a small bubble, always in reach, which opens Prism's own
 * Writer keyboard over whatever the user is looking at. It is the same keyboard object the focus rule
 * raises ([com.prism.launcher.writer.WriterTouchKeyboard] on a [VrToolPanel]) and the same typing path (the focused page field's
 * `Editable`), so nothing about typing differs — only the way it is summoned.
 *
 * Pressing it again puts the keyboard away, so the bubble is a toggle rather than a one-way door.
 */
class VrWriterBubble(private val onPress: () -> Unit) {

    companion object {
        private const val TAG = "PrismWriterBubble"

        /** The panel key the pointer looks for and the renderer places. */
        const val PANEL_KEY = "writer-bubble"

        const val WIDTH = 256
        const val HEIGHT = 256

        /** Metres across: a bubble at arm's length, not a window. */
        const val SIZE_M = 0.11f

        /** Where it sits: to the user's right and a little forward, clear of the arc's edge panels. */
        const val CENTRE_X = 0.44f
        const val CENTRE_Y = 1.10f
        const val CENTRE_Z = -0.80f
    }

    private var tool: VrToolPanel? = null
    private var freePlaced = false
    private var down = false

    /** Ticks spent asking the renderer for the panel, so a paused session is not blocked every one. */
    private var asks = 0

    /** Wanted in the room. Cleared by [close], so a tick after that does nothing. */
    @Volatile
    private var wanted = false

    /** True only once the panel is open and placed: what [VrPointer] checks before believing a hit. */
    @Volatile
    var visible: Boolean = false
        private set

    val panelKey: String get() = PANEL_KEY

    /** Asks for the bubble. [tick] does the work, because a panel is never open on the first ask. */
    fun start(activity: android.app.Activity) {
        wanted = true
        tick(activity)
    }

    /**
     * Makes sure the bubble is on screen.
     *
     * `VrToolPanel.start` is asynchronous — the renderer has to name a texture before the panel can
     * have a display — so the first ask always fails. This is the retry, and it is what actually
     * puts the bubble in the room: the old version said "visible" on that first failed attempt, so
     * the retry never came and the panel was never given the corner the bubble is meant to sit in.
     */
    fun tick(activity: android.app.Activity) {
        if (!wanted) return
        val panel = tool ?: VrToolPanel(PANEL_KEY, WIDTH, HEIGHT) { context ->
            BubbleView(context) { onPress() }
        }.also { tool = it }
        if (!panel.isOpen) {
            // Not named by the renderer yet. The panel retries on its own every 250 ms; asking again
            // is only for the case where it gave up (a session that paused before its first frame),
            // and it is spaced out because each ask waits briefly for the render thread.
            if (asks % 10 == 0) panel.start(activity, VrPanels.PANEL_DENSITY)
            asks++
            visible = false
            return
        }
        asks = 0
        visible = true
        if (!freePlaced) place()
    }

    /**
     * A controller or fingertip press, routed here by [VrPointer] because the bubble is not a page.
     *
     * It fires on the edge, not on every polled frame: a trigger held for a second is one press.
     */
    fun onTouch(pressed: Boolean) {
        if (pressed && !down) {
            PrismLogger.logInfo(TAG, "bubble pressed")
            onPress()
        }
        down = pressed
    }

    fun close() {
        wanted = false
        visible = false
        freePlaced = false
        down = false
        runCatching { tool?.close() }
        tool = null
    }

    private fun place() {
        freePlaced = true
        PrismLogger.logInfo(
            TAG,
            "bubble placed right of the arc at $CENTRE_X/$CENTRE_Y/$CENTRE_Z, ${SIZE_M}m",
        )
        // Facing the user: the yaw that turns the panel's front toward the origin.
        val yaw = Math.atan2(CENTRE_X.toDouble(), -CENTRE_Z.toDouble()).toFloat()
        VrWorld.nativePanelTransform(PANEL_KEY, CENTRE_X, CENTRE_Y, CENTRE_Z, yaw, true)
        VrWorld.nativePanelSize(PANEL_KEY, SIZE_M, SIZE_M)
    }

    /** The bubble itself: a round, themed button with the Writer's mark on it. */
    private class BubbleView(context: Context, private val onPress: () -> Unit) : View(context) {

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val mode get() = PrismThemes.modeFor(IosUi.isDark(context))

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val palette = mode.palette
            val radius = minOf(width, height) * 0.46f
            val cx = width / 2f
            val cy = height / 2f
            fill.color = palette.card.toInt()
            canvas.drawCircle(cx, cy, radius, fill)
            ring.color = palette.accent.toInt()
            ring.strokeWidth = radius * 0.09f
            canvas.drawCircle(cx, cy, radius * 0.94f, ring)

            text.color = palette.accent.toInt()
            text.textSize = radius * 0.62f
            val baseline = cy - (text.ascent() + text.descent()) / 2f - radius * 0.12f
            canvas.drawText("W", cx, baseline, text)

            text.color = palette.text.toInt()
            text.textSize = radius * 0.30f
            canvas.drawText("Writer", cx, cy + radius * 0.52f, text)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) onPress()
            return true
        }
    }
}
