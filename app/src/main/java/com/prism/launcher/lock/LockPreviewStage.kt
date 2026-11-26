package com.prism.launcher.lock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.wallpaper.LockWidget
import com.prism.launcher.wallpaper.LockWidgetLayerView

/**
 * The real lock screen, built off-screen at the lock screen's real pixel size, for the wallpaper
 * editor to draw scaled down.
 *
 * THE PREVIEW IS NOT A PICTURE OF THE LOCK SCREEN, IT IS THE LOCK SCREEN. The editor used to paint
 * its own impression -- a generic PIN pad, a plain-text clock, a darkening gradient -- over a canvas
 * of whatever shape the page happened to be, so widget fractions landed on a different shape and the
 * xOS glass clock, the status bar, the controls and the depth effect never appeared at all. Here
 * the same views the lock activity builds are laid out at the size the lock activity last recorded,
 * so position, size and look are the lock screen's, one to one.
 */
class LockPreviewStage(
    private val context: Context,
    wallpaper: Bitmap?,
    val lockWidth: Int,
    val lockHeight: Int,
    private val onChanged: () -> Unit,
) {
    private val root = FrameLayout(context)
    private var xos: XosLockScreenView? = null
    private var clockLayer: LockWidgetLayerView? = null
    private var widgetLayer: LockWidgetLayerView? = null

    init {
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val palette = com.prism.launcher.theme.PrismThemes.modeFor(isDark()).palette
        if (wallpaper != null) {
            image.setImageBitmap(wallpaper)
        } else {
            image.setImageDrawable(GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(palette.surface.toInt(), palette.background.toInt()),
            ))
        }
        root.setBackgroundColor(palette.background.toInt())
        root.addView(image, match())

        if (isXos()) {
            val view = XosLockScreenView(context, wallpaper, image)
            view.onDepthReady = onChanged
            xos = view
            root.addView(view, match())
        } else {
            // The generic lock, in the activity's order: scrim, clock, subject, widgets, PIN pad.
            val scrim = palette.background
            root.addView(View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(alpha(scrim, 0x99), alpha(scrim, 0x44), alpha(scrim, 0xCC)),
                )
            }, match())
            // The activity's order: widgets, then the wallpaper's foreground objects, then the PIN pad.
            val clocks = LockWidgetLayerView(context).apply { includeTypes = setOf(LockWidget.CLOCK) }
            clockLayer = clocks
            root.addView(clocks, match())
            val rest = LockWidgetLayerView(context).apply { excludeTypes = setOf(LockWidget.CLOCK) }
            widgetLayer = rest
            root.addView(rest, match())
            if (wallpaper != null && PrismSettings.getLockDepthEffect()) {
                val depth = LockDepthEffect.attach(context, wallpaper)
                depth.onReady = onChanged
                depth.targets = { clocks.depthTargets() + rest.depthTargets() }
                root.addView(depth, match())
            }
            root.addView(pinColumn(palette), match())
        }
        layout()
    }

    /** The editor's live layout. */
    fun setWidgets(widgets: List<LockWidget>) {
        xos?.previewWidgets(widgets)
        clockLayer?.setWidgets(widgets)
        widgetLayer?.setWidgets(widgets)
        layout()
        // xOS places its clock from the frame after it knows its own size: once more after layout.
        xos?.previewWidgets(widgets)
        layout()
    }

    /** Draws the lock screen at its real size; the caller scales the canvas. */
    fun draw(canvas: Canvas) {
        xos?.updateTime()
        root.draw(canvas)
    }

    private fun layout() {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(lockWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(lockHeight, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, lockWidth, lockHeight)
    }

    /** The activity's PIN column (hint, dots, keypad), with the same sizes and colours. */
    private fun pinColumn(palette: com.prism.launcher.theme.ThemePalette): View {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = IosUi.dp(context, 24f)
            setPadding(pad, IosUi.dp(context, 72f), pad, pad)
        }
        column.addView(View(context), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(TextView(context).apply {
            textSize = 14f
            setTextColor(palette.muted.toInt())
            gravity = Gravity.CENTER
            text = when (LockStore.mechanism()) {
                LockStore.Mechanism.PIN -> "Enter your PIN"
                LockStore.Mechanism.PASSWORD -> "Enter your password"
                LockStore.Mechanism.PATTERN -> "Draw your pattern"
                null -> ""
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = IosUi.dp(context, 12f)
        })
        if (LockStore.mechanism() == null || LockStore.mechanism() == LockStore.Mechanism.PIN) {
            column.addView(View(context), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, IosUi.dp(context, 48f)))
            val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫")
            var row: LinearLayout? = null
            keys.forEachIndexed { index, key ->
                if (index % 3 == 0) {
                    row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    column.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                }
                row?.addView(TextView(context).apply {
                    text = key
                    textSize = if (key == "⌫") 22f else 26f
                    gravity = Gravity.CENTER
                    setTextColor(palette.text.toInt())
                    if (key.isNotBlank()) {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(alpha(palette.text, 0x2E))
                        }
                    }
                }, LinearLayout.LayoutParams(0, IosUi.dp(context, 68f), 1f))
            }
        }
        return column
    }

    private fun match() = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)

    private fun alpha(color: Long, a: Int): Int = (color.toInt() and 0x00FFFFFF) or (a shl 24)

    private fun isDark(): Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** The same test the lock activity uses to choose its layout. */
    private fun isXos(): Boolean {
        val theme = runCatching { com.prism.launcher.theme.PrismThemes.active() }.getOrNull() ?: return false
        return theme.id.equals("xos", ignoreCase = true) || theme.name.equals("xOS", ignoreCase = true)
    }
}
