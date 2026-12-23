package com.prism.launcher

import com.prism.launcher.accesspoint.AccessPointStore
import com.prism.core.MeshUtils
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.prism.launcher.databinding.ActivitySettingsBinding
import com.prism.launcher.databinding.ItemSettingHeaderBinding
import com.prism.launcher.databinding.ItemSettingNavBinding
import com.prism.launcher.databinding.ItemSettingToggleBinding
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.provider.OpenableColumns
import com.prism.launcher.browser.P2pDnsManager
import com.prism.launcher.mouse.MouseGlow
import com.prism.launcher.nora.IosUi
import com.prism.launcher.stremio.StremioStore

class SettingsActivity : PrismBaseActivity() {

    /**
     * How the flat setting list is carved into top-level screens.
     *
     * Grouping is derived from the `SettingItem.Header` rows that already existed rather than
     * from a second, parallel description of the settings. That is deliberate and it is the
     * whole reason this refactor is safe: [buildItems] is untouched, so a setting cannot be
     * dropped by being forgotten in a new list. Anything whose header is not claimed below
     * still appears, under "Other" — the partition is total by construction.
     */
    internal data class Group(val title: String, val summary: String, val headers: List<String>)

    internal companion object {
        const val EXTRA_GROUP = "settings_group"

        /**
         * A section to scroll to when this screen opens.
         *
         * Set by a drawer search result, which names one section rather than only the group it
         * lives in. Without it a tap on "Speech" would open Intelligence & Messaging at its top,
         * which is not what the row said.
         */
        const val EXTRA_HEADER = "settings_header"

        /** A query to run as soon as the screen opens, for the drawer's "search all settings" row. */
        const val EXTRA_QUERY = "settings_query"

        val GROUPS = listOf(
            Group("Mods", "Manage installed Prism mods", listOf("Mods")),
            Group("Battery", "Charge history, app usage and power saving", listOf("Battery")),
            Group(
                "Themes",
                "Prebuilt and custom interfaces for every screen",
                listOf("Themes")
            ),
            Group(
                "Launcher & Appearance",
                "Default page, gestures, layout, theme and fonts",
                listOf("Launcher", "Launcher Aesthetic", "Typography")
            ),
            Group(
                "Browser & Content",
                "Search engine, browsing behaviour and blocked domains",
                listOf("Browser", "Blocklist")
            ),
            Group(
                "Network, VPN & Mesh",
                "Tunnelling, hotspot gateway, WireGuard and decentralized DNS",
                listOf(
                    "Privacy & VPN",
                    // Claimed here rather than left to fall through to "Other": history sits with
                    // the other privacy controls, which is where someone looking for it will go.
                    "Privacy & History",
                    "Mesh Bootstrap Server",
                    "Access Points (Hotspot Gateway)",
                    "Native VPN Server (WireGuard)",
                    "Decentralized Name System"
                )
            ),
            // A top-level group of its own, not a row under diagnostics: this is the screen that
            // tells you which of the app's forty subsystems is lying to you, and burying it one
            // level deeper than the thing it replaces would hide the only page worth opening when
            // "it doesn't work".
            Group(
                "System Health",
                "Self-checks and one-tap repairs for mesh, tunnel, models, speech and storage",
                listOf("System Health")
            ),
            Group(
                "Phone and Meshnet Calls",
                "Microphone, camera and ringtones for phone, meshnet and video calls",
                listOf("Phone and Meshnet Calls")
            ),
            Group(
                "Intelligence & Messaging",
                "AI engine, models, image generation, Nora, Aether and response behaviour",
                listOf(
                    // Sam's own screen: voice, personality, appearance and privacy.
                    "Sam",
                    "Intelligence & Messaging",
                    // Claimed explicitly, or it falls through to "Other" -- a header that no group
                    // lists is not shown where it was written, it is swept into the catch-all.
                    "Speech",
                    // The face models Podcasts' portraits use, and the music models MusicCraft uses.
                    "Face Models",
                    "Music Models",
                    // The local image checkpoints, and the video generators VideoCraft draws clips with.
                    "Image Models",
                    "Video Models",
                    "Available LLM Models",
                    "Visual Intelligence (Diffusion)",
                    "Nora (Brain-Based Generation)",
                    "Aether (Second Brain-Based AI)",
                    "Response Behavior"
                )
            ),
            Group(
                "Virtualization",
                "Run a guest OS inside Prism",
                listOf("OS Virtualization")
            ),
            Group(
                "Mouse",
                "RGB glow styles, flows and custom effects",
                listOf("Mouse")
            ),
            // Only ever populated on a handheld console, where buildItems() has rows for it. The
            // group is still declared here so the drawer's settings search can say where a row
            // lives without a second list of section names to keep in step.
            Group(
                "Handheld",
                "Present this console as a Bluetooth controller and map its buttons",
                listOf("Handheld")
            ),
            Group(
                "Storage",
                "Where Prism keeps imported models, datasets, editor projects and generated files",
                listOf("Storage")
            ),
            Group(
                "Minigames",
                "Echo Chamber, GameCraft and the other games",
                listOf("Minigames", "GameCraft")
            ),
            Group(
                "Developer options",
                "Prism Debug Bridge and developer tooling",
                listOf("Developer options")
            )
        )
    }

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var adapter: SettingsAdapter

    /** Null on the root screen; otherwise the group whose settings are being shown. */
    private var activeGroup: String? = null

    private var searchQuery: String = ""

