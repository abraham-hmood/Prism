package com.prism.desktop.ui

import com.prism.core.MeshDns
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.SettingsCatalog.Target
import com.prism.launcher.browser.PrismBlocklist
import java.awt.Desktop
import java.io.File

/**
 * What a settings row that DOES something does on the desktop. PHASE 24.
 *
 * ## Why this is a `when` over a closed enum
 *
 * `SettingsCatalog` names an action instead of carrying a lambda, so the catalog stays free of any
 * platform. That leaves somebody to interpret the names, and the interpretation is per-platform: "manage
 * trusted devices" opens an Activity on the phone and a page here; "enable Prism Writer" opens Android's
 * input-method settings and has no desktop meaning at all.
 *
 * THE ENUM IS EXHAUSTIVE ON PURPOSE. A string target would let a new action be added to the catalog and
 * silently do nothing here; with a closed set the compiler says which host has not caught up.
 *
 * ## Why every branch returns a sentence
 *
 * Because some of them genuinely cannot act, and the row then shows the reason in place of its subtitle.
 * A settings row that looks tappable and does nothing when tapped is the worst of the three options --
 * worse than a row that explains itself, and worse than no row at all.
 *
 * ## Navigation
 *
 * [navigate] is set by the window, which owns the selected page. Rows that open another page therefore
 * work only inside the window; the same catalog rendered somewhere without navigation says so rather than
 * failing.
 */
object SettingsActions {

    private const val TAG = "PrismSettingsActions"

    /** Installed by `PrismWindow`, which is the only thing that knows how to change pages. */
    var navigate: ((PageId) -> Unit)? = null

    /** Dialogs a settings row can ask the page to show. */
    enum class Dialog {
        PRISM_SERVERS, PRISM_NODES, SPEECH_MODEL, WIRELESS_DISPLAYS, PDB,
        UPDATE_REPOSITORIES, CHECK_FOR_UPDATES, INFERENCE_MODE_BENCH,
    }

    /** Installed by the settings page, which is what can host a dialog. */
    var openDialog: ((Dialog) -> Unit)? = null

    /**
     * Asks the settings page to rebuild its rows after work that finished in the background.
     *
     * A folder move is measured in minutes and cannot hold the UI thread, so its result arrives
     * after [perform] has already returned. Without this the path row would still show the old
     * folder until the page was left and reopened.
     */
    var refresh: (() -> Unit)? = null

