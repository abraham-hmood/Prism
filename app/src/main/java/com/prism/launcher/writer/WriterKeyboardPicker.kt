package com.prism.launcher.writer

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.theme.ThemeModeSpec

/**
 * The keyboard picker that opens from a held search key.
 *
 * It lives INSIDE the IME's own view tree rather than as a Dialog. A Dialog created by an
 * InputMethodService has no activity window token, and on several OEM builds it either fails to
 * appear or appears behind the keyboard. An overlay is attached to the keyboard's own window, so
 * it is always above the keys, always dismissed by the same back gesture, and can use the theme's
 * exact palette instead of a platform dialog theme.
 */
class WriterKeyboardPicker(context: Context) : FrameLayout(context) {

    var onSelect: ((InputMethodInfo) -> Unit)? = null
    var onManage: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        elevation = dp(18f).toFloat()
    }

    init {
        setBackgroundColor(Color.argb(150, 0, 0, 0))
        isClickable = true
        setOnClickListener { onDismiss?.invoke() }
        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                leftMargin = dp(10f)
                rightMargin = dp(10f)
                bottomMargin = dp(10f)
            },
        )
    }

    fun bind(
        mode: ThemeModeSpec,
        dark: Boolean,
        installed: List<InputMethodInfo>,
        enabledIds: Set<String>,
        currentId: String?,
    ) {
        val palette = mode.palette
        val cardColor = if (dark) palette.card.toInt() else palette.surface.toInt()
        card.background = GradientDrawable().apply {
            cornerRadius = dp(mode.shape.card.coerceAtLeast(12).toFloat()).toFloat()
            setColor(cardColor)
            setStroke(dp(1f), palette.divider.toInt())
        }
        card.removeAllViews()

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(12f), dp(10f), dp(8f))
        }
        header.addView(TextView(context).apply {
            text = "Keyboards"
            textSize = 19f
            paint.isFakeBoldText = true
            setTextColor(palette.text.toInt())
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "×"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(palette.muted.toInt())
            setPadding(dp(8f), 0, dp(8f), 0)
            contentDescription = "Close keyboard picker"
            setOnClickListener { onDismiss?.invoke() }
        })
        card.addView(header)

        card.addView(TextView(context).apply {
            text = if (currentId == null) {
                "Choose the keyboard to use. It becomes Android's default."
            } else {
                "Choose the keyboard to use. It becomes Android's default everywhere."
            }
            textSize = 12f
            setTextColor(palette.muted.toInt())
            setPadding(dp(16f), 0, dp(16f), dp(9f))
        })

        if (installed.isEmpty()) {
            card.addView(TextView(context).apply {
                text = "No keyboards are installed yet."
                textSize = 14f
                setTextColor(palette.muted.toInt())
                setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
            })
        } else {
            val list = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(2f), 0, dp(4f))
            }
            for (info in installed) {
                list.addView(row(info, mode, dark, enabledIds.contains(info.id), info.id == currentId))
            }
            val scroll = ScrollView(context).apply {
                isFillViewport = false
                addView(list)
            }
            card.addView(
                scroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    minOf(dp(230f), (resources.displayMetrics.heightPixels * 0.20f).toInt()),
                ),
            )
        }

        card.addView(View(context).apply {
            setBackgroundColor(palette.divider.toInt())
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)))

        card.addView(TextView(context).apply {
            text = "Manage keyboards"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(palette.accent.toInt())
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            setOnClickListener { onManage?.invoke() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun row(
        info: InputMethodInfo,
        mode: ThemeModeSpec,
        dark: Boolean,
        enabled: Boolean,
        current: Boolean,
    ): View {
        val palette = mode.palette
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(8f), dp(12f), dp(8f))
            isClickable = true
            alpha = if (enabled) 1f else 0.52f
            background = if (current) GradientDrawable().apply {
                setColor((palette.accent.toInt() and 0x00FFFFFF) or 0x22000000)
                cornerRadius = dp(10f).toFloat()
            } else null
            setOnClickListener {
                if (enabled) onSelect?.invoke(info) else onManage?.invoke()
            }
        }

        val icon = runCatching { info.loadIcon(context.packageManager) }.getOrNull()
        if (icon != null) {
            row.addView(ImageView(context).apply {
                setImageDrawable(icon)
                setPadding(0, 0, dp(10f), 0)
            }, LinearLayout.LayoutParams(dp(32f), dp(32f)))
        } else {
            row.addView(TextView(context).apply {
                text = info.loadLabel(context.packageManager).toString().take(1).uppercase()
                textSize = 15f
                gravity = Gravity.CENTER
                paint.isFakeBoldText = true
                setTextColor(palette.onAccent.toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(palette.accent.toInt())
                }
            }, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { rightMargin = dp(10f) })
        }

        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8f), 0, dp(6f), 0)
        }
        labels.addView(TextView(context).apply {
            text = runCatching { info.loadLabel(context.packageManager).toString() }
                .getOrDefault(info.packageName)
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.text.toInt())
            paint.isFakeBoldText = current
        })
        labels.addView(TextView(context).apply {
            text = if (!enabled) "Not enabled · open keyboard settings"
            else if (current) "Current default"
            else "Switch to this keyboard"
            textSize = 11f
            setTextColor(if (current) palette.accent.toInt() else palette.muted.toInt())
        })
        row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        if (current) {
            row.addView(TextView(context).apply {
                text = "✓"
                textSize = 17f
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                setTextColor(palette.accent.toInt())
                contentDescription = "Current keyboard"
            }, LinearLayout.LayoutParams(dp(26f), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        return row
    }

    private fun dp(value: Float) = (value * resources.displayMetrics.density).toInt()
}