    /**
     * The folder picker for the user-visible Prism folder.
     *
     * A tree picker rather than a path box: on Android a typed path is a path the app may not be
     * able to write to, and the system picker is also where the user grants that access. The URI is
     * converted back to a real directory by [resolveTreePath], because every other part of Prism
     * works in `File`s and rewriting all of them for SAF is a much larger change than moving one
     * folder.
     */
    private val dataFolderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) confirmDataFolder(uri)
        }

    /**
     * The Bluetooth permission the handheld controller needs before it can register a HID profile.
     *
     * Registered as a field rather than when the switch is tapped, because a launcher registered
     * after an Activity is started throws. Granting it is what turns the switch into a running
     * server, so the grant is the moment it starts rather than a step the user has to repeat.
     */
    private val bluetoothPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) com.prism.launcher.handheld.HandheldBluetoothService.start(this)
        }

    /** One header's worth of settings, in the order [buildItems] produced them. */
    private class Block(val header: String, val items: List<SettingItem>)

    /**
     * Splits the flat list at its Header rows.
     *
     * Items before the first header (there are none today, but nothing enforces that) are kept
     * under an empty header so they cannot silently vanish.
     */
    private fun blocks(): List<Block> {
        val out = ArrayList<Block>()
        var header = ""
        var current = ArrayList<SettingItem>()
        for (item in buildItems()) {
            if (item is SettingItem.Header) {
                if (current.isNotEmpty() || header.isNotEmpty()) out.add(Block(header, current))
                header = item.title
                current = ArrayList()
            } else {
                current.add(item)
            }
        }
        if (current.isNotEmpty() || header.isNotEmpty()) out.add(Block(header, current))
        return out
    }

    /**
     * The Prism search engine's current address, pinned to the top of the root settings page and
     * copied to the clipboard on tap.
     *
     * The address is not a fixed string: on a mesh server node the engine is published at the
     * reserved domain so every peer can reach it, and anywhere else it is a loopback server for
     * this device only. Which of those is live depends on mesh state that can change while
     * Settings is open, so this reads it fresh on every refresh rather than caching it.
     */
    private fun searchAddressRow(): SettingItem {
        val address = com.prism.launcher.search.PrismSearchServer.address()
        val where = if (PrismSettings.isPrismSearchOnMesh())
            "Published on the mesh · tap to copy"
        else
            "Running locally on this device · tap to copy"
        return SettingItem.Nav("Prism Search · $address", where, {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Prism Search", address))
            android.widget.Toast.makeText(this, "Copied $address", android.widget.Toast.LENGTH_SHORT).show()
        })
    }

    /**
     * The clipboard history, directly under the search-server address.
     *
     * A row rather than a fifth group: it is a place to go, not a setting, and it belongs beside
     * the other "what this device is sharing right now" item at the top of the page.
     */
    private fun clipboardHistoryRow(): SettingItem {
        val entries = com.prism.launcher.clipboard.ClipboardHistory.all()
        val paired = com.prism.launcher.trusted.TrustedDevices
            .recipientsFor(com.prism.launcher.trusted.TrustedDevices.Kind.CLIPBOARD)
        val where = buildString {
            append(entries.size.toString() + " item(s)")
            if (entries.isEmpty()) append(" · nothing copied yet")
            if (paired.isNotEmpty()) append(" · sharing with " + paired.joinToString(", ") { it.name })
        }
        return SettingItem.Nav("Clipboard history", where, {
            startActivity(Intent(this, com.prism.launcher.clipboard.ClipboardHistoryActivity::class.java))
        })
    }

    /** Which group a header belongs to, falling back so nothing is orphaned. */
    private fun groupOf(header: String): String =
        GROUPS.firstOrNull { header in it.headers }?.title ?: "Other"

    /** What the list should currently show: root, one group, or search results. */
    private fun displayItems(): List<SettingItem> {
        val all = blocks()

        if (searchQuery.isNotBlank()) return searchResults(all, searchQuery)

        val group = activeGroup
        if (group != null) {
            return all.filter { groupOf(it.header) == group }
                .flatMap { listOf(SettingItem.Header(it.header)) + it.items }
        }

        // Root: the search-engine address, then one row per group, plus "Other" if anything fell
        // outside the map.
        val present = all.groupBy { groupOf(it.header) }
        val ordered = GROUPS.map { it.title } + listOf("Other")
        return listOf(searchAddressRow(), clipboardHistoryRow()) + ordered.mapNotNull { title ->
            val members = present[title] ?: return@mapNotNull null
            if (members.all { it.items.isEmpty() }) return@mapNotNull null
            val summary = GROUPS.firstOrNull { it.title == title }?.summary
                ?: members.joinToString(", ") { it.header }
            SettingItem.Nav(title, summary, {
                startActivity(
                    Intent(this, SettingsActivity::class.java).putExtra(EXTRA_GROUP, title)
                )
            })
        }
    }

    /**
     * Flat, cross-group search.
     *
     * Every query token has to appear somewhere in the setting's title or its description, so
     * "wire guard port" finds the WireGuard port field and "dark" finds the theme control.
     * Matching includes the description because that is usually where the word someone
     * remembers actually lives; the result row then replaces that description with the path to
     * the setting, which is the thing you need in order to act on it — the same trade Android's
     * settings search makes.
     */
    private fun searchResults(all: List<Block>, query: String): List<SettingItem> {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val results = ArrayList<SettingItem>()

        for (block in all) {
            val path = "${groupOf(block.header)} › ${block.header}"
            for (item in block.items) {
                val haystack = (titleOf(item) + " " + subtitleOf(item) + " " + block.header).lowercase()
                if (tokens.all { haystack.contains(it) }) results.add(withBreadcrumb(item, path))
            }
        }

        if (results.isEmpty()) {
            return listOf(SettingItem.Nav("No results", "Nothing matches \"$query\"", {}, isEnabled = false))
        }
        return results
    }

    private fun titleOf(item: SettingItem): String = when (item) {
        is SettingItem.Header -> item.title
        is SettingItem.Toggle -> item.title
        is SettingItem.Picker -> item.title
        is SettingItem.TextInput -> item.title
        is SettingItem.Nav -> item.title
        is SettingItem.Custom -> ""
    }

    private fun subtitleOf(item: SettingItem): String = when (item) {
        is SettingItem.Header -> ""
        is SettingItem.Toggle -> item.subtitle
        is SettingItem.Picker -> item.subtitle
        is SettingItem.TextInput -> item.subtitle
        is SettingItem.Nav -> item.subtitle
        is SettingItem.Custom -> ""
    }

    /** Same setting, same behaviour, with its description replaced by where it lives. */
    private fun withBreadcrumb(item: SettingItem, path: String): SettingItem = when (item) {
        is SettingItem.Toggle -> item.copy(subtitle = path)
        is SettingItem.Picker -> item.copy(subtitle = path)
        is SettingItem.TextInput -> item.copy(subtitle = path)
        is SettingItem.Nav -> item.copy(subtitle = path)
        is SettingItem.Header -> item
        is SettingItem.Custom -> item
    }

    /** Rebuilds whatever the screen is currently showing. */
    /**
     * Brings the Prism tunnel up, asking for VPN consent first when Android has not granted it.
     *
     * Android refuses to let an app open a VPN interface without an explicit one-time
     * confirmation, so a settings toggle cannot simply start one. Without this the switch would
     * flip and nothing would happen.
     */
    /** "3 sites · 12.4 MB", or "1 site · 0.4 MB". Shared by every row that reports cache size. */
    private fun webCacheSummary(): String {
        val sites = com.prism.launcher.browser.PrismWebCache.sites()
        val mb = sites.sumOf { it.bytes } / (1024.0 * 1024.0)
        return String.format(
            java.util.Locale.US, "%d site%s · %.1f MB",
            sites.size, if (sites.size == 1) "" else "s", mb
        )
    }

    /**
     * Turns mesh sharing of the web cache on or off.
     *
     * ASKS FIRST, BUT ONLY WHEN THERE IS SOMETHING TO HAND OVER. Switching this on publishes pages
     * the user has already visited, which is a fact about their browsing rather than a file they
     * chose -- so when a cache already exists the dialog says how much of it is about to leave the
     * device. With an empty cache there is nothing to disclose and nothing to confirm, so the
     * switch just takes effect: the checkbox is the decision, and a modal about zero sites would be
     * noise.
     *
     * The preference is written only once the user has agreed, so a cancelled dialog leaves nothing
     * half-applied; [refresh] then puts the switch back where it was.
     */
    private fun onWebCacheSharingChanged(enabled: Boolean) {
        if (!enabled) {
            PrismSettings.setWebCacheMeshSharing(false)
            com.prism.launcher.browser.PrismWebCache.unpublishAll(this)
            refresh()
            return
        }

        val cached = com.prism.launcher.browser.PrismWebCache.sites()
        if (cached.isEmpty()) {
            PrismSettings.setWebCacheMeshSharing(true)
            refresh()
            return
        }

        PrismDialogFactory.show(
            this,
            "Share your cached pages?",
            "${webCacheSummary()} will be served to every peer on the mesh, under " +
                "<site>${com.prism.launcher.browser.PrismWebCache.MESH_SUFFIX}.\n\n" +
                "These are pages you visited, so treat this as publishing part of your browsing " +
                "history. You can stop at any time, and peers keep no copy unless they mirror one.",
            positiveText = "Share",
            negativeText = "Cancel",
            onPositive = {
                PrismSettings.setWebCacheMeshSharing(true)
                com.prism.launcher.browser.PrismWebCache.publishAll(this)
                refresh()
            },
            onNegative = { refresh() }
        )
    }

    /** Lists what has been cached, with one way out: delete all of it. */
    private fun showCachedSites() {
        val sites = com.prism.launcher.browser.PrismWebCache.sites()
        if (sites.isEmpty()) return

        val labels = sites.map { site ->
            val mb = site.bytes / (1024.0 * 1024.0)
            String.format(
                java.util.Locale.US, "%s — %d page%s, %.1f MB",
                site.host, site.pages, if (site.pages == 1) "" else "s", mb
            )
        }

        val list = android.widget.ListView(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@SettingsActivity, android.R.layout.simple_list_item_1, labels
            )
        }

        PrismDialogFactory.show(
            this,
            "Cached sites",
            "Individual sites can be opened or removed from the browser's Downloads list.",
            positiveText = "Delete all",
            negativeText = "Close",
            onPositive = {
                com.prism.launcher.browser.PrismWebCache.clearAll(this)
                Toast.makeText(this, "Web cache deleted", Toast.LENGTH_SHORT).show()
                refresh()
            },
            customView = list
        )
    }

    /** Asks before wiping, and says plainly that it cannot be undone. */
    private fun confirmClearHistory() {
        PrismDialogFactory.show(
            this,
            "Clear personal history?",
            "${com.prism.launcher.history.PrismHistory.count()} recorded entries will be deleted " +
                "from this device. This cannot be undone, and the assistant will no longer be able " +
                "to answer questions about your past activity.",
            positiveText = "Delete",
            negativeText = "Cancel",
            onPositive = {
                com.prism.launcher.history.PrismHistory.clear()
                Toast.makeText(this, "Personal history cleared", Toast.LENGTH_SHORT).show()
                refresh()
            }
        )
    }

    /**
     * Turns Prism's .exe handler on or off in the package manager.
     *
     * The intent filter is declared disabled in the manifest and enabled here, so Prism only shows
     * up in "Open with" for Windows executables when the user has actually asked for that. A
     * launcher that volunteers for file types it cannot open is a nuisance to everyone who installed
     * it for the other twenty features.
     */

    private fun startPrismVpnTunnel() {
        val consent = android.net.VpnService.prepare(this)
        if (consent != null) {
            startActivity(consent)
            return
        }
        // establishTunnel = true. Without it the service saw `!tunnelRequested && !alwaysOn` and
        // stopped itself immediately, which is why the Settings "Connect" button did nothing on a
        // default install.
        com.prism.launcher.browser.PrivateDnsVpnService.start(this, establishTunnel = true)

        // The service comes up on its own thread, so rows gated on a LIVE tunnel are still reading
        // "not connected" when the caller's refresh() runs a microsecond from now. One delayed
        // re-read lets them enable themselves, instead of the user having to leave the screen and
        // come back to discover the state changed.
        if (::binding.isInitialized) {
            binding.root.postDelayed({ if (!isFinishing) refresh() }, 1500L)
        }
    }

    private fun stopPrismVpnTunnel(keepServerAlwaysOn: Boolean = false) {
        if (!keepServerAlwaysOn) PrismSettings.setVpnServerAlwaysOn(false)
        runCatching { (application as PrismApp).tunnelEngine.stop() }
        com.prism.launcher.browser.PrivateDnsVpnService.stop(this)
        refresh()
    }

    /**
     * The page-picker sensitivity slider.
     *
     * A hosted view rather than a Picker row because the useful part is seeing the value move
     * continuously: each step is a different willingness to fire, and a list of five named choices
     * would hide both the current number and the default.
     */
    private fun pagePickerSensitivityRow(): android.view.View {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(IosUi.dp(this@SettingsActivity, 20f), IosUi.dp(this@SettingsActivity, 10f),
                IosUi.dp(this@SettingsActivity, 20f), IosUi.dp(this@SettingsActivity, 10f))
        }

        val label = TextView(this).apply {
            textSize = 15f
            setTextColor(IosUi.label(this@SettingsActivity))
        }
        val description = TextView(this).apply {
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(this@SettingsActivity))
            setPadding(0, IosUi.dp(this@SettingsActivity, 2f), 0, IosUi.dp(this@SettingsActivity, 4f))
        }

        fun describe(value: Int): String = when {
            value <= 30 -> "hard to trigger by accident"
            value <= 60 -> "balanced"
            else -> "easy to trigger"
        }

        val seek = android.widget.SeekBar(this).apply {
            max = 100
            progress = PrismSettings.getPagePickerSensitivity()
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: android.widget.SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    PrismSettings.setPagePickerSensitivity(value)
                    label.text = "Swipe sensitivity — $value% · ${describe(value)}"
                }

                override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {}
            })
        }

        label.text = "Swipe sensitivity — ${seek.progress}% · ${describe(seek.progress)}"
        description.text = "Higher values make the page-picker swipe fire more easily. The " +
            "default is deliberately low so reading a page does not change it."

        wrapper.addView(label)
        wrapper.addView(description)
        wrapper.addView(seek)
        return wrapper
    }

    private fun vpnServerActionRow(): android.view.View {
        val serverRole = PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
        val serverRunning = serverRole &&
            runCatching { (application as PrismApp).tunnelEngine.isPrismServerRunning() }.getOrDefault(false)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(24, 12, 24, 12)
        }

        val startButton = android.widget.Button(this).apply {
            text = if (serverRunning) "Restart VPN server" else "Start VPN server"
            isEnabled = PrismSettings.getVpnTunnelingEnabled() &&
                PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && serverRole
            setOnClickListener {
                PrismSettings.setPrismVpnRole(PrismSettings.PRISM_ROLE_SERVER)
                PrismSettings.setVpnServerAlwaysOn(true)
                if (serverRunning) {
                    stopPrismVpnTunnel(keepServerAlwaysOn = true)
                    binding.root.postDelayed({
                        if (!isFinishing) startPrismVpnTunnel()
                    }, 500L)
                } else {
                    startPrismVpnTunnel()
                }
            }
        }

        val stopButton = android.widget.Button(this).apply {
            text = "Stop VPN server"
            isEnabled = serverRunning
            alpha = if (serverRunning) 1f else 0.4f
            setOnClickListener {
                if (serverRunning) stopPrismVpnTunnel()
            }
        }

        row.addView(startButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(stopButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // Phase 7: the battery warning for the server role.
        //
        // A VPN server is the one Prism feature that is meant to run for days, and on a headset that
        // is a battery decision rather than a background one: the compute unit has no mains unless it
        // is plugged in, and a server role that drains it leaves the room without Prism. The row is
        // therefore always shown on a headset -- before the role is switched on, not after -- so the
        // choice is made with the consequence in front of it.
        if (com.prism.launcher.platform.DeviceClass.onHeadset(this)) {
            val warning = android.widget.TextView(this).apply {
                text = "Headsets run on a battery: the server role keeps the radio and the tunnel up " +
                    "for as long as it is on. Keep the headset on the charger while serving, or the " +
                    "room loses Prism when it runs out."
                textSize = 12f
                alpha = 0.7f
                setPadding(24, 0, 24, 16)
            }
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(row)
                addView(warning)
            }
            return body
        }
        return row
    }

    private fun refresh() {
        if (::adapter.isInitialized) adapter.setItems(displayItems())
    }

    /**
     * Benchmarks every inference mode on the active model and stores the fastest.
     *
     * The test runs off the UI thread because it loads and runs the model; the dialog on top of it
     * is updated from the benchmark's progress callback. Cancelling is deliberately not offered:
     * a native decode cannot be interrupted safely mid-batch, so a "Cancel" button would either
     * lie or tear down the context under the model.
     */
    private fun autoSelectInferenceMode() {
        if (!PrismSettings.hasActiveInferenceModel()) return
        val imageOnly = PrismSettings.hasActiveLocalImageModel() &&
            !PrismSettings.hasActiveLocalModel()
        val videoOnly = PrismSettings.hasActiveLocalVideoModel() &&
            !PrismSettings.hasActiveLocalModel() && !PrismSettings.hasActiveLocalImageModel()
        val progress = com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Finding the fastest mode")
            .setMessage("Starting the smoke test…")
            .setCancelable(false)
            .create()
        progress.show()

        lifecycleScope.launch(Dispatchers.IO) {
            // AN IMAGE MODEL HAS NO TOKENS PER SECOND. When it is the active model -- or the only
            // one -- rank modes by a real 128px render instead of handing every diffusion mode the
            // text benchmark's zero and declaring that nothing completed.
            val imageResults = if (PrismSettings.hasActiveLocalImageModel()) {
                com.prism.launcher.messaging.InferenceModeBench.runImages { index, total, mode ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        progress.setMessage("Testing ${mode.label} on the image model… (${index + 1}/$total)")
                    }
                }
            } else emptyList()
            val textResults = if (imageResults.isEmpty() && PrismSettings.hasActiveLocalModel()) {
                com.prism.launcher.messaging.InferenceModeBench.run { index, total, mode ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        progress.setMessage("Testing ${mode.label}… (${index + 1}/$total)")
                    }
                }
            } else emptyList()
            // A CLIP MODEL IS MEASURED AS A WHOLE TAKE. The benchmark loads it once and renders the
            // same short clip through every mode; it cannot use the image test's frame path because
            // a clip model reads its own step budget and emits whole takes.
            val videoResults = if (
                imageResults.isEmpty() && textResults.isEmpty() &&
                PrismSettings.hasActiveLocalVideoModel()
            ) {
                com.prism.launcher.messaging.InferenceModeBench.runVideos(
                    onProgress = { index, total, mode ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            progress.setMessage("Rendering ${mode.label} on the clip model… (${index + 1}/$total)")
                        }
                    },
                    onStatus = { status ->
                        lifecycleScope.launch(Dispatchers.Main) { progress.setMessage(status) }
                    },
                )
            } else emptyList()

            val best = when {
                imageResults.isNotEmpty() -> com.prism.launcher.messaging.InferenceModeBench.bestImage(imageResults)
                videoResults.isNotEmpty() -> com.prism.launcher.messaging.InferenceModeBench.bestVideo(videoResults)
                else -> com.prism.launcher.messaging.InferenceModeBench.best(textResults)
            }
            if (best != null) PrismSettings.setInferenceMode(best.id)

            withContext(Dispatchers.Main) {
                progress.dismiss()
                val ranked = when {
                    imageResults.isNotEmpty() -> imageResults
                        .filter { it.millis > 0L }
                        .joinToString("\n") {
                            "%.1fs  —  %s (%d steps)".format(it.millis / 1000.0, it.mode.label, it.steps)
                        }
                    videoResults.isNotEmpty() -> videoResults
                        .filter { it.millis > 0L }
                        .joinToString("\n") {
                            "%.1fs  —  %s (%d frames, %d steps)".format(
                                it.millis / 1000.0, it.mode.label, it.frames, it.steps,
                            )
                        }
                    else -> textResults
                        .filter { it.tokensPerSecond > 0.0 }
                        .joinToString("\n") {
                            "%.1f tok/s  —  %s".format(it.tokensPerSecond, it.mode.label)
                        }
                }
                val message = when {
                    best == null -> when {
                        videoOnly && videoResults.isNotEmpty() ->
                            "No mode produced a video clip. The clip model may not be loaded; " +
                                "the log says why."
                        videoOnly ->
                            "The clip benchmark could not run. The active clip model is not " +
                                "available; the log says why."
                        imageOnly ->
                            "No mode produced an image. The checkpoint may not be loaded; the log says why."
                        else ->
                            "No mode produced output. The model may not be loaded; the log says why."
                    }
                    ranked.isBlank() -> "Selected ${best.label}."
                    else -> ranked
                }
                val title = when {
                    best != null -> "Selected ${best.label}"
                    else -> "No mode completed"
                }
                PrismDialogFactory.show(this@SettingsActivity, title, message)
                refresh()
            }
        }
    }
    
    /**
     * Picks a folder to auto-caption.
     *
     * OpenDocumentTree rather than a path field, because that is the only picker Android will show
     * for a directory. The tree URI it returns is not a filesystem path, so [resolveTreePath]
     * converts it -- Prism already holds All Files Access for the agentic file tools, so a real
     * java.io.File is usable once the path is known, and the caption service can then be the same
     * code on both platforms.
     */
    /** Echo Chamber's texture/model folder. A tree picker, because it is a directory. */
    private val echoAssetPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val path = resolveTreePath(uri)
        if (path == null) {
            Toast.makeText(
                this,
                "That folder cannot be addressed directly. Pick one under Internal storage.",
                Toast.LENGTH_LONG,
            ).show()
            return@registerForActivityResult
        }
        PrismSettings.setEchoChamberAssetPath(path.absolutePath)
        PrismSettings.setEchoChamberUseCustomAssets(true)
        com.prism.launcher.minigames.EchoAssets.invalidate()
        refresh()
        Toast.makeText(this, "Echo Chamber assets: ${path.name}", Toast.LENGTH_SHORT).show()
    }

    /** Zombies' optional baseline pack: maps, meshes, 1024² textures and sounds. */
    private val zombiesAssetPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        val path = resolveTreePath(uri)
        if (path == null) {
            Toast.makeText(
                this,
                "That folder cannot be addressed directly. Pick one under Internal storage.",
                Toast.LENGTH_LONG,
            ).show()
            return@registerForActivityResult
        }
        PrismSettings.setZombiesAssetPath(path.absolutePath)
        PrismSettings.setZombiesUseCustomAssets(true)
        com.prism.launcher.minigames.ZombiesAssets.invalidate()
        refresh()
        Toast.makeText(this, "Zombies assets: ${path.name}", Toast.LENGTH_SHORT).show()
    }

    /**
     * A folder holding a ModelCraft game export. Two files means the SAF's single-file picker is the
     * wrong shape; a tree picker is the only Android picker that names a directory.
     */
    private val gameModelFolderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri ?: return@registerForActivityResult
            val path = resolveTreePath(uri)
            if (path == null) {
                Toast.makeText(
                    this,
                    "That folder cannot be addressed directly. Pick one under Internal storage.",
                    Toast.LENGTH_LONG,
                ).show()
                return@registerForActivityResult
            }
            val choice = com.prism.launcher.assetcraft.AssetCraft.importGameFolder(path)
            refresh()
            Toast.makeText(
                this,
                if (choice != null) "Game model ready: ${choice.name}"
                else "No game_model.json and weights found in ${path.name}",
                Toast.LENGTH_LONG,
            ).show()
        }

    /** Picks which mesh generator GameCraft and AssetCraft use. */
    private fun pickActiveGameModel() {
        val choices = com.prism.launcher.assetcraft.AssetCraft.gameChoices()
        if (choices.isEmpty()) {
            Toast.makeText(
                this,
                "No game generator yet. Train one in ModelCraft, or import a game folder above.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val activeId = com.prism.launcher.assetcraft.AssetCraft.activeGameId()
        val labels = choices.map { choice ->
            (if (choice.id == activeId) "✓ " else "") + choice.name + "\n" + choice.detail
        }.toTypedArray()
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Mesh generator model")
            .setItems(labels) { _, which ->
                com.prism.launcher.assetcraft.AssetCraft.setActiveGame(choices.getOrNull(which))
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val captionDirPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val path = resolveTreePath(uri)
            if (path == null) {
                Toast.makeText(
                    this,
                    "That folder is on storage Prism can't address directly (SD card or a cloud provider). " +
                        "Pick one on internal storage.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                startCaptionPreview(path)
            }
        }
    }

    /**
     * Picks a keyboard background.
     *
     * OpenDocument rather than GetContent, because the keyboard reads this URI again every time it
     * is shown — possibly weeks later, from a different process. GetContent hands out a grant that
     * dies with the activity; only OpenDocument's can be persisted.
     */
    private val writerBackgroundPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri ?: return@registerForActivityResult
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            PrismSettings.addWriterBackground(uri.toString())
            writerBackgroundGrid?.refresh()
            refresh()
        }

    /** Held so the picker callback and the settings list share one instance, with its own state. */
    private var writerBackgroundGrid: com.prism.launcher.writer.WriterBackgroundGrid? = null

    private val fontPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            copyFontToInternal(uri)
        }
    }

    private val modelPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val fileName = getFileNameFromUri(uri)
            val progressDialog = com.prism.launcher.messaging.ModelLoadProgressDialog(this)
            progressDialog.show()
            com.prism.launcher.messaging.ModelDownloadManager.copyUriToInternal(
                this, uri, fileName, isPickingImageModel, modelType = pendingImportType,
                onProgress = { copied, total ->
                    if (total > 0) {
                        val pct = ((copied * 100) / total).toInt()
                        progressDialog.update("Copying $fileName… %.1f/%.1f MB".format(
                            copied / (1024.0 * 1024.0), total / (1024.0 * 1024.0)
                        ), pct)
                    } else {
                        progressDialog.update("Copying $fileName…")
                    }
                },
                onStage = { stage -> progressDialog.update(stage) }
            ) { success, error ->
                progressDialog.dismiss()
                if (success) {
                    refresh()
                    // A LittleBit checkpoint is not a runnable model on its own: it is one set of
                    // factors for a base model. Importing it through the text-model picker is what
                    // makes it usable, so the next step is choosing the base to graft it onto.
                    val imported = java.io.File(
                        com.prism.launcher.messaging.ModelRegistry.directory(), fileName
                    )
                    if (com.prism.launcher.quant.PrismQuantizer.isLittleBitCheckpoint(imported)) {
                        offerLittleBitCheckpointImport(imported)
                    }
                } else {
                    Toast.makeText(this, "Import failed: $error Please try again.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    
    private var isPickingImageModel = false

    /**
     * The picker for a safetensors video pipeline, which is a directory.
     *
     * THE TREE IS REFERENCED, NOT COPIED. A clip pipeline is several gigabytes of shards that already
     * live on this device; copying them into the app's private storage would double the disk cost of
     * every import and take minutes on a phone. The path is registered instead, and the model is opened
     * from where the user keeps it -- the same way a ModelCraft artifact is.
     */
    private val videoBundlePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) importVideoBundle(uri)
        }

    private fun importVideoBundle(uri: Uri) {
        val folder = runCatching {
            val raw = uri.path ?: return@runCatching null
            val relative = raw.substringAfter("tree/", "")
            val volume = relative.substringBefore(':', "")
            val rest = relative.substringAfter(':', "")
            when {
                volume.isEmpty() || rest.isEmpty() -> java.io.File(raw)
                volume == "primary" -> java.io.File("/storage/emulated/0", rest)
                else -> java.io.File("/storage/$volume", rest)
            }
        }.getOrNull()
        if (folder == null || !folder.isDirectory) {
            Toast.makeText(
                this,
                "That folder could not be read. Move the pipeline into shared storage and pick it again.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val model = PrismSettings.ImportedModel(
            path = folder.absolutePath,
            displayName = folder.name,
            type = PrismSettings.MODEL_TYPE_VIDEO,
        )
        PrismSettings.addImportedModel(model)
        // A model the user just chose is the one they mean to use; requiring a second trip to the
        // Models page to activate it would look like the import did nothing.
        PrismSettings.setLocalVideoModelPath(model.path)
        refresh()
        Toast.makeText(this, "${folder.name} added as a video model", Toast.LENGTH_SHORT).show()
    }

    // Starts from what earlier scans found -- on any page -- so leaving Settings and coming back
    // does not mean scanning again before the picker has anything in it.
    private var ollamaScanResults: List<com.prism.launcher.messaging.OllamaDiscoveryService.OllamaServer> =
        com.prism.launcher.messaging.OllamaDiscoveryService.cached()
    private var ollamaScanning = false
    private var manualOllamaHost = ""
    private var manualOllamaProbe: kotlinx.coroutines.Job? = null

    private fun rescanOllama() {
        ollamaScanning = true
        refresh()
        lifecycleScope.launch(Dispatchers.IO) {
            val report = com.prism.launcher.messaging.OllamaDiscoveryService.scanReport()
            withContext(Dispatchers.Main) {
                ollamaScanResults = report.servers.ifEmpty { ollamaScanResults }
                ollamaScanning = false
                // With nothing chosen yet, the first model found becomes the active text model --
                // the picker used to SHOW it selected without ever selecting it.
                com.prism.launcher.messaging.OllamaDiscoveryService.ensureDefault(ollamaScanResults)
                refresh()
                // NAMING THE SWEPT NETWORKS IS THE DIAGNOSIS. "Not found" on its own reads as a bug;
                // "nothing on 192.168.1.0/24" points at the two real causes, a server bound to its
                // own loopback or a firewall refusing the port.
                val models = report.servers.sumOf { it.models.size }
                Toast.makeText(
                    this@SettingsActivity,
                    if (report.servers.isEmpty())
                        "Nothing answered on " + report.sweptLabel() +
                            ". For a server on another machine, start it with OLLAMA_HOST=0.0.0.0 " +
                            "and allow port 11434, or type its address above."
                    else
                        "$models model" + (if (models == 1) "" else "s") + " on " +
                            report.servers.size + " server" + (if (report.servers.size == 1) "" else "s"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /**
     * Probes an address the sweep cannot reach -- another VLAN, a router that drops broadcast, or a
     * machine whose address the user already knows.
     *
     * DEBOUNCED, because a text field reports every keystroke and this opens a socket each time.
     */
    private fun probeManualOllama(raw: String) {
        manualOllamaHost = raw
        manualOllamaProbe?.cancel()
        val target = com.prism.launcher.messaging.OllamaDiscoveryService.parseAddress(raw) ?: return
        manualOllamaProbe = lifecycleScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(600)
            val server = com.prism.launcher.messaging.OllamaDiscoveryService.probeHost(target.first, target.second)
            withContext(Dispatchers.Main) {
                if (server == null) {
                    Toast.makeText(
                        this@SettingsActivity,
                        "Nothing answered at " + target.first + ":" + target.second,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@withContext
                }
                ollamaScanResults = (ollamaScanResults + server).distinctBy { it.host + ":" + it.port }
                server.models.firstOrNull()?.let { model ->
                    com.prism.launcher.messaging.OllamaDiscoveryService.activate(
                        server.host, server.port, model
                    )
                }
                refresh()
                Toast.makeText(
                    this@SettingsActivity,
                    server.models.size.toString() + " model" +
                        (if (server.models.size == 1) "" else "s") + " on " + server.host,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun copyFontToInternal(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val file = java.io.File(filesDir, "custom_font.ttf")
                    file.outputStream().use { output ->
                        input.copyTo(output)
                    }
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        PrismSettings.setCustomFontPath(file.absolutePath)
                        refresh()
                        Toast.makeText(this@SettingsActivity, "Custom Font Applied", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private val isoPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) copyIsoToInternal(uri)
    }

    // Nora's backup/import pickers moved to NoraSettingsActivity along with the rest of her
    // options; an ActivityResultLauncher has to be registered by the screen that uses it.

    /**
     * QEMU is a native process and can't resolve content:// URIs — it needs a real path on disk.
     * Mirrors [copyFontToInternal]: copy the picked ISO into internal storage once, then store
     * that absolute path, instead of persisting the content:// URI string directly (which is what
     * made "loading an ISO" silently do nothing — VmController was handing QEMU a URI it could
     * never open).
     */
    private fun copyIsoToInternal(uri: Uri) {
        Toast.makeText(this, "Importing ISO…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val displayName = getFileNameFromUri(uri).ifBlank { "custom.iso" }
                val destDir = java.io.File(filesDir, "prism_os").apply { mkdirs() }
                val file = java.io.File(destDir, displayName)
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                } ?: throw java.io.IOException("Could not open the selected ISO")

                withContext(Dispatchers.Main) {
                    PrismSettings.setCustomIsoPath(file.absolutePath)
                    refresh()
                    Toast.makeText(this@SettingsActivity, "ISO imported", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, "Failed to import ISO: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val vpnProfilePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val contents = stream.reader().readText()
                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                            PrismSettings.setExternalVpnProfile(contents)
                            refresh()
                            Toast.makeText(this@SettingsActivity, "External VPN Profile Loaded", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        Toast.makeText(this@SettingsActivity, "Failed to load profile", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    /**
     * CakeChat's entry point, which does something different depending on what is on disk.
     *
     * ABSENT downloads the repository. Anything else opens the trainer -- including TRAINED, since
     * retraining on a new corpus is the only thing left to do with it. There is deliberately no
     * "download weights" branch: the upstream bucket that served them died with the project, so a
     * fresh install genuinely has nothing to answer with until it has been trained.
     */
    private fun openCakeChat() {
        val install = com.prism.launcher.cakechat.CakeChatInstall
        if (install.state(this) != com.prism.launcher.cakechat.CakeChatInstall.State.ABSENT) {
            startActivity(
                android.content.Intent(
                    this, com.prism.launcher.cakechat.CakeChatTrainingActivity::class.java
                )
            )
            return
        }

        android.widget.Toast.makeText(
            this, "Downloading CakeChat from GitHub…", android.widget.Toast.LENGTH_SHORT
        ).show()
        Thread({
            val ok = install.install(applicationContext)
            runOnUiThread {
                android.widget.Toast.makeText(
                    this,
                    if (ok) "CakeChat installed. Open it again to train."
                    else "CakeChat download failed — see diagnostics.",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                refresh()
            }
        }, "cakechat-install").start()
    }

    private fun downloadModel(name: String, url: String, isImageModel: Boolean = false) {
        com.prism.launcher.messaging.ModelDownloadManager.download(this, name, url, isImageModel)
        refresh()
    }

    private fun getFileNameFromUri(uri: Uri): String {
        var name = ""
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            name = cursor.getString(nameIndex)
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        
        if (name.isEmpty()) {
            name = uri.path?.substringAfterLast('/') ?: "external_model.task"
        }
        
        // A sensible default extension per kind. A diffusion bundle is .task, a speech or score
        // model is usually ONNX, and a language model is GGUF; appending .task to an audio model
        // made the import look like a vision bundle even when its bytes were fine.
        if (!name.contains(".")) {
            name += when (pendingImportType) {
                PrismSettings.MODEL_TYPE_IMAGE -> ".task"
                PrismSettings.MODEL_TYPE_AUDIO,
                PrismSettings.MODEL_TYPE_AUDIO_GEN,
                PrismSettings.MODEL_TYPE_INTERPOLATION -> ".onnx"
                else -> ".gguf"
            }
        }
        
        return name
    }


    /**
     * Asks what kind of model is being imported, then opens the picker.
     *
     * Three kinds now, and a two-button dialog cannot ask a three-way question, so this is a list
     * rather than positive/negative. The order is the order they were added, which is also roughly
     * how often each is used.
     */
    /** Opens the picker for one kind directly, for the dedicated import rows. */
    /**
     * Applies an imported LittleBit / LittleBit-2 checkpoint to a base GGUF.
     *
     * The reference checkpoint holds only the four factors per projection. The tokenizer, norms,
     * embeddings and LM head come from a GGUF of the SAME base model, which is why this asks which
     * one rather than picking silently: a checkpoint applied to the wrong base produces a file that
     * loads and answers nonsense, and nothing in the checkpoint names its base.
     *
     * The checkpoint was registered as a text model by the ordinary import. It is removed once it
     * has been applied (and on cancel), because it cannot be loaded on its own and leaving it in the
     * list offers the user a model that can only fail.
     */
    /** The checkpoint folder picker, for sharded checkpoints (a file picker sees one shard). */
    private val littleBitCheckpointPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            val folder = resolveTreePath(uri)
            if (folder == null || !folder.isDirectory) {
                Toast.makeText(
                    this,
                    "That folder cannot be addressed directly. Pick one under Internal storage.",
                    Toast.LENGTH_LONG,
                ).show()
                return@registerForActivityResult
            }
            // The folder is read as a REPOSITORY, not as a bag of files: its index names every shard the
            // checkpoint consists of (229 of them for the published Qwen3.8 LittleBit files), so an
            // unfinished download is reported as "171 of 229 shards" here instead of failing inside the
            // native reader after several minutes.
            val repo = com.prism.launcher.quant.LittleBitCheckpoint.scan(folder)
            if (repo == null) {
                Toast.makeText(
                    this,
                    "No .safetensors checkpoint in ${folder.name}.",
                    Toast.LENGTH_LONG,
                ).show()
                return@registerForActivityResult
            }
            repo.problem()?.let { problem ->
                Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            applyLittleBitCheckpoint(repo.shards.map { it.file }, removeFromRegistry = null)
        }

    private fun offerLittleBitCheckpointImport(checkpoint: java.io.File) {
        applyLittleBitCheckpoint(listOf(checkpoint), removeFromRegistry = checkpoint)
    }

    /**
     * Asks which base the checkpoint belongs to, then applies every shard.
     *
     * `removeFromRegistry` is the copy that came through the ordinary model picker: it was
     * registered as a text model before anyone knew what it was, and a checkpoint that cannot be
     * loaded on its own must not stay in the list. A folder import has no such row.
     */
    private fun applyLittleBitCheckpoint(
        checkpoints: List<java.io.File>,
        removeFromRegistry: java.io.File?,
    ) {
        val folder = checkpoints.firstOrNull()?.parentFile
        val repo = folder?.let { com.prism.launcher.quant.LittleBitCheckpoint.scan(it) }
        // A SHARDED CHECKPOINT IS APPLIED AS A WHOLE OR NOT AT ALL. One shard holds a few dozen of the
        // factors; applying it alone leaves every other projection at the base model's precision, and the
        // result looks like a working LittleBit model while being almost entirely the parent. `problem()`
        // also names the shards that are still downloading.
        val shards = if (repo != null && repo.expected.size > checkpoints.size) {
            repo.problem()?.let { problem ->
                Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
                return
            }
            repo.shards.map { it.file }
        } else {
            checkpoints
        }
        val checkpoint = shards.first()
        val bases = PrismSettings.getImportedModels()
            .filter { model ->
                model.type == PrismSettings.MODEL_TYPE_TEXT &&
                    model.path.endsWith(".gguf", ignoreCase = true) &&
                    java.io.File(model.path).isFile &&
                    !model.path.equals(checkpoint.absolutePath, ignoreCase = true)
            }
            .distinctBy { it.path }

        if (bases.isEmpty()) {
            removeFromRegistry?.let { PrismSettings.removeImportedModel(it.absolutePath) }
            Toast.makeText(
                this,
                "A LittleBit checkpoint needs a GGUF of the same base model. Import the base first, " +
                    "then import the checkpoint again.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        val labels = bases.map { model ->
            model.displayName + "\n" + java.io.File(model.path).name
        }.toTypedArray()

        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Base model for ${repo?.describe() ?: checkpoint.name}")
            .setItems(labels) { _, which ->
                val base = java.io.File(bases[which].path)
                val destination = java.io.File(
                    base.parentFile ?: filesDir,
                    base.nameWithoutExtension + "-LittleBit.gguf",
                )
                Toast.makeText(this, "Applying the checkpoint to ${base.name}…", Toast.LENGTH_LONG).show()
                lifecycleScope.launch(Dispatchers.IO) {
                    val problem = com.prism.launcher.quant.PrismQuantizer.importLittleBit(
                        base, shards, destination
                    )
                    withContext(Dispatchers.Main) {
                        if (problem == null) {
                            removeFromRegistry?.let { PrismSettings.removeImportedModel(it.absolutePath) }
                            PrismSettings.removeImportedModel(destination.absolutePath)
                            PrismSettings.addImportedModel(
                                PrismSettings.ImportedModel(
                                    path = destination.absolutePath,
                                    displayName = destination.nameWithoutExtension + " (LittleBit)",
                                    type = PrismSettings.MODEL_TYPE_TEXT,
                                )
                            )
                            Toast.makeText(
                                this@SettingsActivity,
                                "${destination.name} added to your models",
                                Toast.LENGTH_LONG,
                            ).show()
                        } else {
                            Toast.makeText(this@SettingsActivity, problem, Toast.LENGTH_LONG).show()
                        }
                        refresh()
                    }
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                removeFromRegistry?.let { PrismSettings.removeImportedModel(it.absolutePath) }
                refresh()
            }
            .show()
    }

    private fun pickLocalModelOfType(type: String) {
        pendingImportType = type
        isPickingImageModel = type == PrismSettings.MODEL_TYPE_IMAGE
        modelPicker.launch("*/*")
    }

    private fun pickLocalModel() {
        val kinds = listOf(
            Triple("Text AI", "A language model — .task, .gguf or .bin", PrismSettings.MODEL_TYPE_TEXT),
            Triple("Image Gen", "A diffusion model for generating pictures", PrismSettings.MODEL_TYPE_IMAGE),
            Triple(
                "Audio",
                "A text-to-speech model — " +
                    com.prism.launcher.speech.ImportedAudioEngine.ACCEPTED_EXTENSIONS
                        .joinToString(", ") { ".$it" },
                PrismSettings.MODEL_TYPE_AUDIO,
            ),
            Triple(
                "Audio Generation",
                "Ambience and music for VideoCraft — ONNX preferred",
                PrismSettings.MODEL_TYPE_AUDIO_GEN,
            ),
            Triple(
                "Frame Interpolation",
                "Start/end frame model for VideoCraft — ONNX preferred",
                PrismSettings.MODEL_TYPE_INTERPOLATION,
            ),
        )

        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Model Type")
            .setItems(kinds.map { it.first }.toTypedArray()) { _, which ->
                pendingImportType = kinds[which].third
                isPickingImageModel = pendingImportType == PrismSettings.MODEL_TYPE_IMAGE
                modelPicker.launch("*/*")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * The Speech Model row: every speech model on this device, and a way to add one.
     *
     * THIS USED TO OPEN THE GENERIC IMPORT DIALOG -- "Text AI, Image Gen, Audio..." -- which never
     * showed the speech models already installed, so a model imported once could only be chosen
     * again by importing the same file a second time. Kokoro is listed first because it is what
     * Prism speaks with when nothing else is chosen; choosing it is what "remove the imported model"
     * used to be. The current choice is checked.
     */
    /** One line under a speech engine's row: whether it is in use, installed, or what it needs. */
    private fun speechEngineSummary(engine: com.prism.launcher.speech.engines.SpeechEngineCatalog.Engine): String {
        val store = com.prism.launcher.speech.engines.SpeechEngineStore
        val installed = store.installedVariant(engine)
        return when {
            store.active().id == engine.id -> "In use as Prism's voice · ${installed?.label ?: "through the mesh"}"
            installed != null && engine.runnable -> "Installed · ${installed.label}"
            installed != null -> "Downloaded · ${installed.label} · needs a runtime this build lacks"
            !engine.runnable -> engine.tagline + " (download only in this build)"
            else -> engine.tagline
        }
    }

    private fun showSpeechModelPicker() {
        runCatching { com.prism.launcher.messaging.ModelRegistry.reconcile() }
        val models = PrismSettings.getImportedModels()
            .filter { it.type == PrismSettings.MODEL_TYPE_AUDIO }
            .sortedByDescending { it.importedAt }
        val current = PrismSettings.getLocalAudioModelPath()
        val kokoroInstalled = runCatching {
            com.prism.launcher.speech.KokoroInstall.isModelInstalled()
        }.getOrDefault(false)

        val labels = buildList {
            add("Kokoro-82M — built in" + if (kokoroInstalled) "" else " (not downloaded yet)")
            models.forEach { model ->
                val format = when (com.prism.launcher.speech.ImportedAudioEngine.formatOf(model.path)) {
                    com.prism.launcher.speech.ImportedAudioEngine.Format.KOKORO_ONNX -> "ONNX"
                    com.prism.launcher.speech.ImportedAudioEngine.Format.PRISM_TTS -> "ModelCraft"
                    com.prism.launcher.speech.ImportedAudioEngine.Format.GGUF -> "GGUF, not runnable yet"
                    com.prism.launcher.speech.ImportedAudioEngine.Format.TFLITE -> "TFLite, not runnable yet"
                    com.prism.launcher.speech.ImportedAudioEngine.Format.TORCH -> "PyTorch, export to ONNX"
                    com.prism.launcher.speech.ImportedAudioEngine.Format.UNKNOWN -> "unrecognised"
                }
                add("${model.displayName.ifBlank { java.io.File(model.path).name }} — $format")
            }
            add("Import a speech model…")
        }
        val checked = when {
            current.isEmpty() -> 0
            else -> models.indexOfFirst { it.path == current }.let { if (it >= 0) it + 1 else -1 }
        }

        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Speech model")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                when {
                    which == 0 -> {
                        PrismSettings.setLocalAudioModelPath("")
                        com.prism.launcher.speech.PrismSpeaker.invalidate()
                        refresh()
                        if (!kokoroInstalled) {
                            // Chosen but not downloaded: the Kokoro screen is where the download is.
                            startActivity(android.content.Intent(
                                this, com.prism.launcher.speech.KokoroSettingsActivity::class.java,
                            ))
                        }
                    }
                    which <= models.size -> {
                        PrismSettings.setLocalAudioModelPath(models[which - 1].path)
                        com.prism.launcher.speech.PrismSpeaker.invalidate()
                        refresh()
                    }
                    // Straight to a speech import: the user already said what kind of model this is.
                    else -> pickLocalModelOfType(PrismSettings.MODEL_TYPE_AUDIO)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Which tone an MP3 being imported is for: mesh or not, ringtone or call tone. */
    private var ringtoneImportForMesh = false
    private var ringtoneImportCallTone = false

    /** MP3s only: that is what the import offers, and it keeps the picker's list to ringtone files. */
    private val ringtoneImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val mesh = ringtoneImportForMesh
        val callTone = ringtoneImportCallTone
        if (uri == null) {
            showRingtonePicker(mesh, callTone)
            return@registerForActivityResult
        }
        Thread({
            val path = com.prism.launcher.calls.RingtonePicker.importFrom(this, uri)
            runOnUiThread {
                if (path == null) {
                    android.widget.Toast.makeText(this, "That file could not be played.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    // Imported AND chosen: picking a file to ring with is choosing it.
                    storeTone(mesh, callTone, path)
                    refresh()
                }
                showRingtonePicker(mesh, callTone)
            }
        }, "prism-ringtone-import").apply { isDaemon = true; start() }
    }

    private fun storeTone(mesh: Boolean, callTone: Boolean, value: String) = when {
        callTone && mesh -> PrismSettings.setMeshCallTone(value)
        callTone -> PrismSettings.setCallTone(value)
        mesh -> PrismSettings.setMeshRingtone(value)
        else -> PrismSettings.setCallRingtone(value)
    }

    /**
     * The tone list for phone calls ([mesh] false; also meshnet calls unless they have their own) or
     * for meshnet voice and video calls. [callTone] picks the tone heard while placing a call
     * rather than the ringtone; the list and the import are the same.
     */
    private fun showRingtonePicker(mesh: Boolean, callTone: Boolean = false) {
        val separate = PrismSettings.getSeparateMeshRingtone()
        val noun = if (callTone) "Call tone" else "Ringtone"
        com.prism.launcher.calls.RingtonePicker.show(
            this,
            title = when {
                mesh -> "$noun for meshnet calls"
                separate -> "$noun for phone calls"
                else -> noun
            },
            current = when {
                callTone && mesh -> PrismSettings.getMeshCallTone()
                callTone -> PrismSettings.getCallTone()
                mesh -> PrismSettings.getMeshRingtone()
                else -> PrismSettings.getCallRingtone()
            },
            onChosen = { value ->
                storeTone(mesh, callTone, value)
                refresh()
            },
            onImport = {
                ringtoneImportForMesh = mesh
                ringtoneImportCallTone = callTone
                ringtoneImport.launch(arrayOf("audio/mpeg", "audio/mp3"))
            },
            callTone = callTone,
        )
    }

    /** Which of the three kinds the open picker is importing. See [pickLocalModel]. */
    private var pendingImportType: String = PrismSettings.MODEL_TYPE_TEXT

    /**
     * Whether Prism Writer is live where the user can actually type.
     *
     * On a phone that is the system IME and nothing else. On a headset it is the Writer panel in
     * the room -- the same keyboard, raised over the page being typed on, because no system IME can
     * appear there -- so the switch reads that flag and nothing else.
     */
    private fun writerEnabled(): Boolean =
        if (com.prism.launcher.writer.WriterIme.onHeadset(this)) com.prism.launcher.PrismSettings.getWriterBubble()
        else com.prism.launcher.writer.WriterIme.isActive(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Setup Toolbar
        setSupportActionBar(binding.settingsToolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowTitleEnabled(false) // Use custom TextView
        binding.settingsToolbar.setNavigationOnClickListener { finish() }

        // Setup Theme Toggle
        //
        // THE MODE IS READ ON EVERY TAP, not captured once. It used to be read into a local before
        // the listener was built, so the closure kept the value the screen was created with and
        // every tap computed its target from that stale copy -- which is why switching the theme
        // took several presses before anything happened.
        //
        // The switch is also left to AppCompat now. Changing the default night mode already
        // recreates every started activity; the old code ALSO did finish() + startActivity() on top
        // of that, so two recreations raced and whichever lost re-read the setting at the wrong
        // moment.
        fun paintThemeToggle() {
            binding.themeToggle.setImageResource(
                if (PrismSettings.getThemeMode() == PrismSettings.THEME_LIGHT)
                    R.drawable.ic_theme_moon
                else
                    R.drawable.ic_theme_sun
            )
        }
        paintThemeToggle()
        binding.themeToggle.setOnClickListener {
            val nextMode =
                if (PrismSettings.getThemeMode() == PrismSettings.THEME_LIGHT)
                    PrismSettings.THEME_DARK
                else
                    PrismSettings.THEME_LIGHT
            PrismSettings.setThemeMode(nextMode)
            paintThemeToggle()
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                if (nextMode == PrismSettings.THEME_LIGHT)
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                else
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            )
            // The visible screen is the one the user is watching change. `uiMode` is declared in
            // the manifest, so AppCompat is not obliged to recreate it; this makes the labels and
            // rows switch on the same tap instead of after a trip through the back stack.
            refreshAppearanceNow()
        }

        // Root screen or one group's screen — same activity either way, so every
        // ActivityResultLauncher and helper stays exactly where it was.
        activeGroup = intent.getStringExtra(EXTRA_GROUP)
        binding.settingsTitle.text = activeGroup ?: "Settings"

        // Search on the root only; inside a group the list is already short. A query handed in by
        // the launcher's search box counts as searching, so the field is shown for it too.
        val handoffQuery = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        binding.settingsSearch.visibility =
            if (activeGroup == null || handoffQuery.isNotBlank()) View.VISIBLE else View.GONE
        binding.settingsSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                searchQuery = s?.toString().orEmpty()
                refresh()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        // Setup RecyclerView
        adapter = SettingsAdapter(displayItems(), this::onItemClick)
        binding.settingsList.layoutManager = LinearLayoutManager(this)
        binding.settingsList.adapter = adapter
        if (activeGroup == "Battery" || activeGroup == "Mods") {
            binding.settingsList.visibility = View.GONE
            (binding.settingsList.parent as ViewGroup).addView(
                if (activeGroup == "Mods") ModPanel(this) else com.prism.launcher.power.BatteryPanel(this), -1, -1)
        }

        // A result from the launcher's search box arrives as a group plus the section it named.
        // Scrolled after layout, because a position can only be scrolled to once the list exists.
        val handoffHeader = intent.getStringExtra(EXTRA_HEADER)
        if (handoffHeader != null) {
            binding.settingsList.post { scrollToHeader(handoffHeader) }
        }
        if (handoffQuery.isNotBlank()) {
            binding.settingsSearch.setText(handoffQuery)
            binding.settingsSearch.setSelection(handoffQuery.length)
        }
    }

    /** Scrolls the current list to the section titled [header], if it is on screen. */
    private fun scrollToHeader(header: String) {
        val index = displayItems().indexOfFirst { it is SettingItem.Header && it.title == header }
        if (index >= 0) binding.settingsList.scrollToPosition(index)
    }

    /**
     * Back inside Settings.
     *
     * OVERRIDES A DEPRECATED MEMBER. The replacement is OnBackPressedDispatcher, and adopting it is not
     * a local change: the dispatcher and this override cannot both be authoritative, so every screen
     * that handles back has to move at once or two mechanisms fight over the same gesture.
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        // Backing out of a search returns to the group list rather than leaving Settings,
        // which is what a search field inside a screen is expected to do.
        if (searchQuery.isNotEmpty()) {
            binding.settingsSearch.setText("")
            binding.settingsSearch.clearFocus()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        // Cloud model profiles (and which one is active) can change in CloudModelsActivity,
        // or on the Models desktop page, while this screen sits in the background -- refresh
        // so the "Manage Cloud Models" subtitle and AI Engine mode stay accurate on return.
        if (::adapter.isInitialized) refresh()
    }

    private fun getLocalIpAddress(): String {
        return MeshUtils.getLocalMeshIp()
    }

    /**
     * The flow chooser.
     *
     * A RADIO GROUP RATHER THAN A DROPDOWN, because the request calls for one and because the
     * set is short enough to show at once: three built-ins plus however many the user wrote. The
     * radio buttons are rebuilt by [refresh], so a flow created in the editor appears here on the
     * way back without restarting Settings.
     */
    private fun mouseFlowChooser(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val h = (16 * resources.displayMetrics.density).toInt()
            val v = (12 * resources.displayMetrics.density).toInt()
            setPadding(h, v, h, v)
        }
        column.addView(TextView(this).apply {
            text = "Color flow"
            textSize = 16f
            setTextColor(IosUi.label(this@SettingsActivity))
        })
        column.addView(TextView(this).apply {
            text = "How the palette moves: liquid, pop, lava-lamp bubbles or a flow you scripted"
            textSize = 12f
            setTextColor(IosUi.secondaryLabel(this@SettingsActivity))
            setPadding(0, (3 * resources.displayMetrics.density).toInt(), 0, 0)
        })

        val group = android.widget.RadioGroup(this).apply {
            orientation = android.widget.RadioGroup.VERTICAL
            setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        val selected = MouseGlow.selectedFlow().id
        MouseGlow.flows().forEach { flow ->
            group.addView(android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                text = flow.name
                textSize = 14f
                setTextColor(IosUi.label(this@SettingsActivity))
                buttonTintList = android.content.res.ColorStateList.valueOf(IosUi.accent(this@SettingsActivity))
                isChecked = flow.id == selected
                setOnClickListener {
                    MouseGlow.selectFlow(flow.id)
                }
            })
        }
        column.addView(group)
        return column
    }

    private fun buildItems(): List<SettingItem> {
        // MINIMUM_INTERVAL_HOURS is the floor the scanner enforces, so the shortest option here
        // matches it rather than offering something it would silently clamp.
        val scannerIntervals = listOf(
            ModelListingScanner.MINIMUM_INTERVAL_HOURS, 2, 4, 6, 12, 24
        ).distinct()

        // THE MAIL SETTINGS ARE READ AND WRITTEN THROUGH THESE TWO, so every row below saves the
        // whole config rather than a field of it. EmailConfig is immutable and EmailSettings stores
        // it as one object: editing a field through a setter per-field would let two screens write
        // stale copies over each other.
        fun mailConfig() = runCatching { com.prism.launcher.email.EmailSettings.load() }
            .getOrElse { com.prism.launcher.email.EmailConfig() }
        fun editMail(block: (com.prism.launcher.email.EmailConfig) -> com.prism.launcher.email.EmailConfig) {
            val next = block(mailConfig())
            next.save()
            if (next.enabled) {
                Thread {
                    val error = com.prism.launcher.email.EmailServer.start(next)
                    // NO TOAST. A mail server's start result is a diagnostic, not a passing
                    // message: it names a port that could not bind or a certificate that could not
                    // be made, and the user needs to be able to read it again after the toast has
                    // gone. It is in System Diagnostics with the rest of the email stack.
                    if (error.isNotBlank()) {
                        PrismLogger.logWarning("PrismMail", "Email server: $error")
                    }
                }.start()
            } else {
                com.prism.launcher.email.EmailServer.stop()
            }
            refresh()
        }

        return listOf(
            SettingItem.Header("Themes"),
            SettingItem.Nav(
                "Themes",
                "Browse, create, edit, back up and import interfaces",
                { startActivity(com.prism.launcher.theme.ThemesActivity.intent(this)) },
            ),
            SettingItem.Nav(
                "System UI",
                "Preview and arm this theme's shade, quick controls and volume HUD",
                { startActivity(Intent(this, com.prism.launcher.systemui.SystemUiSetupActivity::class.java)) },
            ),

            SettingItem.Header("Mods"),
            SettingItem.Nav("Mods", "Enable or disable installed Prism mods", {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_GROUP, "Mods"))
            }),
            SettingItem.Header("Battery"),
            SettingItem.Nav("Battery", "Charge history, capacity and power saving", {
                startActivity(Intent(this, SettingsActivity::class.java).putExtra(EXTRA_GROUP, "Battery"))
            }),
            SettingItem.Header("Launcher"),
            SettingItem.Picker(
                "Default page",
                "Which page shows when Prism opens",
                listOf("Left (Browser)", "Center (Desktop)", "Right (App drawer)"),
                PrismSettings.getDefaultPage(),
                { PrismSettings.setDefaultPage(it) }
            ),

            SettingItem.Header("Launcher Aesthetic"),
            SettingItem.Picker(
                "Icon Pack",
                "Choose the appearance of app icons",
                listOf("System Default") + IconPackEngine.getAvailableIconPacks(this).map { it.first },
                run {
                    val currentPkg = PrismSettings.getIconPackPackage()
                    val packs = IconPackEngine.getAvailableIconPacks(this)
                    val idx = packs.indexOfFirst { it.second == currentPkg }
                    if (idx == -1) 0 else idx + 1
                },
                { idx ->
                    if (idx == 0) {
                        PrismSettings.setIconPackPackage("")
                    } else {
                        val packs = IconPackEngine.getAvailableIconPacks(this)
                        PrismSettings.setIconPackPackage(packs[idx - 1].second)
                    }
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Show drawer labels",
                "Display app names below icons in the drawer",
                PrismSettings.getShowDrawerLabels(),
                { PrismSettings.setShowDrawerLabels(it) }
            ),
            SettingItem.Picker(
                "Glow Accent",
                "Choose the glow color for borders and navigation",
                listOf("Cyan", "Magenta", "Lime", "Gold", "Electric Blue"),
                when (PrismSettings.getGlowColor()) {
                    android.graphics.Color.parseColor("#FFFF00FF") -> 1
                    android.graphics.Color.parseColor("#FF00FF00") -> 2
                    android.graphics.Color.parseColor("#FFFFD700") -> 3
                    android.graphics.Color.parseColor("#FF2222FF") -> 4
                    else -> 0
                },
                { idx ->
                    val color = when (idx) {
                        1 -> "#FFFF00FF" // Magenta
                        2 -> "#FF00FF00" // Lime
                        3 -> "#FFFFD700" // Gold
                        4 -> "#FF2222FF" // Electric Blue
                        else -> "#FF7C9EFF" // Cyan
                    }
                    PrismSettings.setGlowColor(android.graphics.Color.parseColor(color))
                    refresh() // Refresh to update neon borders if needed
                }
            ),

            SettingItem.Header("Email"),
            SettingItem.Toggle(
                "Email server",
                "Serve inbound mail, submission and IMAP from this device",
                mailConfig().enabled,
                { on -> editMail { it.copy(enabled = on) } }
            ),
            SettingItem.Nav(
                "Email server dashboard",
                run {
                    val state = mailConfig()
                    val status = com.prism.launcher.email.EmailServer.status(state)
                    when {
                        !state.enabled -> "Stopped · " + state.addressFor(PrismSettings.getLykeUserName())
                        status.services.any { it.running } ->
                            status.services.filter { it.running }.joinToString(", ") { it.name + " " + it.port }
                        else -> "Not listening"
                    } + " · tap for the log, DNS and certificates"
                },
                { startActivity(android.content.Intent(this, com.prism.launcher.email.EmailServerActivity::class.java)) }
            ),
            SettingItem.Nav(
                "Email client",
                "Inbox, folders, filters, accounts and text alerts",
                { startActivity(android.content.Intent(this, com.prism.launcher.email.EmailClientActivity::class.java)) }
            ),
            SettingItem.Picker(
                "Mail network",
                "Auto follows the mesh; internet mail always uses the standard ports",
                listOf("Auto", "Internet only", "Meshnet only"),
                mailConfig().mode.ordinal,
                { index ->
                    val mode = com.prism.launcher.email.EmailConfig.Mode.entries[index]
                    editMail { it.copy(mode = mode) }
                }
            ),
            SettingItem.TextInput(
                "Mesh mail domain",
                "Claimed in the P2P DNS; other devices cannot use the same name",
                mailConfig().domain,
                { raw ->
                    val name = raw.lowercase().trim().trimEnd('.')
                    if (name.isBlank()) {
                        android.widget.Toast.makeText(this, "Enter a domain", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        editMail { it.copy(domain = name) }
                        val error = com.prism.launcher.email.EmailSettings.publishMeshDomain(name)
                        if (error.isNotBlank()) {
                            android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Inbound SMTP port", "Internet mail arrives on 25",
                mailConfig().inboundPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(inboundPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Submission port", "Internet submission uses 587",
                mailConfig().submissionPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(submissionPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "IMAP port", "TLS-only; internet IMAP uses 993",
                mailConfig().imapPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(imapPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Mesh inbound port", "Used instead of 25 on the meshnet",
                mailConfig().meshInboundPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(meshInboundPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Mesh submission port", "Used instead of 587 on the meshnet",
                mailConfig().meshSubmissionPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(meshSubmissionPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Mesh IMAP port", "Used instead of 993 on the meshnet",
                mailConfig().meshImapPort.toString(),
                { raw -> raw.toIntOrNull()?.let { port -> editMail { it.copy(meshImapPort = port) } } },
                isSingleLine = true
            ),
            SettingItem.Toggle(
                "Require TLS",
                "Refuse authentication and delivery over a plaintext session",
                mailConfig().requireTls,
                { on -> editMail { it.copy(requireTls = on) } }
            ),
            SettingItem.Toggle(
                "Accept external mail",
                "Take mail from servers outside this meshnet",
                mailConfig().acceptExternalMail,
                { on -> editMail { it.copy(acceptExternalMail = on) } }
            ),
            SettingItem.Toggle(
                "Relay outgoing mail",
                "Send through a smart host instead of delivering directly",
                mailConfig().allowRelay,
                { on -> editMail { it.copy(allowRelay = on) } }
            ),
            SettingItem.TextInput(
                "Relay host", "The smart host that sends on your behalf",
                mailConfig().relayHost,
                { raw -> editMail { it.copy(relayHost = raw.trim()) } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Relay username", "The smart host account",
                mailConfig().relayUsername,
                { raw -> editMail { it.copy(relayUsername = raw.trim()) } },
                isSingleLine = true
            ),
            SettingItem.Toggle(
                "Spam filtering",
                "Score every message and sort what scores too high into Spam",
                mailConfig().spamFilter,
                { on -> editMail { it.copy(spamFilter = on) } }
            ),
            SettingItem.Toggle(
                "Malware filtering",
                "Quarantine executables and dangerous attachments",
                mailConfig().malwareFilter,
                { on -> editMail { it.copy(malwareFilter = on) } }
            ),
            SettingItem.Toggle(
                "Blocklist recovery",
                "Check this address against blocklists and explain how to delist it",
                mailConfig().blocklistRecovery,
                { on -> editMail { it.copy(blocklistRecovery = on) } }
            ),
            SettingItem.Toggle(
                "Mail backups",
                "Keep a scheduled copy of the mailbox",
                mailConfig().backups,
                { on -> editMail { it.copy(backups = on) } }
            ),
            SettingItem.TextInput(
                "Backup interval", "Hours between backups",
                mailConfig().backupEveryHours.toString(),
                { raw -> raw.toIntOrNull()?.let { hours -> editMail { it.copy(backupEveryHours = hours) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Email retention", "Days a message is kept before pruning",
                mailConfig().retentionDays.toString(),
                { raw -> raw.toIntOrNull()?.let { days -> editMail { it.copy(retentionDays = days) } } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Abuse contact", "The mailbox complaints are sent to",
                mailConfig().abuseContact,
                { raw -> editMail { it.copy(abuseContact = raw.trim()) } },
                isSingleLine = true
            ),
            SettingItem.TextInput(
                "Privacy contact", "The mailbox data-protection requests are sent to",
                mailConfig().privacyContact,
                { raw -> editMail { it.copy(privacyContact = raw.trim()) } },
                isSingleLine = true
            ),
            SettingItem.Picker(
                "DMARC policy",
                "What receivers do with mail that fails SPF and DKIM",
                listOf("None (monitor)", "Quarantine", "Reject"),
                when (mailConfig().dmarcPolicy) {
                    "reject" -> 2
                    "quarantine" -> 1
                    else -> 0
                },
                { index ->
                    val policy = listOf("none", "quarantine", "reject")[index]
                    editMail { it.copy(dmarcPolicy = policy) }
                }
            ),
            SettingItem.TextInput(
                "DKIM selector", "The name the public key is published under",
                mailConfig().dkimSelector,
                { raw -> editMail { it.copy(dkimSelector = raw.trim().ifBlank { "prism" }) } },
                isSingleLine = true
            ),
            SettingItem.Nav(
                "Back up the mailbox now",
                "Write a copy into the email backups folder",
                {
                    val file = com.prism.launcher.email.EmailStore.backup()
                    android.widget.Toast.makeText(
                        this,
                        if (file == null) "The mailbox could not be backed up" else "Saved ${file.name}",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            ),

            SettingItem.Header("Browser"),
            SettingItem.Picker(
                "Search engine",
                "Default engine for the address bar",
                listOf("Prism", "DuckDuckGo", "Google", "Bing", "Custom"),
                when (PrismSettings.getSearchEngine()) {
                    "prism" -> 0
                    "google" -> 2
                    "bing" -> 3
                    "custom" -> 4
                    else -> 1
                },
                { idx ->
                    val engine = when (idx) {
                        0 -> "prism"
                        2 -> "google"
                        3 -> "bing"
                        4 -> "custom"
                        else -> "ddg"
                    }
                    PrismSettings.setSearchEngine(engine)
                    if (engine == "custom") promptCustomSearchUrl()
                    refresh()
                }
            ),
            SettingItem.Picker(
                "Prism search crawl interval",
                "How often the crawler rebuilds the index",
                listOf("Off", "Every hour", "Every 2 hours", "Every 6 hours", "Every 12 hours", "Daily"),
                when (PrismSettings.getSearchCrawlIntervalHours()) {
                    0 -> 0; 1 -> 1; 6 -> 3; 12 -> 4; 24 -> 5; else -> 2
                },
                { idx ->
                    PrismSettings.setSearchCrawlIntervalHours(
                        when (idx) { 0 -> 0; 1 -> 1; 3 -> 6; 4 -> 12; 5 -> 24; else -> 2 }
                    )
                }
            ),
            SettingItem.TextInput(
                "Search seeds",
                "Where crawls start. One URL per line",
                PrismSettings.getUserSearchSeedsRaw(),
                { PrismSettings.setSearchSeeds(it); refresh() }
            ),
            SettingItem.Nav(
                "View all seeds",
                run {
                    val u = PrismSettings.getUserSearchSeeds().size
                    val d = PrismSettings.getDiscoveredSearchSeeds().size
                    "$u yours + $d found + ${PrismSettings.DEFAULT_SEARCH_SEEDS.size} built-in"
                },
                { showSeedList() }
            ),
            SettingItem.TextInput(
                "Maximum discovered seeds",
                "How many found sites to keep. -1 for no limit",
                PrismSettings.getMaxDiscoveredSeeds().toString(),
                { raw ->
                    val parsed = raw.trim().toIntOrNull()
                    if (parsed == null) {
                        android.widget.Toast.makeText(this, "Enter a number, or -1 for no limit", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        PrismSettings.setMaxDiscoveredSeeds(parsed)
                    }
                    refresh()
                },
                isSingleLine = true
            ),
            SettingItem.Nav(
                "Add a seed",
                "Add one site to the crawl without editing the list",
                { promptAddSearchSeed() }
            ),
            SettingItem.Nav(
                "Sites found by the crawler",
                run {
                    val n = PrismSettings.getDiscoveredSearchSeeds().size
                    if (n == 0) "None yet - they appear here after a crawl"
                    else "$n site(s) discovered automatically - tap to clear"
                },
                {
                    if (PrismSettings.getDiscoveredSearchSeeds().isEmpty()) {
                        android.widget.Toast.makeText(
                            this, "Nothing discovered yet", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        com.prism.launcher.theme.PrismDialogs.Builder(this)
                            .setTitle("Clear discovered sites?")
                            .setMessage(
                                "The crawler will rediscover them on its next run. Your own seeds " +
                                    "are not affected."
                            )
                            .setPositiveButton("Clear") { _, _ ->
                                PrismSettings.clearDiscoveredSearchSeeds()
                                refresh()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            ),
            SettingItem.Nav(
                "Diagnose search & browser",
                "Runs connection checks and opens the log",
                {
                    startActivity(android.content.Intent(this, DiagnosticsActivity::class.java))
                }
            ),
            SettingItem.Nav(
                "Rebuild search index now",
                if (com.prism.launcher.search.PrismSearchServer.isCrawling()) "Crawling…"
                else com.prism.launcher.search.PrismSearchServer.lastCrawlSummary,
                {
                    com.prism.launcher.search.PrismSearchServer.crawlNow()
                    android.widget.Toast.makeText(this, "Crawl started", android.widget.Toast.LENGTH_SHORT).show()
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Enable JavaScript",
                "Allow JS execution in standard tabs",
                PrismSettings.getJsEnabled(),
                { PrismSettings.setJsEnabled(it) }
            ),
            SettingItem.Toggle(
                "Private by default",
                "New tabs open in private mode",
                PrismSettings.getPrivateByDefault(),
                { PrismSettings.setPrivateByDefault(it) }
            ),

            SettingItem.Header("Privacy & VPN"),
            SettingItem.Toggle(
                "Enable VPN Tunneling",
                "Route traffic through Prism or an external VPN",
                PrismSettings.getVpnTunnelingEnabled(),
                {
                    PrismSettings.setVpnTunnelingEnabled(it)
                    // The mesh cannot outlive its transport. Without this the toggle above would
                    // grey out while the gossip loop kept running over a tunnel that no longer
                    // exists.
                    if (!it && PrismSettings.getMeshEnabled()) {
                        PrismSettings.setMeshEnabled(false)
                        com.prism.launcher.mesh.PrismMeshService.stop()
                    }
                    // TELL THE ENGINE, rather than only recording the preference. This used to do
                    // neither -- it wrote the setting and nothing brought the backbone up, so
                    // enabling tunnelling did nothing observable until the app was restarted, and
                    // every feature gated on a live tunnel stayed unavailable in the meantime.
                    // start() reads the setting itself and idles the backbone when it is off.
                    runCatching { (application as PrismApp).tunnelEngine.start() }
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "VPN auto-start",
                "Automatically connect VPN when a private tab opens",
                PrismSettings.getVpnAutoStart(),
                { PrismSettings.setVpnAutoStart(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.Picker(
                "VPN Mode",
                "Choose Prism P2P VPN or an external provider",
                listOf("Prism VPN", "External VPN"),
                if (PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_EXTERNAL) 1 else 0,
                {
                    PrismSettings.setVpnMode(if (it == 1) PrismSettings.VPN_MODE_EXTERNAL else PrismSettings.VPN_MODE_PRISM)
                    // Reconfigures for the new mode; without this the old one kept running.
                    runCatching { (application as PrismApp).tunnelEngine.start() }
                    refresh()
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.Toggle(
                "Persistent VPN Server",
                "Keep Prism Server running even outside of private browsing (Backbone mode)",
                PrismSettings.getVpnServerAlwaysOn(),
                { enabled ->
                    PrismSettings.setVpnServerAlwaysOn(enabled)
                    if (enabled) {
                        PrismSettings.setPrismVpnRole(PrismSettings.PRISM_ROLE_SERVER)
                        startPrismVpnTunnel()
                    }
                    refresh()
                    com.prism.launcher.browser.PrivateDnsVpnService.start(this)
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM
            ),
            SettingItem.Custom(vpnServerActionRow()),
            SettingItem.Picker(
                "Prism VPN Role",
                "Serve, connect, bridge several servers, or relay for the mesh",
                listOf("Client", "Server", "Bridge", "Relay"),
                when (PrismSettings.getPrismVpnRole()) {
                    PrismSettings.PRISM_ROLE_SERVER -> 1
                    PrismSettings.PRISM_ROLE_BRIDGE -> 2
                    PrismSettings.PRISM_ROLE_RELAY -> 3
                    else -> 0
                },
                {
                    PrismSettings.setPrismVpnRole(
                        when (it) {
                            1 -> PrismSettings.PRISM_ROLE_SERVER
                            2 -> PrismSettings.PRISM_ROLE_BRIDGE
                            3 -> PrismSettings.PRISM_ROLE_RELAY
                            else -> PrismSettings.PRISM_ROLE_CLIENT
                        },
                    )
                    // Swapping role swaps which listeners should be bound, so the engine has to be
                    // told; it tears the old role down before building the new one.
                    runCatching { (application as PrismApp).tunnelEngine.start() }
                    // A directory listener is gated on the role, so swapping to or away from Server
                    // has to open or close it now rather than at the next launch.
                    com.prism.launcher.vpn.DirectoryServer.refresh()
                    refresh()
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM
            ),
            SettingItem.Toggle(
                "Host a directory server",
                "Answer other devices asking which Prism servers exist. Server role only; requires a Proxy Auth Password.",
                PrismSettings.getHostDirectoryServer() &&
                    PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER,
                { enabled ->
                    PrismSettings.setHostDirectoryServer(enabled)
                    if (enabled) {
                        val bound = com.prism.launcher.vpn.DirectoryServer.start()
                        Toast.makeText(
                            this,
                            if (bound > 0) "Directory server listening on port $bound"
                            else "Could not start the directory server",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        com.prism.launcher.vpn.DirectoryServer.stop()
                    }
                    refresh()
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() &&
                    PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM &&
                    PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.Nav(
                "Hole punching on mobile data",
                com.prism.launcher.vpn.PhonePunching.status() +
                    " Tap to copy the line a client's WireGuard config needs.",
                {
                    val line = com.prism.launcher.vpn.PhonePunching.clientConfigLine()
                    if (line == null) {
                        Toast.makeText(this, com.prism.launcher.vpn.PhonePunching.status(), Toast.LENGTH_LONG).show()
                    } else {
                        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Prism punch", line))
                        Toast.makeText(
                            this,
                            "Copied. Add it to the client's WireGuard config: Prism clients punch to this " +
                                "phone through the directory before connecting.",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
            ),
            SettingItem.Picker(
                "VPN Protocol",
                "Choose protocol or let Prism auto-detect",
                listOf("Automatic (Detected)", "IKEv2", "L2TP", "Proxy Only"),
                when (PrismSettings.getVpnProtocolMode()) {
                    PrismSettings.VPN_PROTOCOL_IKEV2 -> 1
                    PrismSettings.VPN_PROTOCOL_L2TP -> 2
                    PrismSettings.VPN_PROTOCOL_PROXY -> 3
                    else -> 0
                },
                { idx ->
                    val mode = when(idx) {
                        1 -> PrismSettings.VPN_PROTOCOL_IKEV2
                        2 -> PrismSettings.VPN_PROTOCOL_L2TP
                        3 -> PrismSettings.VPN_PROTOCOL_PROXY
                        else -> PrismSettings.VPN_PROTOCOL_AUTO
                    }
                    PrismSettings.setVpnProtocolMode(mode)
                    refresh()
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.Nav(
                "Device IP Address",
                getLocalIpAddress(),
                {},
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.TextInput(
                "Server Port",
                "Port to accept P2P nodes (Default 8080)",
                PrismSettings.getPrismVpnPort(),
                { PrismSettings.setPrismVpnPort(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.TextInput(
                "Proxy Auth Password",
                "(Optional) Set Password for incoming clients",
                PrismSettings.getPrismVpnPassword(),
                { PrismSettings.setPrismVpnPassword(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.TextInput(
                "Proxy Auth Username",
                "(Optional) Set Username for incoming clients",
                PrismSettings.getPrismVpnUsername(),
                { PrismSettings.setPrismVpnUsername(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.Nav(
                "Manage Prism nodes",
                "Connected nodes on this Prism server",
                { showPrismNodesDialog() },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() &&
                    PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM &&
                    PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            SettingItem.Nav(
                "Manage Prism Servers",
                "${PrismSettings.getPrismServers().size} servers saved (Auto-failover active)",
                { showServerFleetManager() },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.isPrismClientRole()
            ),
            SettingItem.Nav(
                "Prism server directories",
                if (PrismSettings.getDirectoryServers().isEmpty())
                    "Publish this server, or pull a fleet list from a trusted server"
                else
                    "${PrismSettings.getDirectoryServers().size} director" +
                        (if (PrismSettings.getDirectoryServers().size == 1) "y" else "ies") +
                        " saved — sync or publish",
                {
                    startActivity(
                        android.content.Intent(
                            this@SettingsActivity,
                            com.prism.launcher.vpn.ServerDirectoryActivity::class.java,
                        ),
                    )
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() &&
                    PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM
            ),
            SettingItem.Header("Mesh Bootstrap Server"),
            SettingItem.Toggle(
                "Enable Mesh",
                if (PrismSettings.getVpnTunnelingEnabled())
                    "Background discovery/gossip for P2P DNS, hosting and model sharing. Off stops the always-on listener and gossip loop."
                else
                    "Needs VPN tunnelling \u2014 the mesh runs over the Prism tunnel, so it cannot reach a single peer without it.",
                PrismSettings.getMeshEnabled() && PrismSettings.getVpnTunnelingEnabled(),
                { enabled ->
                    PrismSettings.setMeshEnabled(enabled)
                    if (enabled) {
                        com.prism.launcher.mesh.PrismMeshService.start()
                    } else {
                        com.prism.launcher.mesh.PrismMeshService.stop()
                    }
                    refresh()
                },
                // GATED ON THE TUNNEL because every mesh packet rides it. Left switchable, the mesh
                // could be turned on with no transport underneath, and the symptom -- a mesh that
                // finds nobody, a model shop that is always empty -- gives no hint that the missing
                // piece is the tunnel.
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.TextInput(
                "Bootstrap Address",
                "Primary entry point for P2P DNS & Mesh search",
                PrismSettings.getMeshBootstrapAddress(),
                { PrismSettings.setMeshBootstrapAddress(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.isPrismClientRole()
            ),
            SettingItem.TextInput(
                "Bootstrap Port",
                "Port of the bootstrap node (Default 8081)",
                PrismSettings.getMeshBootstrapPort(),
                { PrismSettings.setMeshBootstrapPort(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.isPrismClientRole()
            ),
            SettingItem.Nav(
                "Configure External VPN",
                if (PrismSettings.getExternalVpnProfile().isEmpty()) "Setup WireGuard profile (.conf)" else "WireGuard Profile Loaded",
                {
                    vpnProfilePicker.launch("*/*")
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_EXTERNAL
            ),
            SettingItem.Nav(
                "App Whitelists",
                "Select apps to bypass the VPN tunnel",
                {
                    startActivity(android.content.Intent(this@SettingsActivity, com.prism.launcher.vpn.WhitelistActivity::class.java))
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.Header("Privacy & History"),
            SettingItem.Toggle(
                "Keep a personal history",
                if (PrismSettings.getHistoryEnabled())
                    "Recording the pages you read, videos you watch, messages you send and files " +
                        "you open — ${com.prism.launcher.history.PrismHistory.count()} entries, " +
                        "on this device only. Private tabs are never recorded."
                else
                    "Keep a searchable record of what you have read, watched and opened. Stays on " +
                        "this device; private tabs are never recorded.",
                PrismSettings.getHistoryEnabled(),
                { enabled ->
                    PrismSettings.setHistoryEnabled(enabled)
                    // Switching it off also revokes the AI's access: leaving that on would mean a
                    // model could still read everything recorded up to the moment the user said stop.
                    if (!enabled) PrismSettings.setHistoryToolEnabled(false)
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Let AI search your history",
                when {
                    !PrismSettings.getHistoryEnabled() ->
                        "Turn on personal history first — there is nothing to search."
                    PrismSettings.getHistoryToolEnabled() ->
                        "The assistant can answer questions about your own past using the " +
                            "search_personal_history tool."
                    else ->
                        "Gives the assistant a tool for questions like “that article I read " +
                            "last month”. Note that a cloud AI engine would receive whatever " +
                            "it searches."
                },
                PrismSettings.getHistoryToolEnabled() && PrismSettings.getHistoryEnabled(),
                { enabled -> PrismSettings.setHistoryToolEnabled(enabled); refresh() },
                isEnabled = PrismSettings.getHistoryEnabled()
            ),
            SettingItem.Nav(
                "Clear personal history",
                if (com.prism.launcher.history.PrismHistory.count() == 0)
                    "Nothing recorded yet"
                else
                    "${com.prism.launcher.history.PrismHistory.count()} entries · deletes the file, not just the list",
                { confirmClearHistory() },
                isEnabled = com.prism.launcher.history.PrismHistory.count() > 0
            ),

            SettingItem.Toggle(
                "Locked private tabs",
                "Require biometric unlock to access private tabs",
                PrismSettings.getPrivateTabsLocked(),
                { PrismSettings.setPrivateTabsLocked(it) }
            ),

            // ── Web cache ──────────────────────────────────────────────────
            //
            // Two rows, in dependency order, each greyed out until what it needs is true. The
            // gating conditions are read from PrismWebCache rather than restated here, so a row
            // that looks available cannot disagree with what the next page load actually does.
            SettingItem.Toggle(
                "Allow web caching",
                when {
                    // Says which condition is missing, rather than leaving a greyed row unexplained.
                    com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason() != null ->
                        com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason()!!
                    PrismSettings.getWebCacheEnabled() ->
                        "Keeping a copy of the pages you visit · ${webCacheSummary()}. " +
                            "Private to this device unless you share it below."
                    else ->
                        "Keep a copy of each page you visit so it can be re-opened later without " +
                            "the original site. Private tabs are never cached."
                },
                // ANDed with availability, the way "Enable Mesh" is: a preference left on from a
                // session when the tunnel was up must not read as active once it is down.
                PrismSettings.getWebCacheEnabled() &&
                    com.prism.launcher.browser.PrismWebCache.cachingAvailable(),
                { enabled ->
                    PrismSettings.setWebCacheEnabled(enabled)
                    if (!enabled) {
                        // Sharing cannot outlive caching. Left latently true, re-enabling the cache
                        // later would silently start publishing again -- a decision the user made
                        // about a cache that no longer existed.
                        PrismSettings.setWebCacheMeshSharing(false)
                        com.prism.launcher.browser.PrismWebCache.unpublishAll(this)
                    }
                    refresh()
                },
                isEnabled = com.prism.launcher.browser.PrismWebCache.cachingAvailable()
            ),
            SettingItem.Toggle(
                "Make cached sites available on the Meshnet",
                when {
                    com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason() != null ->
                        com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason()!!
                    !PrismSettings.getWebCacheEnabled() ->
                        "Turn on web caching first — there is nothing to share until pages " +
                            "are being kept."
                    PrismSettings.getWebCacheMeshSharing() ->
                        "Serving ${webCacheSummary()} to peers as " +
                            "<site>${com.prism.launcher.browser.PrismWebCache.MESH_SUFFIX}"
                    else ->
                        "Let mesh peers open your cached pages. Published under " +
                            "${com.prism.launcher.browser.PrismWebCache.MESH_SUFFIX} — never " +
                            "as the real domain, so the live site keeps resolving normally."
                },
                PrismSettings.getWebCacheMeshSharing() &&
                    com.prism.launcher.browser.PrismWebCache.meshSharingAvailable(),
                { enabled -> onWebCacheSharingChanged(enabled) },
                isEnabled = com.prism.launcher.browser.PrismWebCache.meshSharingAvailable()
            ),
            SettingItem.Toggle(
                "Add cached videos to Lyke",
                when {
                    com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason() != null ->
                        com.prism.launcher.browser.PrismWebCache.cachingUnavailableReason()!!
                    !PrismSettings.getWebCacheEnabled() ->
                        "Turn on web caching first — there are no videos to post until pages " +
                            "are being kept."
                    PrismSettings.getWebCacheLykeUpload() ->
                        "Every video cached from a page is posted to your Lyke feed, captioned " +
                            "with where it came from."
                    else ->
                        "Post each cached video to your Lyke feed. These are other people's " +
                            "videos and a Lyke post syncs to peers, so it publishes under your name."
                },
                PrismSettings.getWebCacheLykeUpload() &&
                    com.prism.launcher.browser.PrismWebCache.meshSharingAvailable(),
                { enabled -> PrismSettings.setWebCacheLykeUpload(enabled); refresh() },
                // Same gate as sharing: a live tunnel and caching switched on. Not gated on mesh
                // sharing of the CACHE, which is a different question -- Lyke has its own feed.
                isEnabled = com.prism.launcher.browser.PrismWebCache.meshSharingAvailable()
            ),
            SettingItem.Nav(
                "Cached sites",
                if (com.prism.launcher.browser.PrismWebCache.sites().isEmpty())
                    "Nothing cached yet"
                else
                    "${webCacheSummary()} · tap to review or delete",
                { showCachedSites() },
                isEnabled = com.prism.launcher.browser.PrismWebCache.sites().isNotEmpty()
            ),

            SettingItem.Header("Access Points (Hotspot Gateway)"),
            SettingItem.Nav(
                "Manage Access Points",
                "${AccessPointStore.getAccessPoints().size} hotspot(s) configured",
                {
                    startActivity(android.content.Intent(this@SettingsActivity, com.prism.launcher.accesspoint.AccessPointPortalActivity::class.java))
                }
            ),
            SettingItem.Toggle(
                "Enable DNS Proxy",
                if (com.prism.launcher.browser.DnsProxyService.boundPort > 0)
                    "Listening on port ${com.prism.launcher.browser.DnsProxyService.boundPort} for connected devices"
                else
                    "Port 53 where permitted, otherwise 5353. Set the same port on connected devices.",
                PrismSettings.getDnsProxyEnabled(),
                { enabled ->
                    PrismSettings.setDnsProxyEnabled(enabled)
                    if (enabled) {
                        startService(android.content.Intent(this@SettingsActivity, com.prism.launcher.browser.DnsProxyService::class.java))
                        Toast.makeText(
                            this@SettingsActivity,
                            "DNS Proxy started; it will use port 53 if permitted, otherwise 5353",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        stopService(android.content.Intent(this@SettingsActivity, com.prism.launcher.browser.DnsProxyService::class.java))
                        Toast.makeText(this@SettingsActivity, "DNS Proxy stopped", Toast.LENGTH_SHORT).show()
                    }
                    refresh()
                }
            ),
            SettingItem.Picker(
                "DNS Proxy Mode",
                "Behavior when domain is not in P2P DNS",
                listOf("P2P Isolation (NXDOMAIN)", "Fallback to Global DNS"),
                if (PrismSettings.getDnsProxyMode() == "fallback") 1 else 0,
                { idx ->
                    val mode = if (idx == 1) "fallback" else "p2p_only"
                    PrismSettings.setDnsProxyMode(mode)
                },
                isEnabled = PrismSettings.getDnsProxyEnabled()
            ),
            SettingItem.Nav(
                "P2P DNS Records",
                "${P2pDnsManager.getRecords().size} domains in local DNS ledger",
                {
                    startActivity(android.content.Intent(this@SettingsActivity, com.prism.launcher.browser.P2pDnsActivity::class.java))
                }
            ),
            SettingItem.Nav(
                "P2P Web Hosting",
                "Serve local websites on .p2p domains",
                {
                    startActivity(android.content.Intent(this@SettingsActivity, com.prism.launcher.browser.P2pHostingActivity::class.java))
                }
            ),
            SettingItem.Toggle(
                "Host My Active Model",
                "Let other Prism peers on your mesh use your currently active local AI model",
                PrismSettings.getP2pModelHostingEnabled(),
                { enabled ->
                    PrismSettings.setP2pModelHostingEnabled(enabled)
                    if (enabled) {
                        val modelPath = PrismSettings.getLocalAiModelPath()
                        val displayName = PrismSettings.getImportedModels().find { it.path == modelPath }?.displayName
                            ?: modelPath.substringAfterLast('/').ifBlank { "Local Model" }
                        com.prism.launcher.mesh.P2pModelRegistry.announce(displayName)
                    } else {
                        com.prism.launcher.mesh.P2pModelRegistry.revoke()
                    }
                    refresh()
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.getVpnMode() == PrismSettings.VPN_MODE_PRISM && PrismSettings.getPrismVpnRole() == PrismSettings.PRISM_ROLE_SERVER
            ),
            run {
                val hostedModels = com.prism.launcher.mesh.P2pModelRegistry.getAll()
                    .filter { it.peerIp != MeshUtils.getLocalMeshIp() }
                val selected = PrismSettings.getSelectedP2pModel()
                val options = listOf("None (use Local/Cloud AI)") + hostedModels.map { "${it.peerIp} • ${it.modelName}" }
                val currentIdx = if (selected == null) {
                    0
                } else {
                    (hostedModels.indexOfFirst { it.peerIp == selected.peerIp && it.modelName == selected.modelName } + 1).coerceAtLeast(0)
                }
                SettingItem.Picker(
                    "P2P Models",
                    if (hostedModels.isEmpty()) "No models currently hosted by peers on your mesh" else "Use an AI model hosted by another peer on your mesh",
                    options,
                    currentIdx,
                    { idx ->
                        if (idx == 0) {
                            PrismSettings.clearSelectedP2pModel()
                        } else {
                            val m = hostedModels[idx - 1]
                            PrismSettings.setSelectedP2pModel(m.peerIp, m.modelName)
                            // The other half of the same exclusivity: a peer model outranks every
                            // local engine, so leaving CakeChat marked active would show two
                            // different models as the chosen one in two different screens.
                            PrismSettings.setUseCakeChat(false)
                        }
                        refresh()
                    },
                    isEnabled = PrismSettings.getVpnTunnelingEnabled() && PrismSettings.isPrismClientRole()
                )
            },
            SettingItem.TextInput(
                "Primary DNS",
                "Used by the private VPN tunnel",
                PrismSettings.getPrimaryDns(),
                { PrismSettings.setPrimaryDns(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.TextInput(
                "Secondary DNS",
                "Used by the private VPN tunnel",
                PrismSettings.getSecondaryDns(),
                { PrismSettings.setSecondaryDns(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),

            SettingItem.Header("Native VPN Server (WireGuard)"),
            SettingItem.TextInput(
                "WireGuard Listen Port",
                "Port for direct VPN connections (Default 51820)",
                PrismSettings.getWgServerPort().toString(),
                { 
                    val p = it.toIntOrNull() ?: 51820
                    PrismSettings.setWgServerPort(p) 
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.TextInput(
                "Allowed IPs",
                "Traffic to route through VPN (e.g. 0.0.0.0/0 for everything)",
                PrismSettings.getWgAllowedIps(),
                { PrismSettings.setWgAllowedIps(it) },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.Nav(
                "Copy Client Config",
                "Generate .conf for Windows WireGuard app",
                {
                    val config = PrismSettings.generateWgClientConfig()
                        .replace("YOUR_PHONE_IP_HERE", getLocalIpAddress())
                    
                    val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Prism WireGuard", config))
                    
                    PrismDialogFactory.show(this, "Config Copied", "Paste this into a new tunnel in your Windows WireGuard app. \n\nNOTE: Replace 'CLIENT_PRIVATE_KEY_HERE' in the config with your own generated key.")
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),
            SettingItem.Nav(
                "Establish Mesh Trust",
                "Export Root CA to Downloads to enable HTTPS 'Secure' lock",
                {
                    val path = com.prism.launcher.vpn.PrismCertificateManager.exportRootCA(this)
                    if (path != null) {
                        PrismDialogFactory.show(this, "Root CA Exported", "The certificate has been saved to your Downloads folder ($path).\n\nTo see secure green locks, go to Android Settings -> Security -> Install from Storage -> CA Certificate and select this file.")
                    } else {
                        Toast.makeText(this, "Failed to export Root CA", Toast.LENGTH_SHORT).show()
                    }
                },
                isEnabled = PrismSettings.getVpnTunnelingEnabled()
            ),

            SettingItem.Header("Sam"),
            SettingItem.Nav(
                "Sam",
                "Brain on top, memories, voice profile, personality and privacy",
                { startActivity(Intent(this, com.prism.launcher.sam.SamSettingsActivity::class.java)) },
            ),

            SettingItem.Header("Intelligence & Messaging"),
            run {
                val modes = com.prism.launcher.messaging.InferenceMode.selectable
                SettingItem.Picker(
                    "Inference mode",
                    "How local generation spends model passes, for text and image models alike. " +
                        "Parallel modes trade sampling variety for speed; forced diffusion is experimental.",
                    modes.map { it.label },
                    modes.indexOfFirst { it.id == PrismSettings.getInferenceMode() }.coerceAtLeast(0),
                    { index ->
                        val chosen = modes.getOrNull(index) ?: com.prism.launcher.messaging.InferenceMode.STANDARD
                        if (!chosen.experimental) {
                            PrismSettings.setInferenceMode(chosen.id)
                            refresh()
                        } else {
                            com.prism.launcher.theme.PrismDialogs.Builder(this)
                                .setTitle("Forced diffusion is experimental")
                                .setMessage(
                                    "This applies diffusion-style parallel denoising to a model that " +
                                        "was not trained for it. Replies are greedy, can be less coherent, " +
                                        "and can repeat themselves.\n\nEnable it anyway?"
                                )
                                .setPositiveButton("Enable anyway") { _, _ ->
                                    PrismSettings.setInferenceMode(chosen.id)
                                    refresh()
                                }
                                // The picker has already moved its own highlight; rebuilding the
                                // rows is what puts it back on the stored value.
                                .setNegativeButton("Cancel") { _, _ -> refresh() }
                                .setOnCancelListener { refresh() }
                                .show()
                        }
                    },
                    isEnabled = PrismSettings.hasActiveInferenceModel(),
                )
            },
            SettingItem.Nav(
                "Select the fastest inference mode",
                if (PrismSettings.hasActiveInferenceModel())
                    "Benchmarks the active local model and keeps the fastest mode"
                else
                    "Set a local AI or image model first",
                { autoSelectInferenceMode() },
                isEnabled = PrismSettings.hasActiveInferenceModel(),
            ),
            SettingItem.Nav(
                "Messaging apps",
                com.prism.launcher.messaging.MessagingBridges.summary() +
                    " — WhatsApp, Messenger and Signal in one place",
                {
                    startActivity(android.content.Intent(
                        this, com.prism.launcher.messaging.MessagingBridgesActivity::class.java
                    ))
                }
            ),
            SettingItem.Nav(
                "Calls, meshcall and meshvoice",
                run {
                    val plan = com.prism.launcher.calls.PrismPhonePlan.status()
                    val planText = if (plan.active) "Plan ready" else "No phone plan"
                    "$planText — ${com.prism.launcher.calls.PrismCalls.meshDescription()}"
                },
                {
                    com.prism.launcher.calls.PrismCalls.openDialer(this)
                }
            ),
            SettingItem.Nav(
                "Meshvoice and voicemail",
                "Voicemails from your phone plan alongside sealed meshnet voicemails",
                {
                    com.prism.launcher.calls.PrismCalls.openMeshvoice(this)
                }
            ),
            SettingItem.Nav(
                "Auto-caption a folder",
                "Caption every image in a folder and rename each file to match. Shows a preview " +
                    "first -- nothing is renamed until you confirm.",
                { captionDirPicker.launch(null) }
            ),
            SettingItem.Picker(
                "Prism AI Engine",
                "Choose between local on-device AI, cloud LLM, or a Local Cloud (Ollama) server found on your WiFi network",
                listOf("Local AI", "Cloud API", "Local Cloud (Ollama)"),
                when (PrismSettings.getAiMode()) {
                    PrismSettings.AI_MODE_CLOUD -> 1
                    PrismSettings.AI_MODE_LOCAL_CLOUD -> 2
                    else -> 0
                },
                { idx ->
                    val newMode = when (idx) {
                        1 -> PrismSettings.AI_MODE_CLOUD
                        2 -> PrismSettings.AI_MODE_LOCAL_CLOUD
                        else -> PrismSettings.AI_MODE_LOCAL
                    }
                    PrismSettings.setAiMode(newMode)
                    if (newMode == PrismSettings.AI_MODE_LOCAL_CLOUD && ollamaScanResults.isEmpty() && !ollamaScanning) {
                        rescanOllama()
                    } else {
                        if (newMode == PrismSettings.AI_MODE_LOCAL_CLOUD) {
                            com.prism.launcher.messaging.OllamaDiscoveryService.ensureDefault(ollamaScanResults)
                        }
                        refresh()
                    }
                }
            ),
            SettingItem.Toggle(
                "On-device context offload",
                "Let any AI model save long context to this device and retrieve only the parts it " +
                    "needs. Adds the context_offload and access_context_part tools.",
                PrismSettings.getContextOffloadEnabled(),
                { enabled ->
                    PrismSettings.setContextOffloadEnabled(enabled)
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Relay my texts to my devices",
                "Send incoming SMS to your trusted devices and show texts they relay here. Sealed " +
                    "with your wallet phrase. Off means nothing is relayed or ingested.",
                PrismSettings.getSmsRelayEnabled(),
                { enabled ->
                    PrismSettings.setSmsRelayEnabled(enabled)
                    refresh()
                }
            ),
            SettingItem.Nav(
                "Rescan Network for Ollama",
                if (ollamaScanning) "Scanning your WiFi network…" else "Find Ollama servers hosting models on your network",
                { if (!ollamaScanning) rescanOllama() },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL_CLOUD && !ollamaScanning
            ),
            SettingItem.TextInput(
                "Ollama server address",
                "192.168.1.42 or 192.168.1.42:11434. For a server on another machine, start it with " +
                    "OLLAMA_HOST=0.0.0.0 and allow port 11434 through that machine's firewall; a " +
                    "server bound to its own loopback cannot be reached from this phone.",
                manualOllamaHost,
                { value -> probeManualOllama(value) },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL_CLOUD,
                isSingleLine = true
            ),
            run {
                val entries = ollamaScanResults.flatMap { server -> server.models.map { m -> server to m } }
                val selected = PrismSettings.getSelectedOllamaEndpoint()
                val options = if (entries.isEmpty()) listOf("None found yet") else entries.map { (s, m) -> "${s.host} • $m" }
                val currentIdx = entries.indexOfFirst { (s, m) -> selected != null && s.host == selected.host && m == selected.model }
                SettingItem.Picker(
                    "Ollama Server & Model",
                    if (entries.isEmpty()) "Tap \"Rescan Network for Ollama\" above to search" else "Pick which discovered model Prism should use",
                    options,
                    currentIdx.coerceAtLeast(0),
                    { idx ->
                        if (entries.isNotEmpty()) {
                            val (server, modelName) = entries[idx]
                            // The pick IS the active text model, exactly as choosing it on the Models page.
                            com.prism.launcher.messaging.OllamaDiscoveryService.activate(server.host, server.port, modelName)
                            refresh()
                        }
                    },
                    isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL_CLOUD && entries.isNotEmpty()
                )
            },

            run {
                val cloudModels = PrismSettings.getCloudModels()
                val active = PrismSettings.getActiveCloudModel()
                val activeKinds = PrismSettings.CLOUD_KINDS.count {
                    PrismSettings.getActiveCloudModelId(it) != null
                }
                SettingItem.Nav(
                    "Manage Cloud Models",
                    when {
                        cloudModels.isEmpty() -> "No cloud models saved yet"
                        active != null ->
                            "${cloudModels.size} saved • $activeKinds of " +
                                "${PrismSettings.CLOUD_KINDS.size} kinds active"
                        else -> "${cloudModels.size} saved • None active"
                    },
                    { startActivity(android.content.Intent(this, CloudModelsActivity::class.java)) },
                    isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_CLOUD
                )
            },

            SettingItem.Nav(
                "Local AI Model",
                "Select a .task, .gguf, or .bin LLM from storage",
                { pickLocalModel() },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),
            SettingItem.Nav(
                "Import LittleBit Checkpoint",
                "Add a LittleBit / LittleBit-2 safetensors checkpoint and apply it to a base GGUF. " +
                    "Pick the folder for a sharded checkpoint.",
                { littleBitCheckpointPicker.launch(null) }
            ),
            SettingItem.Nav(
                "Import Image Model",
                "Add a diffusion bundle for image generation — " +
                    com.prism.launcher.videocraft.VideoCraftModels.summary(
                        com.prism.launcher.videocraft.VideoCraftModels.Kind.IMAGE,
                    ),
                { pickLocalModelOfType(PrismSettings.MODEL_TYPE_IMAGE) }
            ),
            SettingItem.Nav(
                "Import Audio Generation Model",
                "Add a model for VideoCraft's ambience and score — " +
                    com.prism.launcher.videocraft.VideoCraftModels.summary(
                        com.prism.launcher.videocraft.VideoCraftModels.Kind.AUDIO_GEN,
                    ),
                { pickLocalModelOfType(PrismSettings.MODEL_TYPE_AUDIO_GEN) }
            ),
            SettingItem.Nav(
                "Import Frame Interpolation Model",
                "Add a start/end frame interpolator — " +
                    com.prism.launcher.videocraft.VideoCraftModels.summary(
                        com.prism.launcher.videocraft.VideoCraftModels.Kind.INTERPOLATION,
                    ),
                { pickLocalModelOfType(PrismSettings.MODEL_TYPE_INTERPOLATION) }
            ),

            // TWO ROWS BECAUSE A CLIP MODEL COMES IN TWO SHAPES. A GGUF is one file and goes through
            // the ordinary picker; a safetensors pipeline is a FOLDER of encoder, transformer and
            // decoder shards, and a file picker cannot express it.
            SettingItem.Nav(
                "Import Video Model (GGUF)",
                "Add a single-file clip model for VideoCraft — " +
                    com.prism.launcher.videocraft.VideoCraftModels.summary(
                        com.prism.launcher.videocraft.VideoCraftModels.Kind.VIDEO,
                    ),
                { pickLocalModelOfType(PrismSettings.MODEL_TYPE_VIDEO) }
            ),
            SettingItem.Nav(
                "Import Video Model (safetensors)",
                "Pick the FOLDER holding a clip pipeline — encoder, decoder and shards together",
                { videoBundlePicker.launch(null) }
            ),

            SettingItem.Header("Phone and Meshnet Calls"),
            run {
                // Read when the list is built, so a headset plugged in since shows up on reopening.
                val microphones = com.prism.launcher.calls.CallDevices.microphones(this)
                val chosen = microphones.indexOfFirst { it.key == PrismSettings.getCallMicrophone() }
                SettingItem.Picker(
                    "Microphone",
                    "Used for phone calls, meshnet voice and video calls (one-to-one and group), " +
                        "call recording and meshvoice voicemail",
                    microphones.map { it.label },
                    if (chosen >= 0) chosen else 0,
                    { index -> PrismSettings.setCallMicrophone(microphones.getOrNull(index)?.key.orEmpty()) },
                )
            },
            run {
                // Read when the list is built, like the microphones: a Bluetooth headset connected
                // since appears on reopening.
                val speakers = com.prism.launcher.calls.CallDevices.speakers(this)
                val chosen = speakers.indexOfFirst { it.key == PrismSettings.getCallSpeaker() }
                SettingItem.Picker(
                    "Speaker",
                    "Where meshnet voice and video calls play, one-to-one and group. The speaker " +
                        "button during a call still switches to the loudspeaker.",
                    speakers.map { it.label },
                    if (chosen >= 0) chosen else 0,
                    { index -> PrismSettings.setCallSpeaker(speakers.getOrNull(index)?.key.orEmpty()) },
                )
            },
            run {
                val cameras = com.prism.launcher.calls.CallDevices.cameras(this)
                val chosen = cameras.indexOfFirst { it.key == PrismSettings.getCallCamera() }
                SettingItem.Picker(
                    "Camera",
                    "Used for meshnet video calls, one-to-one and group. Switching camera during a " +
                        "call still flips front and back.",
                    cameras.map { it.label },
                    if (chosen >= 0) chosen else 0,
                    { index -> PrismSettings.setCallCamera(cameras.getOrNull(index)?.key.orEmpty()) },
                )
            },
            SettingItem.Nav(
                if (PrismSettings.getSeparateMeshRingtone()) "Ringtone for phone calls" else "Ringtone",
                (if (PrismSettings.getSeparateMeshRingtone()) "Phone calls · " else "Phone, meshnet and video calls · ") +
                    com.prism.launcher.calls.RingtonePicker.nameOf(this, PrismSettings.getCallRingtone()),
                { showRingtonePicker(mesh = false) },
            ),
            SettingItem.Toggle(
                "Separate ringtone for meshnet calls",
                "Give meshnet voice and video calls a ringtone and a call tone of their own",
                PrismSettings.getSeparateMeshRingtone(),
                { enabled ->
                    PrismSettings.setSeparateMeshRingtone(enabled)
                    // The extra row appears or goes; the list is rebuilt to show it.
                    refresh()
                },
            ),
            *(if (PrismSettings.getSeparateMeshRingtone()) arrayOf<SettingItem>(
                SettingItem.Nav(
                    "Ringtone for meshnet calls",
                    "Meshnet voice and video calls · " +
                        com.prism.launcher.calls.RingtonePicker.nameOf(this, PrismSettings.getMeshRingtone()),
                    { showRingtonePicker(mesh = true) },
                ),
            ) else emptyArray()),
            SettingItem.Nav(
                if (PrismSettings.getSeparateMeshRingtone()) "Call tone for phone calls" else "Call tone",
                (if (PrismSettings.getSeparateMeshRingtone()) "Heard while placing a phone call · "
                else "Heard while placing a phone, meshnet or video call, one-to-one or group · ") +
                    com.prism.launcher.calls.RingtonePicker.nameOf(this, PrismSettings.getCallTone(), callTone = true),
                { showRingtonePicker(mesh = false, callTone = true) },
            ),
            *(if (PrismSettings.getSeparateMeshRingtone()) arrayOf<SettingItem>(
                SettingItem.Nav(
                    "Call tone for meshnet calls",
                    "Heard while placing a meshnet voice or video call, one-to-one or group · " +
                        com.prism.launcher.calls.RingtonePicker.nameOf(this, PrismSettings.getMeshCallTone(), callTone = true),
                    { showRingtonePicker(mesh = true, callTone = true) },
                ),
            ) else emptyArray()),
            SettingItem.Nav(
                "Call recording access",
                if (com.prism.launcher.calls.CallRecordingAccessService.isEnabled(this)) {
                    "On. Phone calls can be recorded."
                } else {
                    "Off. Android silences the microphone during phone calls until \"Prism call " +
                        "recording\" is on in Accessibility."
                },
                { startActivity(com.prism.launcher.calls.CallRecordingAccessService.settingsIntent()) },
            ),
            SettingItem.Toggle(
                "Record both sides through the speaker",
                "Recording a phone call turns the speaker on, so the other person is captured too. " +
                    "Off records only your side unless your phone allows the call line itself.",
                PrismSettings.getCallRecordSpeaker(),
                { enabled -> PrismSettings.setCallRecordSpeaker(enabled) },
            ),

            SettingItem.Header("Speech"),
            run {
                // DISABLED, NOT HIDDEN, when a different engine is in charge.
                //
                // Importing a speech model of your own overrides Kokoro, and every setting behind
                // this row belongs to Kokoro -- its voices, its speed, its quantisation. Hiding the
                // row would make the override look like the feature had vanished; greying it out
                // says "this exists, and something else is using its place", which is the truth.
                val usingKokoro = PrismSettings.isUsingKokoro()
                SettingItem.Nav(
                    "Kokoro-82M Voice & Speech",
                    if (usingKokoro) {
                        "Sam's voice, speed, and the Kokoro download — " +
                            com.prism.launcher.speech.KokoroVoicePicker.summaryFor(
                                this, PrismSettings.VOICE_SPEAKER_SAM,
                            )
                    } else {
                        "Unavailable while \"${java.io.File(PrismSettings.getLocalAudioModelPath()).name}\" " +
                            "is your speech model — remove it to go back to Kokoro"
                    },
                    {
                        startActivity(android.content.Intent(
                            this, com.prism.launcher.speech.KokoroSettingsActivity::class.java,
                        ))
                    },
                    isEnabled = usingKokoro
                )
            },
            // Every other speech engine, Qwen3-TTS first: one page each, laid out like Kokoro's.
            *com.prism.launcher.speech.engines.SpeechEngineCatalog.ADDITIONAL.map { engine ->
                SettingItem.Nav(
                    engine.name,
                    speechEngineSummary(engine),
                    { com.prism.launcher.speech.SpeechEngineActivity.open(this, engine.id) },
                )
            }.toTypedArray(),
            run {
                val path = PrismSettings.getLocalAudioModelPath()
                SettingItem.Nav(
                    "Speech Model",
                    com.prism.launcher.speech.ImportedAudioEngine.describe(path),
                    { showSpeechModelPicker() }
                )
            },

            // FACE MODELS for Podcasts' talking portraits: one page each, to download and make active.
            SettingItem.Header("Face Models"),
            *com.prism.launcher.podcasts.portrait.FaceModels.ALL.map { model ->
                SettingItem.Nav(
                    model.name,
                    com.prism.launcher.models.LocalModelActivity.summary(com.prism.launcher.models.LocalModelActivity.FACE, model.id),
                    { com.prism.launcher.models.LocalModelActivity.open(this, com.prism.launcher.models.LocalModelActivity.FACE, model.id) },
                )
            }.toTypedArray(),

            // MUSIC MODELS for MusicCraft, VideoCraft's score and the Models page: one page each.
            SettingItem.Header("Music Models"),
            *com.prism.launcher.music.MusicModels.ENGINES.map { engine ->
                SettingItem.Nav(
                    engine.name,
                    com.prism.launcher.models.LocalModelActivity.summary(com.prism.launcher.models.LocalModelActivity.MUSIC, engine.id),
                    { com.prism.launcher.models.LocalModelActivity.open(this, com.prism.launcher.models.LocalModelActivity.MUSIC, engine.id) },
                )
            }.toTypedArray(),

            // IMAGE MODELS: SD 1.5-class single-file checkpoints chosen to fit the S22's 8 GB of
            // memory. Each row opens the same download/active page the video models use.
            SettingItem.Header("Image Models"),
            *com.prism.launcher.image.ImageModels.ALL.map { model ->
                SettingItem.Nav(
                    model.name,
                    com.prism.launcher.models.LocalModelActivity.summary(
                        com.prism.launcher.models.LocalModelActivity.IMAGE_MODEL, model.id,
                    ),
                    {
                        com.prism.launcher.models.LocalModelActivity.open(
                            this,
                            com.prism.launcher.models.LocalModelActivity.IMAGE_MODEL,
                            model.id,
                        )
                    },
                )
            }.toTypedArray(),

            // VIDEO MODELS for VideoCraft: one page each, to download and make the active video model.
            SettingItem.Header("Video Models"),
            *com.prism.launcher.video.VideoModels.ALL.map { model ->
                SettingItem.Nav(
                    model.name,
                    com.prism.launcher.models.LocalModelActivity.summary(com.prism.launcher.models.LocalModelActivity.VIDEO, model.id),
                    { com.prism.launcher.models.LocalModelActivity.open(this, com.prism.launcher.models.LocalModelActivity.VIDEO, model.id) },
                )
            }.toTypedArray(),

            SettingItem.Header("Available LLM Models"),
            SettingItem.Nav(
                "Falcon3-1B-Instruct",
                "Pick a quantisation — the dialog lists what the repo actually publishes",
                {
                    QuantPickerDialog.show(
                        this, "Falcon3-1B-Instruct", PrismSettings.MODEL_FALCON_1B_REPO
                    )
                },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),
            SettingItem.Nav(
                "Qwen2.5-1.5B (Expert)",
                "User-preferred high performance task bundle",
                { downloadModel("Qwen-1.5B", PrismSettings.MODEL_QWEN_1_5) },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),
            SettingItem.Toggle(
                "Answer With CakeChat",
                if (com.prism.launcher.cakechat.CakeChatInstall.state(this) ==
                    com.prism.launcher.cakechat.CakeChatInstall.State.TRAINED
                )
                    "Sam's local replies come from your trained CakeChat instead of the GGUF model"
                else
                    "Train CakeChat first — there are no pretrained weights to fall back on",
                PrismSettings.getUseCakeChat(),
                { PrismSettings.setUseCakeChat(it); refresh() },
                isEnabled = com.prism.launcher.cakechat.CakeChatInstall.state(this) ==
                    com.prism.launcher.cakechat.CakeChatInstall.State.TRAINED
            ),
            SettingItem.Nav(
                "CakeChat (Replika)",
                when (com.prism.launcher.cakechat.CakeChatInstall.state(this)) {
                    com.prism.launcher.cakechat.CakeChatInstall.State.ABSENT ->
                        "Download the source from GitHub — a conditioned seq2seq, trained on your own corpus"
                    com.prism.launcher.cakechat.CakeChatInstall.State.INSTALLED ->
                        "Installed but untrained — tap to supply a corpus and train it"
                    com.prism.launcher.cakechat.CakeChatInstall.State.TRAINED ->
                        "Trained and ready — tap to train again on a new corpus"
                },
                { openCakeChat() },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),
            SettingItem.Nav(
                "Phi-2 (Microsoft)",
                "High Intellect (2.7B params, ~1.5GB RAM)",
                { downloadModel("Phi-2", PrismSettings.MODEL_PHI_2) },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),

            SettingItem.Header("Visual Intelligence (Diffusion)"),
            SettingItem.Nav(
                "Search for Models",
                "Browse, search, and download text and image models from the Model Store",
                { startActivity(android.content.Intent(this, ModelStoreActivity::class.java)) }
            ),
            SettingItem.Nav(
                "Stable Diffusion v1.5",
                "Generate realistic images locally (~2GB RAM needed)",
                { downloadModel("SD-1.5", PrismSettings.MODEL_SD_1_5_CPU, isImageModel = true) },
                isEnabled = PrismSettings.getAiMode() == PrismSettings.AI_MODE_LOCAL
            ),
            // Every imported image checkpoint gets its own page, exactly as the video models do,
            // so its quantisation dropdown lives beside the model it belongs to rather than in a
            // list on the Models page.
            *PrismSettings.getImportedModels()
                .filter { it.type == PrismSettings.MODEL_TYPE_IMAGE }
                .map { model ->
                    SettingItem.Nav(
                        model.displayName,
                        com.prism.launcher.models.LocalModelActivity.summary(
                            com.prism.launcher.models.LocalModelActivity.IMAGE, model.path,
                        ),
                        {
                            com.prism.launcher.models.LocalModelActivity.open(
                                this,
                                com.prism.launcher.models.LocalModelActivity.IMAGE,
                                model.path,
                            )
                        },
                    )
                }.toTypedArray(),

            SettingItem.Header("AI Images"),
            run {
                // THE RESOLUTION IMAGECRAFT ASKS FOR, on the phone's own row style so it matches the
                // rest of the group. The list is shared with the catalog (ImageSize.CHOICES), which is
                // what keeps the desktop and the phone offering the same sizes -- a size one platform
                // can offer and the other cannot is how a setting becomes a platform difference.
                val sizes = com.prism.launcher.messaging.ImageSize.CHOICES
                val current = PrismSettings.getImageCraftSize()
                SettingItem.Picker(
                    "Image Resolution",
                    "What ImageCraft asks the image model for. A checkpoint trained at 512 is clamped " +
                        "to the largest size it can actually draw, and the page says when that happened.",
                    sizes.map { it.label },
                    sizes.indexOfFirst { it == current }.coerceAtLeast(0),
                    { idx ->
                        sizes.getOrNull(idx)?.let { PrismSettings.setImageCraftSize(it) }
                        refresh()
                    }
                )
            },

            SettingItem.Header("Nora (Brain-Based Generation)"),
            run {
                // Everything Nora lives on its own screen now. Brain size alone is nine coupled
                // numbers plus a cost readout, which does not belong interleaved with the
                // AI-model and messaging options it used to sit among.
                val g = com.prism.launcher.nora.NoraConfig.geometry
                SettingItem.Nav(
                    "Nora",
                    "Brain size, training, self-test, backup — " +
                        "${com.prism.launcher.nora.NoraGeometry.formatCount(g.totalNeurons)} neurons",
                    { startActivity(android.content.Intent(this, com.prism.launcher.nora.NoraSettingsActivity::class.java)) }
                )
            },

            SettingItem.Header("Aether (Second Brain-Based AI)"),
            SettingItem.Nav(
                "Aether",
                "Spiking neurons, not predictive coding — training, biotrain/biogen toggles",
                { startActivity(android.content.Intent(this, com.prism.launcher.aether.AetherSettingsActivity::class.java)) }
            ),

            SettingItem.Header("Response Behavior"),
            SettingItem.Toggle(
                "Stream Responses",
                "Show tokens as they're generated instead of waiting for the full reply",
                PrismSettings.getStreamingEnabled(),
                {
                    PrismSettings.setStreamingEnabled(it)
                    refresh()
                }
            ),
            SettingItem.TextInput(
                "Max Tokens",
                "Cap on generated tokens per response. -1 = unlimited (generate until the model stops)",
                PrismSettings.getMaxTokens().toString(),
                { PrismSettings.setMaxTokens(it.toIntOrNull() ?: -1) },
                isSingleLine = true
            ),
            SettingItem.Picker(
                "KV Cache Compression",
                "Compress conversation memory for GGUF models — trades a little accuracy for lower RAM use and longer context",
                listOf("Off (Full Precision)", "Light (Q8, ~2x smaller)", "Max (Q4, ~4x smaller)"),
                when (PrismSettings.getKvCacheQuant()) {
                    PrismSettings.KV_CACHE_Q8_0 -> 1
                    PrismSettings.KV_CACHE_Q4_0 -> 2
                    else -> 0
                },
                {
                    val value = when (it) {
                        1 -> PrismSettings.KV_CACHE_Q8_0
                        2 -> PrismSettings.KV_CACHE_Q4_0
                        else -> PrismSettings.KV_CACHE_F16
                    }
                    PrismSettings.setKvCacheQuant(value)
                    refresh()
                }
            ),
            run {
                // NPU IS ALWAYS LISTED, and that is the point of this block.
                //
                // It used to be hidden whenever the Hexagon backend was absent, which is most
                // builds -- so the answer to "why is there no NPU option?" was an empty space. The
                // option is shown now and, if it cannot be used, says exactly why for THIS chip:
                // the wrong Hexagon version, a build without the SDK, or a vendor llama.cpp has no
                // backend for at all. Those are three different answers and only one of them is
                // something the user could act on.
                val npu = com.prism.launcher.messaging.AndroidNpuReporter.capability()

                SettingItem.Picker(
                    "AI Backend",
                    buildString {
                        append(
                            "Which processor runs your models. NPU is used only when NPU is what " +
                                "you pick here and the model's format has a path to it. "
                        )
                        append(npu.summary())
                        append(System.lineSeparator() + System.lineSeparator())
                        append(
                            "TFLite and ONNX models can use the NPU on every vendor (Qualcomm, " +
                                "Exynos, Tensor, Dimensity, Kirin) through NNAPI. A GGUF can use " +
                                "Qualcomm's Hexagon DSP where the build includes it. Diffusion " +
                                "checkpoints cannot: stable-diffusion.cpp has no NPU backend. " +
                                "Anything that cannot use the NPU runs on the CPU or GPU and the " +
                                "page says so rather than pretending."
                        )
                    },
                    listOf("CPU", "GPU", "NPU"),
                    PrismSettings.getAiBackend().coerceIn(0, 2),
                    { idx ->
                        if (idx == PrismSettings.AI_BACKEND_NPU && !npu.usable) {
                            // Refused rather than accepted-and-ignored. Storing the choice would
                            // leave the picker reading "NPU" while every token came off the CPU.
                            // The message is per-workload, because "why can't I use my NPU" has a
                            // different answer for a GGUF than for an ONNX graph.
                            com.prism.launcher.theme.PrismDialogs.Builder(this)
                                .setTitle("NPU unavailable")
                                .setMessage(npu.detail())
                                .setPositiveButton("OK", null)
                                .show()
                            refresh()
                        } else if (idx == PrismSettings.AI_BACKEND_NPU) {
                            PrismSettings.setAiBackend(idx)
                            // The format-by-format table, shown once on choosing NPU: the user is
                            // about to run things that will or will not reach the accelerator, and
                            // finding out from a notification halfway through is too late.
                            com.prism.launcher.theme.PrismDialogs.Builder(this)
                                .setTitle("NPU on this device")
                                .setMessage(npu.detail())
                                .setPositiveButton("OK", null)
                                .show()
                            refresh()
                        } else {
                            PrismSettings.setAiBackend(idx)
                            refresh()
                        }
                    }
                )
            },
            SettingItem.Nav(
                "Prism Swap",
                "Lets Sam's local .gguf models spill onto disk when they don't fit in free RAM -- swap file size and activation thresholds" +
                    if (PrismSettings.getPrismSwapEnabled()) " (on)" else " (off)",
                { startActivity(android.content.Intent(this, com.prism.launcher.messaging.PrismSwapSettingsActivity::class.java)) }
            ),
            SettingItem.Nav(
                "Dataset Downloads",
                "Find and download training datasets from Hugging Face/GitHub for Nora and Aether" +
                    if (PrismSettings.getDatasetAutoDownloadEnabled()) " (automatic downloads on)" else "",
                { startActivity(android.content.Intent(this, com.prism.launcher.messaging.DatasetDownloadSettingsActivity::class.java)) }
            ),
            run {
                val intervalHours = listOf(1, 2, 4, 6, 12, 24)
                val nebulaActive = SlotPreferences().getAssignments().any { it is SlotAssignment.NebulaSocial }
                SettingItem.Picker(
                    "Nebula Post Generation Interval",
                    if (nebulaActive)
                        "How often the background service invents new Nebula personas/posts using your AI model."
                    else
                        "Add the Nebula Social page to a desktop slot to enable background post generation.",
                    intervalHours.map { "$it hour${if (it == 1) "" else "s"}" },
                    intervalHours.indexOf(PrismSettings.getNebulaGenerationIntervalHours()).coerceAtLeast(0),
                    { idx ->
                        PrismSettings.setNebulaGenerationIntervalHours(intervalHours[idx])
                        com.prism.launcher.social.SocialBotWorker.schedule(this)
                        refresh()
                    },
                    isEnabled = nebulaActive
                )
            },

            // Trusted devices sits next to the mesh settings rather than under privacy, because what it
            // configures is WHICH machines on the meshnet may receive this device's data -- it is a mesh
            // relationship, and finding it under privacy would suggest it is a local toggle.
            SettingItem.Header("Trusted devices"),
            SettingItem.Nav(
                "Manage trusted devices",
                "Devices allowed to receive your texts, browsing, clipboard and apps",
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.trusted.TrustedDevicesActivity::class.java
                        )
                    )
                }
            ),
            run {
                // The pairing code's length. A picker rather than free text: the useful range is small,
                // and the interesting number is not the length but what it is worth, which is shown.
                val lengths = listOf(4, 6, 8, 10, 12, 16, 24, 32)
                val current = PrismSettings.getPairingCodeLength()
                SettingItem.Picker(
                    "Pairing code length",
                    "Shown on the device that offers, typed on the device that accepts. Longer is " +
                        "harder to guess and harder to type.",
                    lengths.map { length ->
                        "$length characters  (~${com.prism.launcher.trusted.PairingCode.strengthBits(length)} bits)"
                    },
                    lengths.indexOf(current).coerceAtLeast(0),
                    { index -> PrismSettings.setPairingCodeLength(lengths[index]) }
                )
            },

            SettingItem.Header("Storage"),
            SettingItem.Nav(
                "Prism data folder",
                run {
                    val folder = com.prism.core.PrismPlatform.host.documentsDir()
                    val kind = if (com.prism.core.PrismStorage.configuredRoot() == null) "default" else "custom"
                    folder.absolutePath + " · " + kind + " · tap to move"
                },
                { dataFolderPicker.launch(null) }
            ),

            // Developer options is a top-level group rather than a row buried in another screen:
            // the bridge is a shell, and putting it one level deeper than the trusted devices it
            // depends on would make the feature hard to find at exactly the moment it is needed.
            SettingItem.Header("Developer options"),
            SettingItem.Nav(
                "Prism Debug Bridge",
                "Run a shell on a trusted device over the mesh. No USB or wireless debugging needed.",
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.pdb.PdbActivity::class.java
                        )
                    )
                }
            ),

            SettingItem.Header("Blocklist"),
            SettingItem.Nav(
                "Manage blocklist",
                "Add, remove, or import custom blocked domains",
                {
                    val intent = android.content.Intent(this, BlocklistActivity::class.java)
                    startActivity(intent)
                }
            ),
            SettingItem.Header("Decentralized Name System"),
            SettingItem.Nav(
                "Manage P2P DNS",
                "View and edit domain mappings in the mesh ledger",
                {
                    startActivity(android.content.Intent(this, com.prism.launcher.browser.P2pDnsActivity::class.java))
                }
            ),
            SettingItem.Nav(
                "P2P Web Hosting",
                "Host local folders as websites on the mesh",
                {
                    startActivity(android.content.Intent(this, com.prism.launcher.browser.P2pHostingActivity::class.java))
                }
            ),
            SettingItem.Header("System Health"),
            SettingItem.Nav(
                "Open Health & Repair",
                "Checks every subsystem that can fail quietly, and repairs what can be repaired",
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.health.SystemHealthActivity::class.java
                        )
                    )
                }
            ),
            SettingItem.Nav(
                "System Diagnostics",
                "Live terminal console and error logs",
                {
                    startActivity(android.content.Intent(this, DiagnosticsActivity::class.java))
                }
            ),

            SettingItem.Header("System Update"),
            SettingItem.Nav(
                "Update repositories",
                run {
                    val repositories = com.prism.launcher.update.UpdateCenter.Repositories.all()
                    "${repositories.size} GitHub repositor${if (repositories.size == 1) "y" else "ies"} · add a fork or discover them"
                },
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.update.UpdateRepositoriesActivity::class.java
                        )
                    )
                }
            ),
            SettingItem.Nav(
                "Check for updates",
                "Read every repository, quarantine the release, then install it if it passes",
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.update.UpdateCheckActivity::class.java
                        )
                    )
                }
            ),

            SettingItem.Header("Typography"),
            SettingItem.Picker(
                "Font Style",
                "Choose the default app & browser font",
                listOf("System Default", "Nasalization (Modern)", "Custom File (.ttf)"),
                when(PrismSettings.getFontStyle()) {
                    PrismSettings.FONT_STYLE_NASALIZATION -> 1
                    PrismSettings.FONT_STYLE_CUSTOM -> 2
                    else -> 0
                },
                { idx ->
                    val style = when(idx) {
                        1 -> PrismSettings.FONT_STYLE_NASALIZATION
                        2 -> PrismSettings.FONT_STYLE_CUSTOM
                        else -> PrismSettings.FONT_STYLE_DEFAULT
                    }
                    PrismSettings.setFontStyle(style)
                    // If Custom is selected but no path exists, prompt to pick
                    if (style == PrismSettings.FONT_STYLE_CUSTOM && PrismSettings.getCustomFontPath().isEmpty()) {
                        fontPicker.launch("*/*")
                    } else {
                        Toast.makeText(this, "Restart app to fully apply fonts", Toast.LENGTH_SHORT).show()
                    }
                }
            ),
            SettingItem.Nav(
                "Select Custom Font",
                "Load a .ttf or .otf file from storage",
                { fontPicker.launch("*/*") },
                isEnabled = PrismSettings.getFontStyle() == PrismSettings.FONT_STYLE_CUSTOM
            ),

            SettingItem.Toggle(
                "AI Search Summaries",
                "Summarise Prism search results with a model you run yourself. Needs an imported " +
                    "local model or an Ollama server — cloud models are deliberately not used.",
                PrismSettings.getSearchAiSummary(),
                { PrismSettings.setSearchAiSummary(it); refresh() }
            ),
            SettingItem.Nav(
                "Summary Status",
                com.prism.launcher.search.PrismSearchSummary.unavailableReason(),
                { refresh() },
                isEnabled = PrismSettings.getSearchAiSummary()
            ),

            // ── Prism Writer ─────────────────────────────────────────────────
            // ── Prism VR ─────────────────────────────────────────────────────
            // Ordinary rows, not a hosted Custom view: these have to be visible next to the Writer
            // switch below, and the standard renderer is the one that is known to draw here.
            SettingItem.Header("Prism VR"),
            SettingItem.Nav(
                "Open Prism VR",
                "The immersive stage — the Writer bubble is in it, to your right",
                {
                    runCatching {
                        startActivity(
                            android.content.Intent().setClassName(
                                this,
                                "com.prism.launcher.vr.VrActivity",
                            ),
                        )
                    }.onFailure {
                        Toast.makeText(this, "This build has no VR stage.", Toast.LENGTH_SHORT).show()
                    }
                },
            ),
            SettingItem.Toggle(
                "One hand",
                "The left controller and hand are not pointers in Prism VR",
                PrismSettings.getVrOneHand(),
                { PrismSettings.setVrOneHand(it); refresh() },
            ),
            SettingItem.Toggle(
                "Seated",
                "The arc hangs lower, for a chair rather than a standing user",
                PrismSettings.getVrSeated(),
                { PrismSettings.setVrSeated(it); refresh() },
            ),
            SettingItem.Toggle(
                "Reduced motion",
                "The carousel settles into a slot instead of stopping askew",
                PrismSettings.getVrReducedMotion(),
                { PrismSettings.setVrReducedMotion(it); refresh() },
            ),
            SettingItem.Toggle(
                "Hold to select",
                "A page press must be held before it counts, for a tremor",
                PrismSettings.getVrHoldToSelect(),
                { PrismSettings.setVrHoldToSelect(it); refresh() },
            ),
            SettingItem.Toggle(
                "Allow mining in a headset",
                "Off by default: hashing spends the frame budget and the battery Prism VR needs",
                PrismSettings.getMiningOnHeadset(),
                { PrismSettings.setMiningOnHeadset(it); refresh() },
            ),
            SettingItem.Toggle(
                "Passthrough",
                "The real room behind Prism's windows; off shows the theme's virtual room",
                PrismSettings.getVrPassthrough(),
                { PrismSettings.setVrPassthrough(it); refresh() },
            ),
            SettingItem.Toggle(
                "High-contrast panels",
                "Panel text at the theme's primary colour, 12% larger",
                PrismSettings.getVrHighContrast(),
                { PrismSettings.setVrHighContrast(it); refresh() },
            ),
            SettingItem.Toggle(
                "Room shell",
                "The launcher as a pinboard, app shelf, hotseat tray and Kinetic Halo around the workshop",
                PrismSettings.getVrRoomShell(),
                { PrismSettings.setVrRoomShell(it); refresh() },
            ),
            SettingItem.Nav(
                "Set up my room",
                if (PrismSettings.getVrRoomAnchor().isBlank()) "Choose the desk or the wall Prism's windows belong to"
                else "Anchored to your room — choose another surface, or forget it",
                {
                    runCatching {
                        startActivity(
                            android.content.Intent().setClassName(
                                this,
                                "com.prism.launcher.vr.VrActivity",
                            ).putExtra("com.prism.launcher.vr.ROOM_SETUP", true),
                        )
                    }.onFailure {
                        Toast.makeText(this, "This build has no VR stage.", Toast.LENGTH_SHORT).show()
                    }
                },
            ),
            SettingItem.Nav(
                "VR theme",
                run {
                    val id = PrismSettings.getVrThemeId()
                    val stage = com.prism.launcher.theme.PrismThemes.stageTheme()
                    if (id == com.prism.launcher.theme.PrismThemes.VR_THEME_FOLLOW) {
                        "Follows your theme (${stage.name}) — change it in Themes"
                    } else {
                        "${stage.name} — the stage's material, room and controls"
                    }
                },
                {
                    val all = com.prism.launcher.theme.PrismThemes.all()
                    val labels = ArrayList<String>()
                    labels += "Follow my theme (${com.prism.launcher.theme.PrismThemes.active().name})"
                    labels += all.map { it.name + " — " + it.description.take(56) }
                    com.prism.launcher.theme.PrismDialogs.Builder(this)
                        .setTitle("VR theme")
                        .setMessage(
                            "Workshop is the default: card stock panels, a felt bench and brushed " +
                                "aluminium keys. Follow applies whichever theme Prism is using.",
                        )
                        .setItems(labels.toTypedArray()) { _, which ->
                            val id = if (which == 0) {
                                com.prism.launcher.theme.PrismThemes.VR_THEME_FOLLOW
                            } else {
                                all[which - 1].id
                            }
                            com.prism.launcher.theme.PrismThemes.setStageTheme(id)
                            refresh()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                },
            ),
            SettingItem.Header("Prism Writer (Keyboard)"),
            // The switch IS the feature. On a headset it turns the in-room Writer panel (and its
            // bubble) on and off, which is the keyboard a Prism page can be typed on; on a phone it
            // makes Prism Writer the system IME, through PDB (`ime enable` / `ime set`) with a
            // privileged secure-settings write and the system picker as the last resort. See WriterIme.
            SettingItem.Toggle(
                if (writerEnabled()) "Disable Prism Writer" else "Enable Prism Writer",
                if (com.prism.launcher.writer.WriterIme.onHeadset(this))
                    "Prism Writer's own keyboard comes into the room: every fingertip the headset tracks types, " +
                        "a controller's ray types too, and it wears the Prism theme you chose."
                else com.prism.launcher.writer.WriterIme.summary(this),
                writerEnabled(),
                { enable ->
                    // On a phone the switch spawns a shell (`ime enable`/`ime set`) and may wait, so it
                    // runs off the UI thread; the row is rebuilt when the answer is known. On a headset it answers at once.
                    Thread({
                        // The headset branch of WriterIme answers immediately by turning the panel
                        // on, so nothing below runs there: PDB runs the `ime enable` / `ime set` pair
                        // on the phone, and the IME that comes up is Prism Writer's own multi-touch
                        // key surface.

                        val done = if (enable) {
                            com.prism.launcher.writer.WriterIme.enable(this)
                        } else {
                            com.prism.launcher.writer.WriterIme.disable(this)
                        }
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                if (done) {
                                    if (enable) (if (com.prism.launcher.writer.WriterIme.onHeadset(this)) "Prism Writer is in the room" else "Prism Writer is now your keyboard") else "Prism Writer is off"
                                } else {
                                    // Neither PDB nor a secure-settings write moved it, which on a
                                    // sideload means the `ime` command was refused this app's uid.
                                    if (com.prism.launcher.writer.WriterIme.onHeadset(this)) {
                                        "PDB could not select the keyboard; the Writer bubble is on in VR"
                                    } else {
                                        "Android did not allow the switch; the keyboard settings are open"
                                    }
                                },
                                Toast.LENGTH_LONG,
                            ).show()
                            refresh()
                        }
                    }, "prism-writer-ime").start()
                }
            ),
            SettingItem.Picker(
                "Keyboard Theme",
                "Follows the app you are typing in unless set explicitly",
                listOf("Follow system", "Always light", "Always dark"),
                when (PrismSettings.getWriterTheme()) {
                    PrismSettings.WRITER_THEME_LIGHT -> 1
                    PrismSettings.WRITER_THEME_DARK -> 2
                    else -> 0
                },
                { idx ->
                    PrismSettings.setWriterTheme(
                        when (idx) {
                            1 -> PrismSettings.WRITER_THEME_LIGHT
                            2 -> PrismSettings.WRITER_THEME_DARK
                            else -> PrismSettings.WRITER_THEME_SYSTEM
                        }
                    )
                    refresh()
                }
            ),
            SettingItem.Custom(
                (writerBackgroundGrid ?: com.prism.launcher.writer.WriterBackgroundGrid(this).also {
                    writerBackgroundGrid = it
                    it.onAddRequested = { writerBackgroundPicker.launch(arrayOf("image/*")) }
                    // Colour rows are enabled from this same flag, so the list has to be rebuilt
                    // when the active image changes -- otherwise they stay greyed out until the
                    // screen is reopened.
                    it.onActiveChanged = { _ -> refresh() }
                })
            ),
            SettingItem.Picker(
                "Keyboard Background Dim",
                "How much a background image is darkened so key labels stay readable",
                listOf("None", "Light", "Medium", "Heavy"),
                when (PrismSettings.getWriterBackgroundDim()) {
                    0 -> 0
                    in 1..25 -> 1
                    in 26..50 -> 2
                    else -> 3
                },
                { index ->
                    PrismSettings.setWriterBackgroundDim(
                        when (index) { 0 -> 0; 1 -> 20; 2 -> 40; else -> 65 }
                    )
                    writerBackgroundGrid?.refresh()
                    refresh()
                },
                isEnabled = PrismSettings.getWriterBackgroundImage().isNotBlank(),
            ),
            SettingItem.Nav(
                "Dictionary",
                "Your word lists and redefinitions",
                {
                    startActivity(
                        android.content.Intent(
                            this, com.prism.launcher.writer.WriterDictionaryActivity::class.java
                        )
                    )
                }
            ),
            SettingItem.Toggle(
                "Suggestion Strip",
                "Three candidates while you type, the likeliest in the middle",
                PrismSettings.getWriterSuggestions(),
                { PrismSettings.setWriterSuggestions(it); refresh() }
            ),
            hexColour(
                "Keyboard Colour",
                "The panel behind the keys. Blank follows the theme.",
                PrismSettings.getWriterPanelColor(),
                { PrismSettings.setWriterPanelColor(it) },
                enabled = PrismSettings.getWriterBackgroundImage().isBlank(),
            ),
            hexColour(
                "Key Colour",
                "The keys themselves. Blank follows the theme.",
                PrismSettings.getWriterKeyColor(),
                { PrismSettings.setWriterKeyColor(it) },
            ),
            hexColour(
                "Key Text Colour",
                "Letters and icons. Blank follows the theme.",
                PrismSettings.getWriterKeyTextColor(),
                { PrismSettings.setWriterKeyTextColor(it) },
            ),
            hexColour(
                "Accent Colour",
                "Return key, and the highlight on long-press alternates.",
                PrismSettings.getWriterAccentColor(),
                { PrismSettings.setWriterAccentColor(it) },
            ),
            hexColour(
                "Swipe Trail Colour",
                "The glide path. Blank uses the default red.",
                PrismSettings.getWriterTrailColor(),
                { PrismSettings.setWriterTrailColor(it) },
            ),
            SettingItem.Toggle(
                "Glowing Swipe Trail",
                "Draws the glide path with a soft glow",
                PrismSettings.getWriterTrailGlow(),
                { PrismSettings.setWriterTrailGlow(it); refresh() }
            ),
            SettingItem.Toggle(
                "Swipe Typing",
                "Glide across letters to write a whole word",
                PrismSettings.getWriterSwipeEnabled(),
                { PrismSettings.setWriterSwipeEnabled(it); refresh() }
            ),
            SettingItem.Toggle(
                "Autocorrect",
                "Fixes a word when it is finished, never while it is being typed",
                PrismSettings.getWriterAutocorrect(),
                { PrismSettings.setWriterAutocorrect(it); refresh() }
            ),
            SettingItem.Picker(
                "Key Vibration",
                "Strength of the tick under each key",
                listOf("Off", "Light", "Medium", "Strong"),
                when (PrismSettings.getWriterHapticsMs()) {
                    0 -> 0
                    in 1..10 -> 1
                    in 11..20 -> 2
                    else -> 3
                },
                { idx ->
                    PrismSettings.setWriterHapticsMs(listOf(0, 8, 14, 25)[idx])
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "AI Assisted Typing",
                "Needs an active model. Also enables the live-translate key on the keyboard.",
                PrismSettings.getWriterAiAssist(),
                { PrismSettings.setWriterAiAssist(it); refresh() }
            ),
            SettingItem.TextInput(
                "Translate Into",
                PrismSettings.getWriterTranslateTarget(),
                PrismSettings.getWriterTranslateTarget(),
                { PrismSettings.setWriterTranslateTarget(it); refresh() },
                isEnabled = PrismSettings.getWriterAiAssist(),
                isSingleLine = true
            ),
            SettingItem.Toggle(
                "Speak Translations",
                "Reads the translation aloud in the target language as well as typing it",
                PrismSettings.getWriterSpeakTranslation(),
                { PrismSettings.setWriterSpeakTranslation(it); refresh() },
                isEnabled = PrismSettings.getWriterAiAssist()
            ),

            // ── Mining ───────────────────────────────────────────────────────
            SettingItem.Header("Wallet Mining"),
            SettingItem.Picker(
                "Mining Mode",
                when (PrismSettings.getMiningMode()) {
                    PrismSettings.MINING_MODE_SOLO ->
                        "Solo: whole blocks only, and it needs your own full node"
                    PrismSettings.MINING_MODE_MESH ->
                        com.prism.launcher.wallet.MeshPool.unavailableReason()
                            ?: ("Mesh pool: this device holds the pool connection and shares the " +
                                "work with " + com.prism.launcher.wallet.MeshPool.memberCount() +
                                " peer(s)")
                    else ->
                        "Pool: paid per share, which is the only mode where anything happens on a phone"
                },
                // The mesh entry is listed whatever the mesh is doing, and refused on selection
                // instead of being hidden. A mode that vanishes gives a user nothing to act on;
                // one that explains what it needs tells them to turn the mesh on.
                listOf("Pool (Stratum)", "Solo (your own node)", "Mesh pool (share the connection)"),
                when (PrismSettings.getMiningMode()) {
                    PrismSettings.MINING_MODE_SOLO -> 1
                    PrismSettings.MINING_MODE_MESH -> 2
                    else -> 0
                },
                { idx ->
                    if (idx == 2 && !com.prism.launcher.wallet.MeshPool.isAvailable()) {
                        android.widget.Toast.makeText(
                            this,
                            com.prism.launcher.wallet.MeshPool.unavailableReason()
                                ?: "Mesh pooling is unavailable.",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        PrismSettings.setMiningMode(
                            when (idx) {
                                1 -> PrismSettings.MINING_MODE_SOLO
                                2 -> PrismSettings.MINING_MODE_MESH
                                else -> PrismSettings.MINING_MODE_POOL
                            }
                        )
                        // A device in mesh mode answers other people's coordinators even when it
                        // is not mining itself; that is what makes it a pool rather than a list of
                        // devices that happen to be mining.
                        com.prism.launcher.wallet.MeshPool.setMemberEnabled(idx == 2)
                    }
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Host Prism's Own Node",
                "Run the node on this device instead of connecting to one you already have. " +
                    "Forces pruned mode on every chain that supports it; chains that cannot " +
                    "prune need a 1-2 TB USB-C drive.",
                PrismSettings.getSelfHostNode(),
                { PrismSettings.setSelfHostNode(it); refresh() },
                isEnabled = PrismSettings.getMiningMode() == PrismSettings.MINING_MODE_SOLO
            ),
            SettingItem.TextInput(
                "Solo Node RPC URL",
                // Disabled rather than hidden when Prism hosts its own node: a field that vanishes
                // reads as a bug, whereas a greyed one with this subtitle explains itself.
                if (PrismSettings.getSelfHostNode())
                    "Not used — Prism is hosting its own node on 127.0.0.1"
                else PrismSettings.getSoloNodeUrl().ifBlank { "e.g. http://192.168.1.10:8332" },
                PrismSettings.getSoloNodeUrl(),
                { PrismSettings.setSoloNodeUrl(it); refresh() },
                isEnabled = PrismSettings.getMiningMode() == PrismSettings.MINING_MODE_SOLO &&
                    !PrismSettings.getSelfHostNode(),
                isSingleLine = true
            ),
            // ── Selling models ───────────────────────────────────────────────
            SettingItem.Header("Selling Models"),
            SettingItem.Toggle(
                "Check On Every Sale",
                "Check GitHub and Hugging Face the moment somebody buys, instead of waiting for " +
                    "the periodic sweep. If the model is not publicly downloadable the sale is " +
                    "approved and the buyer's payment is taken immediately. If it is, the listing " +
                    "is removed and you are told why — Prism only allows selling models you made.",
                ModelListingScanner.verifyOnSale(),
                { ModelListingScanner.setVerifyOnSale(it); refresh() }
            ),
            SettingItem.Picker(
                "Check Interval",
                // DISABLED RATHER THAN HIDDEN when checking on every sale. A control that
                // disappears reads as a bug and hides what the fallback cadence would be; a greyed
                // one with this subtitle says why it is not in use and what it would do if it were.
                if (ModelListingScanner.verifyOnSale())
                    "Not used — every sale is checked as it happens"
                else
                    "How often your listings are re-checked against GitHub and Hugging Face",
                scannerIntervals.map { "$it hour${if (it == 1) "" else "s"}" },
                scannerIntervals.indexOf(ModelListingScanner.intervalHours())
                    .coerceAtLeast(0),
                { idx -> ModelListingScanner.setIntervalHours(scannerIntervals[idx]); refresh() },
                isEnabled = !ModelListingScanner.verifyOnSale()
            ),

            SettingItem.TextInput(
                "Solo Node Credentials",
                // The same field means two different things depending on the toggle above, so the
                // subtitle has to say which one is in force.
                if (PrismSettings.getSelfHostNode())
                    "Credentials Prism's own node will be configured with (blank generates one)"
                else if (PrismSettings.getSoloNodeCredentials().isBlank()) "rpcuser:rpcpassword"
                else "Set",
                PrismSettings.getSoloNodeCredentials(),
                { PrismSettings.setSoloNodeCredentials(it); refresh() },
                isEnabled = PrismSettings.getMiningMode() == PrismSettings.MINING_MODE_SOLO,
                isSingleLine = true
            ),
            SettingItem.Toggle(
                "Compile Missing Libraries On Device",
                "EXPERIMENTAL. Lets Prism build mining libraries it does not ship, then load them " +
                    "into its own process.",
                PrismSettings.getExperimentalCompiler(),
                { wanted ->
                    // Enabling ALWAYS warns, every single time -- this is the largest trust
                    // decision the app makes, and a toggle that goes quiet after the first
                    // acceptance is how people forget it is on.
                    if (wanted) {
                        PrismDialogFactory.show(
                            this@SettingsActivity,
                            "This is highly experimental",
                            "Prism will download source code, compile it on this device, and load " +
                                "the result into its own process. Compiled code runs with EVERY " +
                                "permission Prism has — storage, network, notifications, the " +
                                "wallet.\n\n" +
                                "Source archives are checked against a pinned hash before " +
                                "anything is compiled, but you are still choosing to run code " +
                                "that was not reviewed or signed by anyone.\n\n" +
                                "Builds take a long time, run the CPU at full load, and may fail " +
                                "for reasons that are not obvious.",
                            positiveText = "I understand, enable it",
                            negativeText = "Leave it off",
                            onPositive = { PrismSettings.setExperimentalCompiler(true); refresh() },
                            onNegative = { refresh() },
                        )
                    } else {
                        PrismSettings.setExperimentalCompiler(false)
                        refresh()
                    }
                }
            ),
            SettingItem.TextInput(
                "Toolchain Pack URL",
                PrismSettings.getToolchainUrl().ifBlank {
                    "Not set — no clang pack is bundled or hosted yet"
                },
                PrismSettings.getToolchainUrl(),
                { PrismSettings.setToolchainUrl(it); refresh() },
                isEnabled = PrismSettings.getExperimentalCompiler(),
                isSingleLine = true
            ),
            SettingItem.Picker(
                "Mining Threads",
                "0 lets Prism pick from the core count, leaving one core for everything else",
                listOf("Automatic", "1", "2", "3", "4", "6", "8"),
                listOf(0, 1, 2, 3, 4, 6, 8).indexOf(PrismSettings.getMiningThreads()).coerceAtLeast(0),
                { idx -> PrismSettings.setMiningThreads(listOf(0, 1, 2, 3, 4, 6, 8)[idx]); refresh() }
            ),

            // ── OS Virtualization ────────────────────────────────────────────
            SettingItem.Header("OS Virtualization"),
            SettingItem.Toggle(
                "Virtualize Android apps",
                if (PrismSettings.getVirtualizeAndroidApps()) {
                    "On — apps open inside Prism, with their APK and data kept in Prism's " +
                        "encrypted vault. Not sandboxed from Prism, and Play Protect will not pass."
                } else {
                    "Runs an app's own code inside Prism instead of launching it normally. Its APK " +
                        "is backed up on first use and its data is encrypted at rest."
                },
                PrismSettings.getVirtualizeAndroidApps(),
                { enabled ->
                    PrismSettings.setVirtualizeAndroidApps(enabled)
                    // A guest that is already up would go on running behind a page that no longer
                    // boots one -- QEMU is a subprocess and outlives both the page and the app
                    // process, so nothing else would ever stop it.
                    if (enabled) runCatching {
                        com.prism.launcher.virtualization.VmController.get(this).stop()
                    }
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Run Windows and Linux programs",
                if (!PrismSettings.getWindowsMode()) {
                    "Turns the Virtualization page into a runner for 64-bit Windows (.exe) and Linux " +
                        "programs, through NINE -- nothing to install. Replaces the guest-OS view while on."
                } else {
                    "On -- the Virtualization page runs Windows and Linux x86-64 programs with NINE. " +
                        com.prism.launcher.virtualization.NineRuntime.describe()
                },
                PrismSettings.getWindowsMode(),
                { enabled ->
                    PrismSettings.setWindowsMode(enabled)
                    // The .exe chooser entry is a manifest component, toggled at runtime: leaving
                    // Prism in the Open-with list for a mode the user switched off would offer to
                    // open files it would then refuse.
                    // The chooser entry follows the virtualization PAGE, not this switch -- see
                    // ExeLaunchActivity.syncHandlerRegistration. Re-synced here anyway so the two
                    // cannot drift while Settings is open.
                    com.prism.launcher.virtualization.ExeLaunchActivity.syncHandlerRegistration(this)
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Enable Virtualization",
                "Route app launches through the virtualization page",
                PrismSettings.getVirtualizationEnabled(),
                {
                    PrismSettings.setVirtualizationEnabled(it)
                    refresh()
                }
            ),
            SettingItem.Picker(
                "Virtualization Mode",
                "Select the OS to run in the virtualization page",
                listOf("PrismOS (lightweight AOSP)", "Custom ISO"),
                if (PrismSettings.getVirtualizationMode() == PrismSettings.VIRT_MODE_PRISM_OS) 0 else 1,
                { idx ->
                    PrismSettings.setVirtualizationMode(if (idx == 0) PrismSettings.VIRT_MODE_PRISM_OS else PrismSettings.VIRT_MODE_CUSTOM_ISO)
                    refresh()
                },
                isEnabled = PrismSettings.getVirtualizationEnabled()
            ),
            SettingItem.Nav(
                "Select ISO File",
                PrismSettings.getCustomIsoPath().ifBlank { "No file selected" },
                { isoPicker.launch(arrayOf("application/octet-stream", "*/*")) },
                isEnabled = PrismSettings.getVirtualizationEnabled() &&
                    PrismSettings.getVirtualizationMode() == PrismSettings.VIRT_MODE_CUSTOM_ISO
            ),

            // ── The tour ─────────────────────────────────────────────────────
            SettingItem.Header("Getting started"),
            SettingItem.Nav(
                "Page picker swipe",
                PrismSettings.getPagePickerSwipe()?.let { trigger ->
                    "${trigger.label} — ${trigger.detail}. Tap to change."
                } ?: "Using the built-in vertical overscroll. Tap to define your own.",
                { startActivity(Intent(this, PagePickerSwipeActivity::class.java)) }
            ),
            SettingItem.Custom(pagePickerSensitivityRow()),
            SettingItem.Toggle(
                "Open page switcher from Settings",
                "Adds an Open page switcher button below and turns the swipe trigger off.",
                PrismSettings.getPagePickerFromSettings(),
                { enabled ->
                    PrismSettings.setPagePickerFromSettings(enabled)
                    refresh()
                }
            ),
            *if (PrismSettings.getPagePickerFromSettings()) arrayOf(
                SettingItem.Nav(
                    "Open page switcher",
                    "Opens the page picker now",
                    {
                        // The picker is an overlay in the launcher's window, which is behind this
                        // screen. CLEAR_TOP rather than finish(): a group screen is a SECOND
                        // SettingsActivity over the root one, so finishing it would reveal the
                        // root Settings page and the launcher would never resume to consume the
                        // request. Clearing to the launcher brings it back in one step.
                        PrismSettings.requestOpenPagePicker()
                        startActivity(
                            Intent(this, LauncherActivity::class.java).addFlags(
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            )
                        )
                        finish()
                    }
                )
            ) else emptyArray<SettingItem>(),
            SettingItem.Nav(
                "Take the tour again",
                "Every feature Prism has, and what each one costs",
                {
                    // Finishing Settings first, because the tour draws over the launcher and would
                    // otherwise be behind this screen.
                    PrismSettings.setOnboardingSeen(false)
                    android.widget.Toast.makeText(
                        this,
                        "The tour will start when you return to the home screen.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            ),

            // ── Handedness ───────────────────────────────────────────────────
            //
            // Outside every group above, so it lands under Other with the lock-screen controls.
            // This changes the direction of the whole app, not one screen; the switch applies to
            // the current window immediately and every other screen picks it up on resume.
            SettingItem.Header("Handedness"),
            SettingItem.Toggle(
                "Right-to-left layout",
                "Left-handed mode. Mirrors navigation, rows, sheets, dialogs and controls; text " +
                    "keeps its normal reading direction.",
                PrismSettings.getRtlLayout(),
                { enabled ->
                    PrismSettings.setRtlLayout(enabled)
                    PrismDirection.apply(this)
                    refresh()
                }
            ),

            // ── Lock screen ──────────────────────────────────────────────────
            //
            // Outside every group above, so it lands under Other. The credential controls come
            // first; the medical card follows in its own section because it is readable without
            // unlocking, and a reader is usually a stranger giving first aid.
            SettingItem.Header("Lock screen"),
            SettingItem.Nav(
                "Lock screen",
                when {
                    !com.prism.launcher.lock.LockStore.isConfigured() ->
                        "Off — set a PIN, password or pattern"
                    com.prism.launcher.lock.LockStore.hasDuress() ->
                        "On, with an emergency code set"
                    else -> "On — no emergency code yet"
                },
                { startActivity(Intent(this, com.prism.launcher.lock.LockSetupActivity::class.java)) }
            ),
            SettingItem.Toggle(
                "Lock screen enabled",
                "Turn Prism's own lock on or off. Android's system lock is separate and is never " +
                    "changed by this.",
                PrismSettings.getLockScreenEnabled() &&
                    com.prism.launcher.lock.LockStore.isConfigured(),
                { enabled ->
                    if (enabled) {
                        if (!com.prism.launcher.lock.LockStore.isConfigured()) {
                            startActivity(Intent(this, com.prism.launcher.lock.LockSetupActivity::class.java))
                        } else {
                            com.prism.launcher.lock.LockStore.setEnabled(true)
                            PrismSettings.setLockScreenEnabled(true)
                        }
                    } else {
                        // Both stores, not just one: a disabled setting with a configured credential
                        // left behind is exactly how the lock used to come back on its own.
                        com.prism.launcher.lock.LockStore.setEnabled(false)
                        PrismSettings.setLockScreenEnabled(false)
                        com.prism.launcher.lock.LockGate.reset(this)
                        com.prism.launcher.lock.DuressResponder.standDown(this)
                    }
                    refresh()
                },
                isEnabled = com.prism.launcher.lock.LockStore.isConfigured()
            ),
            SettingItem.Toggle(
                "Fingerprint unlock",
                "Offer the sensor on Prism's lock screen. A fingerprint can never trigger the " +
                    "emergency code.",
                PrismSettings.getLockBiometric(),
                { enabled -> PrismSettings.setLockBiometric(enabled); refresh() },
                isEnabled = com.prism.launcher.lock.LockStore.isConfigured() &&
                    com.prism.launcher.lock.LockGate.biometricAvailable(this)
            ),
            SettingItem.Toggle(
                "Depth effect",
                "Put the wallpaper's subject in front of the clock with on-device depth and " +
                    "segmentation. " + com.prism.launcher.lock.LockDepthEffect.summary(this),
                PrismSettings.getLockDepthEffect(),
                { enabled ->
                    PrismSettings.setLockDepthEffect(enabled)
                    if (enabled) {
                        com.prism.launcher.lock.LockDepthEffect.prepareAsync(this) { _, message ->
                            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                            refresh()
                        }
                    }
                    refresh()
                },
            ),
            SettingItem.Nav(
                "Emergency code",
                if (com.prism.launcher.lock.LockStore.hasDuress())
                    "Set — tap to change or remove it"
                else
                    "Not set — a second code that opens a decoy launcher and alerts your contacts",
                {
                    if (!com.prism.launcher.lock.LockStore.isConfigured()) {
                        Toast.makeText(this, "Set a lock screen first", Toast.LENGTH_SHORT).show()
                    } else {
                        startActivity(
                            Intent(this, com.prism.launcher.lock.LockSetupActivity::class.java)
                                .putExtra("step", "duress")
                        )
                    }
                },
                isEnabled = com.prism.launcher.lock.LockStore.isConfigured()
            ),
            SettingItem.Nav(
                "Leave decoy mode",
                if (com.prism.launcher.lock.DuressResponder.isActive)
                    "The decoy launcher is active — tap to return to the real one"
                else
                    "Only needed if an emergency unlock left the decoy launcher active",
                {
                    com.prism.launcher.lock.DuressResponder.standDown(this)
                    startActivity(
                        Intent(this, LauncherActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                    finish()
                },
                isEnabled = com.prism.launcher.lock.DuressResponder.isActive
            ),
            SettingItem.Header("Medical"),
            SettingItem.Toggle(
                "Show the medical card on the lock screen",
                "Readable without unlocking, which is the point — a paramedic cannot unlock it. " +
                    "Nothing is shown while every field below is empty.",
                PrismSettings.getMedicalOnLock(),
                { PrismSettings.setMedicalOnLock(it); refresh() },
                isEnabled = com.prism.launcher.lock.LockStore.isConfigured()
            ),
            SettingItem.Picker(
                "Blood type",
                com.prism.launcher.lock.MedicalRecord.get().bloodType.ifBlank { "Not set" },
                com.prism.launcher.lock.MedicalRecord.BLOOD_TYPES.map { it.ifBlank { "Not set" } },
                com.prism.launcher.lock.MedicalRecord.BLOOD_TYPES
                    .indexOf(com.prism.launcher.lock.MedicalRecord.get().bloodType)
                    .coerceAtLeast(0),
                { index ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(bloodType = com.prism.launcher.lock.MedicalRecord.BLOOD_TYPES[index])
                    )
                    refresh()
                }
            ),
            SettingItem.TextInput(
                "Severe allergies",
                com.prism.launcher.lock.MedicalRecord.get().allergies
                    .ifBlank { "Penicillin, peanuts, latex…" },
                com.prism.launcher.lock.MedicalRecord.get().allergies,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(allergies = value))
                    refresh()
                }
            ),
            SettingItem.TextInput(
                "Conditions",
                com.prism.launcher.lock.MedicalRecord.get().conditions
                    .ifBlank { "Epilepsy, diabetes, anticoagulants…" },
                com.prism.launcher.lock.MedicalRecord.get().conditions,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(conditions = value))
                    refresh()
                }
            ),
            SettingItem.TextInput(
                "Medications",
                com.prism.launcher.lock.MedicalRecord.get().medications.ifBlank { "None recorded" },
                com.prism.launcher.lock.MedicalRecord.get().medications,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(medications = value))
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Do not resuscitate",
                "Shown on the lock card as your stated wish. A phone screen is not an advance " +
                    "directive and clinicians will treat it as information, not instruction.",
                com.prism.launcher.lock.MedicalRecord.get().dnr,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(dnr = value))
                    refresh()
                }
            ),
            SettingItem.Toggle(
                "Organ donor",
                "Shown alongside the rest of the card.",
                com.prism.launcher.lock.MedicalRecord.get().organDonor,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(organDonor = value))
                    refresh()
                }
            ),
            SettingItem.TextInput(
                "Notes for a first responder",
                com.prism.launcher.lock.MedicalRecord.get().notes.ifBlank { "Anything else that changes treatment" },
                com.prism.launcher.lock.MedicalRecord.get().notes,
                { value ->
                    val record = com.prism.launcher.lock.MedicalRecord.get()
                    com.prism.launcher.lock.MedicalRecord.save(record.copy(notes = value))
                    refresh()
                }
            ),
            SettingItem.Nav(
                "Emergency contacts",
                com.prism.launcher.lock.EmergencyContacts.all().let { list ->
                    when (list.size) {
                        0 -> "None — add them from Messaging > Contacts"
                        1 -> list.first().name
                        else -> "${list.size} people"
                    }
                },
                {
                    android.widget.Toast.makeText(
                        this,
                        "Open Messaging, switch to Contacts, and choose someone.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            ),

            // ── Mouse ────────────────────────────────────────────────────────
            SettingItem.Header("Mouse"),
            SettingItem.Toggle(
                "Touchpad view",
                "Use a glowing touchpad instead of the mouse body",
                PrismSettings.getMouseTouchpad(),
                { enabled -> PrismSettings.setMouseTouchpad(enabled); refresh() }
            ),
            SettingItem.Picker(
                "Color style",
                "The palette of light that flows around the mouse, its buttons and its wheel",
                MouseGlow.styles().map { it.name },
                MouseGlow.styles().indexOfFirst { it.id == MouseGlow.selectedStyle().id }
                    .coerceAtLeast(0),
                { index ->
                    MouseGlow.styles().getOrNull(index)?.let { MouseGlow.selectStyle(it.id) }
                    refresh()
                }
            ),
            SettingItem.Custom(mouseFlowChooser()),
            SettingItem.Nav(
                "Create a color style",
                "Choose any number of colours and name the palette",
                {
                    startActivity(
                        Intent(this, com.prism.launcher.mouse.MouseColorStyleActivity::class.java)
                    )
                }
            ),
            SettingItem.Nav(
                "Create a color flow",
                "Write a Prism flow script to move the light your own way",
                {
                    startActivity(
                        Intent(this, com.prism.launcher.mouse.MouseFlowScriptActivity::class.java)
                    )
                }
            ),

            // ── Wireless displays ────────────────────────────────────────────
            //
            // Deliberately outside every group in GROUPS, so it lands under "Other": a display is
            // a local-network feature, not a launcher preference or a privacy switch.
            SettingItem.Header("Display"),
            // STAY ON FOREVER. The service below is what actually holds the wake lock; Android
            // starts it again from StayAwakeBootReceiver after a reboot, which is what makes the
            // switch outlive a restart instead of ending at the first one.
            SettingItem.Toggle(
                "Stay on forever",
                "Keep this device awake, with its screen lit, until you turn this off. The background service starts again by itself when the device is rebooted.",
                PrismSettings.getStayAwake(),
                { enabled ->
                    com.prism.launcher.power.StayAwake.setEnabled(this, enabled)
                    refresh()
                }
            ),
            // WHERE THE EMULATED SUIT GOES. The body tracker already reaches a receiver on this
            // machine and on the network with nothing configured; this is for one that is
            // neither, or that listens on a port of its own. A row here names an address and a
            // protocol, not an app, so anything on the other end works.
            SettingItem.TextInput(
                "Suit receivers",
                "Extra apps to send the tracked body to. One host:port per entry, separated by commas. Start an entry with slime://, vmc:// or vrchat:// to pick the protocol; a bare host:port is VMC. Leave empty for just this machine and the network.",
                PrismSettings.getSuitReceivers(),
                { PrismSettings.setSuitReceivers(it) },
                canBeEmpty = true,
            ),
            // The one interface-wide choice in this section: how much of the screen a page may
            // use. Same stored value the desktop reads, so a phone and a PC agree about it.
            SettingItem.Toggle(
                "Windowed pages",
                "Draw each page as a titled window with the desktop around it",
                PrismSettings.getWindowedPages(),
                { PrismSettings.setWindowedPages(it) }
            ),
            // The home screen as the room: pages on walls, the floor and the ceiling. Same stored
            // value the desktop reads.
            SettingItem.Toggle(
                "Augmented reality for all of Prism",
                "The home screen becomes your room: put each page on a wall, the floor or the ceiling, and it stays there",
                PrismSettings.getArEverywhere(),
                {
                    PrismSettings.setArEverywhere(it)
                    if (it) com.prism.launcher.ar.ArHomeActivity.flat = false
                    refresh()
                }
            ),
            // Greyed out until AR is on: it only means something there.
            SettingItem.Toggle(
                "Interact live",
                "Use a placed page where it is, instead of tapping it up into a movable window first",
                PrismSettings.getArInteractLive(),
                { PrismSettings.setArInteractLive(it) },
                isEnabled = PrismSettings.getArEverywhere(),
            ),
            // Same stored value the desktop reads.
            SettingItem.Toggle(
                "Talking portraits in Podcasts",
                "Show the host who is speaking instead of a show's cover: lips synced to the words, blinking, and breathing",
                PrismSettings.getPodcastTalkingPortraits(),
                { PrismSettings.setPodcastTalkingPortraits(it); refresh() }
            ),
            SettingItem.Nav(
                "Wireless displays",
                run {
                    val target = PrismSettings.getWirelessDisplayTargetName()
                    if (target.isBlank()) "Mirror this screen to a Prism device, TV or monitor"
                    else "Mirroring to $target"
                },
                {
                    startActivity(
                        Intent(this, com.prism.launcher.display.WirelessDisplaysActivity::class.java)
                    )
                }
            ),

            // What a headset controller does to the screen being shown. It sits next to the
            // display picker because it is only meaningful in stereoscopic mode.
            SettingItem.Nav(
                "Controller mapping",
                "Map the headset's triggers, sticks and buttons to actions, and write your own",
                {
                    startActivity(
                        Intent(this, com.prism.launcher.stereo.ControllerMapActivity::class.java)
                    )
                }
            ),

            // ── Minigames ───────────────────────────────────────────────────
            //
            // Echo Chamber's art direction is generated at 1024 × 1024, but a folder of PNGs and
            // two OBJ files replaces any part of it. The folder picker is Android's own tree
            // picker so the app is actually granted access to what it reads.
            SettingItem.Header("Minigames"),
            SettingItem.Toggle(
                "Use custom Echo Chamber assets",
                "Replace the generated 1024² textures and 3D meshes with your own folder",
                PrismSettings.getEchoChamberUseCustomAssets(),
                {
                    PrismSettings.setEchoChamberUseCustomAssets(it)
                    com.prism.launcher.minigames.EchoAssets.invalidate()
                    refresh()
                },
            ),
            SettingItem.Nav(
                "Echo Chamber assets folder",
                run {
                    val path = PrismSettings.getEchoChamberAssetPath()
                    if (path.isBlank()) "Generated 1024² textures and meshes"
                    else path.substringAfterLast('/').ifBlank { path }
                },
                { echoAssetPicker.launch(null) },
            ),
            SettingItem.Picker(
                "Echo Chamber difficulty",
                "How fast and how persistent the hunters are",
                com.prism.launcher.minigames.Echo.DIFFICULTY_LABELS,
                PrismSettings.getEchoChamberDifficulty(),
                { PrismSettings.setEchoChamberDifficulty(it) },
            ),
            SettingItem.Picker(
                "Echo Chamber hunters",
                "How many enemies share the maze with you",
                (1..5).map { it.toString() },
                PrismSettings.getEchoChamberEnemies() - 1,
                { PrismSettings.setEchoChamberEnemies(it + 1) },
            ),
            SettingItem.Picker(
                "Echo Chamber microphone sensitivity",
                "How loud a noise has to be to become a shout",
                listOf("Whisper friendly", "Normal", "Loud room"),
                when {
                    PrismSettings.getEchoChamberMicSensitivity() < 0.04f -> 0
                    PrismSettings.getEchoChamberMicSensitivity() > 0.08f -> 2
                    else -> 1
                },
                {
                    PrismSettings.setEchoChamberMicSensitivity(
                        when (it) { 0 -> 0.028f; 2 -> 0.10f; else -> 0.055f },
                    )
                },
            ),
            SettingItem.Nav(
                "Reset Echo Chamber assets",
                "Forget the custom folder and go back to the generated pack",
                {
                    PrismSettings.setEchoChamberUseCustomAssets(false)
                    PrismSettings.setEchoChamberAssetPath("")
                    com.prism.launcher.minigames.EchoAssets.invalidate()
                    refresh()
                    Toast.makeText(this, "Echo Chamber assets reset", Toast.LENGTH_SHORT).show()
                },
            ),
            SettingItem.Toggle(
                "Use custom Zombies assets",
                "Replace generated maps, meshes, 1024² textures and sounds with your own folder",
                PrismSettings.getZombiesUseCustomAssets(),
                {
                    PrismSettings.setZombiesUseCustomAssets(it)
                    com.prism.launcher.minigames.ZombiesAssets.invalidate()
                    refresh()
                },
            ),
            SettingItem.Nav(
                "Zombies assets folder",
                run {
                    val path = PrismSettings.getZombiesAssetPath()
                    if (path.isBlank()) "Generated baseline maps, meshes, textures and sounds"
                    else path.substringAfterLast('/').ifBlank { path }
                },
                { zombiesAssetPicker.launch(null) },
            ),
            SettingItem.Nav(
                "Reset Zombies assets",
                "Forget the custom folder and go back to the generated baseline pack",
                {
                    PrismSettings.setZombiesUseCustomAssets(false)
                    PrismSettings.setZombiesAssetPath("")
                    com.prism.launcher.minigames.ZombiesAssets.invalidate()
                    refresh()
                    Toast.makeText(this, "Zombies assets reset", Toast.LENGTH_SHORT).show()
                },
            ),

            // ── GameCraft ─────────────────────────────────────────────────────
            //
            // A game generator is a MODEL, so its import belongs in Settings. A ModelCraft run
            // registers its own folder automatically; this row is for one made elsewhere or carried
            // over on a stick. A folder is required because a game model is two files, not one.
            SettingItem.Header("GameCraft"),
            SettingItem.Nav(
                "Mesh generator model",
                run {
                    val active = com.prism.launcher.assetcraft.AssetCraft.activeGame()
                    if (active == null) "None active — GameCraft needs one before it can make anything"
                    else "${active.name} · ${active.detail}"
                },
                { pickActiveGameModel() },
            ),
            SettingItem.Nav(
                "Import game generator model",
                "Choose a folder holding a ModelCraft game export (game_model.json and its weights)",
                { gameModelFolderPicker.launch(null) },
            ),

            // ── Stremio ──────────────────────────────────────────────────────
            //
            // Deliberately NOT in any group in GROUPS, so groupOf() drops it into "Other" -- which
            // is where it was asked for. Two rows rather than one screen with tabs: adding a
            // repository and installing an add-on are separate decisions, and a user who has not
            // added a repository has nothing to install.
            SettingItem.Header("Stremio"),
            SettingItem.Nav(
                "Stremio repositories",
                StremioStore.repositories().size.let { count ->
                    when (count) {
                        0 -> "None yet — a repository is a list of add-ons"
                        1 -> "1 repository"
                        else -> "$count repositories"
                    }
                },
                {
                    startActivity(
                        Intent(this, com.prism.launcher.stremio.StremioRepositoriesActivity::class.java)
                    )
                }
            ),
            SettingItem.Nav(
                "Stremio add-ons",
                StremioStore.installed().size.let { count ->
                    when (count) {
                        0 -> "None installed — their catalogs appear in Lyke's search"
                        1 -> "1 add-on installed"
                        else -> "$count add-ons installed"
                    }
                },
                {
                    startActivity(
                        Intent(this, com.prism.launcher.stremio.StremioAddonsActivity::class.java)
                    )
                }
            ),
            SettingItem.Nav(
                "Torrent & Debrid",
                com.prism.launcher.stremio.StremioPlaybackSettings.summary(),
                {
                    startActivity(
                        Intent(this, com.prism.launcher.stremio.StremioPlaybackActivity::class.java)
                    )
                }
            )
        ) + handheldRows()
    }

    /**
     * The Handheld section.
     *
     * EMPTY ON ANYTHING THAT IS NOT A CONSOLE, which is what keeps this feature invisible on a phone
     * rather than merely irrelevant: a section with no rows is skipped by the list, and a header with
     * nothing under it would be a worse answer than no header.
     */
    private fun handheldRows(): List<SettingItem> =
        com.prism.launcher.handheld.HandheldSettingsRows.items(
            activity = this,
            onChanged = { refresh() },
            requestBluetooth = { requestHandheldBluetooth() },
        )

    /** Asks for BLUETOOTH_CONNECT on the releases that have it, then starts the server. */
    private fun requestHandheldBluetooth() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            bluetoothPermission.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            com.prism.launcher.handheld.HandheldBluetoothService.start(this)
        }
    }

    /**
     * A colour as a hex code.
     *
     * TEXT RATHER THAN A LIST OF PRESETS, because a preset list can only ever offer the handful of
     * colours somebody thought of. Blank means "unset", which is how every one of these falls back
     * to the light/dark palette — see PrismSettings, where 0 carries that meaning.
     *
     * Accepts `#RRGGBB`, `RRGGBB`, `#AARRGGBB`, with or without the hash. Anything unparseable is
     * REJECTED RATHER THAN GUESSED AT: silently keeping the old colour after the user typed a new
     * one looks like the setting is broken, so a bad code clears back to "follow the theme" and
     * says so in the subtitle.
     */
    private fun hexColour(
        title: String,
        subtitle: String,
        current: Int,
        onChanged: (Int) -> Unit,
        enabled: Boolean = true,
    ): SettingItem = SettingItem.TextInput(
        title,
        if (enabled) subtitle else "Turned off while a background image is active",
        if (current == 0) "" else String.format("#%06X", current and 0xFFFFFF),
        { typed ->
            val cleaned = typed.trim().removePrefix("#")
            val parsed = when {
                cleaned.isEmpty() -> 0
                cleaned.length == 6 || cleaned.length == 8 ->
                    cleaned.toLongOrNull(16)?.let { value ->
                        // A six-digit code has no alpha; opaque is the only sensible reading.
                        if (cleaned.length == 6) (0xFF000000L or value).toInt() else value.toInt()
                    } ?: 0
                else -> 0
            }
            onChanged(parsed)
            refresh()
        },
        isEnabled = enabled,
        isSingleLine = true,
    )

    private fun onItemClick(item: SettingItem, position: Int) {
        when (item) {
            // Hosted views handle their own touches; listed so the compiler keeps
            // checking that every other case is covered.
            is SettingItem.Custom -> Unit
            is SettingItem.Toggle -> {
                item.value = !item.value
                item.onChanged(item.value)
                refresh()
            }
            is SettingItem.Picker -> {
                // A LISTVIEW INSIDE THE DIALOG'S SCROLLVIEW MEASURES AS ONE ROW. The dialog
                // factory wraps custom views in a ScrollView so tall forms stay reachable; a
                // nested ListView then reports only enough height for its first item, which hid
                // every picker option after the first (including Cloud API and Local Cloud
                // (Ollama)). A plain vertical group measures all of its children, and the
                // dialog's ScrollView still handles long lists.
                val choices = android.widget.RadioGroup(this).apply {
                    orientation = android.widget.RadioGroup.VERTICAL
                    val pad = (8 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                }
                item.options.forEachIndexed { index, label ->
                    val button = android.widget.RadioButton(this).apply {
                        id = View.generateViewId()
                        text = label
                        setTextColor(resolveAttr(com.prism.launcher.R.attr.prismTextPrimary))
                        setOnClickListener {
                            item.currentSelection = index
                            item.onChanged(index)
                            this@SettingsActivity.refresh()
                        }
                    }
                    choices.addView(
                        button,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ),
                    )
                    if (index == item.currentSelection) choices.check(button.id)
                }
                PrismDialogFactory.show(
                    this,
                    item.title,
                    "Choose an option:",
                    onPositive = {},
                    customView = choices,
                )
            }
            is SettingItem.TextInput -> {
                val input = EditText(this).apply {
                    val p = (16 * resources.displayMetrics.density).toInt()
                    setPadding(p, p, p, p)
                    setTextColor(resolveAttr(R.attr.prismTextPrimary))
                    setHintTextColor(resolveAttr(R.attr.prismTextSecondary))
                    
                    if (item.isSingleLine) {
                        isSingleLine = true
                        maxLines = 1
                    }
                    if (item.isEncoded) {
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    } else {
                        inputType = InputType.TYPE_CLASS_TEXT
                    }
                    setText(item.value)
                }
                PrismDialogFactory.show(
                    this,
                    item.title,
                    item.subtitle,
                    onPositive = {
                        val newValue = input.text.toString().trim()
                        if (newValue.isNotEmpty() || item.canBeEmpty) {
                            item.value = newValue
                            item.onChanged(newValue)
                            this@SettingsActivity.refresh()
                        }
                    },
                    customView = FrameLayout(this).apply {
                        val pad = (24 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, pad)
                        addView(input)
                    }
                )
            }
            is SettingItem.Nav -> {
                item.onClick()
            }
            is SettingItem.Header -> {} 
        }
    }

    private fun showPrismNodesDialog() {
        if (!PrismSettings.getVpnTunnelingEnabled() ||
            PrismSettings.getVpnMode() != PrismSettings.VPN_MODE_PRISM ||
            PrismSettings.getPrismVpnRole() != PrismSettings.PRISM_ROLE_SERVER
        ) return

        val nodes = mutableListOf<com.prism.core.MeshTransport.Node>()
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = nodes.size
            override fun getItem(position: Int) = nodes[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val node = nodes[position]
                val row = convertView ?: LayoutInflater.from(this@SettingsActivity)
                    .inflate(android.R.layout.simple_list_item_2, parent, false)
                row.findViewById<TextView>(android.R.id.text1).apply {
                    text = node.name
                    setTextColor(com.prism.launcher.nora.IosUi.label(this@SettingsActivity))
                }
                row.findViewById<TextView>(android.R.id.text2).apply {
                    text = node.address + (node.serverPort?.let { ":$it" } ?: "") + " · " + node.latency + " ms"
                    setTextColor(com.prism.launcher.nora.IosUi.secondaryLabel(this@SettingsActivity))
                }
                return row
            }
        }
        val list = android.widget.ListView(this).apply {
            this.adapter = adapter
            setOnItemLongClickListener { _, _, position, _ ->
                showPrismNodeActions(nodes[position]) {
                    nodes.clear()
                    nodes.addAll(com.prism.core.MeshTransport.nodes())
                    adapter.notifyDataSetChanged()
                }
                true
            }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 8)
            addView(list, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (560 * resources.displayMetrics.density).toInt(),
            ))
        }
        val dialog = PrismDialogFactory.show(
            this,
            "Prism nodes",
            "Nodes recently connected to this Prism mesh server. Long-press a node for actions.",
            customView = content,
        )
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var refreshNodes: Runnable
        var scanRounds = 8
        refreshNodes = Runnable {
            nodes.clear()
            nodes.addAll(com.prism.core.MeshTransport.nodes())
            adapter.notifyDataSetChanged()
            if (scanRounds-- > 0 && dialog.isShowing) handler.postDelayed(refreshNodes, 700L)
        }
        dialog.setOnDismissListener { handler.removeCallbacks(refreshNodes) }
        com.prism.core.MeshTransport.discover()
        handler.post(refreshNodes)
    }

    private fun showPrismNodeActions(
        node: com.prism.core.MeshTransport.Node,
        refresh: () -> Unit,
    ) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(24, 20, 24, 20)
        }
        lateinit var actionDialog: AlertDialog

        fun iconAction(description: String, icon: Int, tint: Int, action: () -> Boolean) {
            val button = android.widget.ImageButton(this).apply {
                contentDescription = description
                setImageResource(icon)
                setColorFilter(tint)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                isEnabled = node.id.isNotBlank()
                alpha = if (isEnabled) 1f else 0.35f
                setOnClickListener {
                    val succeeded = action()
                    actionDialog.dismiss()
                    refresh()
                    Toast.makeText(
                        this@SettingsActivity,
                        when {
                            !succeeded -> "Could not apply the node action."
                            description == "Kick node" -> "Node disconnected."
                            else -> "Node disconnected and permanently banned."
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            val size = (56 * resources.displayMetrics.density).toInt()
            content.addView(button, LinearLayout.LayoutParams(size, size))
        }

        iconAction(
            "Kick node",
            android.R.drawable.ic_menu_close_clear_cancel,
            android.graphics.Color.rgb(255, 205, 55),
        ) {
            com.prism.core.MeshTransport.kickNode(node.id)
        }
        iconAction(
            "Ban node permanently",
            android.R.drawable.ic_delete,
            android.graphics.Color.rgb(220, 55, 60),
        ) {
            com.prism.core.MeshTransport.banNode(node.id)
        }

        actionDialog = PrismDialogFactory.show(
            this,
            node.name,
            "Kick disconnects this node. Ban also blocks its Prism app identity from rejoining this server.",
            positiveText = null,
            negativeText = "Cancel",
            customView = content,
        )
        actionDialog.window?.let { window ->
            window.setGravity(android.view.Gravity.BOTTOM)
            window.setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    private fun showServerFleetManager() {
        val servers = PrismSettings.getPrismServers()
        val nearby = mutableListOf<com.prism.core.MeshTransport.Node>()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var refreshNearby: Runnable
        var scanRounds = 8
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        lateinit var fleetDialog: AlertDialog

        val addBtn = android.widget.Button(this).apply {
            text = "+ ADD PRISM SERVER"
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setTextColor(com.prism.launcher.nora.IosUi.accent(this@SettingsActivity))
            setOnClickListener {
                fleetDialog.dismiss()
                showServerEditor(null)
            }
        }
        container.addView(addBtn)

        val list = android.widget.ListView(this).apply {
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount(): Int = servers.size
                override fun getItem(p0: Int) = servers[p0]
                override fun getItemId(p0: Int) = p0.toLong()
                override fun getView(idx: Int, convertView: android.view.View?, parent: android.view.ViewGroup?): android.view.View {
                    val s = servers[idx]
                    val view = convertView ?: android.view.LayoutInflater.from(this@SettingsActivity).inflate(android.R.layout.simple_list_item_2, parent, false)
                    val t1 = view.findViewById<android.widget.TextView>(android.R.id.text1)
                    val t2 = view.findViewById<android.widget.TextView>(android.R.id.text2)
                    
                    t1.text = buildString {
                        if (s.isActive) append("● ")
                        append(s.name)
                        if (s.isActive) append(" (ACTIVE)")
                        if (s.isBridged) append(" · BRIDGED")
                    }
                    t1.setTextColor(if (s.isActive || s.isBridged) com.prism.launcher.nora.IosUi.accent(this@SettingsActivity) else com.prism.launcher.nora.IosUi.label(this@SettingsActivity))
                    t2.text = "${s.address}:${s.port} | User: ${s.username}"
                    t2.setTextColor(com.prism.launcher.nora.IosUi.secondaryLabel(this@SettingsActivity))
                    
                    view.setOnClickListener {
                        servers.forEach { it.isActive = false }
                        s.isActive = true
                        PrismSettings.setPrismServers(servers)
                        this@SettingsActivity.refresh()
                        fleetDialog.dismiss()
                        showServerFleetManager() // Refresh
                    }
                    
                    view.setOnLongClickListener {
                        showServerActions(s, fleetDialog)
                        true
                    }
                    return view
                }
            }
        }
        
        container.addView(list, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            (360 * resources.displayMetrics.density).toInt(),
        ))

        val nearbyTitle = TextView(this).apply {
            text = "NEARBY PRISM SERVERS"
            textSize = 12f
            setTextColor(com.prism.launcher.nora.IosUi.accent(this@SettingsActivity))
            setPadding(4, 16, 4, 4)
        }
        container.addView(nearbyTitle)
        val nearbyList = android.widget.ListView(this).apply {
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount(): Int = nearby.size
                override fun getItem(position: Int) = nearby[position]
                override fun getItemId(position: Int): Long = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                    val node = nearby[position]
                    val view = convertView ?: LayoutInflater.from(this@SettingsActivity)
                        .inflate(android.R.layout.simple_list_item_2, parent, false)
                    view.findViewById<TextView>(android.R.id.text1).text = node.name
                    val protocol = node.serverProtocol?.uppercase() ?: "PRISM"
                    view.findViewById<TextView>(android.R.id.text2).text =
                        "${node.address}:${node.serverPort} · $protocol" +
                            if (node.serverProtocol == "wireguard") " · peer invite required" else " · Tap to add"
                    return view
                }
            }
            setOnItemClickListener { _, _, position, _ ->
                val node = nearby[position]
                if (node.serverProtocol == "wireguard") {
                    Toast.makeText(
                        this@SettingsActivity,
                        "WireGuard server found. Import a peer config from that server to connect.",
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnItemClickListener
                }
                val updated = PrismSettings.getPrismServers().toMutableList()
                if (updated.none { it.address == node.address && it.port == node.serverPort }) {
                    updated += PrismSettings.PrismServer(
                        name = node.name,
                        address = node.address,
                        port = node.serverPort ?: return@setOnItemClickListener,
                        username = "",
                        password = "",
                    )
                    PrismSettings.setPrismServers(updated)
                    refresh()
                }
                fleetDialog.dismiss()
                showServerFleetManager()
            }
        }
        container.addView(nearbyList, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            (180 * resources.displayMetrics.density).toInt(),
        ))
        val scanButton = android.widget.Button(this).apply {
            text = "Scan Wi-Fi again"
            setOnClickListener {
                com.prism.core.MeshTransport.discover()
                scanRounds = 8
                handler.removeCallbacks(refreshNearby)
                handler.post(refreshNearby)
            }
        }
        container.addView(scanButton)
        
        fleetDialog = PrismDialogFactory.show(
            this,
            "Prism Server Fleet",
            if (PrismSettings.isPrismBridgeRole()) {
                "Select an active server, or long-press one to include it in the bridge. " +
                    "Bridged servers share their P2P DNS, hosted sites, mirrors and Lyke videos."
            } else {
                "Select an active server or long-press for server actions."
            },
            customView = container,
        )
        if (PrismSettings.isPrismBridgeRole()) {
            // The fleet manager is the natural place to refresh: the user is looking at exactly
            // the servers the bridge reads.
            Thread {
                runCatching { com.prism.launcher.vpn.FleetBridge.refresh() }
            }.apply { isDaemon = true }.start()
        }
        refreshNearby = Runnable {
            val saved = PrismSettings.getPrismServers()
            nearby.clear()
            nearby.addAll(
                com.prism.core.MeshTransport.nodes().filter { node ->
                    node.serverPort != null && saved.none {
                        it.address == node.address && it.port == node.serverPort
                    }
                },
            )
            (nearbyList.adapter as android.widget.BaseAdapter).notifyDataSetChanged()
            if (scanRounds-- > 0 && fleetDialog.isShowing) handler.postDelayed(refreshNearby, 700L)
        }
        fleetDialog.setOnDismissListener { handler.removeCallbacks(refreshNearby) }
        com.prism.core.MeshTransport.discover()
        handler.post(refreshNearby)
    }

    private fun showAddServerDialog() {
        showServerEditor(null)
    }

    private fun showServerActions(server: PrismSettings.PrismServer, fleetDialog: AlertDialog) {
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
        }
        lateinit var actionDialog: AlertDialog

        fun addAction(label: String, color: Int, action: () -> Unit) {
            val button = android.widget.Button(this).apply {
                text = label
                textSize = 17f
                setTextColor(color)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                minHeight = (52 * resources.displayMetrics.density).toInt()
                setOnClickListener {
                    actionDialog.dismiss()
                    action()
                }
            }
            actions.addView(button, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
            val divider = View(this).apply {
                setBackgroundColor(android.graphics.Color.LTGRAY)
                alpha = 0.35f
            }
            actions.addView(divider, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density).toInt().coerceAtLeast(1),
            ))
        }

        if (PrismSettings.isPrismBridgeRole()) {
            addAction(
                if (server.isBridged) "Remove from bridge" else "Include in bridge",
                com.prism.launcher.nora.IosUi.accent(this),
            ) {
                PrismSettings.setServerBridged(server.id, !server.isBridged)
                refresh()
                fleetDialog.dismiss()
                showServerFleetManager()
            }
        }
        addAction("Edit", com.prism.launcher.nora.IosUi.accent(this)) {
            fleetDialog.dismiss()
            showServerEditor(server)
        }
        addAction("Test connection", com.prism.launcher.nora.IosUi.accent(this)) {
            testServerInPopup(server)
        }
        addAction("Delete", android.graphics.Color.rgb(220, 65, 70)) {
            com.prism.launcher.vpn.PrismServerClient.delete(server.id)
            refresh()
            fleetDialog.dismiss()
            showServerFleetManager()
        }

        actionDialog = PrismDialogFactory.show(
            this,
            server.name.ifBlank { "Prism server" },
            "",
            positiveText = null,
            negativeText = "Cancel",
            customView = actions,
        )
        actionDialog.window?.let { window ->
            window.setGravity(android.view.Gravity.BOTTOM)
            window.setLayout(
                android.view.WindowManager.LayoutParams.MATCH_PARENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    private fun showServerEditor(existing: PrismSettings.PrismServer?) {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
        }

        val nameInput = EditText(this).apply {
            hint = "Server Name (e.g. Home Lab)"
            setText(existing?.name.orEmpty())
        }
        val ipInput = EditText(this).apply {
            hint = "Target IP/Hostname"
            setText(existing?.address.orEmpty())
        }
        val portInput = EditText(this).apply {
            hint = "Port (Default 8888)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(existing?.port?.toString().orEmpty())
        }
        val userInput = EditText(this).apply {
            hint = "Username"
            setText(existing?.username.orEmpty())
        }
        val passInput = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(existing?.password.orEmpty())
        }
        val testResult = TextView(this).apply {
            visibility = View.GONE
            textSize = 14f
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(0, pad, 0, pad)
        }
        
        layout.addView(nameInput)
        layout.addView(ipInput)
        layout.addView(portInput)
        layout.addView(userInput)
        layout.addView(passInput)
        layout.addView(testResult)

        val dialog = com.prism.launcher.theme.PrismDialogs.Builder(this, R.style.Theme_PrismSettings)
            .setTitle(if (existing == null) "Add Prism Server" else "Edit Prism Server")
            .setMessage("Enter your server credentials below.")
            .setView(layout)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Test", null)
            .setPositiveButton("OK", null)
            .create()

        dialog.setOnDismissListener {
            if (!isFinishing) showServerFleetManager()
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val candidate = serverFromFields(
                    existing, nameInput, ipInput, portInput, userInput, passInput,
                )
                testResult.visibility = View.VISIBLE
                testResult.setTextColor(android.graphics.Color.DKGRAY)
                testResult.text = "Testing connection..."
                testServer(candidate) { result ->
                    if (!dialog.isShowing) return@testServer
                    val connected = result is com.prism.launcher.vpn.PrismServerClient.Result.Connected
                    testResult.setTextColor(
                        if (connected) android.graphics.Color.rgb(46, 150, 82)
                        else android.graphics.Color.rgb(210, 55, 60),
                    )
                    testResult.text = result.message
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim()
                val address = ipInput.text.toString().trim()
                if (name.isEmpty() || address.isEmpty()) {
                    Toast.makeText(this, "Enter a server name and address.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                com.prism.launcher.vpn.PrismServerClient.save(
                    serverFromFields(existing, nameInput, ipInput, portInput, userInput, passInput),
                )
                refresh()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun serverFromFields(
        existing: PrismSettings.PrismServer?,
        name: EditText,
        address: EditText,
        port: EditText,
        username: EditText,
        password: EditText,
    ) = PrismSettings.PrismServer(
        id = existing?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.text.toString().trim(),
        address = address.text.toString().trim(),
        port = port.text.toString().toIntOrNull() ?: 8888,
        username = username.text.toString(),
        password = password.text.toString(),
        isActive = existing?.isActive ?: false,
    )

    private fun testServerInPopup(server: PrismSettings.PrismServer) {
        val progress = com.prism.launcher.theme.PrismDialogs.Builder(this, R.style.Theme_PrismSettings)
            .setTitle("Testing connection")
            .setView(android.widget.ProgressBar(this).apply {
                isIndeterminate = true
                val pad = (24 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            })
            .setCancelable(false)
            .show()
        testServer(server) { result ->
            progress.dismiss()
            if (isFinishing) return@testServer
            val connected = result is com.prism.launcher.vpn.PrismServerClient.Result.Connected
            val message = TextView(this).apply {
                text = result.message
                textSize = 16f
                setTextColor(
                    if (connected) android.graphics.Color.rgb(46, 150, 82)
                    else android.graphics.Color.rgb(210, 55, 60),
                )
            }
            PrismDialogFactory.show(
                this,
                if (connected) "Connection successful" else "Connection failed",
                "",
                customView = message,
            )
        }
    }

    private fun testServer(
        server: PrismSettings.PrismServer,
        onResult: (com.prism.launcher.vpn.PrismServerClient.Result) -> Unit,
    ) {
        Thread({
            val result = com.prism.launcher.vpn.PrismServerClient.probe(server)
            runOnUiThread { onResult(result) }
        }, "prism-server-probe").apply { isDaemon = true }.start()
    }

    /**
     * Adds a single seed without making the user hand-edit the whole list.
     *
     * Prefixes a bare host with https:// rather than rejecting it: someone adding a seed types
     * "example.com", and refusing that on a technicality is the kind of thing that makes a
     * feature feel broken when it is merely pedantic.
     */
    /**
     * Shows every seed a crawl would start from, grouped by where it came from.
     *
     * Grouped rather than merged because the three sources behave differently: the user's are
     * permanent and hand-edited, the crawler's are automatic and subject to the retention cap, and
     * the built-ins are a floor that cannot be removed. A flat list would hide which of those an
     * entry belongs to, and therefore whether clearing discoveries would remove it.
     *
     * Scrollable by construction (AlertDialog scrolls its message), and capped at a readable
     * number per section with a count of the remainder -- an unlimited retention setting can make
     * this list tens of thousands of lines long.
     */
    private fun showSeedList() {
        val shown = 200
        fun section(title: String, items: List<String>): String {
            if (items.isEmpty()) return "$title\n  (none)\n\n"
            val head = items.take(shown).joinToString("\n") { "  $it" }
            val rest = items.size - shown
            return "$title (${items.size})\n" + head + (if (rest > 0) "\n  ...and $rest more" else "") + "\n\n"
        }

        val body = StringBuilder()
            .append(section("YOUR SEEDS", PrismSettings.getUserSearchSeeds()))
            .append(section("FOUND BY THE CRAWLER", PrismSettings.getDiscoveredSearchSeeds()))
            .append(section("BUILT IN", PrismSettings.DEFAULT_SEARCH_SEEDS))
            .toString()
            .trimEnd()

        val limit = PrismSettings.getMaxDiscoveredSeeds()
        val cap = if (limit < 0) "no limit" else "keeping up to $limit found sites"

        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Search seeds - $cap")
            .setMessage(body)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Prism search seeds", body))
                android.widget.Toast.makeText(this, "Seed list copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun promptAddSearchSeed() {
        val input = android.widget.EditText(this).apply {
            hint = "https://example.com"
            setSingleLine(true)
        }
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Add search seed")
            .setMessage("Crawls will start from this address as well.")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                var value = input.text.toString().trim()
                if (value.isNotEmpty() && !value.startsWith("http")) value = "https://" + value
                val added = PrismSettings.addUserSearchSeed(value)
                android.widget.Toast.makeText(
                    this,
                    if (added) "Added $value" else "Not added - already listed, or not a URL",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptCustomSearchUrl() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(PrismSettings.getCustomSearchUrl())
        }
        PrismDialogFactory.show(
            this,
            "Custom Search Engine",
            "Enter search URL. Use %s for query placeholder.",
            onPositive = {
                PrismSettings.setCustomSearchUrl(input.text.toString().trim())
            },
            customView = input
        )
    }


    // ── Auto-caption ────────────────────────────────────────────────────────────────────────
    //
    // Ports prism-os/scripts/auto_caption.py. The script itself CANNOT run here: it needs CPython
    // plus torch, transformers, OpenCV and Pillow, and none of that has an Android build. So the
    // captions come from the vision model Prism already talks to, while the file operations --
    // slug rules, collision suffixes, refusal to overwrite -- are CaptionService, shared with the
    // desktop build so both platforms rename identically.

    /** Asks before moving a folder full of the user's models and projects. */
    private fun confirmDataFolder(uri: android.net.Uri) {
        val target = resolveTreePath(uri)
        if (target == null) {
            Toast.makeText(
                this,
                "That folder is not on this device's storage. Pick a folder under Internal storage or an SD card.",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val current = com.prism.core.PrismPlatform.host.documentsDir()
        val same = runCatching { target.canonicalFile == current.canonicalFile }.getOrDefault(false)
        if (same) {
            Toast.makeText(this, "Prism already uses this folder", Toast.LENGTH_SHORT).show()
            return
        }
        com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("Move Prism's data folder?")
            .setMessage(
                "Prism will copy everything from\n$current\nto\n$target,\nswitch to the new folder, " +
                    "then remove the old copy.\n\nKeep Prism open while it copies. Large model " +
                    "folders can take several minutes, and nothing is removed until every file " +
                    "has arrived."
            )
            .setPositiveButton("Move here") { _, _ -> moveDataFolder(uri, target) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Runs the move off the main thread, with a modal progress note.
     *
     * The old folder is not deleted until the new one is complete ([com.prism.core.PrismStorage]),
     * so backing out of this screen mid-copy is safe: Prism keeps using the folder it already had.
     */
    @Suppress("DEPRECATION")
    private fun moveDataFolder(uri: android.net.Uri, target: java.io.File) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val progress = android.app.ProgressDialog(this).apply {
            setTitle("Moving Prism's data folder")
            setMessage("Copying to ${target.absolutePath}…")
            isIndeterminate = true
            setCancelable(false)
            show()
            PrismDirection.apply(this)
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { com.prism.core.PrismStorage.relocate(target) }
            progress.dismiss()
            Toast.makeText(this@SettingsActivity, result.message, Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    /**
     * Turns a Storage Access Framework tree URI into a real path.
     *
     * `primary:` is the device's shared storage and a UUID volume is a physical SD card. A cloud
     * document provider has no filesystem path at all, and guessing one produces a File that
     * silently refers to nothing -- returning null lets the caller say so instead.
     */
    private fun resolveTreePath(uri: android.net.Uri): java.io.File? {
        val docId = try {
            android.provider.DocumentsContract.getTreeDocumentId(uri)
        } catch (e: Exception) {
            return null
        }
        val parts = docId.split(":", limit = 2)
        if (parts.size < 2) return null
        val root = when {
            parts[0].equals("primary", true) -> android.os.Environment.getExternalStorageDirectory()
            else -> java.io.File("/storage", parts[0])
        }
        if (!root.isDirectory) return null
        val relative = parts[1]
        val file = if (relative.isEmpty()) root else java.io.File(root, relative)
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (canonicalFile != canonicalRoot &&
            !canonicalFile.path.startsWith(canonicalRoot.path.trimEnd(java.io.File.separatorChar) + java.io.File.separator)
        ) {
            return null
        }
        return canonicalFile.takeIf { it.isDirectory }
    }

    /**
     * Captions the folder and shows the plan.
     *
     * THE PREVIEW IS NOT OPTIONAL, and that is inherited rather than invented: auto_caption.py
     * defaults to a dry run and only renames when given --apply, because renaming someone's own
     * content directory is hard to reverse. A one-tap "caption this folder" would have been less
     * code and would have thrown that away.
     */
    /**
     * Captions a folder of images, reporting progress.
     *
     * USES ProgressDialog, WHICH IS DEPRECATED AND IS KEPT ON PURPOSE. It was deprecated because a
     * modal spinner blocks the user, and this is the one shape it is least bad at: a determinate bar
     * over a job with a known step count that the user chose to start and should not interleave with
     * other settings changes. The replacement is a dialog somebody has to design and lay out, and a
     * visual change to a shipped screen does not belong in a pass that is clearing compiler warnings.
     */
    @Suppress("DEPRECATION")
    private fun startCaptionPreview(directory: java.io.File) {
        val captioner = com.prism.launcher.nora.VisionModelCaptioner()
        if (!captioner.isAvailable()) {
            com.prism.launcher.theme.PrismDialogs.Builder(this)
                .setTitle("No vision model configured")
                .setMessage(
                    "Auto-captioning needs a cloud model that accepts images. Set one up under " +
                        "Cloud Models, then try again.\n\n" +
                        "The desktop build can instead run prism-os/scripts/auto_caption.py " +
                        "directly with BLIP; that script needs Python and PyTorch, which do not " +
                        "exist on Android."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val total = com.prism.launcher.nora.CaptionService.countCaptionable(directory)
        if (total == 0) {
            Toast.makeText(this, "No images in ${directory.name}", Toast.LENGTH_LONG).show()
            return
        }

        val progress = android.app.ProgressDialog(this).apply {
            setTitle("Captioning")
            setMessage("Preparing...")
            setCancelable(false)
            isIndeterminate = false
            max = total
            show()
            PrismDirection.apply(this)
        }

        lifecycleScope.launch {
            val plan = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.prism.launcher.nora.CaptionService.plan(directory, captioner) { done, all ->
                    runOnUiThread {
                        progress.progress = done
                        progress.setMessage("$done of $all")
                    }
                }
            }
            progress.dismiss()
            showCaptionPlan(plan)
        }
    }

    /** The dry-run preview. Renaming happens only from the positive button here. */
    private fun showCaptionPlan(plan: com.prism.launcher.nora.CaptionService.Plan) {
        val body = StringBuilder()

        if (plan.renames.isEmpty()) {
            body.append("Nothing to rename.\n\n")
        } else {
            for (r in plan.renames.take(40)) {
                body.append(r.from.name).append("\n    -> ").append(r.to.name)
                if (r.unchanged) body.append("  (unchanged)")
                if (r.blocked) body.append("  (SKIPPED - name taken)")
                body.append("\n")
            }
            if (plan.renames.size > 40) {
                body.append("\n...and ").append(plan.renames.size - 40).append(" more.\n")
            }
        }

        if (plan.failures.isNotEmpty()) {
            body.append("\nCould not caption ").append(plan.failures.size).append(" file(s):\n")
            plan.failures.take(8).forEach { body.append("  ").append(it).append("\n") }
        }

        body.append("\nCaptions come from a general-purpose vision model, not one trained on ")
        body.append("your content -- expect generic or off-target descriptions on anything ")
        body.append("unusual. Review the list above before applying.")

        val builder = com.prism.launcher.theme.PrismDialogs.Builder(this)
            .setTitle("${plan.actionable} file(s) would be renamed")
            .setMessage(body.toString())
            .setNegativeButton("Cancel", null)

        if (plan.actionable > 0) {
            builder.setPositiveButton("Rename ${plan.actionable}") { _, _ ->
                lifecycleScope.launch {
                    val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.prism.launcher.nora.CaptionService.apply(plan)
                    }
                    val message = buildString {
                        append("Renamed ").append(result.renamed)
                        if (result.skipped > 0) append(", skipped ").append(result.skipped)
                        if (result.errors.isNotEmpty()) append(", ").append(result.errors.size).append(" failed")
                    }
                    Toast.makeText(this@SettingsActivity, message, Toast.LENGTH_LONG).show()
                }
            }
        }
        builder.show()
    }
}

// ── Models & Adapter ────────────────────────────────────────────────────────

sealed class SettingItem(open val isEnabled: Boolean = true) {
    data class Header(val title: String) : SettingItem(true)
    data class Toggle(val title: String, val subtitle: String, var value: Boolean, val onChanged: (Boolean) -> Unit, override val isEnabled: Boolean = true) : SettingItem(isEnabled)
    data class Picker(val title: String, val subtitle: String, val options: List<String>, var currentSelection: Int, val onChanged: (Int) -> Unit, override val isEnabled: Boolean = true) : SettingItem(isEnabled)
    data class TextInput(val title: String, val subtitle: String, var value: String, val onChanged: (String) -> Unit, override val isEnabled: Boolean = true, val isSingleLine: Boolean = false, val isEncoded: Boolean = false, val canBeEmpty: Boolean = false) : SettingItem(isEnabled)
    data class Nav(val title: String, val subtitle: String, val onClick: () -> Unit, override val isEnabled: Boolean = true) : SettingItem(isEnabled)

    /**
     * A row that hosts an arbitrary view.
     *
     * The list is otherwise made of titles and controls, which cannot express a grid of pictures.
     * The view is BUILT BY THE CALLER and supplied here rather than constructed by the adapter,
     * because it owns state -- which image is active, which one is mid-delete -- that a recycled
     * holder would lose.
     */
    data class Custom(val view: android.view.View) : SettingItem(true)
}

class SettingsAdapter(
    private var items: List<SettingItem>,
    private val onItemClick: (SettingItem, Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    fun setItems(newItems: List<SettingItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    class CustomVH(val host: android.widget.FrameLayout) : RecyclerView.ViewHolder(host)

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is SettingItem.Header -> 0
        is SettingItem.Toggle -> 1
        is SettingItem.Custom -> 2
        else -> 3
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> HeaderVH(ItemSettingHeaderBinding.inflate(inflater, parent, false))
            1 -> ToggleVH(ItemSettingToggleBinding.inflate(inflater, parent, false))
            2 -> CustomVH(android.widget.FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT,
                )
            })
            else -> NavVH(ItemSettingNavBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        
        holder.itemView.alpha = if (item.isEnabled) 1.0f else 0.4f
        holder.itemView.setOnClickListener { if (item.isEnabled) onItemClick(item, position) }

        applyCardBackground(holder, position)

        if (item is SettingItem.Custom && holder is CustomVH) {
            holder.host.removeAllViews()
            // Re-parented rather than copied: the view carries its own state (which image is
            // active, which tile is mid-delete) that a fresh instance would lose on every scroll.
            (item.view.parent as? android.view.ViewGroup)?.removeView(item.view)
            holder.host.addView(item.view)
            // Not clickable as a row: the hosted view handles its own touches, and a row click
            // would swallow taps meant for individual tiles.
            holder.itemView.setOnClickListener(null)
            return
        }

        when (item) {
            is SettingItem.Header -> (holder as HeaderVH).binding.headerTitle.text = item.title
            // Hosted views handle their own touches; listed so the compiler keeps
            // checking that every other case is covered.
            is SettingItem.Custom -> Unit
            is SettingItem.Toggle -> {
                val h = holder as ToggleVH
                h.binding.itemTitle.text = item.title
                h.binding.itemSubtitle.text = item.subtitle
                h.binding.itemToggle.isChecked = item.value
                h.binding.itemToggle.isEnabled = item.isEnabled
            }
            is SettingItem.Picker -> {
                val h = holder as NavVH
                h.binding.itemTitle.text = item.title
                h.binding.itemSubtitle.text = item.subtitle
                h.binding.itemValue.text = item.options.getOrNull(item.currentSelection) ?: ""
            }
            is SettingItem.TextInput -> {
                val h = holder as NavVH
                h.binding.itemTitle.text = item.title
                h.binding.itemSubtitle.text = item.subtitle
                h.binding.itemValue.text = item.value
            }
            is SettingItem.Nav -> {
                val h = holder as NavVH
                h.binding.itemTitle.text = item.title
                h.binding.itemSubtitle.text = item.subtitle
                h.binding.itemValue.text = ""
            }
        }
    }

    private fun applyCardBackground(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        if (item is SettingItem.Header) {
            holder.itemView.background = null
            return
        }

        val context = holder.itemView.context
        val bg = android.graphics.drawable.GradientDrawable()
        
        val typedValue = android.util.TypedValue()
        context.theme.resolveAttribute(R.attr.prismCardColor, typedValue, true)
        val color = if (typedValue.type != android.util.TypedValue.TYPE_NULL) typedValue.data else android.graphics.Color.WHITE
        
        bg.setColor(color)

        val radius = 16f * context.resources.displayMetrics.density
        val isFirst = position == 0 || items[position - 1] is SettingItem.Header
        val isLast = position == items.size - 1 || items[position + 1] is SettingItem.Header

        when {
            isFirst && isLast -> bg.cornerRadius = radius
            isFirst -> bg.cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            isLast -> bg.cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
            else -> {}
        }

        holder.itemView.background = bg
        val params = holder.itemView.layoutParams as ViewGroup.MarginLayoutParams
        params.setMargins(
            (16 * context.resources.displayMetrics.density).toInt(),
            if (isFirst) (8 * context.resources.displayMetrics.density).toInt() else 0,
            (16 * context.resources.displayMetrics.density).toInt(),
            if (isLast) (8 * context.resources.displayMetrics.density).toInt() else 0
        )
        holder.itemView.layoutParams = params
    }

    override fun getItemCount() = items.size

    class HeaderVH(val binding: ItemSettingHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class ToggleVH(val binding: ItemSettingToggleBinding) : RecyclerView.ViewHolder(binding.root)
    class NavVH(val binding: ItemSettingNavBinding) : RecyclerView.ViewHolder(binding.root)


}
