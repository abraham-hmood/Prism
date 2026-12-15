package com.prism.launcher.sam

import android.app.NotificationManager
import android.app.SearchManager
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import java.io.File
import java.util.Calendar

/**
 * What Sam can really do on an Android device.
 *
 * ## True means it happened
 *
 * Every method returns true only when the intent actually launched or the setting actually
 * changed. That is what lets a skill say "the alarm is set" instead of "I tried", and it is why the
 * Wi-Fi and Bluetooth switches below return false: modern Android does not let an app change them,
 * so the best available action is opening the panel, which is not the same thing as doing it.
 *
 * ## Nothing here asks for a permission it does not have
 *
 * Where a permission is missing the action opens the screen that grants it, or declines. None of
 * them throws, because a skill that crashed the assistant would be worse than one that says it
 * cannot.
 */
class AndroidSamActions(context: Context) : SamDeviceActions {

    private val app: Context = context.applicationContext

    /** The camera currently lit by [setFlashlight], so it can be turned off again. */
    private var torchCamera: String? = null

    // ── Apps and settings ───────────────────────────────────────────────────

    override fun openApp(name: String): Boolean {
        val wanted = name.trim().lowercase()
        if (wanted.isBlank()) return false
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = app.packageManager.queryIntentActivities(launcher, 0)
        val best = candidates
            .mapNotNull { info ->
                val label = info.loadLabel(app.packageManager).toString()
                val packageName = info.activityInfo.packageName
                val score = when {
                    label.equals(wanted, ignoreCase = true) -> 3
                    packageName.equals(wanted, ignoreCase = true) -> 3
                    label.lowercase().startsWith(wanted) -> 2
                    label.lowercase().contains(wanted) -> 1
                    else -> 0
                }
                if (score == 0) null else Triple(packageName, label, score)
            }
            .sortedByDescending { it.third }
            .firstOrNull()
            ?: return false
        val intent = app.packageManager.getLaunchIntentForPackage(best.first) ?: return false
        return launch(intent)
    }

    override fun openSetting(panel: String): Boolean {
        val action = when (panel.lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            "keyboard" -> Settings.ACTION_INPUT_METHOD_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            "date", "time" -> Settings.ACTION_DATE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return launch(Intent(action))
    }

    // ── Alarms, timers, time ────────────────────────────────────────────────

    override fun setAlarm(hour: Int, minute: Int, label: String): Boolean {
        val base = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
        // Skipping the clock app's own screen is what makes this feel like Sam set it. Some clock
        // apps refuse without the alarm permission, so the visible version is the fallback.
        if (launch(base.putExtra(AlarmClock.EXTRA_SKIP_UI, true))) return true
        return launch(base.putExtra(AlarmClock.EXTRA_SKIP_UI, false))
    }

    override fun showAlarms(): Boolean = launch(Intent(AlarmClock.ACTION_SHOW_ALARMS))

    override fun setTimer(seconds: Long, label: String): Boolean {
        if (seconds <= 0) return false
        val base = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds.toInt())
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
        if (launch(base.putExtra(AlarmClock.EXTRA_SKIP_UI, true))) return true
        return launch(base.putExtra(AlarmClock.EXTRA_SKIP_UI, false))
    }

    override fun showTimers(): Boolean = launch(Intent(AlarmClock.ACTION_SHOW_TIMERS))

    override fun startStopwatch(): Boolean = launch(Intent(AlarmClock.ACTION_SHOW_TIMERS))

    // ── Communication ───────────────────────────────────────────────────────

