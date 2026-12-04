package com.prism.desktop

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * "Stay on forever" on a computer.
 *
 * ## What actually keeps a PC awake
 *
 * `SetThreadExecutionState` is the API Windows provides for exactly this. The flags are per thread,
 * which is why the hold runs on a thread of its own that reasserts them while it is alive and clears
 * them when it stops: `ES_CONTINUOUS` tells Windows the state applies until somebody changes it, so
 * one call would be enough, and reasserting costs nothing and survives a session that resets it.
 * `ES_SYSTEM_REQUIRED` stops sleep and `ES_DISPLAY_REQUIRED` stops the display turning off, which
 * together are what the switch promises.
 *
 * JNA rather than a native helper, for the same reason the WinTun and keychain code uses it: the
 * desktop build already depends on it, and shelling out to `powercfg` would mean changing the
 * machine's own power plan -- a system-wide edit where what the user asked for is a hold that ends
 * when this application does.
 *
 * On Linux the equivalent is an inhibitor: `systemd-inhibit --what=idle:sleep` held open by a child
 * process for as long as the switch is on, and macOS ships `caffeinate`, which works the same way.
 * On both, the child process IS the hold: it keeps the assertion only while it runs, and killing it
 * releases the machine to its normal power policy with nothing left behind.
 *
 * ## Why the switch also touches autostart
 *
 * A hold dies with the process, and a computer that reboots and never restarts Prism would report
 * the switch on while sleeping anyway. So turning the switch on also registers Prism at login
 * (a per-user `Run` value on Windows, a `~/.config/autostart` entry on Linux), and turning it off
 * removes it. Both are per-user, reversible, and skipped when Prism is already the shell -- in that
 * case it starts at sign-in on its own and a second entry would launch a second copy.
 *
 * The registration only happens for an installed Prism (see [ShellReplacement.executable]); a
 * development run holds the machine awake while it runs and says in the log why it cannot promise
 * the reboot half.
 */
object DesktopStayAwake {

    private const val TAG = "PrismStayAwake"
    private const val RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val RUN_NAME = "PrismStayAwake"
    private const val INTERVAL_MS = 30_000L
    private const val PROBE_MS = 400L

    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_SYSTEM_REQUIRED = 0x1
    private const val ES_DISPLAY_REQUIRED = 0x2

    private val windows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
    private val linux = System.getProperty("os.name").orEmpty().lowercase().contains("nux")
    private val mac = System.getProperty("os.name").orEmpty().lowercase().contains("mac")

    @Volatile private var held = false

    /**
     * The switch value the autostart entry was last written for.
     *
     * Here so [sync] can be called after every settings change on the page without running `reg`
     * each time: only a change of the switch itself touches the login item.
     */
    @Volatile private var armedFor: Boolean? = null

    private var worker: Thread? = null
    private var inhibitor: Process? = null

    /** JNA's binding for the one function this needs. Windows only. */
    private interface Kernel32 : com.sun.jna.win32.StdCallLibrary {
        fun SetThreadExecutionState(flags: Int): Int
    }

    /**
     * Brings the hold in line with the stored switch, and keeps the login entry in step.
     *
     * Called when the row changes, and once at startup so a launch that follows a reboot re-arms
     * without anybody opening Settings. Safe to call repeatedly.
     */
    @Synchronized
    fun sync() {
        val wanted = runCatching { PrismSettings.getStayAwake() }.getOrDefault(false)
        if (wanted) start() else stop()
        autostart(wanted)
    }

    /** Whether a hold is actually in force, for a caller that wants to say so. */
    fun isHeld(): Boolean = held

    // ── The hold ───────────────────────────────────────────────────────────

    @Synchronized
    fun start() {
        if (held) return
        when {
            windows -> startWindows()
            linux -> hold(
                listOf(
                    "systemd-inhibit",
                    "--what=idle:sleep",
                    "--who=Prism",
                    "--why=Stay on forever is enabled in Prism's settings",
                    "sleep",
                    "infinity",
                ),
                "systemd-inhibit",
            )
            // macOS ships the tool for exactly this: caffeinate holds the display and the system
            // awake for as long as it runs, and ends the hold when it is killed.
            mac -> hold(listOf("caffeinate", "-d", "-i", "-m", "-s"), "caffeinate")
            else -> PrismPlatform.log.warn(
                TAG,
                "This platform does not let an application stop the machine sleeping. " +
                    "The switch is stored but nothing is holding the computer awake.",
            )
        }
    }

