package com.prism.launcher.minigames.heroes

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.prism.launcher.PrismSettings
import com.prism.launcher.heroes.BoosterType
import com.prism.launcher.heroes.Character
import com.prism.launcher.heroes.Emergency
import com.prism.launcher.heroes.HeroBanter
import com.prism.launcher.heroes.HeroEmergencies
import com.prism.launcher.heroes.HeroPlace
import com.prism.launcher.heroes.HeroPlaces
import com.prism.launcher.heroes.HeroPortraits
import com.prism.launcher.heroes.HeroRoster
import com.prism.launcher.heroes.HeroesStore
import com.prism.launcher.heroes.HeroesWorld
import com.prism.launcher.heroes.Incident
import com.prism.launcher.heroes.IncidentStatus
import com.prism.launcher.heroes.PlotStatus
import com.prism.launcher.heroes.Power
import com.prism.launcher.heroes.Side
import com.prism.launcher.heroes.ServiceKind
import com.prism.launcher.heroes.UnitState
import com.prism.launcher.maps.LatLon
import com.prism.launcher.maps.MapGeo
import com.prism.launcher.maps.MapProjection
import com.prism.launcher.maps.MapServices
import com.prism.launcher.maps.MapsPageView
import com.prism.launcher.maps.OsmMapView
import com.prism.launcher.minigames.TopInsetAware
import com.prism.launcher.nora.IosUi
import com.prism.launcher.trusted.PrismLocations
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Heroes: a superhero dispatch game played on the Map page's own map.
 *
 * Emergencies appear at real places in the player's state or province, as pins coloured by
 * severity. Tapping one opens a panel (a view on the map, not a dialog) to choose who to send; the
 * chosen heroes leave from where the player is, follow the road (or fly straight), and take time to
 * deal with it. Each emergency leaves a mark on the map that stays.
 *
 * The switch at the top swaps sides. In villain mode the roster is the villains, tapping a place lists
 * what they can do to it, and the game's heroes come to stop them.
 */
class HeroesGameView(context: Context) : FrameLayout(context), TopInsetAware {

    private val world = HeroesWorld()
    private val map = OsmMapView(context)

    init { HeroArt.assets = context.applicationContext.assets }
    private val handler = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-heroes").apply { isDaemon = true } }
    private val routeWork = Executors.newFixedThreadPool(2) { r -> Thread(r, "prism-heroes-route").apply { isDaemon = true } }
    private val paintWork = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-heroes-paint").apply { isDaemon = true } }
    private val routing = ConcurrentHashMap.newKeySet<String>()
    private val density = resources.displayMetrics.density
    private val rtl = PrismSettings.getRtlLayout()

    private var atlas: HeroPlaces.Atlas? = null
    private var ready = false
    private var running = false
    private var lastFrame = 0L
    private var lastSave = 0L
    private var lastRefresh = 0L
    private var bootStarted = false

    // Chrome.
    private val topBar = LinearLayout(context)
    private val modeSwitch = Switch(context)
    private val modeLabel = TextView(context)
    private val statusText = TextView(context)
    private val menuButton = TextView(context)
    private val ticker = TextView(context)
    private val banterButton = TextView(context)
    private val panelHost = FrameLayout(context)
    private var panel: View? = null
    private var panelKind = PanelKind.NONE
    private var panelUpdate: (() -> Unit)? = null

    private enum class PanelKind { NONE, INCIDENT, PLACE, ROSTER, PROFILE, NOTICE, STRIKE }

    private var openIncidentId: String? = null
    private var rosterQuery = ""
    private val team = LinkedHashSet<String>()
    private var pendingScheme: Int? = null

    // Banter.
    private var muted = false
    private var nextBanterAt = 0L
    private val banterBusy = AtomicBoolean(false)
    private val banterCancelled = AtomicBoolean(false)
    @Volatile private var speaking: HeroBanter.Line? = null

