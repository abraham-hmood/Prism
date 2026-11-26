package com.prism.launcher.systemui

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * Controls Prism's system shell.
 *
 * ## Two modes
 *
 * **Overlay shell** needs only the Prism accessibility service. An accessibility overlay sits
 * above the real status bar and covers it with Prism's own strip, so the system shade cannot be
 * pulled down from the top. It needs no device owner and no factory reset. The real status bar
 * still exists underneath, the navigation bar remains, and the keyguard is untouched.
 *
 * **Device-owner kiosk** is the stricter option. A device-owner package may disable the status
 * bar (and with it the system notification shade and quick settings), disable the keyguard, and
 * put the device into lock task. The system navigation bar still exists; [SystemUiAccessService]
 * puts its quick-control strip just above it.
 *
 * ## It is opt-in and reversible
 *
 * Arming either mode is an explicit action. [disableOverlay] removes the overlay strip and
 * restores the real status bar. [disable] additionally restores the device-owner policy and clears
 * the lock-task allowlist. Device owner itself is provisioned outside the app (normally with ADB
 * on a fresh device); the overlay mode does not need it.
 *
 * ## Why all launchable apps are allowlisted
 *
 * A kiosk shell that can only open Prism is not a shell. The point is to keep Prism's system
 * surfaces over the user's real apps, so every launcher activity is placed in the lock-task
 * allowlist. Lock task still prevents leaving the shell. Overlay mode has no allowlist because it
 * does not pin apps; it just keeps the surfaces on top.
 */
object PrismKiosk {

    const val ACTION_STATE_CHANGED = "com.prism.launcher.systemui.KIOSK_STATE_CHANGED"

    private const val PREFS = "prism_system_ui"
    private const val KEY_ENABLED = "kiosk_enabled"
    private const val KEY_OVERLAY = "overlay_shell_enabled"
    private const val KEY_OVERLAY_POLICY = "overlay_previous_policy_control"
    private const val POLICY_CONTROL = "policy_control"
    private const val IMMERSIVE_STATUS = "immersive.status=*"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun policy(context: Context): DevicePolicyManager? =
        context.getSystemService(DevicePolicyManager::class.java)

    fun admin(context: Context): ComponentName =
        ComponentName(context, PrismDeviceAdminReceiver::class.java)

