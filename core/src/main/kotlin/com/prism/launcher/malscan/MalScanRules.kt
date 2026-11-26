package com.prism.launcher.malscan

/**
 * What MalScan looks for. Tables, not logic, so the reasoning for each entry sits beside it and a rule
 * can be changed without reading the analyzer.
 *
 * ## HOW TO READ A SEVERITY HERE
 *
 * Almost nothing in these tables is malware on its own: a messaging app reads contacts, a navigation
 * app reads location, a password manager uses accessibility. Single signals are LOW or MEDIUM. What
 * real Android malware looks like is a COMBINATION -- an accessibility service plus an overlay plus SMS
 * access is a banking trojan's toolkit; a hidden icon plus a notification listener is stalkerware -- and
 * those combinations are where HIGH and CRITICAL come from (see [combinations] in the analyzer).
 */
object MalScanRules {

    class PermissionRule(val severity: Severity, val why: String)

    val PERMISSIONS: Map<String, PermissionRule> = mapOf(
        "android.permission.READ_SMS" to PermissionRule(Severity.MEDIUM, "can read your text messages, including one-time codes"),
        "android.permission.RECEIVE_SMS" to PermissionRule(Severity.MEDIUM, "sees every text as it arrives"),
        "android.permission.SEND_SMS" to PermissionRule(Severity.MEDIUM, "can send texts, including to premium numbers"),
        "android.permission.READ_CALL_LOG" to PermissionRule(Severity.LOW, "can read who you called and when"),
        "android.permission.PROCESS_OUTGOING_CALLS" to PermissionRule(Severity.MEDIUM, "sees and can redirect outgoing calls"),
        "android.permission.READ_CONTACTS" to PermissionRule(Severity.LOW, "can read your contacts"),
        "android.permission.RECORD_AUDIO" to PermissionRule(Severity.LOW, "can use the microphone"),
        "android.permission.CAMERA" to PermissionRule(Severity.LOW, "can use the camera"),
        "android.permission.ACCESS_FINE_LOCATION" to PermissionRule(Severity.LOW, "knows your precise location"),
        "android.permission.ACCESS_BACKGROUND_LOCATION" to PermissionRule(Severity.MEDIUM, "tracks your location when not in use"),
        "android.permission.SYSTEM_ALERT_WINDOW" to PermissionRule(Severity.MEDIUM, "can draw over other apps (fake login screens)"),
        "android.permission.REQUEST_INSTALL_PACKAGES" to PermissionRule(Severity.MEDIUM, "can install other apps"),
        "android.permission.QUERY_ALL_PACKAGES" to PermissionRule(Severity.LOW, "can list every app you have"),
        "android.permission.MANAGE_EXTERNAL_STORAGE" to PermissionRule(Severity.MEDIUM, "can read and change all your files"),
        "android.permission.READ_PHONE_STATE" to PermissionRule(Severity.LOW, "can read phone identifiers and call state"),
        "android.permission.CHANGE_NETWORK_STATE" to PermissionRule(Severity.INFO, "can change network settings"),
        "android.permission.WRITE_SETTINGS" to PermissionRule(Severity.LOW, "can change system settings"),
        "android.permission.RECEIVE_BOOT_COMPLETED" to PermissionRule(Severity.INFO, "starts when the phone boots"),
        "android.permission.USE_FULL_SCREEN_INTENT" to PermissionRule(Severity.LOW, "can take over the screen"),
        "android.permission.PACKAGE_USAGE_STATS" to PermissionRule(Severity.LOW, "can see which apps you use"),
        "android.permission.BIND_ACCESSIBILITY_SERVICE" to PermissionRule(Severity.MEDIUM, "can read the screen and press buttons for you"),
        "android.permission.BIND_DEVICE_ADMIN" to PermissionRule(Severity.MEDIUM, "can lock or wipe the phone and resist removal"),
        "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" to PermissionRule(Severity.MEDIUM, "reads every notification, including codes"),
        "android.permission.BIND_VPN_SERVICE" to PermissionRule(Severity.LOW, "can route your traffic through itself"),
    )

