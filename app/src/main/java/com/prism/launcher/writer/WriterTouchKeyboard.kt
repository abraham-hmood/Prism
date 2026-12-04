package com.prism.launcher.writer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemeModeSpec

/**
 * Prism Writer's key surface, as a canvas of its own.
 *
 * ## One view, two homes
 *
 * This began as the keyboard object inside Prism VR (the panel the Writer bubble raises under a
 * page in Aether's city), and it is now the same view that [PrismWriterService] hands the system as
 * its input view. That is deliberate rather than convenient: the thing that makes it good in a
 * headset — every fingertip is its own pointer — is exactly what a system keyboard needs when the
 * "screen" is a floating panel someone is poking with two hands.
 *
 * ## Multi-finger typing
 *
 * A normal Android keyboard handles one pointer because a finger is one pointer. Here [VrPointer]
 * turns every fingertip in contact with the panel into its own pointer of one `MotionEvent`, so ten
 * fingers are ten simultaneous key presses — the way a physical keyboard is typed on, and the thing
 * single-finger soft keyboards cannot do. This view makes no assumption that a touch has an index:
 * each pointer id gets its own key, its own press and its own release. A system IME receives the
 * same stream, so nothing changes when the same view is used there.
 *
 * ## The theme
 *
 * Every colour is the active theme's: the tray is the theme's card, keys are its raised surface,
 * pressed keys are its accent, labels its text.
 */
class WriterTouchKeyboard(context: Context) : View(context) {

    /** What a key press asks the page to do. */
    interface Listener {
        fun insert(text: String)
        fun backspace()
        fun enter()
        fun dismiss()
    }

    var listener: Listener? = null

    /**
     * A line drawn above the keys when there is nothing to type into.
     *
     * A revealed Writer has no page field yet, and a keyboard that silently does nothing is worse
     * than one that says what it is waiting for.
     */
    var notice: String? = null
        set(value) {
            if (field == value) return
            field = value
            if (width > 0 && height > 0) buildKeys(width.toFloat(), height.toFloat())
            invalidate()
        }

