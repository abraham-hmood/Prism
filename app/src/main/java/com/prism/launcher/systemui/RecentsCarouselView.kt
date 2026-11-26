package com.prism.launcher.systemui

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** One app on the recents carousel. */
data class RecentApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val taskId: Int?,
    val snapshot: Bitmap?,
)

/**
 * The foreground packages this accessibility service has seen, newest first.
 *
 * Android will not reliably hand a third-party app the full task list on current releases. When
 * `getRunningTasks` is restricted it returns only Prism's own task, so this tracker fills the gap
 * with the apps the service actually watched come forward.
 */
object RecentAppTracker {

    private const val MAX_TRACKED = 16
    private val order = LinkedHashMap<String, Long>()

    @Synchronized
    fun record(packageName: String) {
        if (packageName.isBlank()) return
        order.remove(packageName)
        order[packageName] = System.currentTimeMillis()
        while (order.size > MAX_TRACKED) {
            val oldest = order.entries.firstOrNull() ?: break
            order.remove(oldest.key)
        }
    }

    @Synchronized
    fun packages(): List<String> =
        order.entries.sortedByDescending { it.value }.map { it.key }

    @Synchronized
    fun clear() = order.clear()
}

/**
 * Usage history is what lets the carousel contain apps that were already running before the
 * accessibility service was enabled. Android does not expose a reliable "currently running"
 * package list to an ordinary app; usage events are the closest system-supported equivalent.
 *
 * This needs the Usage Access special permission. Reading events is harmless when it is refused:
 * the list simply falls back to the tasks and foreground packages the service can see.
 */
object RecentUsage {

    private const val LOOKBACK_MS = 7L * 24L * 60L * 60L * 1000L

    fun hasAccess(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun requestAccess(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** Package names ordered by their most recent foreground event. */
    @Suppress("DEPRECATION")
    fun packages(context: Context): List<String> {
        if (!hasAccess(context)) return emptyList()
        val manager = context.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val now = System.currentTimeMillis()
        val events = runCatching {
            manager.queryEvents(now - LOOKBACK_MS, now)
        }.getOrNull() ?: return emptyList()

        val latest = LinkedHashMap<String, Long>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.MOVE_TO_FOREGROUND) continue
            val packageName = event.packageName ?: continue
            if (packageName.isBlank()) continue
            latest.remove(packageName)
            latest[packageName] = event.timeStamp
        }
        // Some OEM builds report only the currently foregrounded package through the event
        // stream even when Usage Access is granted. queryUsageStats still carries the last-used
        // timestamp for the rest of the installed apps, so merge both sources.
        runCatching {
            manager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - LOOKBACK_MS,
                now,
            )
        }.getOrNull()?.forEach { stats ->
            val packageName = stats.packageName ?: return@forEach
            if (packageName.isBlank() || stats.lastTimeUsed <= 0L) return@forEach
            latest[packageName] = maxOf(latest[packageName] ?: 0L, stats.lastTimeUsed)
        }
        return latest.entries.sortedByDescending { it.value }.map { it.key }
    }
}

/** The last picture captured for an app, in memory only. */
object RecentSnapshots {

    /** Twelve megabytes of card-sized screenshots; enough for the carousel without hoarding. */
    private val cache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            maxOf(1, value.byteCount / 1024)
    }

    fun put(packageName: String, bitmap: Bitmap) {
        if (packageName.isBlank() || bitmap.isRecycled) return
        cache.put(packageName, bitmap)
    }

    fun get(packageName: String): Bitmap? {
        val bitmap = cache.get(packageName) ?: return null
        if (bitmap.isRecycled) {
            cache.remove(packageName)
            return null
        }
        return bitmap
    }

    fun clear() = cache.evictAll()
}

/**
 * Sources the cards.
 *
 * The order is intentional: real tasks first (they have the best thumbnails when Android permits
 * them), then the apps this service watched, then usage history from before the service started.
 * A package that appears in more than one source is only shown once.
 */
object RecentApps {

    private const val MAX_CARDS = 12