    enum class Kind { SOURCE, SINK, DYNAMIC, EXEC, SMS_SEND, SURVEILLANCE, CONTROL, HIDE, OVERLAY, INSTALL, ROOT, CRYPTO, NET }

    /**
     * Framework methods by `Lclass;->name`. [sensitive] marks sources whose data leaving the phone is
     * serious on its own (texts, contacts, audio), as against merely identifying (an ID).
     */
    class ApiRule(
        val key: String,
        val kind: Kind,
        val severity: Severity,
        val title: String,
        val sensitive: Boolean = false,
    )

    val APIS: List<ApiRule> = listOf(
        // Sources: data about the user.
        ApiRule("Landroid/telephony/TelephonyManager;->getDeviceId", Kind.SOURCE, Severity.LOW, "reads the IMEI"),
        ApiRule("Landroid/telephony/TelephonyManager;->getImei", Kind.SOURCE, Severity.LOW, "reads the IMEI"),
        ApiRule("Landroid/telephony/TelephonyManager;->getSubscriberId", Kind.SOURCE, Severity.LOW, "reads the SIM's subscriber ID"),
        ApiRule("Landroid/telephony/TelephonyManager;->getSimSerialNumber", Kind.SOURCE, Severity.LOW, "reads the SIM serial"),
        ApiRule("Landroid/telephony/TelephonyManager;->getLine1Number", Kind.SOURCE, Severity.LOW, "reads your phone number", sensitive = true),
        ApiRule("Landroid/accounts/AccountManager;->getAccounts", Kind.SOURCE, Severity.LOW, "lists your accounts"),
        ApiRule("Landroid/location/LocationManager;->getLastKnownLocation", Kind.SOURCE, Severity.LOW, "reads your location", sensitive = true),
        ApiRule("Landroid/location/LocationManager;->requestLocationUpdates", Kind.SOURCE, Severity.LOW, "tracks your location", sensitive = true),
        ApiRule("Landroid/media/AudioRecord;->startRecording", Kind.SOURCE, Severity.LOW, "records audio", sensitive = true),
        ApiRule("Landroid/media/MediaRecorder;->setAudioSource", Kind.SOURCE, Severity.LOW, "records audio", sensitive = true),
        ApiRule("Landroid/hardware/Camera;->open", Kind.SOURCE, Severity.LOW, "opens the camera", sensitive = true),
        ApiRule("Landroid/hardware/camera2/CameraManager;->openCamera", Kind.SOURCE, Severity.LOW, "opens the camera", sensitive = true),
        ApiRule("Landroid/content/ClipboardManager;->getPrimaryClip", Kind.SOURCE, Severity.LOW, "reads the clipboard", sensitive = true),
        ApiRule("Landroid/view/accessibility/AccessibilityEvent;->getText", Kind.SOURCE, Severity.MEDIUM, "reads text from other apps' screens", sensitive = true),
        ApiRule("Landroid/view/accessibility/AccessibilityNodeInfo;->getText", Kind.SOURCE, Severity.MEDIUM, "reads text from other apps' screens", sensitive = true),
        ApiRule("Landroid/service/notification/StatusBarNotification;->getNotification", Kind.SOURCE, Severity.LOW, "reads other apps' notifications", sensitive = true),
        ApiRule("Landroid/content/pm/PackageManager;->getInstalledPackages", Kind.SOURCE, Severity.LOW, "lists your apps"),
        ApiRule("Landroid/content/pm/PackageManager;->getInstalledApplications", Kind.SOURCE, Severity.LOW, "lists your apps"),
        ApiRule("Landroid/telephony/SmsMessage;->getMessageBody", Kind.SOURCE, Severity.MEDIUM, "reads incoming texts", sensitive = true),
        ApiRule("Landroid/telephony/SmsMessage;->createFromPdu", Kind.SOURCE, Severity.MEDIUM, "decodes incoming texts", sensitive = true),
        ApiRule("Landroid/media/projection/MediaProjection;->createVirtualDisplay", Kind.SOURCE, Severity.MEDIUM, "captures the screen", sensitive = true),

        // Sinks: ways data leaves.
        ApiRule("Ljava/net/URL;->openConnection", Kind.SINK, Severity.INFO, "opens a network connection"),
        ApiRule("Ljava/net/HttpURLConnection;->getOutputStream", Kind.SINK, Severity.INFO, "uploads over HTTP"),
        ApiRule("Ljava/net/URLConnection;->getOutputStream", Kind.SINK, Severity.INFO, "uploads over HTTP"),
        ApiRule("Ljava/net/Socket;->getOutputStream", Kind.SINK, Severity.LOW, "writes to a raw socket"),
        ApiRule("Ljava/net/Socket;-><init>", Kind.SINK, Severity.INFO, "opens a raw socket"),
        ApiRule("Lokhttp3/OkHttpClient;->newCall", Kind.SINK, Severity.INFO, "makes HTTP requests"),
        ApiRule("Lokhttp3/RequestBody;->create", Kind.SINK, Severity.INFO, "builds an upload"),
        ApiRule("Lokhttp3/WebSocket;->send", Kind.SINK, Severity.LOW, "sends over a websocket"),
        ApiRule("Lorg/apache/http/impl/client/DefaultHttpClient;->execute", Kind.SINK, Severity.INFO, "makes HTTP requests"),
        ApiRule("Ljava/net/DatagramSocket;->send", Kind.SINK, Severity.LOW, "sends UDP packets"),

        // Code that was not in the APK.
        ApiRule("Ldalvik/system/DexClassLoader;-><init>", Kind.DYNAMIC, Severity.MEDIUM, "loads code from a file at runtime"),
        ApiRule("Ldalvik/system/InMemoryDexClassLoader;-><init>", Kind.DYNAMIC, Severity.HIGH, "loads code straight from memory"),
        ApiRule("Ldalvik/system/PathClassLoader;-><init>", Kind.DYNAMIC, Severity.LOW, "builds its own class loader"),
        ApiRule("Ldalvik/system/DexFile;->loadDex", Kind.DYNAMIC, Severity.MEDIUM, "loads a dex file at runtime"),
        ApiRule("Ljava/lang/System;->load", Kind.DYNAMIC, Severity.LOW, "loads a native library by path"),
        ApiRule("Ljava/lang/Runtime;->load", Kind.DYNAMIC, Severity.LOW, "loads a native library by path"),
        ApiRule("Ljava/lang/reflect/Method;->invoke", Kind.DYNAMIC, Severity.INFO, "calls methods by reflection"),
        ApiRule("Ljava/lang/Runtime;->exec", Kind.EXEC, Severity.MEDIUM, "runs shell commands"),
        ApiRule("Ljava/lang/ProcessBuilder;->start", Kind.EXEC, Severity.MEDIUM, "runs shell commands"),

        // Actions with consequences.
        ApiRule("Landroid/telephony/SmsManager;->sendTextMessage", Kind.SMS_SEND, Severity.MEDIUM, "sends text messages"),
        ApiRule("Landroid/telephony/SmsManager;->sendMultipartTextMessage", Kind.SMS_SEND, Severity.MEDIUM, "sends text messages"),
        ApiRule("Landroid/telephony/SmsManager;->sendDataMessage", Kind.SMS_SEND, Severity.MEDIUM, "sends binary SMS"),
        ApiRule("Landroid/content/BroadcastReceiver;->abortBroadcast", Kind.HIDE, Severity.MEDIUM, "can hide incoming texts from other apps"),
        ApiRule("Landroid/accessibilityservice/AccessibilityService;->performGlobalAction", Kind.CONTROL, Severity.MEDIUM, "presses system buttons for you"),
        ApiRule("Landroid/accessibilityservice/AccessibilityService;->dispatchGesture", Kind.CONTROL, Severity.MEDIUM, "taps and swipes for you"),
        ApiRule("Landroid/view/accessibility/AccessibilityNodeInfo;->performAction", Kind.CONTROL, Severity.MEDIUM, "operates other apps' controls"),
        ApiRule("Landroid/app/admin/DevicePolicyManager;->lockNow", Kind.CONTROL, Severity.MEDIUM, "can lock the phone"),
        ApiRule("Landroid/app/admin/DevicePolicyManager;->resetPassword", Kind.CONTROL, Severity.HIGH, "can change your lock-screen password"),
        ApiRule("Landroid/app/admin/DevicePolicyManager;->wipeData", Kind.CONTROL, Severity.HIGH, "can wipe the phone"),
        ApiRule("Landroid/content/pm/PackageManager;->setComponentEnabledSetting", Kind.HIDE, Severity.LOW, "can hide its own icon"),
        ApiRule("Landroid/service/notification/NotificationListenerService;->cancelNotification", Kind.HIDE, Severity.MEDIUM, "can dismiss other apps' notifications"),
        ApiRule("Landroid/service/notification/NotificationListenerService;->cancelAllNotifications", Kind.HIDE, Severity.MEDIUM, "can dismiss all notifications"),
        ApiRule("Landroid/view/WindowManager;->addView", Kind.OVERLAY, Severity.INFO, "adds windows"),
        ApiRule("Landroid/content/pm/PackageInstaller\$Session;->commit", Kind.INSTALL, Severity.MEDIUM, "installs apps"),
        ApiRule("Landroid/media/projection/MediaProjectionManager;->createScreenCaptureIntent", Kind.SURVEILLANCE, Severity.LOW, "asks to record the screen"),
        ApiRule("Landroid/net/VpnService\$Builder;->establish", Kind.NET, Severity.LOW, "routes traffic through itself"),
        ApiRule("Landroid/app/ActivityManager;->killBackgroundProcesses", Kind.CONTROL, Severity.LOW, "kills other apps"),
    )