    // Portraits.
    private val painting = LinkedHashSet<String>()
    @Volatile private var paintProgress = 0f
    @Volatile private var paintingId: String? = null
    private val paintErrors = HashMap<String, String>()
    @Volatile private var noImageModel = false

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val dt = if (lastFrame == 0L) 0.0 else min((now - lastFrame) / 1000.0, 0.25)
            lastFrame = now
            if (ready) {
                world.tick(dt)
                pumpRoutes()
                maybeBanter(now)
                if (now - lastRefresh > 400) {
                    lastRefresh = now
                    refreshChrome()
                    panelUpdate?.invoke()
                }
                if (now - lastSave > 20_000) {
                    lastSave = now
                    saveSoon()
                }
            }
            map.invalidate()
            handler.postDelayed(this, 33L)
        }
    }

    init {
        setBackgroundColor(Color.rgb(14, 14, 18))
        map.dark = IosUi.isDark(context)
        map.overlay = { canvas, projection -> drawWorld(canvas, projection) }
        map.onTapAt = { x, y -> handleTap(x, y) }
        map.onMapTap = { if (panelKind == PanelKind.INCIDENT || panelKind == PanelKind.PLACE || panelKind == PanelKind.STRIKE) closePanel() }
        addView(map, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        buildTopBar()
        buildBottomBar()
        addView(panelHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        panelHost.isClickable = false
        refreshChrome()
    }

    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    // ---- Lifecycle -----------------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        banterCancelled.set(false)
        if (!bootStarted) {
            bootStarted = true
            boot()
        }
        start()
    }

    override fun onDetachedFromWindow() {
        stop()
        banterCancelled.set(true)
        runCatching { com.prism.launcher.speech.PrismSpeaker.stop() }
        if (ready) {
            val snapshot = world.toJson().toString()
            work.execute { saveSnapshot(snapshot) }
        }
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) start() else {
            stop()
            if (ready) saveSoon()
        }
    }

    private fun start() {
        if (running || !isAttachedToWindow) return
        running = true
        lastFrame = 0L
        handler.post(frame)
    }

    private fun stop() {
        running = false
        handler.removeCallbacks(frame)
    }

    override fun applyTopInset(pixels: Int) {
        (topBar.layoutParams as LayoutParams).topMargin = pixels + dp(4f)
        topBar.requestLayout()
        (panelHost.layoutParams as LayoutParams).topMargin = pixels
        panelHost.requestLayout()
    }

    private fun saveSoon() {
        val snapshot = world.toJson().toString()
        work.execute { saveSnapshot(snapshot) }
    }

    private fun saveSnapshot(json: String) {
        runCatching {
            val copy = HeroesWorld()
            copy.loadJson(com.prism.core.json.JSONObject(json))
            HeroesStore.save(copy)
        }
    }

    /** Loads the saved game and the map of the player's region, then starts the clock. */
    private fun boot() {
        status("Loading…")
        work.execute {
            // Read here, applied on the UI thread: the world is drawn every frame, and loading it
            // from this thread while a frame iterated its units crashed the launcher.
            val saved = HeroesStore.read()
            val cached = HeroPlaces.cached()
            handler.post {
                if (saved != null) {
                    world.loadJson(saved)
                    saved.optLong("savedAt").takeIf { it > 0 }?.let { world.recoverWhileAway((System.currentTimeMillis() - it) / 1000.0) }
                }
                modeSwitch.isChecked = world.mode == Side.VILLAIN
                if (cached != null) applyAtlas(cached, null, fit = true)
                locate { here -> work.execute { refreshAtlas(here, cached) } }
            }
        }
    }

    private fun refreshAtlas(here: LatLon?, cached: HeroPlaces.Atlas?) {
        val known = world.home.takeIf { it.lat != 0.0 || it.lon != 0.0 }
        val home = here ?: known ?: cached?.bounds?.centre
        val stale = cached == null || cached.places.size < HeroPlaces.THIN ||
            System.currentTimeMillis() - cached.fetchedAt > 14L * 24 * 3600 * 1000 ||
            (here != null && cached.bounds?.contains(here.lat, here.lon) == false)
        var built: HeroPlaces.Atlas? = null
        if (home != null && stale) {
            var fitted = cached != null
            built = HeroPlaces.build(
                home,
                step = { step -> handler.post { if (!ready || cached == null) status(step) } },
                partial = { growing ->
                    // Show the state as soon as its outline is known; play once it has places.
                    // A good cached atlas keeps playing until the fresh one is complete.
                    if (cached == null || cached.places.size < HeroPlaces.THIN) handler.post {
                        val first = !fitted
                        fitted = true
                        applyAtlas(growing, here, fit = first, keepStatus = true)
                    }
                },
            )
            if (built != null) handler.post { applyAtlas(built, here, fit = cached == null && !fitted || cached != null && cached.region != built.region) }
        }
        if ((cached == null || cached.places.size < HeroPlaces.THIN) && built == null) {
            val offline = HeroPlaces.fromDownloadedMap(here)
            handler.post {
                if (offline != null) {
                    applyAtlas(offline, here, fit = true)
                    toast("Offline: playing on your downloaded map of ${offline.region}.")
                } else {
                    showNotice(
                        "Where do you play?",
                        "Heroes plays on your state or province. Without your location, type your town or state and it " +
                            "starts there. (It needs a connection the first time, or a map downloaded on the Map page to play offline.)",
                        search = true,
                    )
                }
            }
        } else if (here != null && cached != null && built == null) {
            handler.post { world.home = here }
        }
    }

    private fun applyAtlas(found: HeroPlaces.Atlas, here: LatLon?, fit: Boolean, keepStatus: Boolean = false) {
        atlas = found
        world.places = found.places
        val known = world.home.takeIf { it.lat != 0.0 || it.lon != 0.0 }
        world.home = here ?: known ?: found.bounds?.centre ?: found.places.firstOrNull()?.point() ?: world.home
        // The game's heroes are based in the biggest town that is not the player's own.
        world.heroBase = found.places.filter { it.kind == HeroEmergencies.TOWN }
            .firstOrNull { MapGeo.distanceMetres(it.point(), world.home) > 10_000 }?.point() ?: world.home
        // Hero mode's villains hole up in another town: not the player's, not the heroes' base.
        if (world.villainLair == null) world.villainLair = found.places.filter { it.kind == HeroEmergencies.TOWN }
            .firstOrNull { MapGeo.distanceMetres(it.point(), world.home) > 10_000 && MapGeo.distanceMetres(it.point(), world.heroBase ?: world.home) > 5_000 }
            ?.point() ?: world.home
        ready = found.places.isNotEmpty()
        if (fit) map.post {
            val bounds = found.bounds
            if (bounds != null) map.fitBounds(bounds, dp(24f).toFloat()) else map.centerOn(world.home.lat, world.home.lon, 11)
        }
        if (panelKind == PanelKind.NOTICE) closePanel()
        if (!keepStatus) status(null)
    }

    /** The player's position, asking for permission once. Null when there is none. */
    private fun locate(then: (LatLon?) -> Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fetch = {
            work.execute {
                val fix = runCatching { PrismLocations.latestFix(context) }.getOrNull()
                val point = if (fix != null) LatLon(fix.latitude, fix.longitude)
                else runCatching { PrismLocations.freshFix(context) }.getOrNull()?.let { LatLon(it.latitude, it.longitude) }
                handler.post { then(point) }
            }
        }
        if (granted) { fetch(); return }
        // Asked once. After that the game plays where it last played, or where the player chose,
        // rather than putting the same system question up every time it opens.
        val prefs = context.getSharedPreferences("prism_heroes", Context.MODE_PRIVATE)
        val activity = context as? Activity
        // ...unless the game has nowhere at all to start from yet, when asking again is the useful thing.
        val nowhere = world.home.lat == 0.0 && world.home.lon == 0.0 && atlas == null
        if (activity == null || (prefs.getBoolean("asked_location", false) && !nowhere)) { then(null); return }
        prefs.edit().putBoolean("asked_location", true).apply()
        MapsPageView.requestLocationPermission(activity) { ok -> if (ok) fetch() else then(null) }
    }

    // ---- Chrome --------------------------------------------------------------------------------

    private fun glass(radius: Float, alpha: Int = 0xE6): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor((alpha shl 24) or 0x1C1C1E)
        setStroke(dp(0.6f), 0x33FFFFFF)
    }

    private fun accent(): Int = if (world.mode == Side.HERO) Color.rgb(10, 132, 255) else Color.rgb(255, 69, 58)

    private fun buildTopBar() {
        topBar.orientation = LinearLayout.HORIZONTAL
        topBar.gravity = Gravity.CENTER_VERTICAL
        // The switch sits at the top left, or the top right when Prism is set to right-to-left.
        topBar.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        topBar.setPadding(dp(8f), dp(4f), dp(8f), dp(4f))

        val switchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glass(18f)
            setPadding(dp(10f), dp(2f), dp(6f), dp(2f))
        }
        modeLabel.text = "Villain mode"
        modeLabel.setTextColor(Color.WHITE)
        modeLabel.textSize = 12f
        modeLabel.typeface = Typeface.DEFAULT_BOLD
        switchBox.addView(modeLabel)
        modeSwitch.contentDescription = "Villain mode"
        modeSwitch.setOnCheckedChangeListener { _, checked -> setMode(if (checked) Side.VILLAIN else Side.HERO) }
        switchBox.addView(modeSwitch)
        topBar.addView(switchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)))

        statusText.setTextColor(Color.WHITE)
        statusText.textSize = 11.5f
        statusText.gravity = Gravity.CENTER
        statusText.maxLines = 2
        statusText.ellipsize = TextUtils.TruncateAt.END
        statusText.setShadowLayer(dp(3f).toFloat(), 0f, 0f, Color.BLACK)
        topBar.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(6f); marginEnd = dp(6f)
        })

        menuButton.text = "☰"
        menuButton.textSize = 20f
        menuButton.gravity = Gravity.CENTER
        menuButton.setTextColor(Color.WHITE)
        menuButton.background = glass(20f)
        menuButton.contentDescription = "All characters"
        menuButton.setOnClickListener { openRoster() }
        topBar.addView(menuButton, LinearLayout.LayoutParams(dp(40f), dp(40f)))

        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }

    private fun buildBottomBar() {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = glass(16f)
            setPadding(dp(12f), dp(8f), dp(6f), dp(8f))
        }
        ticker.setTextColor(Color.WHITE)
        ticker.textSize = 12f
        ticker.maxLines = 2
        ticker.ellipsize = TextUtils.TruncateAt.END
        bar.addView(ticker, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fun round(label: String, description: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = description
            setOnClickListener { onClick() }
        }
        banterButton.text = "🔊"
        banterButton.textSize = 16f
        banterButton.gravity = Gravity.CENTER
        banterButton.setTextColor(Color.WHITE)
        banterButton.contentDescription = "Banter"
        banterButton.setOnClickListener { toggleBanter() }
        bar.addView(banterButton, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        bar.addView(round("⌖", "Show the whole region") {
            val bounds = atlas?.bounds
            if (bounds != null) map.fitBounds(bounds, dp(24f).toFloat()) else map.centerOn(world.home.lat, world.home.lon, 12)
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        bar.addView(round("⌂", "Go to your base") { map.centerOn(world.home.lat, world.home.lon, 14) }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(10f), 0, dp(10f), dp(10f))
        })
    }

    private var statusOverride: String? = null

    private fun status(text: String?) {
        statusOverride = text
        refreshChrome()
    }

    private fun refreshChrome() {
        val region = atlas?.region?.takeIf { it.isNotBlank() } ?: "Heroes"
        val open = world.incidents.values.count { it.status == IncidentStatus.OPEN }
        statusText.text = statusOverride ?: if (world.mode == Side.HERO) {
            "$region · Reputation ${world.reputation.toInt()}\n$open open · ${world.resolved} handled · ${world.failed} lost"
        } else {
            val schemes = world.plots.values.count { it.status == PlotStatus.TRAVELLING || it.status == PlotStatus.INDUCING }
            "$region · Notoriety ${world.notoriety.toInt()}\n$schemes scheme${if (schemes == 1) "" else "s"} · ${world.plotsDone} done · ${world.plotsFoiled} foiled"
        }
        modeLabel.setTextColor(if (world.mode == Side.VILLAIN) Color.rgb(255, 105, 97) else Color.WHITE)
        val line = speaking?.let { "${it.speaker.name}: “${it.text}”" } ?: world.events.lastOrNull()?.text
            ?: if (world.mode == Side.HERO) "Waiting for the first call. Tap a pin to send someone." else "Tap a place to plan something terrible."
        ticker.text = line
        ticker.setTextColor(if (speaking != null) Color.rgb(255, 214, 10) else if (world.events.lastOrNull()?.important == true) Color.rgb(255, 159, 10) else Color.WHITE)
        banterButton.alpha = if (muted) 0.4f else 1f
        banterButton.text = if (muted) "🔇" else "🔊"
    }

    private fun setMode(side: Side) {
        if (world.mode == side) return
        world.mode = side
        team.clear()
        pendingScheme = null
        closePanel()
        toast(if (side == Side.VILLAIN) "Villain mode. Tap a place to cause trouble — the heroes will come for you." else "Hero mode. Tap an emergency to send help.")
        refreshChrome()
        saveSoon()
    }

    private fun toggleBanter() {
        if (!muted) {
            muted = true
            banterCancelled.set(true)
            runCatching { com.prism.launcher.speech.PrismSpeaker.stop() }
            speaking = null
            refreshChrome()
            return
        }
        muted = false
        banterCancelled.set(false)
        work.execute {
            val missing = HeroBanter.missing()
            handler.post {
                if (missing.isNotEmpty()) toast("Banter needs an active text model and speech model.\n" + missing.joinToString("\n"))
                else toast("Banter on. Characters on the job will talk now and then.")
                nextBanterAt = SystemClock.uptimeMillis() + 5_000
                refreshChrome()
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    // ---- The clock's side jobs ----------------------------------------------------------------

    private fun pumpRoutes() {
        world.pendingRoutes().forEach { (id, from, to) ->
            if (!routing.add(id)) return@forEach
            routeWork.execute {
                val points = MapServices.route(from, to, MapServices.TravelMode.CAR).getOrNull()?.points
                handler.post {
                    if (points != null && points.size >= 2) world.applyRoute(id, points)
                    routing.remove(id)
                }
            }
        }
    }

    private fun maybeBanter(now: Long) {
        if (muted || now < nextBanterAt || banterBusy.get()) return
        nextBanterAt = now + 90_000 + (Math.random() * 70_000).toLong()
        val deployed = world.units.values.map { it.characterId }.distinct().mapNotNull { HeroRoster.find(it) }
        val onScene = world.incidents.values.filter { it.status == IncidentStatus.OPEN }.flatMap { world.foesAt(it) }
        val cast = (deployed + onScene).distinctBy { it.id }.take(3)
        if (cast.size < 2) return
        val unit = world.units.values.firstOrNull { it.characterId == cast.first().id }
        val target = unit?.targetId?.let { world.incidents[it]?.emergency ?: world.plots[it]?.emergency }
        val place = unit?.targetId?.let { world.incidents[it]?.place ?: world.plots[it]?.place }
        val situation = buildString {
            append(cast.joinToString(" and ") { it.name })
            if (target != null && place != null) append(" are on a call: ${target.type.title.lowercase()} (severity ${target.severity}) at ${place.name}.")
            else append(" are out on the map.")
            if (world.mode == Side.VILLAIN) append(" The villains are scheming and the heroes are trying to stop them.")
        }
        banterBusy.set(true)
        work.execute {
            try {
                if (!HeroBanter.available()) return@execute
                val lines = HeroBanter.write(cast, situation) ?: return@execute
                HeroBanter.speak(lines, banterCancelled) { line -> speaking = line }
            } finally {
                speaking = null
                banterBusy.set(false)
            }
        }
    }

    // ---- Drawing on the map -------------------------------------------------------------------

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }

    private fun drawWorld(canvas: Canvas, p: MapProjection) {
        val unit = density
        val w = width.toFloat()
        val h = height.toFloat()
        fun visible(x: Float, y: Float, margin: Float) = x > -margin && y > -margin && x < w + margin && y < h + margin

        // The map's history first, underneath everything.
        world.scars.forEach { scar ->
            val x = p.x(scar.lon)
            val y = p.y(scar.lat)
            val r = p.pixels(scar.radiusMetres, scar.lat)
            if (visible(x, y, r + 10f)) HeroArt.drawScar(canvas, scar, x, y, r, unit)
        }

        // Villain mode: every real place is a target.
        if (world.mode == Side.VILLAIN) {
            // Labels that would overlap one already drawn are left out; the dot is still there.
            val labels = ArrayList<RectF>()
            world.places.forEach { place ->
                val town = place.kind == HeroEmergencies.TOWN
                if (!town && p.zoom < 11) return@forEach
                val x = p.x(place.lon)
                val y = p.y(place.lat)
                if (!visible(x, y, 20f)) return@forEach
                fillPaint.color = if (town) 0xCCFF453A.toInt() else 0x99FF9F0A.toInt()
                canvas.drawCircle(x, y, unit * (if (town) 5f else 3.2f), fillPaint)
                if (town && p.zoom >= 7) {
                    labelPaint.textSize = unit * 10f
                    val box = RectF(x + unit * 6f, y - unit * 8f, x + unit * 9f + labelPaint.measureText(place.name), y + unit * 6f)
                    if (labels.none { RectF.intersects(it, box) }) {
                        labels += box
                        labelPaint.setShadowLayer(unit * 2f, 0f, 0f, Color.BLACK)
                        canvas.drawText(place.name, x + unit * 7f, y + unit * 3.5f, labelPaint)
                        labelPaint.clearShadowLayer()
                    }
                }
            }
            world.heroBase?.let { base -> drawBase(canvas, p.x(base.lon), p.y(base.lat), Side.HERO, unit, small = true) }
        }

        // The villains' lair in hero mode (in villain mode it is home): where turned heroes go.
        if (world.mode == Side.HERO) world.villainLair?.let { lair -> drawBase(canvas, p.x(lair.lon), p.y(lair.lat), Side.VILLAIN, unit, small = true) }
        drawBase(canvas, p.x(world.home.lon), p.y(world.home.lat), world.mode, unit, small = false)

        // The real fire stations, hospitals and police stations the services set out from (close in).
        if (p.zoom >= 11) ServiceKind.entries.forEach { kind ->
            world.stations(kind).forEach { st ->
                val x = p.x(st.lon); val y = p.y(st.lat)
                if (visible(x, y, 20f)) drawService(canvas, kind, x, y, unit * 7f)
            }
        }

        // Schemes in progress: a pulsing ring with the scheme's progress.
        val t = SystemClock.uptimeMillis() / 1000f
        world.plots.values.forEach { plot ->
            if (plot.status != PlotStatus.INDUCING && plot.status != PlotStatus.TRAVELLING) return@forEach
            val x = p.x(plot.place.lon)
            val y = p.y(plot.place.lat)
            linePaint.color = 0xAAAF52DE.toInt()
            linePaint.strokeWidth = unit * 3f
            canvas.drawCircle(x, y, unit * (18f + 4f * sin(t * 4f)), linePaint)
            if (plot.status == PlotStatus.INDUCING) {
                linePaint.color = 0xFFFF453A.toInt()
                linePaint.strokeWidth = unit * 4f
                canvas.drawArc(RectF(x - unit * 24f, y - unit * 24f, x + unit * 24f, y + unit * 24f), -90f, 360f * plot.progress.toFloat(), false, linePaint)
            }
        }

        // Routes, then the emergencies, then the people on top.
        world.units.values.forEach { u ->
            if (u.path.size < 2 || u.state == UnitState.ON_SCENE) return@forEach
            val c = HeroRoster.find(u.characterId) ?: return@forEach
            val path = Path()
            path.moveTo(p.x(u.position.lon), p.y(u.position.lat))
            val f = ((world.clock - u.departedAt) / u.travelSeconds).coerceIn(0.0, 1.0)
            var travelled = 0.0
            val goal = f * u.pathLength
            for (i in 0 until u.path.size - 1) {
                travelled += MapGeo.distanceMetres(u.path[i], u.path[i + 1])
                if (travelled > goal) path.lineTo(p.x(u.path[i + 1].lon), p.y(u.path[i + 1].lat))
            }
            linePaint.color = if (world.sideOf(c) == Side.HERO) 0xCC0A84FF.toInt() else 0xCCFF453A.toInt()
            linePaint.strokeWidth = unit * 3f
            linePaint.pathEffect = if (u.state == UnitState.RETURNING) DashPathEffect(floatArrayOf(unit * 6f, unit * 5f), 0f) else null
            canvas.drawPath(path, linePaint)
            linePaint.pathEffect = null
        }

        val pulse = (t % 1.4f) / 1.4f
        world.incidents.values.forEach { incident ->
            if (incident.status != IncidentStatus.OPEN) return@forEach
            val x = p.x(incident.place.lon)
            val y = p.y(incident.place.lat)
            if (!visible(x, y, 60f)) return@forEach
            val crewHere = world.units.values.any { it.targetId == incident.id && it.state == UnitState.ON_SCENE }
            HeroArt.drawPin(
                canvas, x, y, incident.severity, unit,
                pulse = if (incident.severity >= 60) pulse else 0f,
                villain = world.foesAt(incident).isNotEmpty() || incident.causedBy != null,
                selected = incident.id == openIncidentId,
            )
            if (crewHere) {
                val cy = y - HeroArt.pinCentreOffset(unit)
                linePaint.color = Color.WHITE
                linePaint.strokeWidth = unit * 3f
                canvas.drawArc(RectF(x - unit * 18f, cy - unit * 18f, x + unit * 18f, cy + unit * 18f), -90f, 360f * incident.progress.toFloat().coerceIn(0f, 1f), false, linePaint)
            }
        }

        // Villains standing at their scenes (hero mode), with any heroes they have turned beside them.
        world.incidents.values.forEach { incident ->
            if (incident.status != IncidentStatus.OPEN) return@forEach
            // (Villains who caused it and stayed are units on the map, drawn with everyone else below.)
            world.foesAt(incident).filter { f -> world.units.values.none { it.characterId == f.id } }.forEachIndexed { k, foe ->
                val x = p.x(incident.place.lon) + unit * (22f + 20f * k)
                val y = p.y(incident.place.lat) - unit * 6f
                HeroArt.drawIcon(canvas, foe, x, y, unit * 12f, world.foeHealth(incident, foe) * 100f, ai = true, side = world.sideOf(foe)) { postInvalidateMap() }
            }
        }

        // Several units at one scene fan out around it rather than stacking.
        val atScene = HashMap<String, Int>()
        world.units.values.forEach { u ->
            val c = HeroRoster.find(u.characterId) ?: return@forEach
            var x = p.x(u.position.lon)
            var y = p.y(u.position.lat)
            if (u.state == UnitState.ON_SCENE) {
                val k = atScene.merge(u.targetId ?: "", 1, Int::plus)!! - 1
                val angle = k * 1.1 + 2.4
                x += (kotlin.math.cos(angle) * unit * 30f).toFloat()
                y += (sin(angle) * unit * 30f).toFloat() - unit * 10f
            }
            if (!visible(x, y, 40f)) return@forEach
            HeroArt.drawIcon(canvas, c, x, y, unit * 15f, world.state(c.id).health, u.ai, side = world.sideOf(c)) { postInvalidateMap() }
            speaking?.takeIf { it.speaker.id == c.id }?.let { drawSpeech(canvas, x, y - unit * 22f, it.text, unit) }
        }

        // The emergency services: on the road, and fanned round the scene once there.
        val atAftermath = HashMap<String, Int>()
        world.responders.values.forEach { r ->
            var x = p.x(r.position.lon)
            var y = p.y(r.position.lat)
            if (r.state == UnitState.ON_SCENE) {
                val k = atAftermath.merge(r.sceneId, 1, Int::plus)!! - 1
                val angle = k * 0.9 + 0.6
                x += (kotlin.math.cos(angle) * unit * 44f).toFloat()
                y += (sin(angle) * unit * 44f).toFloat()
            }
            if (visible(x, y, 30f)) drawService(canvas, r.kind, x, y, unit * 9f)
        }
    }

    private fun postInvalidateMap() = map.postInvalidate()

    /** A fire engine, an ambulance or a police car (or their station): a coloured badge with its mark. */
    private fun drawService(canvas: Canvas, kind: ServiceKind, x: Float, y: Float, r: Float) {
        fillPaint.color = Color.WHITE
        canvas.drawCircle(x, y, r + r * 0.25f, fillPaint)
        fillPaint.color = when (kind) {
            ServiceKind.FIRE -> Color.rgb(214, 40, 40)
            ServiceKind.AMBULANCE -> Color.WHITE
            ServiceKind.POLICE -> Color.rgb(20, 60, 160)
        }
        canvas.drawCircle(x, y, r, fillPaint)
        fillPaint.color = when (kind) {
            ServiceKind.FIRE -> Color.rgb(255, 200, 40)
            ServiceKind.AMBULANCE -> Color.rgb(214, 40, 40)
            ServiceKind.POLICE -> Color.WHITE
        }
        when (kind) {
            ServiceKind.AMBULANCE -> {
                canvas.drawRect(x - r * 0.18f, y - r * 0.6f, x + r * 0.18f, y + r * 0.6f, fillPaint)
                canvas.drawRect(x - r * 0.6f, y - r * 0.18f, x + r * 0.6f, y + r * 0.18f, fillPaint)
            }
            ServiceKind.FIRE -> {
                val flame = Path()
                flame.moveTo(x, y - r * 0.65f)
                flame.quadTo(x + r * 0.55f, y, x, y + r * 0.55f)
                flame.quadTo(x - r * 0.55f, y, x, y - r * 0.65f)
                canvas.drawPath(flame, fillPaint)
            }
            ServiceKind.POLICE -> {
                val star = Path()
                for (i in 0 until 10) {
                    val a = Math.PI / 2 + i * Math.PI / 5
                    val rr = if (i % 2 == 0) r * 0.62f else r * 0.26f
                    val px = x + (kotlin.math.cos(a) * rr).toFloat(); val py = y - (sin(a) * rr).toFloat()
                    if (i == 0) star.moveTo(px, py) else star.lineTo(px, py)
                }
                star.close()
                canvas.drawPath(star, fillPaint)
            }
        }
    }

    private fun drawBase(canvas: Canvas, x: Float, y: Float, side: Side, unit: Float, small: Boolean) {
        val r = unit * (if (small) 10f else 14f)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(x, y, r + unit * 2.5f, fillPaint)
        fillPaint.color = if (side == Side.HERO) Color.rgb(10, 132, 255) else Color.rgb(40, 10, 14)
        canvas.drawCircle(x, y, r, fillPaint)
        fillPaint.color = if (side == Side.HERO) Color.WHITE else Color.rgb(255, 69, 58)
        HeroArt.drawEmblem(canvas, if (side == Side.HERO) com.prism.launcher.heroes.Emblem.SHIELD else com.prism.launcher.heroes.Emblem.SKULL, x, y, r * 0.55f, fillPaint)
    }

    private fun drawSpeech(canvas: Canvas, x: Float, y: Float, text: String, unit: Float) {
        labelPaint.textSize = unit * 11f
        val words = text.split(' ')
        val lines = ArrayList<String>()
        var line = ""
        for (word in words) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (labelPaint.measureText(next) > unit * 170f && line.isNotEmpty()) { lines += line; line = word } else line = next
            if (lines.size == 3) break
        }
        if (line.isNotEmpty() && lines.size < 3) lines += line
        val wide = lines.maxOf { labelPaint.measureText(it) } + unit * 16f
        val tall = lines.size * unit * 14f + unit * 10f
        val left = (x - wide / 2f).coerceIn(unit * 4f, width - wide - unit * 4f)
        val rect = RectF(left, y - tall - unit * 8f, left + wide, y - unit * 8f)
        fillPaint.color = 0xF2FFFFFF.toInt()
        canvas.drawRoundRect(rect, unit * 10f, unit * 10f, fillPaint)
        canvas.drawPath(Path().apply { moveTo(x - unit * 6f, rect.bottom - 1f); lineTo(x, y); lineTo(x + unit * 6f, rect.bottom - 1f); close() }, fillPaint)
        labelPaint.color = Color.rgb(28, 28, 30)
        lines.forEachIndexed { i, s -> canvas.drawText(s, rect.left + unit * 8f, rect.top + unit * 16f + i * unit * 14f, labelPaint) }
        labelPaint.color = Color.WHITE
    }

    // ---- Taps ----------------------------------------------------------------------------------

    private fun handleTap(x: Float, y: Float): Boolean {
        if (!ready) return false
        val p = map.projection()
        val unit = density
        // People first: they are drawn on top.
        world.units.values.firstOrNull { u ->
            hypot(p.x(u.position.lon) - x, p.y(u.position.lat) - y) < unit * 22f
        }?.let { u ->
            HeroRoster.find(u.characterId)?.let { c ->
                // Villain mode: a hero on the map is a target -- their preview, and villains to send after them.
                if (world.mode == Side.VILLAIN && world.sideOf(c) == Side.HERO) openStrike(c) else openProfile(c)
            }
            return true
        }
        if (world.mode == Side.VILLAIN) world.heroBase?.let { base ->
            if (hypot(p.x(base.lon) - x, p.y(base.lat) - y) < unit * 22f) { openHeroBase(); return true }
        }
        val hit = world.incidents.values.filter { it.status == IncidentStatus.OPEN }.minByOrNull { incident ->
            hypot(p.x(incident.place.lon) - x, p.y(incident.place.lat) - HeroArt.pinCentreOffset(unit) - y)
        }
        if (hit != null && hypot(p.x(hit.place.lon) - x, p.y(hit.place.lat) - HeroArt.pinCentreOffset(unit) - y) < unit * 26f) {
            openIncident(hit)
            return true
        }
        if (world.mode == Side.VILLAIN) {
            val place = world.places.filter { it.kind == HeroEmergencies.TOWN || p.zoom >= 11 }.minByOrNull { hypot(p.x(it.lon) - x, p.y(it.lat) - y) }
            if (place != null && hypot(p.x(place.lon) - x, p.y(place.lat) - y) < unit * 22f) {
                openPlace(place)
                return true
            }
        }
        return false
    }

    // ---- Panels --------------------------------------------------------------------------------

    private fun closePanel() {
        panel?.let { panelHost.removeView(it) }
        panel = null
        panelKind = PanelKind.NONE
        panelUpdate = null
        openIncidentId = null
        pendingScheme = null
    }

    /** A panel over the map: a bottom sheet for a place or an emergency, a side sheet for the roster. */
    private fun showPanel(kind: PanelKind, content: View, side: Boolean, update: (() -> Unit)? = null) {
        panel?.let { panelHost.removeView(it) }
        val scroller = ScrollView(context).apply {
            isFillViewport = false
            addView(content)
        }
        val cap = if (side) Int.MAX_VALUE else (resources.displayMetrics.heightPixels * 0.6f).toInt()
        val card = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = min(cap, MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: cap)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            background = glass(20f, 0xF2)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            isClickable = true
            addView(scroller)
            elevation = dp(8f).toFloat()
        }
        val params = if (side) {
            val wide = min(dp(380f), (resources.displayMetrics.widthPixels * 0.94f).toInt())
            LayoutParams(wide, LayoutParams.MATCH_PARENT, Gravity.END or Gravity.TOP).apply { setMargins(dp(8f), dp(52f), dp(8f), dp(72f)) }
        } else {
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(8f), 0, dp(8f), dp(72f)) }
        }
        panelHost.addView(card, params)
        card.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        card.translationY = if (side) 0f else dp(40f).toFloat()
        card.alpha = 0f
        card.animate().translationY(0f).alpha(1f).setDuration(180).start()
        panel = card
        panelKind = kind
        panelUpdate = update
    }

    private fun showNotice(title: String, body: String, search: Boolean = false) {
        val content = column()
        content.addView(heading(title))
        content.addView(note(body))
        if (search) {
            val field = EditText(context).apply {
                hint = "Town, city or state"
                textSize = 15f
                isSingleLine = true
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                setTextColor(Color.WHITE)
                setHintTextColor(0xFF8E8E93.toInt())
                background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(0x22FFFFFF) }
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
            }
            val results = column()
            fun find() {
                val query = field.text.toString().trim()
                if (query.length < 2) return
                results.removeAllViews()
                results.addView(note("Searching…"))
                work.execute {
                    val found = runCatching { MapServices.search(query, 6) }.getOrDefault(emptyList())
                    handler.post {
                        results.removeAllViews()
                        if (found.isEmpty()) results.addView(note("Nothing found — check the spelling, or the connection."))
                        found.forEach { place ->
                            results.addView(TextView(context).apply {
                                text = place.address.ifBlank { place.name }
                                textSize = 13.5f
                                setTextColor(Color.WHITE)
                                setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
                                setOnClickListener { startAt(LatLon(place.lat, place.lon)) }
                            })
                        }
                    }
                }
            }
            field.setOnEditorActionListener { _, _, _ -> find(); true }
            content.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })
            content.addView(button("Search") { find() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
            content.addView(results)
        }
        showPanel(PanelKind.NOTICE, content, side = false)
        status(null)
    }

    /** Starts the game at a place the player chose, when there is no location to start from. */
    private fun startAt(point: LatLon) {
        closePanel()
        world.home = point
        // Remembered at once, so a restart before the region has loaded does not ask again.
        saveSoon()
        status("Finding your region…")
        work.execute { refreshAtlas(point, null) }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private fun heading(text: String, size: Float = 17f) = TextView(context).apply {
        this.text = text
        textSize = size
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
    }

    private fun note(text: String, colour: Int = 0xFFB8B8C0.toInt(), size: Float = 12.5f) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(colour)
        setPadding(0, dp(2f), 0, dp(2f))
    }

    private fun section(text: String) = TextView(context).apply {
        this.text = text.uppercase()
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setTextColor(0xFF8E8E93.toInt())
        setPadding(0, dp(12f), 0, dp(4f))
    }

    private fun chip(text: String, colour: Int, solid: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = 11.5f
        setTextColor(if (solid) (if (isLight(colour)) Color.rgb(28, 28, 30) else Color.WHITE) else colour)
        background = GradientDrawable().apply {
            cornerRadius = dp(10f).toFloat()
            if (solid) setColor(colour) else { setColor((colour and 0x00FFFFFF) or 0x26000000); setStroke(dp(1f), (colour and 0x00FFFFFF) or 0x80000000.toInt()) }
        }
        setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
    }

    private fun isLight(colour: Int) = Color.red(colour) * 0.3 + Color.green(colour) * 0.59 + Color.blue(colour) * 0.11 > 150

    private fun button(text: String, colour: Int = accent(), enabled: Boolean = true, onClick: () -> Unit) = TextView(context).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(if (isLight(colour)) Color.rgb(28, 28, 30) else Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(colour) }
        setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.4f
        setOnClickListener { onClick() }
    }

    /** A wrapping row of chips, since a fixed row would push the last hazard off the panel. */
    private fun flow(views: List<View>): View {
        val box = column()
        var current = row()
        var used = 0
        val limit = 4
        views.forEach { v ->
            if (used == limit) { box.addView(current); current = row(); used = 0 }
            current.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f); bottomMargin = dp(6f) })
            used++
        }
        if (used > 0) box.addView(current)
        return box
    }

    private inner class Bar(colour: Int) : View(context) {
        var fraction = 0f
            set(value) { field = value.coerceIn(0f, 1f); invalidate() }
        var colour = colour
            set(value) { field = value; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            p.color = 0x33FFFFFF
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            p.color = colour
            canvas.drawRoundRect(0f, 0f, width * fraction, height.toFloat(), r, r, p)
        }
    }

    private fun bar(fraction: Float, colour: Int): Bar = Bar(colour).apply { this.fraction = fraction }

    private fun barRow(label: String, fraction: Float, colour: Int, value: String): Pair<View, Bar> {
        val r = row()
        r.addView(note(label, Color.WHITE, 12f), LinearLayout.LayoutParams(dp(92f), ViewGroup.LayoutParams.WRAP_CONTENT))
        val b = bar(fraction, colour)
        r.addView(b, LinearLayout.LayoutParams(0, dp(7f), 1f))
        r.addView(note(value, 0xFFB8B8C0.toInt(), 11.5f).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(dp(48f), ViewGroup.LayoutParams.WRAP_CONTENT))
        r.setPadding(0, dp(2f), 0, dp(2f))
        return r to b
    }

    private fun avatar(c: Character, size: Float): ImageView = ImageView(context).apply {
        val px = dp(size)
        setImageBitmap(HeroArt.portrait(c) { post { setImageBitmap(HeroArt.portrait(c) {} ?: HeroArt.bust(c, 128)) } } ?: HeroArt.bust(c, 128))
        scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setOval(0, 0, px, px)
        }
        layoutParams = LinearLayout.LayoutParams(px, px)
    }

    private fun closeButton(onClick: () -> Unit = { closePanel() }) = TextView(context).apply {
        text = "✕"
        textSize = 16f
        gravity = Gravity.CENTER
        setTextColor(0xFFB8B8C0.toInt())
        contentDescription = "Close"
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f))
    }

    /** "Hero" or "Villain", and how they got there if they changed sides. */
    private fun sideLabel(c: Character): String {
        val side = world.sideOf(c)
        val turned = side != c.side
        return when {
            side == Side.HERO && turned -> "Hero (reformed villain)"
            side == Side.VILLAIN && turned -> "Villain (turned hero)"
            side == Side.HERO -> "Hero"
            else -> "Villain"
        }
    }

    private fun stateLine(c: Character): String {
        val s = world.state(c.id)
        val u = world.deployed(c)
        val where = when {
            u != null && u.state == UnitState.ON_SCENE -> "On the scene"
            u != null && u.state == UnitState.RETURNING -> "Heading back"
            u != null && u.state == UnitState.ROUTING -> "Plotting a route"
            u != null -> "En route · ${(u.travelSeconds - (world.clock - u.departedAt)).coerceAtLeast(0.0).toInt()} s"
            s.outUntil > world.clock -> (if (world.sideOf(c) == Side.VILLAIN) "Locked up" else "Recovering") + " · ${(s.outUntil - world.clock).toInt()} s"
            s.health < 10f -> "Too hurt to go"
            else -> "Ready"
        }
        return "$where · ♥ ${s.health.toInt()} · ⚡ ${s.energy.toInt()} · ${"%.3f".format(s.skillPoints)} SP"
    }

    private fun powerLabel(p: Power) = p.label

    // ---- The emergency panel -------------------------------------------------------------------

    private fun openIncident(incident: Incident) {
        team.clear()
        openIncidentId = incident.id
        val content = column()
        val emergency = incident.emergency

        val head = row()
        head.addView(chip(incident.severity.toString(), HeroEmergencies.colourOf(incident.severity), solid = true))
        head.addView(heading(emergency.type.title, 16f).apply { setPadding(dp(8f), 0, dp(4f), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)
        val where = note("${incident.place.name} · ${placeKind(incident.place)}")
        content.addView(where)
        val stage = note("", Color.WHITE)
        content.addView(stage)
        val (progressRow, progressBar) = barRow("Progress", 0f, Color.rgb(48, 209, 88), "0%")
        content.addView(progressRow)
        val villainLine = note("", Color.rgb(255, 105, 97))
        val foesList = column()
        content.addView(villainLine)
        content.addView(foesList)
        val heroDownButton = button("Hero down", Color.rgb(255, 69, 58)) {
            toast(world.heroDown(incident))
            openIncident(incident)
        }
        heroDownButton.visibility = View.GONE
        content.addView(heroDownButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })

        content.addView(section("Needs"))
        content.addView(flow(emergency.type.needs.entries.sortedByDescending { it.value }.map { (p, w) -> chip("${powerLabel(p)} ×${w.toInt()}", accent()) }))
        if (emergency.type.hazards.isNotEmpty()) {
            content.addView(section("Hazards"))
            content.addView(flow(emergency.type.hazards.map { chip(it.label, Color.rgb(255, 159, 10)) }))
        }
        content.addView(section("Responding"))
        val responders = column()
        content.addView(responders)

        val sendButton = button("Choose who to send") {}
        if (world.mode == Side.HERO) {
            content.addView(section("Send"))
            content.addView(note("Sorted by how well they fit. Weaknesses to this emergency's hazards count against them."))
            val list = column()
            val heroes = world.team(Side.HERO).sortedWith(compareByDescending<Character> { world.available(it) }.thenByDescending { world.fit(it, emergency) })
            heroes.forEach { c ->
                val r = row()
                r.setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
                r.addView(avatar(c, 38f))
                val text = column()
                text.addView(heading(c.name, 14f))
                val fitPct = (world.fit(c, emergency) * 100).toInt()
                text.addView(note("Fit $fitPct% · ${stateLine(c)}", 0xFFB8B8C0.toInt(), 11.5f))
                r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
                val tick = TextView(context).apply { textSize = 18f; setTextColor(accent()); this.text = "" }
                r.addView(tick, LinearLayout.LayoutParams(dp(28f), dp(28f)))
                val usable = world.available(c)
                r.alpha = if (usable) 1f else 0.45f
                r.setOnClickListener {
                    if (!world.available(c)) { toast("${c.name}: ${stateLine(c)}"); return@setOnClickListener }
                    if (!team.add(c.id)) team.remove(c.id)
                    tick.text = if (c.id in team) "✓" else ""
                    r.background = if (c.id in team) GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(0x330A84FF) } else null
                    sendButton.text = if (team.isEmpty()) "Choose who to send" else "Send ${team.size}"
                    sendButton.alpha = if (team.isEmpty()) 0.4f else 1f
                }
                list.addView(r)
            }
            sendButton.alpha = 0.4f
            sendButton.setOnClickListener {
                val chosen = team.mapNotNull { HeroRoster.find(it) }
                if (chosen.isEmpty()) return@setOnClickListener
                val error = world.deploy(incident, chosen)
                if (error != null) toast(error) else {
                    toast("${chosen.joinToString { it.name }} on the way.")
                    openIncident(incident)
                }
            }
            content.addView(sendButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f); bottomMargin = dp(8f) })
            content.addView(list)
        } else {
            content.addView(note(if (incident.causedBy != null) "Your work. The heroes will try to clean it up." else "In villain mode, the heroes deal with emergencies themselves."))
        }

        val update = update@{
            val live = world.incidents[incident.id]
            if (live == null || live.status != IncidentStatus.OPEN) {
                stage.text = if (live?.status == IncidentStatus.RESOLVED) "Handled." else "This one is over."
                progressBar.fraction = if (live?.status == IncidentStatus.RESOLVED) 1f else progressBar.fraction
                return@update
            }
            val crew = world.units.values.filter { it.targetId == live.id }
            val onScene = crew.any { it.state == UnitState.ON_SCENE }
            val next = live.emergency.stage.next()
            stage.text = buildString {
                append(live.emergency.stage.label).append(" · severity ").append(live.severity)
                if (!onScene) {
                    val left = (HeroesWorld.ESCALATE_EVERY - (world.clock - live.stageSince)).toInt().coerceAtLeast(0)
                    append(if (next != null) " · gets worse in ${left}s" else " · lost in ${(HeroesWorld.FAIL_AFTER - (world.clock - live.stageSince)).toInt().coerceAtLeast(0)}s")
                }
            }
            progressBar.fraction = live.progress.toFloat()
            ((progressRow as LinearLayout).getChildAt(2) as TextView).text = "${(live.progress * 100).toInt()}%"
            val foes = world.foesAt(live)
            foesList.removeAllViews()
            if (foes.isNotEmpty()) {
                villainLine.visibility = View.VISIBLE
                val goons = live.goons.size
                villainLine.text = when {
                    goons > 0 -> "${foes.first().name} has turned $goons ${if (goons == 1) "hero" else "heroes"}. Beat them to bring them back."
                    else -> "${foes.first().name} is at the scene and has to be beaten first."
                }
                foes.forEach { f ->
                    val (r, bar) = barRow(f.name, world.foeHealth(live, f), Color.rgb(255, 69, 58), "")
                    bar.fraction = world.foeHealth(live, f)
                    foesList.addView(r)
                }
            } else {
                villainLine.visibility = View.GONE
            }
            heroDownButton.visibility = if (world.mode == Side.HERO && live.heroDown && foes.isNotEmpty()) View.VISIBLE else View.GONE
            responders.removeAllViews()
            if (crew.isEmpty()) responders.addView(note("Nobody yet."))
            crew.forEach { u ->
                val c = HeroRoster.find(u.characterId) ?: return@forEach
                val r = row()
                r.addView(avatar(c, 28f))
                r.addView(note("${c.name} · ${stateLine(c)}", Color.WHITE, 12f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
                r.setOnClickListener { openProfile(c) }
                responders.addView(r)
            }
        }
        update()
        showPanel(PanelKind.INCIDENT, content, side = false, update = update)
    }

    private fun placeKind(place: HeroPlace): String = when (place.kind) {
        HeroEmergencies.TOWN -> "Town"
        else -> runCatching { com.prism.launcher.maps.PoiCategory.valueOf(place.kind).label }.getOrDefault("Place")
    }

    // ---- The villain's place panel -------------------------------------------------------------

    private fun openPlace(place: HeroPlace) {
        val content = column()
        val head = row()
        head.addView(heading(place.name, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)
        content.addView(note("${placeKind(place)} · what your villains can do here"))

        content.addView(section("Your crew"))
        val crewStrip = row()
        val crewScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(crewStrip) }
        content.addView(crewScroll)
        content.addView(note("Pick one or more. Each scheme costs every villain on it energy and health, and the heroes will come.", 0xFF8E8E93.toInt(), 11.5f))

        content.addView(section("Schemes"))
        val list = column()
        content.addView(list)

        fun renderList() {
            list.removeAllViews()
            val crew = team.mapNotNull { HeroRoster.find(it) }
            val causes = if (crew.isEmpty()) world.team(Side.VILLAIN).filter { world.available(it) }.flatMap { it.causes }.toSet() else crew.flatMap { it.causes }.toSet()
            val schemes = HeroEmergencies.inducible(causes, place.kind)
            if (schemes.isEmpty()) {
                list.addView(note(if (crew.isEmpty()) "Nobody free can do anything to this place right now." else "This crew's powers can't cause anything here. Try someone else."))
                return
            }
            if (crew.isEmpty()) list.addView(note("Showing what any free villain could do. Tap one and the best villain for it goes.", 0xFF8E8E93.toInt(), 11.5f))
            schemes.forEach { e -> list.addView(schemeRow(place, e, crew) { renderList() }) }
        }

        fun renderCrew() {
            crewStrip.removeAllViews()
            world.team(Side.VILLAIN).sortedByDescending { world.available(it) }.forEach { v ->
                val cell = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
                    addView(avatar(v, 44f))
                    addView(note(v.name, Color.WHITE, 10.5f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER })
                    alpha = if (world.available(v)) 1f else 0.35f
                    if (v.id in team) background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(0x44FF453A) }
                    setOnClickListener {
                        if (!world.available(v)) { toast("${v.name}: ${stateLine(v)}"); return@setOnClickListener }
                        if (!team.add(v.id)) team.remove(v.id)
                        pendingScheme = null
                        renderCrew()
                        renderList()
                    }
                }
                crewStrip.addView(cell, LinearLayout.LayoutParams(dp(72f), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        renderCrew()
        renderList()
        showPanel(PanelKind.PLACE, content, side = false)
    }

    private fun schemeRow(place: HeroPlace, e: Emergency, crew: List<Character>, changed: () -> Unit): View {
        val box = column().apply { setPadding(dp(4f), dp(6f), dp(4f), dp(6f)) }
        val r = row()
        r.addView(chip(e.severity.toString(), HeroEmergencies.colourOf(e.severity), solid = true))
        val squad = crew.ifEmpty {
            world.team(Side.VILLAIN).filter { world.available(it) && e.type.cause in it.causes }
                .maxByOrNull { world.state(it.id).energy * it.tier }?.let { listOf(it) }.orEmpty()
        }
        val (energy, health) = world.plotCost(e, squad.size.coerceAtLeast(1))
        val text = column()
        text.addView(heading(e.title, 13.5f))
        text.addView(note("${e.type.cause.label} · ⚡ ${energy.toInt()} energy · ♥ ${health.toInt()} health each" +
            if (crew.isEmpty() && squad.isNotEmpty()) " · ${squad.first().name}" else "", 0xFFB8B8C0.toInt(), 11.5f))
        r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
        box.addView(r)
        if (pendingScheme == e.id) {
            box.addView(button("Do it", Color.rgb(255, 69, 58)) {
                val error = world.scheme(place, e, squad)
                if (error != null) toast(error) else {
                    toast("${squad.joinToString { it.name }} set out for ${place.name}.")
                    team.clear()
                    closePanel()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        }
        box.setOnClickListener {
            pendingScheme = if (pendingScheme == e.id) null else e.id
            changed()
        }
        return box
    }

    // ---- Strikes (villain mode) ----------------------------------------------------------------

    /** The heroes' base, in villain mode: every hero, to pick one to go after. */
    private fun openHeroBase() {
        val content = column()
        val head = row()
        head.addView(heading("The heroes", 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)
        content.addView(note("Tap a hero to see them and send villains after them.", 0xFF8E8E93.toInt(), 11.5f))
        world.team(Side.HERO).sortedByDescending { world.power(it) }.forEach { h ->
            val r = row()
            r.setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
            r.addView(avatar(h, 42f))
            val text = column()
            text.addView(heading(h.name, 14f))
            text.addView(note("${h.primary.label} · tier ${h.tier} · power ${world.power(h).toInt()}", 0xFFB8B8C0.toInt(), 11.5f))
            text.addView(note(stateLine(h), 0xFF8E8E93.toInt(), 11f))
            r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
            r.addView(note("›", 0xFF8E8E93.toInt(), 18f))
            r.setOnClickListener { openStrike(h) }
            content.addView(r)
        }
        showPanel(PanelKind.STRIKE, content, side = true)
    }

    /**
     * Villain mode, a hero tapped: the hero's preview, below it every villain to choose from, and below that the button
     * that sends the chosen villains after them. The strike plays out like any fight: if the villains win, the hero
     * becomes a villain; if the hero wins, the villains become heroes.
     */
    private fun openStrike(hero: Character) {
        val chosen = LinkedHashSet<String>()
        val content = column()
        val head = row()
        head.addView(heading(hero.name), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)

        // The preview: their portrait, who they are, and how they are doing.
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(0xFF0E0E12.toInt()) }
            clipToOutline = true
        }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        content.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240f)).apply { topMargin = dp(6f) })
        if (HeroPortraits.has(hero) || HeroArt.hasBundled(hero)) {
            image.setImageBitmap(HeroArt.bust(hero, 512))
            work.execute { HeroArt.loadPortrait(hero)?.let { b -> handler.post { image.setImageBitmap(b) } } }
        } else image.setImageBitmap(HeroArt.bust(hero, 512))
        content.addView(note("${sideLabel(hero)} · ${hero.primary.label} · ${hero.secondary.label} · tier ${hero.tier}", Color.rgb(10, 132, 255), 12f).apply { setPadding(0, dp(8f), 0, 0) })
        content.addView(note(hero.bio, Color.WHITE, 13f))
        val stateText = note(stateLine(hero), 0xFFB8B8C0.toInt(), 12f)
        content.addView(stateText)
        val (healthRow, healthBar) = barRow("Health", world.state(hero.id).health / 100f, Color.rgb(48, 209, 88), "${world.state(hero.id).health.toInt()}")
        content.addView(healthRow)

        // The villains to send.
        content.addView(section("Send villains after ${hero.name}"))
        val odds = note("", 0xFFB8B8C0.toInt(), 12f)
        val list = column()
        content.addView(list)
        content.addView(odds)
        val send = button("Choose villains to send", Color.rgb(255, 69, 58), enabled = false) {}
        content.addView(send, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f); bottomMargin = dp(8f) })
        content.addView(note("If your villains win, ${hero.name} becomes a villain. If ${hero.name} wins, every villain you send becomes a hero.", 0xFF8E8E93.toInt(), 11.5f))

        fun refresh() {
            val crew = chosen.mapNotNull { HeroRoster.find(it) }
            val (ours, theirs) = world.strikeOdds(hero, crew)
            odds.text = if (crew.isEmpty()) "${hero.name}'s strength: ${theirs.toInt()}." else
                "Your villains' strength: ${ours.toInt()} against ${hero.name}'s ${theirs.toInt()}" + when {
                    ours > theirs * 1.5f -> " — they should win."
                    ours > theirs -> " — close, in your favour."
                    else -> " — ${hero.name} is stronger."
                }
            val blocked = world.strikable(hero)
            send.text = when {
                blocked != null -> blocked
                crew.isEmpty() -> "Choose villains to send"
                else -> "Send ${crew.size} villain${if (crew.size == 1) "" else "s"} after ${hero.name}"
            }
            send.isEnabled = blocked == null && crew.isNotEmpty()
            send.alpha = if (send.isEnabled) 1f else 0.45f
        }
        fun renderList() {
            list.removeAllViews()
            val villains = world.team(Side.VILLAIN).sortedWith(compareByDescending<Character> { world.available(it) }.thenByDescending { world.power(it) })
            if (villains.isEmpty()) list.addView(note("You have no villains."))
            villains.forEach { v ->
                val free = world.available(v)
                val r = row().apply {
                    setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                    alpha = if (free) 1f else 0.4f
                    if (v.id in chosen) background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(0x44FF453A) }
                }
                r.addView(avatar(v, 40f))
                val text = column()
                text.addView(heading(v.name, 13.5f))
                text.addView(note("tier ${v.tier} · power ${world.power(v).toInt()} · ♥ ${world.state(v.id).health.toInt()} · ${if (free) "free" else stateLine(v)}", 0xFFB8B8C0.toInt(), 11f))
                r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
                r.addView(note(if (v.id in chosen) "✓" else "", Color.rgb(255, 69, 58), 18f))
                r.setOnClickListener {
                    if (!free) { toast("${v.name}: ${stateLine(v)}"); return@setOnClickListener }
                    if (!chosen.add(v.id)) chosen.remove(v.id)
                    renderList()
                    refresh()
                }
                list.addView(r)
            }
        }
        send.setOnClickListener {
            val crew = chosen.mapNotNull { HeroRoster.find(it) }
            val error = world.strike(hero, crew)
            if (error != null) toast(error) else {
                toast("${crew.joinToString { it.name }} ${if (crew.size == 1) "is" else "are"} going after ${hero.name}.")
                saveSoon()
                closePanel()
            }
        }
        renderList()
        refresh()
        showPanel(PanelKind.STRIKE, content, side = true) {
            stateText.text = stateLine(hero)
            healthBar.fraction = world.state(hero.id).health / 100f
            ((healthRow as LinearLayout).getChildAt(2) as TextView).text = "${world.state(hero.id).health.toInt()}"
            refresh()
        }
    }

    // ---- Roster and profile --------------------------------------------------------------------

    private fun openRoster() {
        val side = world.mode
        val content = column()
        val head = row()
        head.addView(heading(if (side == Side.HERO) "Heroes" else "Villains"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)
        val search = EditText(context).apply {
            hint = "Search by name, power or skill"
            setText(rosterQuery)
            textSize = 14f
            isSingleLine = true
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF8E8E93.toInt())
            background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(0x22FFFFFF) }
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        }
        content.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f); bottomMargin = dp(6f) })
        val list = column()
        content.addView(list)
        val rows = HashMap<String, TextView>()
        fun fill() {
            list.removeAllViews()
            rows.clear()
            val found = HeroRoster.search(world.team(side), rosterQuery)
            if (found.isEmpty()) list.addView(note("Nobody matches “$rosterQuery”."))
            found.forEach { c ->
                val r = row()
                r.setPadding(dp(2f), dp(6f), dp(2f), dp(6f))
                r.addView(avatar(c, 42f))
                val text = column()
                text.addView(heading(c.name, 14f))
                text.addView(note("${c.primary.label} · ${c.secondary.label}", 0xFFB8B8C0.toInt(), 11.5f))
                val line = note(stateLine(c), 0xFF8E8E93.toInt(), 11f)
                rows[c.id] = line
                text.addView(line)
                r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
                r.addView(note("›", 0xFF8E8E93.toInt(), 18f))
                r.setOnClickListener { openProfile(c) }
                list.addView(r)
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                rosterQuery = s?.toString().orEmpty()
                fill()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        fill()
        showPanel(PanelKind.ROSTER, content, side = true) {
            rows.forEach { (id, line) -> HeroRoster.find(id)?.let { line.text = stateLine(it) } }
        }
    }

    private fun openProfile(c: Character) {
        val content = column()
        val head = row()
        head.addView(TextView(context).apply {
            text = "‹"
            textSize = 24f
            setTextColor(Color.WHITE)
            contentDescription = "Back to the list"
            gravity = Gravity.CENTER
            setOnClickListener { openRoster() }
        }, LinearLayout.LayoutParams(dp(32f), dp(36f)))
        head.addView(heading(c.name), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(closeButton())
        content.addView(head)

        // The portrait: painted by the active image model, or the character's look until it is.
        val frame = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(0xFF0E0E12.toInt()) }
            clipToOutline = true
        }
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val caption = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            setBackgroundColor(0x99000000.toInt())
        }
        frame.addView(caption, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        content.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(300f)).apply { topMargin = dp(6f) })

        fun showPortrait() {
            if (HeroPortraits.has(c) || HeroArt.hasBundled(c)) {
                work.execute {
                    val bitmap: Bitmap? = HeroArt.loadPortrait(c)
                    handler.post { if (bitmap != null) image.setImageBitmap(bitmap) }
                }
                caption.visibility = View.GONE
            } else {
                image.setImageBitmap(HeroArt.bust(c, 512))
                caption.visibility = View.VISIBLE
            }
        }
        showPortrait()
        val portraitUpdate = {
            if (!HeroPortraits.has(c)) {
                caption.text = when {
                    paintingId == c.id -> "Painting a photoreal portrait… ${(paintProgress * 100).toInt()}%"
                    c.id in painting -> "Waiting to paint a photoreal portrait…"
                    paintErrors[c.id] != null && noImageModel -> "This is ${c.name}'s painted look. Activate an image model on the Models page, then tap here for a photoreal portrait."
                    paintErrors[c.id] != null -> "The portrait didn't paint (${paintErrors[c.id]?.lineSequence()?.firstOrNull()?.take(80)}). Tap to try again."
                    else -> "Tap to paint a photoreal portrait with your image model."
                }
            }
        }
        caption.setOnClickListener {
            paintErrors[c.id]?.let { if (noImageModel) toast(it) }
            requestPortrait(c, force = true)
        }
        requestPortrait(c, force = false)
        portraitUpdate()

        content.addView(note("${sideLabel(c)} · ${c.primary.label} · ${c.secondary.label} · tier ${c.tier}", accent(), 12f).apply { setPadding(0, dp(8f), 0, 0) })
        content.addView(note(c.bio, Color.WHITE, 13f))
        val stateText = note(stateLine(c), 0xFFB8B8C0.toInt(), 12f)
        content.addView(stateText)

        val s = world.state(c.id)
        val (healthRow, healthBar) = barRow("Health", s.health / 100f, Color.rgb(48, 209, 88), "${s.health.toInt()}")
        val (energyRow, energyBar) = barRow("Energy", s.energy / 100f, Color.rgb(255, 214, 10), "${s.energy.toInt()}")
        content.addView(healthRow)
        content.addView(energyRow)
        val points = heading("%.4f skill points".format(s.skillPoints), 15f).apply { setTextColor(Color.rgb(255, 214, 10)); setPadding(0, dp(8f), 0, 0) }
        content.addView(points)
        content.addView(note("Earned on every emergency: 0.0025 × its severity. ${s.wins} of ${s.missions} missions succeeded.", 0xFF8E8E93.toInt(), 11.5f))

        content.addView(section("Powers"))
        val powers = world.powers(c)
        Power.entries.filter { powers[it.ordinal] > 0.05f }.sortedByDescending { powers[it.ordinal] }.forEach { p ->
            content.addView(barRow(p.label, powers[p.ordinal] / 14f, accent(), "%.1f".format(powers[p.ordinal])).first)
        }

        content.addView(section("Weaknesses"))
        world.weaknesses(c).entries.sortedByDescending { it.value }.forEach { (w, v) ->
            content.addView(barRow(w.label, v, Color.rgb(255, 159, 10), "${(v * 100).toInt()}%").first)
        }

        content.addView(section("Skills"))
        content.addView(note("Each level adds ${HeroesWorld.SKILL_STEP} to its power, and makes a weakness ${(HeroesWorld.STRAIN_STEP * 100).toInt()}% worse.", 0xFF8E8E93.toInt(), 11.5f))
        c.skills.forEachIndexed { i, skill ->
            val level = s.skillLevels[i]
            val r = row()
            r.setPadding(0, dp(5f), 0, dp(5f))
            val text = column()
            text.addView(heading(skill.name, 13.5f))
            text.addView(note("${skill.power.label} · level $level/${HeroesWorld.MAX_SKILL} · costs ${skill.strain.label.lowercase()} +${(HeroesWorld.STRAIN_STEP * 100).toInt()}%", 0xFFB8B8C0.toInt(), 11.5f))
            r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val maxed = level >= HeroesWorld.MAX_SKILL
            val cost = world.skillCost(level)
            r.addView(button(if (maxed) "Max" else "+ %.2f".format(cost), accent(), enabled = !maxed && s.skillPoints + 1e-9 >= cost) {
                val error = world.upgradeSkill(c, i)
                if (error != null) toast(error) else { saveSoon(); openProfile(c) }
            })
            content.addView(r)
        }

        content.addView(section("Boosters"))
        content.addView(note("Bought with skill points. Every booster has a price when used: chosen at random, either a weakness gets worse or the booster hurts.", 0xFF8E8E93.toInt(), 11.5f))
        BoosterType.entries.forEach { type ->
            val owned = s.boosters[type] ?: 0
            val activeLeft = (s.active[type] ?: 0.0) - world.clock
            val r = row()
            r.setPadding(0, dp(5f), 0, dp(5f))
            val text = column()
            text.addView(heading(type.label + if (owned > 0) " ×$owned" else "", 13.5f))
            text.addView(note(type.blurb + if (activeLeft > 0) " · active, ${activeLeft.toInt()} s left" else "", 0xFFB8B8C0.toInt(), 11.5f))
            r.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(button("Buy %.2f".format(type.cost), Color.rgb(90, 90, 100), enabled = s.skillPoints + 1e-9 >= type.cost) {
                val error = world.buyBooster(c, type)
                if (error != null) toast(error) else { saveSoon(); openProfile(c) }
            })
            r.addView(button("Use", accent(), enabled = owned > 0) {
                val price = world.useBooster(c, type)
                toast("${type.label} used on ${c.name}. It cost: $price.")
                saveSoon()
                openProfile(c)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) })
            content.addView(r)
        }

        var lastSp = s.skillPoints
        var hadPortrait = HeroPortraits.has(c)
        showPanel(PanelKind.PROFILE, content, side = true) {
            stateText.text = stateLine(c)
            healthBar.fraction = s.health / 100f
            ((healthRow as LinearLayout).getChildAt(2) as TextView).text = "${s.health.toInt()}"
            energyBar.fraction = s.energy / 100f
            ((energyRow as LinearLayout).getChildAt(2) as TextView).text = "${s.energy.toInt()}"
            if (s.skillPoints != lastSp) {
                lastSp = s.skillPoints
                points.text = "%.4f skill points".format(s.skillPoints)
            }
            if (!hadPortrait && HeroPortraits.has(c)) {
                hadPortrait = true
                showPortrait()
            }
            portraitUpdate()
        }
    }

    /**
     * Queues [c]'s portrait. Opening a profile asks for it once when an image model is ready; a tap on
     * the caption asks again (after an error, say). One painting at a time: they are heavy.
     */
    private fun requestPortrait(c: Character, force: Boolean) {
        if (HeroPortraits.has(c) || c.id in painting) return
        if (!force && (paintErrors.containsKey(c.id) || HeroArt.hasBundled(c))) return
        paintErrors.remove(c.id)
        painting += c.id
        paintWork.execute {
            val reason = HeroPortraits.unavailableReason()
            if (reason.isNotBlank()) {
                handler.post {
                    painting -= c.id
                    paintErrors[c.id] = reason
                    noImageModel = true
                }
                return@execute
            }
            noImageModel = false
            paintingId = c.id
            paintProgress = 0f
            val error = HeroPortraits.paint(c) { paintProgress = it }
            paintingId = null
            handler.post {
                painting -= c.id
                if (error != null) paintErrors[c.id] = error else HeroArt.forgetPortrait(c)
                map.invalidate()
            }
        }
    }

    /** The launcher's back gesture: closes the open panel, or steps from a profile back to the list. */
    fun onBack(): Boolean = when (panelKind) {
        PanelKind.NONE -> false
        PanelKind.PROFILE -> { openRoster(); true }
        else -> { closePanel(); true }
    }
}