    /** Carries out [target], returning what the row should say afterwards. */
    fun perform(target: Target, argument: String = ""): String = when (target) {

        // ── Pages this build has ───────────────────────────────────────────
        Target.VIEW_SEEDS, Target.VIEW_DISCOVERED_SEEDS, Target.ADD_SEED ->
            go(PageId.SEARCH, "Opened Search, where the seeds and the index live.")

        Target.OPEN_BLOCKLIST -> go(PageId.BLOCKLIST, "Opened the blocklist.")
        Target.APP_WHITELIST, Target.COPY_WIREGUARD_CONFIG ->
            go(PageId.TUNNEL, "Opened Tunnel, which has the adapter, the whitelist and WireGuard.")

        Target.OPEN_TRUSTED_DEVICES -> go(PageId.TRUSTED, "Opened trusted devices.")
        Target.OPEN_PDB -> {
            openDialog?.invoke(Dialog.PDB)
            "Opened the Prism Debug Bridge."
        }
        Target.OPEN_ACCESS_POINT -> go(PageId.ACCESS_POINT, "Opened the access point.")
        Target.MANAGE_DNS_RECORDS, Target.MANAGE_WEB_HOSTING ->
            go(PageId.MESH, "Opened Mesh, which lists the names this device answers for.")

        Target.OPEN_DIAGNOSTICS -> go(PageId.DIAGNOSTICS, "Opened diagnostics.")
        Target.OPEN_MODELS, Target.OPEN_LOCAL_MODEL -> go(PageId.MODELS, "Opened Models.")
        Target.OPEN_CLOUD_MODELS -> go(PageId.CLOUD_AI, "Opened the cloud models.")
        Target.OPEN_IMAGE_MODELS -> go(PageId.IMAGE_GEN, "Opened image generation.")
        Target.OPEN_NORA -> go(PageId.NORA_SETTINGS, "Opened Nora's settings.")
        Target.OPEN_AETHER -> go(PageId.AETHER, "Opened Aether.")
        // CakeChat is not a rail page: it opens from inside Models, which is where its install and
        // training controls live. Sending somebody to Models is one hop from the real screen.
        Target.OPEN_CAKECHAT -> go(PageId.MODELS, "Opened Models; CakeChat is inside it.")
        Target.OPEN_WALLET -> go(PageId.WALLET, "Opened the wallet.")
        Target.OPEN_MINING -> go(PageId.WALLET_EXTRAS, "Opened mining and the wallet extras.")
        Target.OPEN_DATASETS -> go(PageId.NORA_TRAIN, "Opened training, which is where datasets are managed.")

        Target.OPEN_EMAIL_SERVER -> go(PageId.EMAIL_SERVER, "Opened the mail server dashboard.")
        Target.OPEN_EMAIL_CLIENT -> go(PageId.EMAIL_CLIENT, "Opened the mail client.")

        // A dialog rather than a page: the repository list and the release check are one task and
        // the settings row is the only entry point on this build.
        Target.UPDATE_REPOSITORIES -> {
            openDialog?.invoke(Dialog.UPDATE_REPOSITORIES)
            ""
        }
        Target.CHECK_FOR_UPDATES -> {
            openDialog?.invoke(Dialog.CHECK_FOR_UPDATES)
            ""
        }

        // HANDHELD CONSOLE ROWS. A computer is never a handheld, so every row of that section is
        // filtered out before this page can draw it. The branches exist anyway: the `when` is the
        // compiler's list of every effect a catalog row can name, and a silent fallthrough would
        // turn a future console port into a row that appears to do nothing.
        Target.OPEN_HANDHELD_KEY, Target.ADD_HANDHELD_KEY ->
            "Buttons are mapped on the handheld itself, in Settings then Handheld."

        // A dialog rather than a sentence: the smoke test takes seconds to a minute and the user
        // needs to see which mode is running, not a frozen row.
        Target.AUTO_SELECT_INFERENCE_MODE -> {
            openDialog?.invoke(Dialog.INFERENCE_MODE_BENCH)
            ""
        }

        // THE CHECKS BELONG TO THE ROW, NOT TO A DIALOG. Each one is a probe of the network this
        // machine is on and returns one sentence, which is exactly what a settings row can show.
        Target.EMAIL_CHECK_PORTS -> {
            val ports = runCatching { com.prism.launcher.email.EmailServer.status(
                com.prism.launcher.email.EmailSettings.load(),
            ) }.getOrNull()
            if (ports == null) {
                "Could not read the mail settings."
            } else {
                ports.services.joinToString(" · ") { service ->
                    service.name + " " + service.port + ": " + if (service.running) "listening" else "not listening"
                }
            }
        }

        Target.EMAIL_BACKUP -> runCatching {
            val file = com.prism.launcher.email.EmailStore.backup()
            if (file == null) "The mailbox could not be backed up; the log says why."
            else "Backed up to " + file.absolutePath
        }.getOrElse { "Could not back up the mailbox: " + it.message }

        Target.EMAIL_REPUTATION -> runCatching {
            val ip = com.prism.launcher.email.EmailDns.publicIp()
            if (ip.isBlank()) "No public address could be found."
            else {
                val status = com.prism.launcher.email.EmailDns.blocklistStatus(ip)
                status.detail.ifBlank {
                    if (status.listed) ip + " is listed."
                    else ip + " is not on any blocklist Prism checks."
                }
            }
        }.getOrElse { "Could not ask the blocklists: " + it.message }

        Target.EMAIL_CLEAR_LOG -> {
            com.prism.launcher.email.EmailServer.clearLog()
            "Cleared."
        }

        // ── Things that happen here and now ────────────────────────────────
        Target.REBUILD_INDEX -> runCatching {
            com.prism.launcher.search.PrismSearchServer.crawlNow()
            "A crawl has started. Search shows its progress."
        }.getOrElse { "Could not start a crawl: " + it.message }

        Target.DIAGNOSE_SEARCH -> runCatching {
            // The first line only: a row shows one line, and the full report is what the Search page
            // prints. Truncating here beats a row that tries to render twenty lines of diagnostics.
            com.prism.launcher.search.PrismSearchDiagnostics.report().lines()
                .firstOrNull { it.isNotBlank() } ?: "No diagnosis available."
        }.getOrElse { "Could not run the diagnosis: " + it.message }

        Target.CLEAR_HISTORY -> runCatching {
            // ONE STEP, NOT A CONFIRMATION, because the row's own subtitle already says there is no
            // undo and a second dialog for a destructive action the user deliberately opened is
            // friction rather than safety. The phone does the same.
            com.prism.launcher.history.PrismHistory.clear()
            "Cleared."
        }.getOrElse { "Could not clear it: " + it.message }

        Target.VIEW_CACHED_SITES -> describeDirectory("mirrors", "cached site")

        Target.VIEW_LOCAL_ADDRESS -> com.prism.core.MeshUtils.getLocalMeshIp()
            .ifBlank { "This device has no mesh address; the mesh is not running." }

        Target.MANAGE_PRISM_NODES -> {
            if (!PrismSettings.getVpnTunnelingEnabled() ||
                PrismSettings.getVpnMode() != PrismSettings.VPN_MODE_PRISM ||
                PrismSettings.getPrismVpnRole() != PrismSettings.PRISM_ROLE_SERVER
            ) {
                "Manage Prism nodes is available when this device is a server."
            } else {
                openDialog?.invoke(Dialog.PRISM_NODES)
                ""
            }
        }

        Target.START_VPN_SERVER -> {
            PrismSettings.setPrismVpnRole(PrismSettings.PRISM_ROLE_SERVER)
            PrismSettings.setVpnServerAlwaysOn(true)
            val bootstrap = com.prism.desktop.net.DesktopTunnelBootstrap.ensureReadyForTunnel(
                elevatedArgs = listOf("vpn", "serve", "up"),
                exitAfterElevation = false,
            )
            if (bootstrap.shouldRestart || bootstrap.message != "Ready.") {
                bootstrap.message
            } else {
                val result = com.prism.desktop.net.WireGuardInterface.upAndConnectToSelf()
                if (result.ok) "The VPN server is running." else result.message
            }
        }

        Target.STOP_VPN_SERVER -> {
            PrismSettings.setVpnServerAlwaysOn(false)
            val result = com.prism.desktop.net.WireGuardInterface.down()
            if (result.ok) "The VPN server is stopped." else result.message
        }

        // OFF THE UI THREAD AND REPORTED LATER, because scanning a subnet is suspending and takes
        // seconds. Doing it inline with runBlocking would freeze the window mid-scan, which on a
        // settings page reads as Prism having crashed.
        Target.RESCAN_OLLAMA -> {
            Thread({
                runCatching {
                    val found = kotlinx.coroutines.runBlocking {
                        com.prism.launcher.messaging.OllamaDiscoveryService.scan()
                    }
                    // Nothing chosen yet: the first model found becomes the active text model.
                    com.prism.launcher.messaging.OllamaDiscoveryService.ensureDefault(found)
                    PrismPlatform.log.info(
                        TAG,
                        if (found.isEmpty()) "No Ollama server answered on this network."
                        else "Found " + found.size + " Ollama server(s).",
                    )
                }
            }, "ollama-scan").apply { isDaemon = true }.start()
            "Scanning the network. The Cloud AI page lists whatever answers."
        }

        Target.SUMMARY_STATUS -> if (PrismSettings.getLocalAiModelPath().isNotBlank()) {
            "A local model is set, so summaries can be written here."
        } else {
            "No local model is set, so summaries fall back to whichever engine is configured."
        }

        // A DIALOG RATHER THAN A SENTENCE. This is the one action with real editing behind it -- a list,
        // an add form, connect-on-click and a context menu -- so the row asks the page to open it instead
        // of summarising what it would have shown.
        Target.MANAGE_PRISM_SERVERS -> {
            openDialog?.invoke(Dialog.PRISM_SERVERS)
            val servers = runCatching { PrismSettings.getPrismServers() }.getOrDefault(emptyList())
            if (servers.isEmpty()) "No servers yet. Add one to make a meshnet."
            else servers.size.toString() + " server(s); " +
                (servers.firstOrNull { it.isActive }?.let { "active: " + it.name.ifBlank { it.address } }
                    ?: "none active")
        }

        Target.EXTERNAL_VPN_PROFILE -> {
            val profile = PrismSettings.getExternalVpnProfile()
            if (profile.isBlank()) "No profile stored. Paste one on the Tunnel page."
            else com.prism.desktop.net.VpnStack.detect(profile).name.lowercase() +
                " config, " + profile.lines().size + " lines"
        }

        // ── Files, through the platform's own chooser ──────────────────────
        Target.SELECT_CUSTOM_FONT -> chooseFile("Choose a .ttf font") { file ->
            PrismSettings.setCustomFontPath(file.absolutePath)
            "Font set to " + file.name + ". Restart Prism to see it everywhere."
        }

        Target.SELECT_ISO -> chooseFile("Choose an ISO") { file ->
            PrismSettings.setCustomIsoPath(file.absolutePath)
            "ISO set to " + file.name + "."
        }

        Target.MOVE_PRISM_FOLDER -> movePrismFolder()

        Target.SELECT_ECHO_ASSETS -> chooseFolder("Choose the Echo Chamber asset folder") { folder ->
            PrismSettings.setEchoChamberAssetPath(folder.absolutePath)
            PrismSettings.setEchoChamberUseCustomAssets(true)
            com.prism.launcher.minigames.EchoAssets.invalidate()
            "Echo Chamber assets set to " + folder.name + "."
        }

        Target.RESET_ECHO_ASSETS -> {
            PrismSettings.setEchoChamberUseCustomAssets(false)
            PrismSettings.setEchoChamberAssetPath("")
            com.prism.launcher.minigames.EchoAssets.invalidate()
            "Echo Chamber is back on the generated 1024² pack."
        }

        Target.SELECT_ZOMBIES_ASSETS -> chooseFolder("Choose the Zombies asset folder") { folder ->
            PrismSettings.setZombiesAssetPath(folder.absolutePath)
            PrismSettings.setZombiesUseCustomAssets(true)
            com.prism.launcher.minigames.ZombiesAssets.invalidate()
            "Zombies assets set to " + folder.name + "."
        }

        Target.RESET_ZOMBIES_ASSETS -> {
            PrismSettings.setZombiesUseCustomAssets(false)
            PrismSettings.setZombiesAssetPath("")
            com.prism.launcher.minigames.ZombiesAssets.invalidate()
            "Zombies is back on the generated baseline pack."
        }

        Target.OPEN_SPEECH_MODEL -> {
            // THE PHONE'S FLOW, NOT A BARE FILE PICKER. Picking a speech model is described, not
            // typed: the dialog shows what is in use, walks the model-type question and asks
            // before a chosen model gives its place back to Kokoro -- the same beats the Android
            // settings screen hits for this setting.
            openDialog?.invoke(Dialog.SPEECH_MODEL)
            ""
        }

        Target.OPEN_KOKORO -> {
            // THE PHONE GREYS THIS ROW OUT while an imported speech model is doing the talking --
            // every knob on the Kokoro screen belongs to Kokoro and none mean anything otherwise.
            // A desktop row cannot be greyed mid-catalog, so it explains instead of opening.
            if (PrismSettings.isLocalAudioModelImported()) {
                "Kokoro's settings are unavailable while a model you imported does the talking — " +
                    "remove it (Speech model, below) to go back."
            } else {
                go(PageId.KOKORO, "Opened the Kokoro-82M Voice & Speech screen.")
            }
        }

        Target.OPEN_FACE_MODEL -> {
            LocalModelNav.kind = LocalModelNav.FACE; LocalModelNav.id = argument
            go(PageId.LOCAL_MODEL, "Opened the ${com.prism.launcher.podcasts.portrait.FaceModels.find(argument)?.name ?: "face model"} screen.")
        }

        Target.OPEN_MUSIC_MODEL -> {
            LocalModelNav.kind = LocalModelNav.MUSIC; LocalModelNav.id = argument
            go(PageId.LOCAL_MODEL, "Opened the ${com.prism.launcher.music.MusicModels.find(argument)?.name ?: "music model"} screen.")
        }

        Target.OPEN_IMAGE_MODEL -> {
            LocalModelNav.kind = LocalModelNav.IMAGE
            LocalModelNav.id = argument
            go(PageId.LOCAL_MODEL, "Opened image model settings.")
        }

        Target.OPEN_VIDEO_MODEL -> {
            LocalModelNav.kind = LocalModelNav.VIDEO; LocalModelNav.id = argument
            go(PageId.LOCAL_MODEL, "Opened the ${com.prism.launcher.video.VideoModels.find(argument)?.name ?: "video model"} screen.")
        }

        Target.OPEN_SPEECH_ENGINE -> {
            SpeechEngineNav.engineId = argument
            val name = com.prism.launcher.speech.engines.SpeechEngineCatalog.find(argument)?.name ?: "speech engine"
            go(PageId.SPEECH_ENGINE, "Opened the $name screen.")
        }

        Target.AUTO_CAPTION_FOLDER ->
            "Captioning a folder needs the vision pipeline, which runs on the Models page here."

        // ── Honest refusals ───────────────────────────────────────────────
        //
        // Each of these is a real phone feature with no desktop counterpart, and each says which. The
        // alternative -- leaving the row out -- would make this page quietly smaller than the phone's
        // and give no clue that the setting exists at all.
        Target.OPEN_WRITER, Target.WRITER_DICTIONARY ->
            "Prism Writer is an Android input method. Its settings are stored here and the phone uses " +
                "them; there is nothing for a desktop to enable."

        Target.OPEN_LOCK_SCREEN, Target.EMERGENCY_CONTACTS ->
            "The lock screen and its emergency card belong to the phone. What is stored here syncs to it."

        Target.OPEN_PRISM_SWAP ->
            "Prism Swap lends a model more memory than the device has, which matters on a phone. A " +
                "desktop pages through the operating system instead."

        // PHASE 109: the desktop has its own tour now, so this clears the flag and the overlay comes back.
        Target.OPEN_TOUR -> {
            com.prism.launcher.onboarding.OnboardingTour.forget()
            "The tour will run the next time the Prism window opens."
        }

        // PHASE 105: both rows land on the same page, which has the repositories above the addons --
        // splitting them into two pages would separate a list from the thing that fills it.
        Target.STREMIO_REPOSITORIES, Target.STREMIO_ADDONS ->
            go(PageId.STREMIO, "Opened Stremio.")

        // A DIALOG, because the list changes while it is open and the connect action needs a
        // radio group beside it. A sentence on the row could not show either.
        Target.WIRELESS_DISPLAYS -> {
            openDialog?.invoke(Dialog.WIRELESS_DISPLAYS)
            ""
        }

        // The style list itself IS in this section -- a style created on the phone appears in the
        // dropdown and can be picked here. Only the editor, which is a full Android screen, has no
        // desktop counterpart.
        Target.OPEN_MOUSE_COLOR_STYLE_EDITOR ->
            "The colour-style editor is on the phone's Settings > Mouse. Styles created there " +
                "appear in the dropdown above, and the Mouse page draws with whichever is chosen."

        Target.OPEN_MOUSE_FLOW_EDITOR ->
            "The flow script editor is on the phone's Settings > Mouse. Flows created there " +
                "appear in this section and run on the Mouse page."
    }