    val API_INDEX: Map<String, ApiRule> = APIS.associateBy { it.key }

    /** Strings whose presence is meaningful: shell, root, mining, and the paths spyware reads. */
    class StringRule(val pattern: Regex, val severity: Severity, val title: String, val category: Category)

    val STRINGS: List<StringRule> = listOf(
        StringRule(Regex("^/system/(x)?bin/su$|^su$|^/sbin/su$"), Severity.MEDIUM, "looks for or runs the root binary", Category.API),
        StringRule(Regex("magisk|supersu|com\\.topjohnwu", RegexOption.IGNORE_CASE), Severity.LOW, "checks for root tools", Category.API),
        StringRule(Regex("^pm (install|uninstall|grant|disable)"), Severity.MEDIUM, "issues package-manager shell commands", Category.API),
        StringRule(Regex("stratum\\+tcp|xmrig|cryptonight|coinhive", RegexOption.IGNORE_CASE), Severity.HIGH, "contains cryptocurrency-mining code", Category.API),
        StringRule(Regex("^content://sms|^content://mms-sms"), Severity.MEDIUM, "reads the text-message database", Category.API),
        StringRule(Regex("^content://call_log"), Severity.LOW, "reads the call log", Category.API),
        StringRule(Regex("^/proc/net/(tcp|udp)"), Severity.LOW, "reads other apps' network connections", Category.API),
        StringRule(Regex("enabled_accessibility_services"), Severity.MEDIUM, "checks whether its accessibility service is on", Category.API),
        StringRule(Regex("application/vnd\\.android\\.package-archive"), Severity.LOW, "handles APK files", Category.API),
        StringRule(Regex("frida|xposed|substrate", RegexOption.IGNORE_CASE), Severity.LOW, "checks for analysis tools", Category.OBFUSCATION),
        StringRule(Regex("^(AES/ECB|DES/|DESede/ECB)"), Severity.LOW, "uses weak encryption (ECB or DES)", Category.VULNERABILITY),
    )

