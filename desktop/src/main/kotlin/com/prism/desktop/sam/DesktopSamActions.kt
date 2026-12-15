package com.prism.desktop.sam

import com.prism.core.PrismPlatform
import com.prism.launcher.sam.SamDeviceActions
import java.awt.Desktop
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.TimeZone
import javax.imageio.ImageIO

/**
 * What Sam can actually do on a computer.
 *
 * The interface's defaults are all "this device cannot", so only the actions that a desktop really
 * supports are overridden here. That matters more than usual: Sam is asked to set alarms and place
 * calls, and on a PC the honest answer is that it cannot. Claiming otherwise would make the skills
 * report success for something that never happened.
 *
 * Everything here goes through the desktop's own facilities, the default browser, the system
 * clipboard and the JVM's idea of the machine. Nothing opens a network connection of its own and
 * nothing runs a shell command: a name that arrives from a spoken sentence must never become an
 * argument to a process.
 */
object DesktopSamActions : SamDeviceActions {

    override fun openApp(name: String): Boolean {
        // A computer has no single app-launch API that works everywhere. What it can do is open a
        // file or folder the user named, which is the common intent behind "open ...".
        val file = resolveFile(name) ?: return false
        return openFile(file)
    }

    override fun openFiles(path: String?): Boolean {
        val target = if (path.isNullOrBlank()) {
            File(System.getProperty("user.home"))
        } else {
            resolveFile(path) ?: return false
        }
        return openFile(target)
    }

    override fun openUrl(url: String): Boolean {
        val normalised = if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            "https://" + url
        }
        return browse(normalised)
    }

    override fun searchWeb(query: String): Boolean {
        if (query.isBlank()) return false
        return browse("https://www.google.com/search?q=" + encode(query))
    }

    override fun navigate(query: String): Boolean {
        if (query.isBlank()) return false
        return browse("https://www.google.com/maps/search/" + encode(query))
    }

    override fun nearby(kind: String): Boolean {
        if (kind.isBlank()) return false
        return browse("https://www.google.com/maps/search/" + encode(kind + " near me"))
    }

    override fun share(text: String): Boolean = copyToClipboard(text)

    override fun copyToClipboard(text: String): Boolean = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    }.getOrDefault(false)

    override fun readClipboard(): String? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (!clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) return null
        clipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()

    /**
     * A screenshot of the whole desktop, saved beside Prism's other generated files.
     *
     * A headless session has no screen to capture, and some window managers refuse the request, so
     * this reports failure rather than writing an empty image.
     */
    override fun takeScreenshot(): Boolean = runCatching {
        if (java.awt.GraphicsEnvironment.isHeadless()) return false
        val size = Toolkit.getDefaultToolkit().screenSize
        val shot = Robot().createScreenCapture(Rectangle(size))
        val dir = File(PrismPlatform.host.dataDir(), "sam").apply { mkdirs() }
        val file = File(dir, "screenshot-" + System.currentTimeMillis() + ".png")
        ImageIO.write(shot, "png", file)
    }.getOrDefault(false)

    override fun storageFreeBytes(): Long = runCatching {
        File.listRoots().firstOrNull()?.usableSpace ?: -1L
    }.getOrDefault(-1L)

    override fun deviceName(): String = runCatching {
        InetAddress.getLocalHost().hostName ?: System.getProperty("user.name").orEmpty()
    }.getOrElse { System.getProperty("user.name").orEmpty() }

    override fun utcOffsetMinutes(): Int {
        val now = System.currentTimeMillis()
        return TimeZone.getDefault().getOffset(now) / 60_000
    }

    override fun openSetting(panel: String): Boolean = false

    override fun canCommunicate(): Boolean = false

    // ── Helpers ─────────────────────────────────────────────────────────────

    private fun browse(url: String): Boolean = runCatching {
        if (!Desktop.isDesktopSupported()) return false
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.BROWSE)) return false
        desktop.browse(URI(url))
        true
    }.getOrDefault(false)

    private fun openFile(file: File): Boolean = runCatching {
        if (!file.exists()) return false
        if (!Desktop.isDesktopSupported()) return false
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.OPEN)) return false
        desktop.open(file)
        true
    }.getOrDefault(false)

    /**
     * A path the user named, or a well known folder.
     *
     * Only existing paths are returned. A spoken name that is not a file is not a file, and
     * inventing one would make "open my notes" look like it worked.
     */
    private fun resolveFile(name: String): File? {
        val trimmed = name.trim().trim('"', '\'')
        if (trimmed.isEmpty()) return null
        val direct = File(trimmed)
        if (direct.exists()) return direct
        val home = File(System.getProperty("user.home"))
        val known = when (trimmed.lowercase()) {
            "home", "home folder" -> home
            "desktop" -> File(home, "Desktop")
            "documents", "my documents" -> File(home, "Documents")
            "downloads" -> File(home, "Downloads")
            "pictures", "photos" -> File(home, "Pictures")
            "music" -> File(home, "Music")
            "videos" -> File(home, "Videos")
            else -> null
        }
        return known?.takeIf { it.exists() }
    }

    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")
}
