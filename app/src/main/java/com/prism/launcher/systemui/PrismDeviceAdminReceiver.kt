package com.prism.launcher.systemui

import android.app.admin.DeviceAdminReceiver

/**
 * The admin component Android requires before a package may become device owner.
 *
 * It is intentionally empty. The capabilities Prism uses -- disabling the status bar, disabling
 * the keyguard and entering lock task -- are device-owner methods on DevicePolicyManager; the
 * receiver is the identity Android checks, not a policy engine of its own.
 */
class PrismDeviceAdminReceiver : DeviceAdminReceiver()