    /** URL hosts that are routinely abused as malware command channels or drops. */
    class UrlRule(val pattern: Regex, val severity: Severity, val why: String)

    val URLS: List<UrlRule> = listOf(
        UrlRule(Regex("api\\.telegram\\.org/bot", RegexOption.IGNORE_CASE), Severity.HIGH, "a Telegram bot -- a common way spyware sends data out"),
        UrlRule(Regex("discord(app)?\\.com/api/webhooks", RegexOption.IGNORE_CASE), Severity.HIGH, "a Discord webhook -- a common exfiltration channel"),
        UrlRule(Regex("pastebin\\.com/raw|paste\\.ee/r|ghostbin|rentry\\.co", RegexOption.IGNORE_CASE), Severity.MEDIUM, "a paste site -- used to fetch commands or payloads"),
        UrlRule(Regex("\\.(ngrok\\.io|ngrok-free\\.app|duckdns\\.org|no-ip\\.(org|biz)|ddns\\.net|hopto\\.org|serveo\\.net|trycloudflare\\.com)", RegexOption.IGNORE_CASE), Severity.MEDIUM, "a tunnel or dynamic-DNS host -- often a home-run command server"),
        UrlRule(Regex("^https?://\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/|$)"), Severity.MEDIUM, "a bare IP address rather than a domain"),
        UrlRule(Regex("\\.(apk|dex|jar)(\\?|$)", RegexOption.IGNORE_CASE), Severity.MEDIUM, "downloads code (.apk, .dex or .jar)"),
        UrlRule(Regex("^http://", RegexOption.IGNORE_CASE), Severity.INFO, "unencrypted HTTP"),
    )