    fun isDeviceOwner(context: Context): Boolean = runCatching {
        policy(context)?.isDeviceOwnerApp(context.packageName) == true
    }.getOrDefault(false)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false) && isDeviceOwner(context)

    /** The no-provisioning shell. It is inactive while the stricter kiosk is armed. */
    fun isOverlayEnabled(context: Context): Boolean =
        !isEnabled(context) && prefs(context).getBoolean(KEY_OVERLAY, false)

    /** True when either the overlay shell or device-owner kiosk is drawing Prism surfaces. */
    fun isShellActive(context: Context): Boolean =
        isEnabled(context) || isOverlayEnabled(context)

    fun isLockTaskActive(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@runCatching false
        manager.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    }.getOrDefault(false)

    /**
     * Arms the shell. Returns the first failure rather than silently leaving a half-disabled
     * device: if the status bar cannot be disabled, nothing is pinned.
     */
    fun enable(activity: Activity): Result<Unit> {
        val dpm = policy(activity)
            ?: return Result.failure(IllegalStateException("This build has no device policy service."))
        if (!isDeviceOwner(activity)) {
            return Result.failure(
                IllegalStateException("Prism is not device owner yet. Provision it first.")
            )
        }
        val admin = admin(activity)

        val statusBar = runCatching { dpm.setStatusBarDisabled(admin, true) }
        if (statusBar.isFailure) {
            return Result.failure(
                IllegalStateException(
                    "Android refused to disable the status bar: " +
                        (statusBar.exceptionOrNull()?.message ?: "unknown error")
                )
            )
        }

        // A secure lock screen cannot always be disabled. Kiosk still works when the keyguard is
        // allowed to remain, so this is best effort rather than a reason to abort.
        runCatching { dpm.setKeyguardDisabled(admin, true) }

        val packages = allowedPackages(activity)
        val lockPackages = runCatching { dpm.setLockTaskPackages(admin, packages) }
        if (lockPackages.isFailure) {
            runCatching { dpm.setStatusBarDisabled(admin, false) }
            return Result.failure(
                IllegalStateException(
                    "Android refused the kiosk allowlist: " +
                        (lockPackages.exceptionOrNull()?.message ?: "unknown error")
                )
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // No home, overview, notification shade or global actions inside the shell. Prism
            // supplies all of them.
            runCatching { dpm.setLockTaskFeatures(admin, 0) }
        }

        val pinned = runCatching { activity.startLockTask() }
        if (pinned.isFailure) {
            runCatching { dpm.setStatusBarDisabled(admin, false) }
            runCatching { dpm.setLockTaskPackages(admin, emptyArray()) }
            return Result.failure(
                IllegalStateException(
                    "Android did not enter lock task: " +
                        (pinned.exceptionOrNull()?.message ?: "unknown error")
                )
            )
        }

        // Kiosk supersedes the overlay shell. Clear its immersive policy and flag here so exiting
        // kiosk does not leave the real status bar hidden by the lighter shell.
        restoreOverlayPolicy(activity)
        prefs(activity).edit()
            .putBoolean(KEY_OVERLAY, false)
            .putBoolean(KEY_ENABLED, true)
            .apply()
        SystemUiAccessService.refresh(activity)
        activity.sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(activity.packageName))
        return Result.success(Unit)
    }

    /**
     * Arms the accessibility-only overlay shell. No device policy is touched.
     *
     * The status bar still exists underneath. The secure-setting grant lets Prism apply Android's
     * global `policy_control` immersive-status rule, which removes the real bar from the layout.
     * [SystemUiAccessService] then draws Prism's strip at the top and consumes the top edge. The
     * previous policy string is saved and restored on [disableOverlay].
     */
    fun enableOverlay(context: Context): Result<Unit> {
        if (!SystemUiAccessService.isEnabled(context)) {
            return Result.failure(
                IllegalStateException("Enable Prism system UI accessibility first.")
            )
        }
        if (!SystemUiAccessService.connected) {
            return Result.failure(
                IllegalStateException("Prism accessibility is still starting. Try again in a moment.")
            )
        }
        if (!canWriteSecureSettings(context)) {
            return Result.failure(
                IllegalStateException("Grant Prism the secure-settings permission shown below first.")
            )
        }
        if (isOverlayEnabled(context)) return Result.success(Unit)

        val preferences = prefs(context)
        val resolver = context.contentResolver
        val previousPolicy = Settings.Global.getString(resolver, POLICY_CONTROL)

        preferences.edit()
            .putBoolean(KEY_OVERLAY, true)
            .putString(KEY_OVERLAY_POLICY, previousPolicy ?: "")
            .apply()
        SystemUiAccessService.refresh(context)
        SystemUiAccessService.closePanels(context)

        val hidden = runCatching {
            Settings.Global.putString(resolver, POLICY_CONTROL, mergeImmersiveStatus(previousPolicy))
        }
        if (hidden.isFailure) {
            preferences.edit()
                .putBoolean(KEY_OVERLAY, false)
                .remove(KEY_OVERLAY_POLICY)
                .apply()
            SystemUiAccessService.refresh(context)
            return Result.failure(
                IllegalStateException(
                    "Android refused to hide the real status bar: " +
                        (hidden.exceptionOrNull()?.message ?: "unknown error")
                )
            )
        }

        SystemUiAccessService.closePanels(context)
        context.sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(context.packageName))
        return Result.success(Unit)
    }

    /** Removes the overlay strip and restores the real status bar, without touching kiosk state. */
    fun disableOverlay(context: Context): Result<Unit> {
        val preferences = prefs(context)
        val wasEnabled = preferences.getBoolean(KEY_OVERLAY, false)
        // Restore the system policy before removing the strip. If the grant was revoked, keeping
        // the strip is safer than leaving the real bar hidden with no replacement on top.
        if (!restoreOverlayPolicy(context)) {
            return Result.failure(
                IllegalStateException(
                    "Android refused to restore the real status bar. Grant secure settings access " +
                        "again, then disarm the overlay shell."
                )
            )
        }
        preferences.edit().putBoolean(KEY_OVERLAY, false).apply()
        SystemUiAccessService.refresh(context)
        SystemUiAccessService.closePanels(context)
        if (wasEnabled) {
            context.sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(context.packageName))
        }
        return Result.success(Unit)
    }

    /** Restores the `policy_control` value that was in force before the overlay shell was armed. */
    fun restoreOverlayPolicy(context: Context): Boolean {
        val preferences = prefs(context)
        if (!preferences.contains(KEY_OVERLAY_POLICY)) return true
        val saved = preferences.getString(KEY_OVERLAY_POLICY, "") ?: ""
        val target = saved.ifEmpty { null }
        val resolver = context.contentResolver
        if (Settings.Global.getString(resolver, POLICY_CONTROL) == target) {
            preferences.edit().remove(KEY_OVERLAY_POLICY).apply()
            return true
        }
        val restored = runCatching {
            Settings.Global.putString(resolver, POLICY_CONTROL, target)
        }
        if (restored.isSuccess) preferences.edit().remove(KEY_OVERLAY_POLICY).apply()
        return restored.isSuccess
    }

    fun canWriteSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun secureSettingsCommand(context: Context): String =
        "adb shell pm grant " + context.packageName +
            " android.permission.WRITE_SECURE_SETTINGS"

    private fun mergeImmersiveStatus(current: String?): String {
        val parts = current
            ?.split(':')
            ?.filter { it.isNotBlank() && !it.startsWith("immersive.status=") }
            ?: emptyList()
        return (parts + IMMERSIVE_STATUS).joinToString(":")
    }

    /** Restores the normal system bars, keyguard and lock-task allowlist. */
    fun disable(activity: Activity): Result<Unit> {
        runCatching { activity.stopLockTask() }
        val dpm = policy(activity)
        val admin = admin(activity)
        var failure: Throwable? = null
        if (dpm != null && isDeviceOwner(activity)) {
            runCatching { dpm.setStatusBarDisabled(admin, false) }
                .onFailure { failure = it }
            runCatching { dpm.setKeyguardDisabled(admin, false) }
            runCatching { dpm.setLockTaskPackages(admin, emptyArray()) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { dpm.setLockTaskFeatures(admin, 0) }
            }
        }
        prefs(activity).edit().putBoolean(KEY_ENABLED, false).apply()
        SystemUiAccessService.refresh(activity)
        activity.sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(activity.packageName))
        return failure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    /** Re-enters lock task after a reboot without changing any policy. */
    fun reenter(activity: Activity): Result<Unit> {
        if (!isEnabled(activity)) return Result.failure(IllegalStateException("Kiosk mode is off."))
        if (isLockTaskActive(activity)) return Result.success(Unit)
        return runCatching {
            activity.startLockTask()
            SystemUiAccessService.refresh(activity)
            activity.sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(activity.packageName))
        }
    }

    /** Every launcher package Prism can open while pinned, plus Prism itself. */
    fun allowedPackages(context: Context): Array<String> {
        val packages = linkedSetOf(context.packageName)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        runCatching {
            context.packageManager.queryIntentActivities(
                intent,
                PackageManager.MATCH_DEFAULT_ONLY,
            )
        }.getOrDefault(emptyList()).forEach { info ->
            info.activityInfo?.packageName?.takeIf { it.isNotBlank() }?.let { packages += it }
        }
        return packages.toTypedArray()
    }

    fun provisioningCommand(context: Context): String =
        "adb shell dpm set-device-owner " + context.packageName +
            "/.systemui.PrismDeviceAdminReceiver"
}