    override fun call(target: String): Boolean {
        val number = target.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (number.isBlank()) return false
        return launch(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
    }

    override fun showRecents(): Boolean = launch(Intent(Intent.ACTION_DIAL))

    override fun message(target: String, body: String): Boolean {
        if (target.isBlank()) return false
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(target)))
            .putExtra("sms_body", body)
        return launch(intent)
    }

    override fun readMessages(): Boolean =
        launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING))

    override fun sendEmail(to: String, subject: String, body: String): Boolean {
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(to)))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
        return launch(intent)
    }

    override fun addEvent(title: String, beginMillis: Long, durationMinutes: Int): Boolean {
        val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            .putExtra(
                CalendarContract.EXTRA_EVENT_END_TIME,
                beginMillis + durationMinutes.coerceAtLeast(15) * 60_000L,
            )
        return launch(intent)
    }

    override fun showCalendar(): Boolean {
        val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
            .appendPath(now().toString()).build()
        return launch(Intent(Intent.ACTION_VIEW, uri))
    }

    override fun addContact(name: String, number: String): Boolean {
        val intent = Intent(Intent.ACTION_INSERT).setData(ContactsContract.Contacts.CONTENT_URI)
            .putExtra(ContactsContract.Intents.Insert.NAME, name)
            .putExtra(ContactsContract.Intents.Insert.PHONE, number)
        return launch(intent)
    }

    // ── Places and the web ──────────────────────────────────────────────────

    override fun navigate(query: String): Boolean {
        if (query.isBlank()) return false
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(query))))
    }

    override fun nearby(kind: String): Boolean =
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(kind))))

    override fun searchWeb(query: String): Boolean {
        if (query.isBlank()) return false
        return launch(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query))
    }

    override fun openUrl(url: String): Boolean {
        val full = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://" + url
        return launch(Intent(Intent.ACTION_VIEW, Uri.parse(full)))
    }

    // ── Media ───────────────────────────────────────────────────────────────

    override fun play(query: String): Boolean {
        if (query.isBlank()) return mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        return launch(
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(SearchManager.QUERY, query)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override fun pause(): Boolean = mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)

    override fun resume(): Boolean = mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)

    override fun next(): Boolean = mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)

    override fun previous(): Boolean = mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    private fun mediaKey(code: Int): Boolean = runCatching {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        true
    }.getOrDefault(false)

    // ── Device controls ─────────────────────────────────────────────────────

    override fun setVolume(percent: Int): Boolean = runCatching {
        val audio = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val level = (max * percent.coerceIn(0, 100) / 100f).toInt()
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        true
    }.getOrDefault(false)

    override fun setBrightness(percent: Int): Boolean {
        if (!Settings.System.canWrite(app)) {
            // The user has to grant "modify system settings" on a screen only they can confirm, so
            // the honest answer is that it was not changed, plus the place to change that.
            launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + app.packageName)))
            return false
        }
        return runCatching {
            Settings.System.putInt(
                app.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                (255 * percent.coerceIn(0, 100) / 100f).toInt(),
            )
            true
        }.getOrDefault(false)
    }

    override fun setWifi(on: Boolean): Boolean {
        // An app cannot change Wi-Fi state on Android 10 and later. The panel is opened so the user
        // is one tap from the switch, and false is returned because the state did not change.
        openPanel("android.settings.panel.action.WIFI", Settings.ACTION_WIFI_SETTINGS)
        return false
    }

    override fun setBluetooth(on: Boolean): Boolean {
        openPanel("android.settings.panel.action.BLUETOOTH", Settings.ACTION_BLUETOOTH_SETTINGS)
        return false
    }

    override fun setAirplane(on: Boolean): Boolean {
        openPanel("android.settings.panel.action.INTERNET_CONNECTIVITY", Settings.ACTION_AIRPLANE_MODE_SETTINGS)
        return false
    }

    private fun openPanel(panelAction: String, fallback: String) {
        if (!launch(Intent(panelAction))) launch(Intent(fallback))
    }

    override fun setFlashlight(on: Boolean): Boolean = runCatching {
        val manager = app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
        if (on) {
            val id = torchCamera ?: manager.cameraIdList.firstOrNull { candidate ->
                manager.getCameraCharacteristics(candidate)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            manager.setTorchMode(id, true)
            torchCamera = id
        } else {
            torchCamera?.let { manager.setTorchMode(it, false) }
            torchCamera = null
        }
        true
    }.getOrDefault(false)

    override fun setDoNotDisturb(on: Boolean): Boolean = runCatching {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        if (!manager.isNotificationPolicyAccessGranted) {
            launch(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return false
        }
        manager.setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        true
    }.getOrDefault(false)

    override fun setRotationLock(on: Boolean): Boolean {
        if (!Settings.System.canWrite(app)) {
            launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + app.packageName)))
            return false
        }
        return runCatching {
            // Accelerometer rotation ON means unlocked.
            Settings.System.putInt(app.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (on) 0 else 1)
            true
        }.getOrDefault(false)
    }

    // ── Camera ──────────────────────────────────────────────────────────────

    override fun openCamera(): Boolean = launch(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))

    override fun takePhoto(): Boolean = launch(Intent(MediaStore.ACTION_IMAGE_CAPTURE))

    override fun recordVideo(): Boolean = launch(Intent(MediaStore.ACTION_VIDEO_CAPTURE))

    override fun takeSelfie(): Boolean = launch(
        Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra("android.intent.extras.CAMERA_FACING", 1)
            .putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
            .putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
    )

    // ── Reminders and notes ─────────────────────────────────────────────────

    override fun setReminder(text: String, atMillis: Long): Boolean {
        val delta = atMillis - now()
        if (delta <= 0) return false
        // A timer is what someone means by "remind me in twenty minutes": it keeps counting even
        // if the phone is asleep, and every clock app supports it without a calendar permission.
        if (delta <= 24L * 60 * 60 * 1000) return setTimer(delta / 1000, text)
        val calendar = Calendar.getInstance().apply { timeInMillis = atMillis }
        return setAlarm(calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), text)
    }

    override fun addNote(text: String): Boolean = runCatching {
        if (text.isBlank()) return false
        val file = notesFile()
        file.parentFile?.mkdirs()
        file.appendText(now().toString() + "\t" + text.replace('\t', ' ').replace('\n', ' ') + "\n")
        true
    }.getOrDefault(false)

    override fun readNotes(): Boolean = false

    /** The last few notes, for a skill that has to read them back. */
    fun notes(limit: Int = 5): List<String> = runCatching {
        notesFile().readLines().takeLast(limit).map { it.substringAfter('\t', it) }
    }.getOrDefault(emptyList())

    private fun notesFile(): File = File(File(app.filesDir, "sam"), "notes.txt")

    // ── Files and the clipboard ─────────────────────────────────────────────

    override fun openFiles(path: String?): Boolean =
        launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"))

    override fun share(text: String): Boolean = launch(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    )

    override fun copyToClipboard(text: String): Boolean = runCatching {
        val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        manager.setPrimaryClip(ClipData.newPlainText("Sam", text))
        true
    }.getOrDefault(false)

    override fun readClipboard(): String? = runCatching {
        val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
    }.getOrNull()

    override fun readNotifications(): String? = runCatching {
        val recent = com.prism.launcher.notifications.NotificationHistory.all().takeLast(5)
        if (recent.isEmpty()) null else recent.joinToString("\n") {
            it.appLabel + ": " + it.title + (if (it.text.isBlank()) "" else " - " + it.text)
        }
    }.getOrNull()

    // ── Screen, speech, Prism ───────────────────────────────────────────────

    override fun lockScreen(): Boolean = runCatching {
        val policy = app.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        // Prism ships no device-admin receiver, so this only works if some other admin already
        // manages the device. Declining is correct; locking someone's phone without that is not.
        val admin = policy.activeAdmins?.firstOrNull() ?: return false
        if (!policy.isAdminActive(admin)) return false
        policy.lockNow()
        true
    }.getOrDefault(false)

    override fun takeScreenshot(): Boolean = false

    override fun speak(text: String): Boolean = runCatching {
        com.prism.launcher.speech.PrismSpeaker.speak(text, com.prism.launcher.PrismSettings.VOICE_SPEAKER_SAM)
        true
    }.getOrDefault(false)

    override fun stopSpeaking(): Boolean = runCatching {
        com.prism.launcher.speech.PrismSpeaker.stop()
        true
    }.getOrDefault(false)

    override fun openPrismPage(page: String): Boolean {
        val intent = when (page.lowercase()) {
            "settings", "prism settings" -> Intent(app, com.prism.launcher.SettingsActivity::class.java)
            "sam", "sam settings" -> Intent(app, SamSettingsActivity::class.java)
            "voice", "voice profile" -> Intent(app, SamVoiceProfileActivity::class.java)
            else -> return false
        }
        return launch(intent)
    }

    // ── Facts about this device ─────────────────────────────────────────────

    override fun batteryPercent(): Int = runCatching {
        val manager = app.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    }.getOrDefault(-1)

    override fun isCharging(): Boolean = runCatching {
        val status = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }.getOrDefault(false)

    override fun storageFreeBytes(): Long = runCatching {
        StatFs(app.filesDir.absolutePath).availableBytes
    }.getOrDefault(-1L)

    override fun deviceName(): String = android.os.Build.MODEL.orEmpty()

    override fun utcOffsetMinutes(): Int =
        java.util.TimeZone.getDefault().getOffset(now()) / 60_000

    override fun canCommunicate(): Boolean = true

    // ── Plumbing ────────────────────────────────────────────────────────────

    /**
     * Starts an activity and says whether it started.
     *
     * No `resolveActivity` check: on Android 11 and later package visibility can make a perfectly
     * good handler look absent, and the exception from `startActivity` is the accurate answer.
     */
    private fun launch(intent: Intent): Boolean = runCatching {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(intent)
        true
    }.getOrDefault(false)
}