    @Suppress("DEPRECATION")
    fun load(context: Context): List<RecentApp> {
        val manager = context.getSystemService(ActivityManager::class.java)
        // getRunningTasks is limited to the caller's own task on modern Android; getRecentTasks
        // is restricted too, but some OEM builds still return the full list. Read both and keep
        // whichever tasks they expose.
        val recentTasks = runCatching {
            manager?.getRecentTasks(24, ActivityManager.RECENT_WITH_EXCLUDED).orEmpty()
        }.getOrDefault(emptyList())
        val runningTasks = runCatching {
            manager?.getRunningTasks(24).orEmpty()
        }.getOrDefault(emptyList())

        val seen = LinkedHashSet<String>()
        val result = mutableListOf<RecentApp>()
        fun addTask(packageName: String?, taskId: Int, thumbnail: Bitmap?, label: String?): Boolean {
            if (packageName == null) return false
            if (!isCandidate(context, packageName) || !seen.add(packageName)) return false
            result += entry(context, packageName, taskId, thumbnail, label)
            return result.size >= MAX_CARDS
        }
        for (task in recentTasks) {
            val packageName = (task.topActivity ?: task.baseActivity)?.packageName
            // RecentTaskInfo carries no thumbnail; RecentSnapshots supplies the card image.
            if (addTask(packageName, task.id, null, task.description?.toString())) {
                return result
            }
        }
        for (task in runningTasks) {
            val packageName = (task.topActivity ?: task.baseActivity)?.packageName
            if (addTask(packageName, task.id, task.thumbnail, task.description?.toString())) {
                return result
            }
        }

        for (packageName in RecentAppTracker.packages()) {
            if (!isCandidate(context, packageName) || !seen.add(packageName)) continue
            result += entry(context, packageName, taskId = null, thumbnail = null, labelHint = null)
            if (result.size >= MAX_CARDS) return result
        }

        for (packageName in RecentUsage.packages(context)) {
            if (!isCandidate(context, packageName) || !seen.add(packageName)) continue
            result += entry(context, packageName, taskId = null, thumbnail = null, labelHint = null)
            if (result.size >= MAX_CARDS) break
        }
        return result
    }

    private fun isCandidate(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        if (packageName == context.packageName) return false
        if (packageName == "android" || packageName == "com.android.systemui") return false
        val inputMethod = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.DEFAULT_INPUT_METHOD,
            )
        }.getOrNull()
        if (inputMethod != null &&
            ComponentName.unflattenFromString(inputMethod)?.packageName == packageName
        ) {
            return false
        }
        // A window with no launcher entry is a permission prompt or a system sub-screen, not an
        // app the carousel can return to.
        return runCatching {
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        }.getOrDefault(false)
    }

    private fun entry(
        context: Context,
        packageName: String,
        taskId: Int?,
        thumbnail: Bitmap?,
        labelHint: String?,
    ): RecentApp {
        val manager = context.packageManager
        val label = labelHint?.takeIf { it.isNotBlank() }
            ?: runCatching {
                manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
            }.getOrDefault(packageName.substringAfterLast('.'))
        val icon = runCatching { manager.getApplicationIcon(packageName) }.getOrNull()
        val snapshot = RecentSnapshots.get(packageName)
            ?: thumbnail?.takeIf { !it.isRecycled }
        return RecentApp(packageName, label, icon, taskId, snapshot)
    }
}

/**
 * The card fan itself.
 *
 * The cards sit on a circular arc whose centre is the Recents button. The newest app is nearest
 * the button and older cards sweep left and down around it, so the whole set reads as one
 * hemisphere rather than a flat row. There is no page background, title, subtitle or footer: the
 * overlay is only the cards, and the app underneath remains visible.
 *
 * A screenshot is the only way an ordinary app can show another app's current UI. The service
 * refreshes the foreground app just before this view opens; each background app's last captured
 * frame is used when Android refuses to expose its task thumbnail. A card without either still
 * shows the app icon instead of disappearing.
 */