    /**
     * The digits and punctuation layer.
     *
     * A keyboard that can only type letters is not a keyboard anyone can use as their system one —
     * there is no pin, no address and no amount of code without this. The VR panel rarely needed it
     * because a page has its own fields, but the IME does.
     */
    var symbols: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (width > 0 && height > 0) buildKeys(width.toFloat(), height.toFloat())
            invalidate()
        }

    private enum class Kind { LETTER, SHIFT, BACKSPACE, SPACE, PERIOD, COMMA, ENTER, DISMISS, SYMBOLS, LETTERS }

    private class Key(
        val label: String,
        val kind: Kind,
        val rect: RectF = RectF(),
        val weight: Float = 1f,
    )

    private val letterRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    private val symbolRows = listOf("1234567890", "-/:;()$&@\"", ".,?!'#%*+=")

    private var shift = false

    /**
     * Whether the keys take the dark half of the theme.
     *
     * "Keyboard Theme" is the same decision here as in the system IME's action row, so the panel in
     * the room and the keyboard Prism Writer serves to other apps cannot disagree about it.
     */
    private fun darkKeys(): Boolean = when (PrismSettings.getWriterTheme()) {
        PrismSettings.WRITER_THEME_DARK -> true
        PrismSettings.WRITER_THEME_LIGHT -> false
        else -> IosUi.isDark(context)
    }

    /**
     * The palette the keys are drawn with: the theme the user selected in Themes, in the half of it
     * the Keyboard Theme setting asks for. The panel in the room and the system IME read the same
     * theme, so the keyboard does not change character between them.
     */
    private val mode: ThemeModeSpec get() = PrismThemes.modeFor(darkKeys())

    private val trayPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    /** The keys of the current layout, rebuilt on a size change, a shift or a layer change. */
    private var keys: List<Key> = emptyList()

    /** pointerId -> the key that pointer is pressing. */
    private val pointerKeys = HashMap<Int, Key>()

    /** Keys currently shown pressed, by label, so a second finger on the same key keeps it lit. */
    private val downLabels = HashMap<String, Int>()

    private var corner = 0f

    init {
        isClickable = true
        isFocusable = false
    }

    /** Dropped on detach, so an IME that outlives many sessions does not keep the view alive. */
    private var unwatchTheme: (() -> Unit)? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        unwatchTheme?.invoke()
        unwatchTheme = PrismThemes.observe { postInvalidateOnAnimation() }
    }

    override fun onDetachedFromWindow() {
        unwatchTheme?.invoke()
        unwatchTheme = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buildKeys(w.toFloat(), h.toFloat())
    }

    /** Room above the keys for [notice], in pixels. */
    private var topInset = 0f

    private fun buildKeys(width: Float, height: Float) {
        val margin = width * 0.012f
        val gap = width * 0.008f
        val rows = if (symbols) symbolRows else letterRows
        val totalRows = rows.size + 1
        topInset = if (notice != null) height * 0.085f else 0f
        val rowHeight = (height - margin * 2 - topInset - gap * (totalRows - 1)) / totalRows
        corner = minOf(rowHeight * 0.22f, width * 0.02f)
        val built = ArrayList<Key>()

        // Three letter (or symbol) rows, each centred on the widest one.
        val widest = rows.maxOf { it.length }
        val unit = (width - margin * 2 - gap * (widest - 1)) / widest
        rows.forEachIndexed { rowIndex, letters ->
            val rowWidth = letters.length * unit + (letters.length - 1) * gap
            var x = (width - rowWidth) / 2f
            val y = margin + topInset + rowIndex * (rowHeight + gap)
            for (letter in letters) {
                val key = Key(
                    label = if (!symbols && shift) letter.uppercase() else letter.toString(),
                    kind = Kind.LETTER,
                    rect = RectF(x, y, x + unit, y + rowHeight),
                )
                built += key
                x += unit + gap
            }
        }

        // The bottom row: letters get shift and the two common marks, symbols get the way back.
        val spec = if (symbols) {
            listOf(
                Key("ABC", Kind.LETTERS, weight = 1.4f),
                Key("space", Kind.SPACE, weight = 4.2f),
                Key("return", Kind.ENTER, weight = 1.8f),
                Key("⌫", Kind.BACKSPACE, weight = 1.4f),
                Key("⌄", Kind.DISMISS, weight = 1f),
            )
        } else {
            listOf(
                Key("⇧", Kind.SHIFT, weight = 1.4f),
                Key(",", Kind.COMMA, weight = 1f),
                Key("space", Kind.SPACE, weight = 4.2f),
                Key(".", Kind.PERIOD, weight = 1f),
                Key("return", Kind.ENTER, weight = 1.8f),
                Key("⌫", Kind.BACKSPACE, weight = 1.4f),
                Key("123", Kind.SYMBOLS, weight = 1.2f),
                Key("⌄", Kind.DISMISS, weight = 1f),
            )
        }
        val totalWeight = spec.sumOf { it.weight.toDouble() }.toFloat()
        val usable = width - margin * 2 - gap * (spec.size - 1)
        var x = margin
        val y = margin + topInset + rows.size * (rowHeight + gap)
        for (key in spec) {
            val keyWidth = usable * key.weight / totalWeight
            key.rect.set(x, y, x + keyWidth, y + rowHeight)
            built += key
            x += keyWidth + gap
        }
        keys = built
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val palette = mode.palette
        // The tray: the theme's card, rounded at the top like the phone keyboard's panel.
        trayPaint.color = palette.card.toInt()
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), corner * 2f, corner * 2f, trayPaint)

        notice?.let { line ->
            labelPaint.color = palette.text.toInt()
            labelPaint.alpha = 190
            labelPaint.textSize = topInset * 0.52f
            val baseline = topInset * 0.62f
            canvas.drawText(line, width / 2f, baseline, labelPaint)
            labelPaint.alpha = 255
        }

        for (key in keys) {
            val pressed = (downLabels[key.label] ?: 0) > 0
            val paint = if (pressed) pressedPaint else keyPaint
            paint.color = if (pressed) palette.accent.toInt() else palette.raised.toInt()
            canvas.drawRoundRect(key.rect, corner, corner, paint)

            labelPaint.color = if (pressed) palette.onAccent.toInt() else palette.text.toInt()
            labelPaint.textSize = when (key.kind) {
                Kind.LETTER -> {
                    // A row of symbols has ten keys where a letter row has ten, so the same size
                    // holds; the digits simply get the letters' size and read perfectly.
                    key.rect.height() * 0.42f
                }
                Kind.SPACE, Kind.ENTER -> key.rect.height() * 0.24f
                Kind.SYMBOLS, Kind.LETTERS -> key.rect.height() * 0.26f
                else -> key.rect.height() * 0.34f
            }
            val baseline = key.rect.centerY() - (labelPaint.ascent() + labelPaint.descent()) / 2f
            canvas.drawText(key.label, key.rect.centerX(), baseline, labelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                press(event.getPointerId(index), event.getX(index), event.getY(index))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                release(event.getPointerId(index))
            }
            MotionEvent.ACTION_UP -> release(event.getPointerId(0))
            MotionEvent.ACTION_CANCEL -> {
                pointerKeys.clear()
                downLabels.clear()
                invalidate()
            }
        }
        return true
    }

    private fun press(pointerId: Int, x: Float, y: Float) {
        val key = keys.firstOrNull { it.rect.contains(x, y) } ?: return
        if (pointerKeys.containsKey(pointerId)) return
        pointerKeys[pointerId] = key
        downLabels[key.label] = (downLabels[key.label] ?: 0) + 1
        // A key fires on press, not on release: typing on a floating keyboard is a poke, and waiting
        // for the finger to leave loses letters when the hand moves on to the next one.
        perform(key)
        invalidate()
    }

    private fun release(pointerId: Int) {
        val key = pointerKeys.remove(pointerId) ?: return
        val left = (downLabels[key.label] ?: 1) - 1
        if (left <= 0) downLabels.remove(key.label) else downLabels[key.label] = left
        invalidate()
    }

    private fun perform(key: Key) {
        when (key.kind) {
            Kind.LETTER -> listener?.insert(key.label)
            Kind.SHIFT -> {
                shift = !shift
                buildKeys(width.toFloat(), height.toFloat())
            }
            Kind.SYMBOLS -> symbols = true
            Kind.LETTERS -> symbols = false
            Kind.BACKSPACE -> listener?.backspace()
            Kind.SPACE -> listener?.insert(" ")
            Kind.PERIOD -> listener?.insert(".")
            Kind.COMMA -> listener?.insert(",")
            Kind.ENTER -> listener?.enter()
            Kind.DISMISS -> listener?.dismiss()
        }
    }
}