    val URL_PATTERN = Regex("(?i)\\b(?:https?|wss?|ftp)://[\\w.-]+(?::\\d+)?(?:/[^\\s\"'<>]*)?")

    /** Native libraries that belong to commercial packers, which hide an app's real code. */
    val PACKERS: Map<String, String> = mapOf(
        "libjiagu" to "Qihoo 360 Jiagu", "libsecexe" to "Bangcle", "libsecmain" to "Bangcle",
        "libDexHelper" to "SecNeo", "libprotectClass" to "SecNeo", "libexec.so" to "Bangcle",
        "libtup" to "Tencent Legu", "libshell" to "Tencent Legu", "libmobisec" to "Alibaba",
        "libnqshield" to "NQ Shield", "libedog" to "Ijiami", "libbaiduprotect" to "Baidu",
        "libtosprotection" to "Tencent", "libAPKProtect" to "APKProtect", "libSecShell" to "SecShell",
        "libx3g" to "Ijiami", "libjgdtc" to "Jiagu", "libapssec" to "AppSealing", "libnesec" to "NetEase",
        "libsgmain" to "Alibaba SecurityGuard",
    )

    /** Strings inside a native library that point at anti-analysis or privilege games. */
    val NATIVE_STRINGS: List<Pair<String, String>> = listOf(
        "ptrace" to "can attach to processes (anti-debugging, or injecting into others)",
        "/proc/self/maps" to "inspects its own memory map (anti-tamper or hooking)",
        "/system/bin/su" to "looks for root",
        "frida" to "checks for the Frida analysis tool",
        "execve" to "runs other programs",
        "mprotect" to "changes memory protection (unpacking code)",
        "inotify_add_watch" to "watches files (anti-debugging)",
        "dlopen" to "loads libraries by name at runtime",
    )
}
