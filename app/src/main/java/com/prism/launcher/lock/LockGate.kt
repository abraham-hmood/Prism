package com.prism.launcher.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.KeyguardManager
import android.os.Build
import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings

/**
 * Decides when the lock screen is shown.
 *
 * ## The mechanism, and its one honest limitation
 *
 * The screen going off arms the lock. A screen coming on with a secure system keyguard waits for
 * `ACTION_USER_PRESENT`, so Prism's lock appears after Android's, not instead of it. With no secure
 * keyguard there is nothing to wait for and the lock appears immediately. These broadcasts cannot
 * be declared in a manifest -- Android requires them to be registered at runtime -- so [install] is
 * called from the Application, which is alive for as long as the launcher is.
 *
 * **This does not replace the keyguard.** Nothing can; there has been no API for it since Android 5.
 * If the system lock is a PIN, the user unlocks twice. Setting the system lock to None or Swipe
 * makes Prism's the only one, and the setup screen says so outright rather than letting someone
 * discover it.
 *
 * ## Why the launcher re-checks
 *
 * Home is not interceptable, but Prism *is* the home app -- so a press of Home brings
 * LauncherActivity forward, and it asks [showIfLocked] on resume. That closes the obvious hole
 * without needing a permission or an overlay.
 */
object LockGate {

    private const val TAG = "PrismLock"

    @Volatile private var locked = false

    /** Set while the lock activity is on screen, so it is not launched on top of itself. */
    @Volatile private var showing = false

    /**
     * When [showing] was last set, on the monotonic clock.
     *
     * Android 10+ can refuse a background activity launch WITHOUT throwing. When that happens the
     * flag used to stay true forever and the lock silently never appeared again for the life of the
     * process. A timestamp makes the flag self-healing: if no lock activity has announced itself
     * within [SHOW_GRACE_MS], the next resume tries again.
     */
    @Volatile private var showingSince = 0L

    val isLocked: Boolean get() = locked

    private var receiver: BroadcastReceiver? = null

    /**
     * Starts watching the screen. Safe to call more than once.
     *
     * Registered even when the lock is switched off: the setting can be turned on while the app is
     * running, and a receiver that only existed when the feature was already enabled would not take
     * effect until the next restart.
     */
    fun install(context: Context) {
        if (receiver != null) return

        val watcher = object : BroadcastReceiver() {
            override fun onReceive(ignored: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> arm(context)
                    Intent.ACTION_SCREEN_ON -> {
                        // With a secure system lock, showing over the keyguard would make the user
                        // unlock Prism before Android. Wait for ACTION_USER_PRESENT instead. A
                        // swipe-only keyguard has nothing to authenticate, so show immediately.
                        if (!hasSecureKeyguard(context)) show(context)
                    }
                    Intent.ACTION_USER_PRESENT -> show(context)
                }
            }
        }

        runCatching {
            context.applicationContext.registerReceiver(
                watcher,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
            )
            receiver = watcher
            PrismLogger.logInfo(TAG, "Lock gate installed")
        }.onFailure { PrismLogger.logWarning(TAG, "Could not watch the screen: ${it.message}") }
    }

    private fun arm(context: Context) {
        if (!enabled(context)) return
        locked = true
    }

    private fun show(context: Context) {
        if (!locked || showing || !enabled(context)) return
        launch(context)
    }

    /**
     * Bring the lock back after another app was opened while it was active.
     *
     * Unlike [showIfLocked], this does not trust the "already showing" flag. The accessibility
     * guard calls it precisely because a different app has just become visible, so the flag can
     * be stale for the length of an activity transition.
     */
    fun reassert(context: Context) {
        if (!locked || !enabled(context)) return
        showing = false
        launch(context)
    }

    /** Called by the launcher when it comes forward, in case Home was used to leave the lock. */
    fun showIfLocked(context: Context) {
        if (!locked || !enabled(context)) return

        if (showing) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - showingSince
            if (elapsed in 0 until SHOW_GRACE_MS) return
            // The launch was blocked, or the activity was destroyed without telling us. Either way
            // the old flag is a lie, and leaving it set is what made the lock disappear for good.
            PrismLogger.logWarning(TAG, "Lock was marked showing but never appeared; retrying")
            showing = false
        }
        launch(context)
    }

    private fun launch(context: Context) {
        showing = true
        showingSince = android.os.SystemClock.elapsedRealtime()
        LockGuardService.start(context)
        runCatching {
            context.applicationContext.startActivity(
                Intent(context.applicationContext, PrismLockActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                }
            )
        }.onFailure {
            showing = false
            PrismLogger.logWarning(TAG, "Could not show the lock: ${it.message}")
        }
    }

    /** The lock activity reporting that it is on screen, which keeps the retry grace honest. */
    fun markShown(context: Context) {
        showing = true
        showingSince = android.os.SystemClock.elapsedRealtime()
        LockGuardService.start(context)
    }

    /** The lock activity reporting that it let the user in. */
    fun markUnlocked(context: Context) {
        locked = false
        showing = false
        showingSince = 0L
        LockGuardService.sync(context)
    }

    /** The lock activity reporting that it is gone without unlocking (it was never configured). */
    fun markDismissed() {
        showing = false
        showingSince = 0L
    }

    /** Lets Settings turn the lock off without leaving stale state behind. */
    fun reset(context: Context) {
        locked = false
        showing = false
        showingSince = 0L
        LockGuardService.sync(context)
    }

    /** Locks immediately, without waiting for the screen to go off. */
    fun lockNow(context: Context) {
        if (!enabled(context)) return
        locked = true
        launch(context)
    }

    private fun hasSecureKeyguard(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(KeyguardManager::class.java)
        manager?.isKeyguardLocked == true && manager.isDeviceSecure
    }.getOrDefault(false)

    private fun enabled(context: Context): Boolean =
        PrismSettings.getLockScreenEnabled() && LockStore.isEnabled()

    /**
     * Whether this device has a usable fingerprint or face sensor.
     *
     * Asked in several places -- setup, settings, the consent prompt for an emergency contact -- so
     * the answer lives in one place rather than three slightly different checks.
     */
    fun biometricAvailable(context: Context): Boolean = runCatching {
        androidx.biometric.BiometricManager.from(context)
            .canAuthenticate(androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    /** Whether the running build can show an activity over the keyguard at all. */
    val canShowOverKeyguard: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    /** How long to wait for a launched lock activity to announce itself. */
    private const val SHOW_GRACE_MS = 2_000L
}
