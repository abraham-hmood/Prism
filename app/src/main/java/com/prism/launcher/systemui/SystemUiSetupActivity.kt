package com.prism.launcher.systemui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.nora.IosUi
import com.prism.launcher.notifications.PrismNotificationListener
import com.prism.launcher.theme.PrismThemes
import com.prism.launcher.theme.ThemePreviewView

/**
 * The honest setup path for a system shell.
 *
 * Device owner cannot be granted by an app. The screen shows the exact ADB command and the state
 * of every permission Prism uses. Arming kiosk is a separate tap, and exiting it restores the
 * status bar, keyguard and lock-task allowlist.
 */
class SystemUiSetupActivity : PrismBaseActivity() {

    private lateinit var root: FrameLayout
    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply {
            setBackgroundColor(IosUi.groupedBackground(this@SystemUiSetupActivity))
        }
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) render()
    }

    private fun render() {
        root.removeAllViews()
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(36f))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(14f), dp(16f), dp(4f))
        }
        header.addView(TextView(this).apply {
            text = "‹"
            textSize = 30f
            setTextColor(IosUi.label(this@SystemUiSetupActivity))
            setPadding(0, 0, dp(14f), 0)
            setOnClickListener { finish() }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SystemUiSetupActivity).apply {
                text = "System UI"
                textSize = 28f
                paint.isFakeBoldText = true
                setTextColor(IosUi.label(this@SystemUiSetupActivity))
            })
            addView(TextView(this@SystemUiSetupActivity).apply {
                text = "Themes for the shade, controls and volume HUD."
                textSize = 13f
                setTextColor(IosUi.secondaryLabel(this@SystemUiSetupActivity))
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(header)

        val activeTheme = PrismThemes.active()
        val activeMode = if (IosUi.isDark(this)) activeTheme.dark else activeTheme.light
        val surfaces = activeMode.systemUi
        val preview = ThemePreviewView(this).apply {
            theme = activeTheme
            dark = IosUi.isDark(this@SystemUiSetupActivity)
            scene = 4
        }
        column.addView(preview, LinearLayout.LayoutParams(
            dp(200f),
            dp(260f),
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8f)
        })

        column.addView(section("THEME SURFACES"))
        column.addView(note(
            activeTheme.name + ": shade " + surfaces.shadeStyle + " (" + access(surfaces.shadeEdge) + "); " +
                "quick controls " + surfaces.quickStyle + " (" + access(surfaces.quickEdge) + "); " +
                "volume " + surfaces.volumeStyle + " on the " + surfaces.volumeSide + " side."
        ))
        column.addView(note(
            "Every theme carries its own volume shape, shade composition and quick-control layout. " +
                "Custom themes start from the active theme's surfaces and can be changed in the designer."
        ))
        column.addView(action("Design " + activeTheme.name) {
            startActivity(Intent(this, SystemUiEditorActivity::class.java))
        })

        column.addView(section("OVERLAY SHELL · NO DEVICE OWNER"))
        if (PrismKiosk.isEnabled(this)) {
            column.addView(statusRow("Overlay shell", "Kiosk active", false))
            column.addView(note(
                "The device-owner kiosk is the stronger shell. Its disabled system bars replace " +
                    "this lighter overlay, so the strip is not used while kiosk is armed."
            ))
        } else if (PrismKiosk.isOverlayEnabled(this)) {
            column.addView(statusRow("Overlay shell", "Active", true))
            column.addView(note(
                "Prism's status strip is covering the real one at the top of the screen. Use " +
                    access(surfaces.shadeEdge) + " for notifications, and " +
                    access(surfaces.quickEdge) + " for controls. Prism temporarily hides the real " +
                    "status bar while armed and restores it when disarmed. The navigation bar and " +
                    "keyguard are untouched. Exit from the quick controls or here at any time."
            ))
            column.addView(primaryAction("Disarm overlay shell") {
                PrismKiosk.disableOverlay(this)
                    .onSuccess {
                        toast("Overlay shell disarmed.")
                        render()
                    }
                    .onFailure {
                        toast(it.message ?: "Overlay shell could not be disarmed.")
                        render()
                    }
            })
        } else {
            column.addView(statusRow("Overlay shell", "Off", false))
            column.addView(note(
                "No factory reset or device owner needed. A one-time ADB grant below lets Prism " +
                    "temporarily hide the real status bar; the accessibility strip then draws " +
                    "Prism's own and consumes the top swipe. No ADB session is needed after that."
            ))
            column.addView(primaryAction("Arm overlay shell") {
                if (!SystemUiAccessService.isEnabled(this)) {
                    toast("Enable Prism system UI accessibility first.")
                    SystemUiAccessService.requestAccess(this)
                    return@primaryAction
                }
                if (!PrismKiosk.canWriteSecureSettings(this)) {
                    toast("Grant secure settings access below first.")
                    return@primaryAction
                }
                PrismKiosk.enableOverlay(this).onSuccess {
                    toast("Overlay shell armed.")
                    render()
                }.onFailure {
                    toast(it.message ?: "Overlay shell could not start.")
                }
            })
        }

        column.addView(section("STATUS BAR HIDING"))
        if (PrismKiosk.canWriteSecureSettings(this)) {
            column.addView(statusRow("Secure settings access", "Granted", true))
            column.addView(note(
                "Prism can hide Android's real status bar while overlay shell is armed, and " +
                    "restores the previous immersive policy when it is disarmed. This permission " +
                    "is used only for policy_control."
            ))
        } else {
            column.addView(statusRow("Secure settings access", "Not granted", false))
            column.addView(note(
                "A one-time ADB grant lets Prism temporarily hide the real status bar. It needs " +
                    "no device owner and no factory reset, and is used only by the overlay shell. " +
                    "Run this while the phone is connected over ADB:"
            ))
            val command = TextView(this).apply {
                text = PrismKiosk.secureSettingsCommand(this@SystemUiSetupActivity)
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(IosUi.label(this@SystemUiSetupActivity))
                setTextIsSelectable(true)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = fieldBackground()
            }
            column.addView(command, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(8f)
            })
            column.addView(action("Copy grant command") {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Prism secure settings", command.text))
                toast("Command copied.")
            })
        }

        column.addView(section("DEVICE OWNER"))
        if (PrismKiosk.isDeviceOwner(this)) {
            column.addView(statusRow("Device owner", "Active", true))
            column.addView(note(
                "Device owner is optional. It enables the stronger kiosk mode below: real system " +
                    "bars off, keyguard disabled and apps pinned. Nothing changes until kiosk is " +
                    "armed."
            ))
        } else {
            column.addView(statusRow("Device owner", "Not provisioned", false))
            column.addView(note(
                "Device owner is optional. It unlocks full kiosk mode (real system bars off and " +
                    "apps pinned), but normally needs a factory-reset or otherwise unprovisioned " +
                    "device. Overlay shell above needs no device owner, only the one-time " +
                    "secure-settings grant. If you want both paths, run:"
            ))
            val command = TextView(this).apply {
                text = PrismKiosk.provisioningCommand(this@SystemUiSetupActivity)
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(IosUi.label(this@SystemUiSetupActivity))
                setTextIsSelectable(true)
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = fieldBackground()
            }
            column.addView(command, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(8f)
            })
            column.addView(action("Copy ADB command") {
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Prism device owner", command.text))
                toast("Command copied.")
            })
        }

        column.addView(section("ACCESS PRISM NEEDS"))
        column.addView(permissionRow(
            "System UI accessibility",
            "Draws the panels and filters volume keys",
            SystemUiAccessService.isEnabled(this),
            { SystemUiAccessService.requestAccess(this) },
        ))
        column.addView(permissionRow(
            "Notification access",
            "Fills the custom shade with real notifications",
            PrismNotificationListener.isEnabled(this),
            { PrismNotificationListener.requestAccess(this) },
        ))
        column.addView(permissionRow(
            "Brightness control",
            "The quick-control brightness slider",
            Settings.System.canWrite(this),
            {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + packageName),
                    )
                )
            },
        ))
        column.addView(permissionRow(
            "Camera permission",
            "The flashlight control",
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
            { cameraPermission.launch(Manifest.permission.CAMERA) },
        ))

        column.addView(section("KIOSK"))
        if (PrismKiosk.isEnabled(this)) {
            val pinned = PrismKiosk.isLockTaskActive(this)
            column.addView(statusRow("Kiosk shell", if (pinned) "Armed" else "Armed · not pinned", true))
            column.addView(note(
                "The real status bar, notification shade and quick settings are disabled. " +
                    "Swipe down from the top for Prism notifications and up from the bottom " +
                    "edge for controls. All launchable apps are allowlisted while pinned."
            ))
            if (!pinned) {
                column.addView(primaryAction("Re-enter kiosk shell") {
                    PrismKiosk.reenter(this).onSuccess {
                        toast("Kiosk shell re-entered.")
                        render()
                    }.onFailure {
                        toast(it.message ?: "Could not re-enter kiosk mode.")
                    }
                })
            }
            column.addView(primaryAction("Exit kiosk and restore system bars") {
                PrismKiosk.disable(this).onSuccess {
                    toast("System bars restored.")
                    render()
                }.onFailure {
                    toast(it.message ?: "Could not restore the system bars.")
                }
            })
        } else {
            column.addView(statusRow("Kiosk shell", "Off", false))
            column.addView(note(
                "Arming kiosk disables the status bar and keyguard, pins Prism, and makes these " +
                    "panels the only system surfaces. It requires device owner and accessibility. " +
                    "The overlay shell above is the lighter no-provisioning option. You can exit " +
                    "from this screen at any time."
            ))
            column.addView(primaryAction("Arm kiosk mode") {
                if (!PrismKiosk.isDeviceOwner(this)) {
                    toast("Provision Prism as device owner first.")
                    return@primaryAction
                }
                if (!SystemUiAccessService.isEnabled(this)) {
                    toast("Enable Prism system UI accessibility first.")
                    SystemUiAccessService.requestAccess(this)
                    return@primaryAction
                }
                PrismKiosk.enable(this).onSuccess {
                    toast("Kiosk mode armed.")
                    render()
                }.onFailure {
                    toast(it.message ?: "Kiosk mode could not start.")
                }
            })
        }

        column.addView(note(
            "Overlay shell needs accessibility plus one secure-settings grant. Device owner and " +
                "full kiosk remain optional; without either shell Prism is a normal launcher and " +
                "Android keeps its own shade."
        ).apply { setPadding(dp(18f), dp(22f), dp(18f), 0) })

        scroll.addView(column, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(scroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Nothing to do here; the manifest's device admin feature is enough. Kept as a
            // version guard for the rest of the screen's APIs.
        }
    }

    private fun section(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 11f
        letterSpacing = 0.09f
        paint.isFakeBoldText = true
        setTextColor(IosUi.tertiaryLabel(this@SystemUiSetupActivity))
        setPadding(dp(18f), dp(24f), dp(18f), dp(7f))
    }

    private fun note(value: String): TextView = TextView(this).apply {
        text = value
        textSize = 12f
        setTextColor(IosUi.secondaryLabel(this@SystemUiSetupActivity))
        setLineSpacing(dp(2f).toFloat(), 1f)
        setPadding(dp(18f), dp(2f), dp(18f), dp(4f))
    }

    private fun statusRow(title: String, value: String, good: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(9f), dp(18f), dp(9f))
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(IosUi.label(this@SystemUiSetupActivity))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = value
            textSize = 12f
            paint.isFakeBoldText = true
            setTextColor(if (good) 0xFF34C759.toInt() else IosUi.secondaryLabel(this@SystemUiSetupActivity))
        })
        return row
    }

    private fun access(edge: String): String = when (edge) {
        "top" -> "a swipe down from the top"
        "bottom" -> "a swipe up from the bottom"
        else -> "the Prism status strip"
    }

    private fun permissionRow(title: String, detail: String, granted: Boolean, action: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
        }
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@SystemUiSetupActivity).apply {
                text = title
                textSize = 15f
                setTextColor(IosUi.label(this@SystemUiSetupActivity))
            })
            addView(TextView(this@SystemUiSetupActivity).apply {
                text = detail
                textSize = 11f
                setTextColor(IosUi.secondaryLabel(this@SystemUiSetupActivity))
            })
        }
        row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = if (granted) "On" else "Enable"
            textSize = 13f
            paint.isFakeBoldText = true
            setTextColor(if (granted) 0xFF34C759.toInt() else IosUi.accent(this@SystemUiSetupActivity))
            setPadding(dp(12f), dp(8f), dp(2f), dp(8f))
            if (!granted) setOnClickListener { action() }
        })
        return row
    }

    private fun action(label: String, action: () -> Unit): View {
        val button = IosUi.tintedButton(this, label)
        button.setOnClickListener { action() }
        return button.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(6f)
            }
        }
    }

    private fun primaryAction(label: String, action: () -> Unit): View {
        val button = IosUi.tintedButton(this, label)
        button.setTextColor(IosUi.palette(this).onAccent.toInt())
        button.background = GradientDrawable().apply {
            setColor(IosUi.accent(this@SystemUiSetupActivity))
            cornerRadius = dp(12f).toFloat()
        }
        button.setOnClickListener { action() }
        return button.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = dp(16f)
                rightMargin = dp(16f)
                topMargin = dp(8f)
            }
        }
    }

    private fun fieldBackground(): GradientDrawable = GradientDrawable().apply {
        setColor(IosUi.fill(this@SystemUiSetupActivity))
        cornerRadius = dp(9f).toFloat()
        setStroke(dp(1f), IosUi.separator(this@SystemUiSetupActivity))
    }

    private fun dp(value: Float): Int = IosUi.dp(this, value)

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