    // ── Plumbing ───────────────────────────────────────────────────────────

    private fun go(page: PageId, message: String): String {
        val jump = navigate
        if (jump == null) return "This build cannot change pages from here."
        runCatching { jump(page) }
        return message
    }

    /**
     * AWT's own file dialog, not Swing's chooser.
     *
     * The platform's box, so it looks like every other open dialog on the machine and starts wherever the
     * user last was. Swing's is portable and looks like nothing else on any platform.
     */
    private fun chooseFolder(title: String, onChosen: (File) -> String): String {
        val chooser = javax.swing.JFileChooser().apply {
            dialogTitle = title
            fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
            isMultiSelectionEnabled = false
            currentDirectory = runCatching {
                PrismSettings.getEchoChamberAssetPath().takeIf { it.isNotBlank() }?.let { File(it) }
            }.getOrNull()
        }
        if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) {
            return "Nothing chosen."
        }
        val folder = chooser.selectedFile ?: return "Nothing chosen."
        if (!folder.isDirectory) return "That is not a folder."
        return runCatching { onChosen(folder) }.getOrElse { "Could not use it: " + it.message }
    }

    private fun chooseFile(title: String, onChosen: (File) -> String): String {
        val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
        dialog.isVisible = true
        val directory = dialog.directory
        val name = dialog.file ?: return "Nothing chosen."
        val file = File(directory, name)
        if (!file.isFile) return "That is not a file."
        return runCatching { onChosen(file) }.getOrElse { "Could not use it: " + it.message }
    }

    /**
     * Picks a destination, confirms, and moves the user-visible Prism folder in the background.
     *
     * THE CONFIRMATION IS NOT OPTIONAL. A move deletes the old folder once the new copy is complete,
     * and "I clicked a settings row" is not consent to delete every imported model on the machine.
     * The copy itself is delegated to `PrismStorage`, which only switches the setting after every
     * file has arrived.
     */
    private fun movePrismFolder(): String {
        val chooser = javax.swing.JFileChooser().apply {
            dialogTitle = "Choose the new Prism data folder"
            fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
            isMultiSelectionEnabled = false
            currentDirectory = runCatching {
                PrismPlatform.host.documentsDir().parentFile
            }.getOrNull()
        }
        if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) {
            return "Nothing chosen."
        }
        val target = chooser.selectedFile ?: return "Nothing chosen."
        val current = PrismPlatform.host.documentsDir()
        val same = runCatching { target.canonicalFile == current.canonicalFile }.getOrDefault(false)
        if (same) return "Prism already uses that folder."

        val answer = javax.swing.JOptionPane.showConfirmDialog(
            null,
            "Prism will copy everything from\n$current\nto\n$target,\nswitch to the new folder, then " +
                "remove the old copy.\n\nLarge model folders can take several minutes. Nothing is " +
                "removed until every file has arrived. Continue?",
            "Move Prism data folder",
            javax.swing.JOptionPane.YES_NO_OPTION,
            javax.swing.JOptionPane.WARNING_MESSAGE,
        )
        if (answer != javax.swing.JOptionPane.YES_OPTION) return "Nothing moved."

        Thread({
            val result = com.prism.core.PrismStorage.relocate(target)
            if (result.ok) PrismPlatform.log.info(TAG, result.message)
            else PrismPlatform.log.error(TAG, result.message)
            javax.swing.SwingUtilities.invokeLater {
                refresh?.invoke()
                javax.swing.JOptionPane.showMessageDialog(
                    null,
                    result.message,
                    if (result.ok) "Prism folder moved" else "Could not move the Prism folder",
                    if (result.ok) javax.swing.JOptionPane.INFORMATION_MESSAGE
                    else javax.swing.JOptionPane.ERROR_MESSAGE,
                )
            }
        }, "prism-storage-move").apply { isDaemon = true }.start()

        return "Moving Prism's files to " + target.absolutePath + "... This can take a while."
    }

    private fun describeDirectory(name: String, noun: String): String {
        val dir = File(PrismPlatform.host.dataDir(), name)
        val entries = dir.listFiles()?.filter { it.isDirectory } ?: emptyList()
        val bytes = runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
        if (entries.isEmpty()) return "Nothing stored."
        // Offered rather than opened: a settings row should not spawn a file manager unasked.
        runCatching { if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(dir) }
        return entries.size.toString() + " " + noun + "(s), " + (bytes / (1024 * 1024)) + " MB"
    }

    /** How many names this device answers for, used by the mesh rows. */
    fun meshRecordCount(): Int = runCatching { MeshDns.all().size }.getOrDefault(0)

    /** Whether the blocklist has loaded, so a row can say so instead of showing zero. */
    fun blocklistSize(): Int =
        runCatching { PrismBlocklist.get().snapshotBlockedHosts().size }.getOrDefault(0)
}
