package com.prism.launcher.handheld

import android.Manifest
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.prism.launcher.PrismSettings
import com.prism.launcher.SettingItem
import com.prism.launcher.SettingsActivity
import com.prism.launcher.nora.IosUi

/**
 * The Handheld section of Prism Settings, built as rows the settings list already understands.
 *
 * ## Why this is not inside SettingsActivity's buildItems
 *
 * That method is 2,700 lines and every one of them is about a row that already existed. This section
 * is a small list with two custom rows, so it lives in one file that can be read whole. The list it
 * returns is spliced in at the end of [SettingsActivity.buildItems], which means it obeys the same
 * grouping, the same search and the same card styling as everything else without duplicating any of
 * them.
 *
 * ## Which way round the lock goes
 *
 * THE LIST IS EDITABLE WHILE THE SERVER IS OFF AND LOCKED WHILE IT IS ON. That is the rule this
 * screen was asked for, and it is the direction that matters at run time: a mapping that changed
 * under a game already reading it would move a button while it is being pressed. So the switch
 * locks the list it just turned on, and the rows stay visible at 40% alpha rather than disappearing,
 * because a section that looks empty reads as broken rather than as switched off.
 */
object HandheldSettingsRows {

    /**
     * Every row of the section, in order.
     *
     * [onChanged] rebuilds the settings list; [requestBluetooth] asks for the runtime permission on
     * Android 12 and newer, where registering a HID profile without it fails.
     */
    fun items(
        activity: SettingsActivity,
        onChanged: () -> Unit,
        requestBluetooth: () -> Unit,
    ): List<SettingItem> {
        val device = HandheldDetection.current() ?: return emptyList()
        val serverOn = PrismSettings.getHandheldServerEnabled()
        val editable = !serverOn
        val rows = ArrayList<SettingItem>()

        rows += SettingItem.Header("Handheld")
        rows += SettingItem.Nav(
            "This console",
            device.describe() + ". Prism can present itself to its own games as a Bluetooth pad.",
            {},
        )
        rows += SettingItem.Toggle(
            "Sandboxed Bluetooth server",
            when {
                serverOn -> "Advertising a controller. The mapping below is locked while it runs, " +
                    "and Prism starts it again by itself when it is restarted."
                else -> "Advertise a Bluetooth controller to the devices you pair with"
            },
            serverOn,
            { wanted ->
                PrismSettings.setHandheldServerEnabled(wanted)
                if (wanted) {
                    // Android 12 and newer gate every adapter call on a runtime permission, and the
                    // classic role additionally needs it before a profile can be registered.
                    val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (needsPermission) requestBluetooth() else HandheldBluetoothService.start(activity)
                } else {
                    HandheldBluetoothService.stop(activity)
                }
                onChanged()
            },
        )
        // The order this feature runs in: itself first, then the meshnet. This switch flips that,
        // and it is the reason the popup can appear without waiting for a failed attempt.
        rows += SettingItem.Toggle(
            "Use the meshnet first",
            if (PrismSettings.getHandheldPreferMesh()) {
                "A trusted device carries the controller back to this console as soon as the server runs"
            } else {
                "Off by default: this console tries to serve a controller to itself, and the meshnet " +
                    "is the fallback"
            },
            PrismSettings.getHandheldPreferMesh(),
            { wanted ->
                PrismSettings.setHandheldPreferMesh(wanted)
                if (wanted && PrismSettings.getHandheldServerEnabled()) {
                    HandheldRelayPrompt.arm(force = true)
                }
                onChanged()
            },
        )
        // What the server last said. Shown while the switch is on, and kept on the screen afterwards
        // because the reason it is not advertising is the only useful thing this row can carry.
        val status = PrismSettings.getHandheldStatus()
        if (serverOn || status.isNotBlank()) {
            rows += SettingItem.Nav(
                "Controller status",
                status.ifBlank { "Not started yet" },
                {},
            )
        }
        rows += SettingItem.Picker(
            "Present as",
            "Which controller a game sees. Most games match on this name.",
            ControllerProfiles.ALL.map { it.label },
            ControllerProfiles.ALL.indexOfFirst { it.id == ControllerProfiles.selected().id }
                .coerceAtLeast(0),
            { index ->
                val profile = ControllerProfiles.ALL.getOrNull(index) ?: ControllerProfiles.GENERIC
                PrismSettings.setHandheldController(profile.id)
                // The advertised name is read once at registration, so a running server has to be
                // restarted or the dropdown would change a value nothing uses until the next boot.
                if (PrismSettings.getHandheldServerEnabled()) {
                    HandheldBluetoothService.stop(activity)
                    HandheldBluetoothService.start(activity)
                }
                onChanged()
            },
            isEnabled = editable,
        )

        // Read once: the map is JSON, and a row that re-parsed it to find out which keys exist would
        // parse the same document once per row on every rebuild.
        val bindings = HandheldMap.load()
        for (binding in bindings) {
            rows += SettingItem.Custom(mappingRow(activity, binding, bindings, editable, onChanged))
        }
        rows += SettingItem.Custom(addKeyRow(activity, editable, onChanged))
        // Where a mapped button's tap actually comes from. Without the accessibility service the
        // Bluetooth report still works, but a game with on-screen controls would see nothing, and
        // "my mapping does nothing" would have no explanation anywhere on this screen.
        rows += SettingItem.Nav(
            "Screen interaction",
            if (com.prism.launcher.systemui.SystemUiAccessService.isEnabled(activity)) {
                "Prism's accessibility service is on, so a mapped button can press on the screen"
            } else {
                "Turn on Prism's accessibility service so a mapped button can press on the screen"
            },
            {
                runCatching {
                    activity.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    )
                }
            },
            isEnabled = editable,
        )
        return rows
    }

    /**
     * One key: the key itself as a dropdown on the left, where it acts on the right.
     *
     * The dropdown REPOINTS THE ROW rather than editing it. Choosing a different button for a row
     * means "this row is about that button now", so the old binding goes and the new one takes its
     * place with the same placement. That is also how two rows can never end up claiming the same
     * button.
     */
    private fun mappingRow(
        activity: SettingsActivity,
        binding: HandheldBinding,
        all: List<HandheldBinding>,
        editable: Boolean,
        onChanged: () -> Unit,
    ): View {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            if (!editable) alpha = 0.4f
        }

        // Every key goes in the list, because a dropdown that only offered the ones not already used
        // would grow shorter as the list grows and eventually offer nothing.
        val keys = ArrayList<HandheldKey>()
        keys += HandheldKeys.DEFAULTS
        for (other in all) {
            if (keys.none { it.id == other.key.id }) keys += other.key
        }
        if (keys.none { it.id == binding.key.id }) keys += binding.key

        val spinner = Spinner(activity).apply {
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_item,
                keys.map { it.label },
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(keys.indexOfFirst { it.id == binding.key.id }.coerceAtLeast(0), false)
            isEnabled = editable
        }
        if (editable) {
            spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val chosen = keys.getOrNull(position) ?: return
                    if (chosen.id == binding.key.id) return
                    val current = HandheldMap.binding(binding.key)?.target ?: binding.target
                    HandheldMap.remove(binding.key)
                    HandheldMap.setTarget(chosen, current)
                    onChanged()
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            }
        }
        row.addView(
            spinner,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        row.addView(TextView(activity).apply {
            text = binding.target.summary
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(activity))
            gravity = Gravity.END
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (editable) {
            row.setOnClickListener {
                activity.startActivity(HandheldMappingActivity.intent(activity, binding.key))
            }
        }
        return row
    }

    /** The "+" row: press a button, learn its code, then place it. */
    private fun addKeyRow(
        activity: SettingsActivity,
        editable: Boolean,
        onChanged: () -> Unit,
    ): View {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            if (!editable) alpha = 0.4f
        }
        row.addView(TextView(activity).apply {
            text = "+"
            textSize = 22f
            setTextColor(IosUi.accent(activity))
        })
        row.addView(TextView(activity).apply {
            text = "Add a key"
            textSize = 14f
            setTextColor(IosUi.label(activity))
            setPadding(dp(14), 0, 0, 0)
        })
        if (editable) {
            row.setOnClickListener {
                activity.startActivity(HandheldKeyCaptureActivity.intent(activity))
            }
        }
        return row
    }
}
