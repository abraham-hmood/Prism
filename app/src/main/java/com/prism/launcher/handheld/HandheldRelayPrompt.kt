package com.prism.launcher.handheld

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.prism.launcher.PrismDialogFactory
import com.prism.launcher.PrismSettings
import com.prism.launcher.mesh.MeshComputeRegistry
import com.prism.launcher.nora.IosUi
import com.prism.launcher.trusted.TrustedDevices

/**
 * The meshnet failsafe, offered only after the console's own attempt has failed.
 *
 * ## When it appears
 *
 * The console advertises its own pad first, always. This dialog is armed by that attempt and asks
 * the user to pick a trusted device only when there is one on the mesh, because the failsafe is a
 * device carrying the pad back over Bluetooth, and a list of devices that are not reachable is a
 * dead end rather than a choice.
 *
 * ## What it asks for, and what it says
 *
 * The device the user picks offers a Bluetooth gamepad; the console pairs to it as a host, which is
 * the only way a game on the console can be handed a real controller. The dialog says that plainly
 * instead of implying the console pairs to itself, because a self-connection is not something
 * Android's Bluetooth stack has: a peripheral's reports go to a host, and one device cannot be both
 * ends of that link.
 *
 * ## The theme
 *
 * Built through [PrismDialogFactory], which applies the user's selected skin and direction to the
 * dialog's own window after it is attached. Nothing here sets a colour, so the theme decides all of
 * them.
 */
object HandheldRelayPrompt {

    private var showing = false

    /**
     * Records that the console's own attempt failed and a relay may be offered.
     *
     * [force] is the "use the meshnet first" switch: it arms the dialog even when no trusted device
     * is online, so the popup still explains itself rather than the switch appearing to do nothing.
     */
    fun arm(force: Boolean = false) {
        if (!force && HandheldRelay.candidates().isEmpty()) return
        PrismSettings.setHandheldRelayPrompt(true)
    }

    /** Shows the dialog once, if it is due and the user is on a meshnet. */
    fun maybeShow(activity: Activity) {
        if (showing) return
        if (!PrismSettings.getHandheldRelayPrompt()) return
        if (activity.isFinishing || activity.isDestroyed) return
        // OFF THE MESH THERE IS NO RELAY TO REACH. The trusted list can hold devices from a network
        // the user is no longer on, and offering them would be a list that cannot be used.
        if (MeshComputeRegistry.localIp().isBlank()) return

        PrismSettings.setHandheldRelayPrompt(false)
        val devices = HandheldRelay.candidates()
        if (devices.isEmpty()) {
            showing = true
            PrismDialogFactory.show(
                activity,
                "No trusted device is online",
                "The console could not present itself as a controller to its own games, and no " +
                    "trusted device is on this meshnet to carry one back over Bluetooth. Bring one " +
                    "of them onto the mesh, or pair this console with a controller directly.",
                positiveText = "OK",
                negativeText = null,
            )
            showing = false
            return
        }

        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        column.addView(TextView(activity).apply {
            setText(
                "This console cannot hand its own games a Bluetooth pad by itself. A trusted " +
                    "device can: it offers the pad, this console pairs to it, and what you press " +
                    "here travels over the meshnet to it.",
            )
            textSize = 13f
            setPadding(0, 0, 0, dp(14))
        })

        var dialog: AlertDialog? = null
        for (device in devices) {
            column.addView(row(activity, device) {
                dialog?.dismiss()
                choose(activity, device)
            })
        }

        dialog = PrismDialogFactory.show(
            activity,
            "Use a trusted device as your controller?",
            message = "",
            customView = ScrollView(activity).apply { addView(column) },
            positiveText = "Not now",
            negativeText = null,
        )
    }

    /** One trusted device: its name, what it is, and a tap that asks it for a pad. */
    private fun row(activity: Activity, device: TrustedDevices.Trust, onClick: () -> Unit): View {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val lines = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        lines.addView(TextView(activity).apply {
            setText(device.name.ifBlank { "Trusted device" })
            textSize = 15f
        })
        lines.addView(TextView(activity).apply {
            setText(device.describe() + " · " + device.lastIp)
            textSize = 11f
            alpha = 0.7f
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(lines, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(activity).apply {
            setText("›")
            textSize = 20f
            alpha = 0.6f
        })
        return row
    }

    /**
     * Asks [device] for a pad and sends the user to pair with it.
     *
     * The pairing itself is the system's, not Prism's. A Bluetooth HID host is bound by the platform
     * when the console pairs with HID devices, and driving that from an app is not a supported path;
     * sending the user to the Bluetooth screen is the one route that reliably produces a real input
     * device. From then on the presses go to [device] over the mesh and come back to this console
     * over Bluetooth, which is what the console's games read.
     */
    private fun choose(activity: Activity, device: TrustedDevices.Trust) {
        val profile = ControllerProfiles.selected()
        if (!HandheldRelay.request(device.lastIp, profile.id)) {
            PrismDialogFactory.show(
                activity,
                "Could not reach " + device.name,
                "The meshnet refused the packet. Check that the device is still online and try again.",
                positiveText = "OK",
                negativeText = null,
            )
            return
        }
        HandheldRelay.activePeer = device.lastIp
        PrismDialogFactory.show(
            activity,
            "Pair with " + device.name,
            device.name + " is now offering a " + profile.sdpName + ".\n\n" +
                "Open Bluetooth settings on this console, find " + device.name + " in the list and " +
                "pair with it. The console then sees a controller, and the buttons you press here " +
                "reach it over the meshnet.",
            positiveText = "Bluetooth settings",
            negativeText = "Later",
            onPositive = {
                runCatching { activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            },
        )
    }
}