    @Synchronized
    fun stop() {
        held = false
        worker?.interrupt()
        worker = null
        inhibitor?.let { process -> runCatching { process.destroy() } }
        inhibitor = null
    }

    private fun startWindows() {
        val kernel = runCatching {
            com.sun.jna.Native.load("kernel32", Kernel32::class.java)
        }.getOrNull()
        if (kernel == null) {
            PrismPlatform.log.warn(TAG, "Could not reach kernel32, so the computer will still sleep.")
            return
        }
        held = true
        val thread = Thread({
            while (held) {
                kernel.SetThreadExecutionState(
                    ES_CONTINUOUS or ES_SYSTEM_REQUIRED or ES_DISPLAY_REQUIRED,
                )
                try {
                    Thread.sleep(INTERVAL_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
            // ES_CONTINUOUS alone means "back to the normal power policy". Without this the
            // machine would keep the state Windows was last told about even after Prism stops.
            kernel.SetThreadExecutionState(ES_CONTINUOUS)
        }, "PrismStayAwake")
        thread.isDaemon = true
        worker = thread
        thread.start()
        PrismPlatform.log.info(TAG, "Holding this computer and its display awake.")
    }

    /**
     * Holds the machine awake with a child process that does nothing but stay alive.
     *
     * Linux and macOS both expose the hold as a command (`systemd-inhibit`, `caffeinate`) that keeps
     * its assertion only for as long as it runs, so the child IS the hold and destroying it ends it.
     * The probe matters: a command that died on the spot, because there is no systemd session bus or
     * no caffeinate, held nothing, and saying otherwise would be a lie the switch repeats.
     */
    private fun hold(command: List<String>, name: String) {
        val process = runCatching {
            ProcessBuilder(command).redirectErrorStream(true).start()
        }.getOrNull()
        if (process == null) {
            PrismPlatform.log.warn(TAG, "" + name + " is not available, so the computer will still sleep.")
            return
        }
        val alive = runCatching { !process.waitFor(PROBE_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!alive) {
            runCatching { process.destroy() }
            PrismPlatform.log.warn(TAG, "" + name + " refused to hold this session awake.")
            return
        }
        inhibitor = process
        held = true
        PrismPlatform.log.info(TAG, "Holding this session awake with " + name + ".")
    }

    // ── Coming back after a reboot ─────────────────────────────────────────

    private fun autostart(wanted: Boolean) {
        if (armedFor == wanted) return
        val executable = ShellReplacement.executable()
        if (windows) {
            val alreadyStartsAtLogin = runCatching { ShellReplacement.state().active }.getOrDefault(false)
            if (wanted && executable != null && !alreadyStartsAtLogin) {
                run(
                    listOf(
                        "reg", "add", RUN_KEY, "/v", RUN_NAME, "/t", "REG_SZ",
                        "/d", "\"" + executable.absolutePath + "\"", "/f",
                    ),
                )
                armedFor = true
            } else {
                if (wanted && executable == null) {
                    PrismPlatform.log.warn(
                        TAG,
                        "This is a development build, so Prism cannot be started at login and the " +
                            "hold ends when this copy closes.",
                    )
                }
                run(listOf("reg", "delete", RUN_KEY, "/v", RUN_NAME, "/f"))
                armedFor = wanted
            }
            return
        }

        if (linux) {
            val entry = linuxEntry()
            if (wanted && executable != null) {
                runCatching {
                    entry.parentFile?.mkdirs()
                    entry.writeText(
                        "[Desktop Entry]\n" +
                            "Type=Application\n" +
                            "Name=Prism (stay on forever)\n" +
                            "Comment=Keeps this computer awake until Prism's switch is turned off\n" +
                            "Exec=\"" + executable.absolutePath + "\"\n" +
                            "Terminal=false\n" +
                            "X-GNOME-Autostart-enabled=true\n",
                    )
                }.onFailure {
                    PrismPlatform.log.warn(TAG, "Could not write the login entry: " + it.message)
                }
            } else {
                runCatching { entry.delete() }
            }
            armedFor = wanted
        }
    }

    private fun linuxEntry(): File = File(
        File(System.getProperty("user.home"), ".config/autostart"),
        "prism-stay-awake.desktop",
    )

    private fun run(command: List<String>): String? = runCatching {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(15, TimeUnit.SECONDS)
        output
    }.getOrNull()
}