class RecentsCarouselView(
    context: Context,
    private val style: SystemUiStyle,
    private val onClose: () -> Unit,
) : ViewGroup(context) {

    var onOpen: ((RecentApp) -> Unit)? = null
    var onRequestUsageAccess: (() -> Unit)? = null

    private val cards = mutableListOf<View>()
    private var apps: List<RecentApp> = emptyList()
    private var selected = 0f
    private var hasUsageAccess = false
    private var animator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var startSelected = 0f
    private var dragging = false

    private val empty = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(style.text)
        setPadding(dp(18f), dp(11f), dp(18f), dp(11f))
        background = GradientDrawable().apply {
            cornerRadius = dp(26f).toFloat()
            setColor(withAlpha(style.surfaceStrong, 235))
            setStroke(dp(1f), style.divider)
        }
        isClickable = true
        visibility = GONE
        setOnClickListener {
            if (!hasUsageAccess) onRequestUsageAccess?.invoke() else onClose()
        }
    }

    private val usagePill = TextView(context).apply {
        gravity = Gravity.CENTER
        text = "Allow access to all recent apps"
        textSize = 11f
        setTextColor(style.text)
        setPadding(dp(13f), dp(7f), dp(13f), dp(7f))
        background = GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat()
            setColor(withAlpha(style.surfaceStrong, 220))
            setStroke(dp(1f), style.divider)
        }
        isClickable = true
        visibility = GONE
        setOnClickListener { onRequestUsageAccess?.invoke() }
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = true
        addView(empty)
        addView(usagePill)
        // Cards use positive translationZ, so the permission prompt must sit above them too;
        // otherwise the lower half of the fan can cover it and make it untappable.
        empty.translationZ = 100f
        usagePill.translationZ = 100f
        alpha = 0f
        post {
            animate().alpha(1f).setDuration(160L).start()
        }
    }

    fun setApps(newApps: List<RecentApp>, usageAllowed: Boolean) {
        animator?.cancel()
        for (card in cards) removeView(card)
        cards.clear()
        apps = newApps
        hasUsageAccess = usageAllowed

        if (apps.isEmpty()) {
            empty.visibility = VISIBLE
            empty.text = if (usageAllowed) "No recent apps" else "Allow access to recent apps"
            empty.bringToFront()
            usagePill.visibility = GONE
        } else {
            empty.visibility = GONE
            apps.forEach { app ->
                val card = buildCard(app)
                cards += card
                addView(card)
            }
            usagePill.visibility = if (usageAllowed) GONE else VISIBLE
            if (usagePill.visibility == VISIBLE) usagePill.bringToFront()
        }
        selected = 0f
        requestLayout()
        invalidate()
    }

    private fun buildCard(app: RecentApp): View {
        val shell = FrameLayout(context).apply {
            clipToOutline = true
            elevation = dp(17f).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = style.cardRadius.toFloat()
                setColor(style.surfaceStrong)
                setStroke(dp(1f), style.divider)
            }
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            isClickable = true
            contentDescription = "Open ${app.label}"
            setOnClickListener { onOpen?.invoke(app) }
        }

        val screen = FrameLayout(context)
        shell.addView(
            screen,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val snapshot = app.snapshot
        if (snapshot != null) {
            screen.addView(
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(snapshot)
                },
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        } else {
            screen.setBackgroundColor(blend(style.surface, style.accent, 0.12f))
            if (app.icon != null) {
                screen.addView(
                    ImageView(context).apply { setImageDrawable(app.icon) },
                    FrameLayout.LayoutParams(dp(76f), dp(76f), Gravity.CENTER),
                )
            }
        }

        val chip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(5f), dp(10f), dp(5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(0xA6000000.toInt())
            }
            if (app.icon != null) {
                addView(
                    ImageView(context).apply { setImageDrawable(app.icon) },
                    LinearLayout.LayoutParams(dp(19f), dp(19f)).apply { marginEnd = dp(6f) },
                )
            }
            addView(
                TextView(context).apply {
                    text = app.label
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    maxWidth = dp(230f)
                },
            )
        }
        screen.addView(
            chip,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START,
            ).apply {
                marginStart = dp(9f)
                bottomMargin = dp(9f)
            },
        )
        return shell
    }

    private fun cardWidth(screenWidth: Int): Int =
        (screenWidth * 0.42f).toInt()
            .coerceAtMost(dp(330f))
            .coerceAtLeast(dp(210f))

    private fun cardHeight(screenHeight: Int): Int =
        (screenHeight * 0.30f).toInt()
            .coerceAtMost(dp(500f))
            .coerceAtLeast(dp(280f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenWidth = MeasureSpec.getSize(widthMeasureSpec)
        val screenHeight = MeasureSpec.getSize(heightMeasureSpec)
        val cardWidth = cardWidth(screenWidth)
        val cardHeight = cardHeight(screenHeight)

        empty.measure(
            MeasureSpec.makeMeasureSpec((screenWidth - dp(40f)).coerceAtLeast(1), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(screenHeight, MeasureSpec.AT_MOST),
        )
        usagePill.measure(
            MeasureSpec.makeMeasureSpec((screenWidth - dp(40f)).coerceAtLeast(1), MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec(screenHeight, MeasureSpec.AT_MOST),
        )
        for (card in cards) {
            card.measure(
                MeasureSpec.makeMeasureSpec(cardWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(cardHeight, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(screenWidth, screenHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val screenWidth = right - left
        val screenHeight = bottom - top
        empty.layout(
            (screenWidth - empty.measuredWidth) / 2,
            (screenHeight - empty.measuredHeight) / 2,
            (screenWidth + empty.measuredWidth) / 2,
            (screenHeight + empty.measuredHeight) / 2,
        )
        usagePill.layout(
            (screenWidth - usagePill.measuredWidth) / 2,
            screenHeight - usagePill.measuredHeight - dp(76f),
            (screenWidth + usagePill.measuredWidth) / 2,
            screenHeight - dp(76f),
        )
        if (cards.isEmpty()) return

        val cardWidth = cardWidth(screenWidth)
        val cardHeight = cardHeight(screenHeight)
        // The arc is centred on the Recents button. Keep its lower edge above the navigation
        // bar: the old anchor let the older half of the fan fall below the screen, which is why
        // the list looked like only the first card existed. Spread the available arc across the
        // whole list so every loaded app has a slot.
        val anchorX = screenWidth * 0.84f
        val anchorY = screenHeight - dp(130f)
        val orbit = min(screenWidth * 0.64f, screenHeight * 0.42f)
        val fanStep = if (cards.size <= 1) 0f else min(12f, 60f / (cards.size - 1))

        cards.forEachIndexed { index, card ->
            val distance = index - selected
            val angle = 260f - distance * fanStep
            val radians = Math.toRadians(angle.toDouble())
            val centerX = anchorX + cos(radians).toFloat() * orbit
            val centerY = anchorY + sin(radians).toFloat() * orbit

            card.layout(
                (centerX - cardWidth / 2f).roundToInt(),
                (centerY - cardHeight / 2f).roundToInt(),
                (centerX + cardWidth / 2f).roundToInt(),
                (centerY + cardHeight / 2f).roundToInt(),
            )
            card.pivotX = cardWidth / 2f
            card.pivotY = cardHeight / 2f
            val spread = abs(distance)
            val scale = (1f - min(spread, 3f) * 0.07f).coerceAtLeast(0.76f)
            card.scaleX = scale
            card.scaleY = scale
            card.rotation = ((angle - 260f) * 0.50f).coerceIn(-20f, 20f)
            card.alpha = (1f - spread * 0.07f).coerceIn(0.55f, 1f)
            card.translationZ = 24f - spread * 4f
            // Every app the carousel loaded stays hittable and visible. The fan can overlap,
            // but the selected card is on top and dragging moves the rest through the arc.
            card.isClickable = true
            card.visibility = View.VISIBLE
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                startSelected = selected
                dragging = false
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (apps.isNotEmpty() &&
                    abs(dx) > touchSlop &&
                    abs(dx) > abs(dy)
                ) {
                    dragging = true
                    startSelected = selected
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                startSelected = selected
                dragging = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragging &&
                    apps.isNotEmpty() &&
                    abs(dx) > touchSlop &&
                    abs(dx) > abs(dy)
                ) {
                    dragging = true
                    startSelected = selected
                }
                if (dragging && apps.isNotEmpty()) {
                    val perCard = (cardWidth(width) * 0.58f).coerceAtLeast(1f)
                    selected = (startSelected - dx / perCard)
                        .coerceIn(0f, (apps.size - 1).toFloat())
                    requestLayout()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (dragging) settle() else onClose()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging) settle()
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun settle() {
        if (apps.isEmpty()) {
            dragging = false
            return
        }
        val target = selected.roundToInt().coerceIn(0, apps.size - 1).toFloat()
        animator?.cancel()
        animator = ValueAnimator.ofFloat(selected, target).apply {
            duration = 170L
            addUpdateListener {
                selected = it.animatedValue as Float
                requestLayout()
            }
            start()
        }
        dragging = false
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()
}
