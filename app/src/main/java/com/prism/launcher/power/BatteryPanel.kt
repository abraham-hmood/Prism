package com.prism.launcher.power

import android.app.usage.UsageStatsManager
import android.content.*
import android.graphics.Canvas
import android.graphics.Paint
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import com.prism.launcher.BatteryHistory
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.security.ShizukuShell
import com.prism.launcher.wallet.MiningService
import kotlin.concurrent.thread

class BatteryPanel(ctx: Context) : ScrollView(ctx) {
    companion object {
        private fun Intent.percent(): Int {
            val scale = getIntExtra("scale",0)
            val level = getIntExtra("level",-1)
            return if (scale > 0 && level in 0..scale) level*100/scale else -1
        }
        fun observe(app: Context) {
            // Protected sticky system broadcast. Never start a service to collect history.
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    BatteryHistory.record(intent.percent(),intent.getIntExtra("plugged",0)!=0)
                }
            }, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }
    }

    private fun dp(n:Int) = (resources.displayMetrics.density*n).toInt()
    private val mode=IosUi.mode(ctx)
    private val primary=mode.palette.text.toInt()
    private val accent=mode.palette.accent.toInt()
    private val body=IosUi.card(ctx)
    private fun label(value:String,size:Int=15,parent:LinearLayout=body) = TextView(context).apply {
        text = value
        textSize = size*mode.typography.scale
        letterSpacing = mode.typography.letterSpacing
        setTextColor(if(size<=14) mode.palette.muted.toInt() else primary)
        setPadding(0,dp(7),0,dp(7))
        if (size>=18) setTypeface(typeface,android.graphics.Typeface.BOLD)
        parent.addView(this)
    }
    private var points = emptyList<BatteryHistory.Point>()
    private val title = label("Battery level",22)
    private val graph = object : View(ctx) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val end = System.currentTimeMillis()
            val h = height-dp(20).toFloat()
            fun x(t:Long) = (width-dp(46))*(1f-(end-t).toFloat()/BatteryHistory.DAY)
            fun y(level:Int) = dp(10)+h*(100-level)/100f
            pen.textSize = dp(12).toFloat()
            for (p in listOf(0,50,100)) {
                pen.color = primary
                canvas.drawText("$p%",width-dp(40).toFloat(),y(p)+dp(4),pen)
                pen.alpha = 45
                pen.strokeWidth = 1f
                canvas.drawLine(0f,y(p),x(end),y(p),pen)
            }
            pen.strokeWidth = dp(3).toFloat()
            for ((i,p) in points.withIndex()) {
                pen.color = if(p.plugged) mode.palette.accentAlt.toInt() else accent
                val prev = points.getOrNull(i-1)
                if(prev!=null && p.time-prev.time<=3600000L)
                    canvas.drawLine(x(prev.time),y(prev.level),x(p.time),y(p.level),pen)
                canvas.drawCircle(x(p.time),y(p.level),dp(2).toFloat(),pen)
            }
        }
    }.also { body.addView(it,-1,dp(150)) }
    private val legend = label("",13)
    private val ranking = label("Apps",18)
    private val icons = LinearLayout(ctx).also {
        val row = HorizontalScrollView(ctx)
        row.addView(it)
        body.addView(row)
    }
    private val info = label("",14)
    private val details: TextView
    private fun toggle(name:String,initial:Boolean,change:(Boolean)->Unit) {
        body.addView(CheckBox(context).apply {
            minimumHeight=dp(48)
            buttonTintList=android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(accent,mode.palette.muted.toInt()))
            textSize=15f*mode.typography.scale
            text = name
            setTextColor(primary)
            isChecked = initial
            setOnCheckedChangeListener { _,value -> change(value) }
        })
    }
    private fun choices(name:String,current:Int,values:List<Int>,zero:String,unit:String,change:(Int)->Unit) {
        label(name)
        val items = (values + current).distinct().sorted()
        body.addView(Spinner(context).apply {
            setPopupBackgroundDrawable(IosUi.fieldBackground(context))
            minimumHeight=dp(48)
            val labels=items.map { if(it==0) zero else "$it $unit" }
            adapter = object:ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels) {
                fun row(index:Int)=TextView(context).apply {
                    text=labels[index]
                    setTextColor(primary)
                    textSize=16f*mode.typography.scale
                    val padding=dp(mode.density.row)
                    setPadding(padding,padding,padding,padding)
                }
                override fun getView(position:Int,convertView:View?,parent:ViewGroup)=row(position)
                override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup)=row(position)
            }
            setSelection(items.indexOf(current))
            var last = current
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent:AdapterView<*>?) {}
                override fun onItemSelected(parent:AdapterView<*>?,v:View?,position:Int,id:Long) {
                    val value = items[position]
                    if(value!=last) { last=value; change(value) }
                }
            }
        })
    }
    private fun button(name:String,click:()->Unit) {
        body.addView(IosUi.tintedButton(context,name).apply { setOnClickListener { click() } },
            LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(mode.density.gap) })
    }
    private fun systemPage(action:String) {
        runCatching { context.startActivity(Intent(action)) }.onFailure {
            Toast.makeText(context,"Unavailable on this device",Toast.LENGTH_SHORT).show()
        }
    }
    init {
        setBackgroundColor(mode.palette.background.toInt())
        val margin=dp(mode.density.page)
        setPadding(margin,margin,margin,margin)
        addView(body)
        button("System battery usage") { systemPage(Intent.ACTION_POWER_USAGE_SUMMARY) }
        button("Manage usage access") { systemPage(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
        if (ShizukuShell.installed() && !ShizukuShell.permitted()) {
            button("Allow Shizuku battery estimates") {
                ShizukuShell.requestPermission { granted -> if(granted) post { loadApps() } }
            }
        }
        body.addView(IosUi.sectionHeader(context,"Save power"))
        toggle("Let the screen sleep normally",!StayAwake.isWanted()) { StayAwake.setEnabled(ctx,!it) }
        toggle("Pause scheduled AI work even when charging",BatteryHistory.pauseJobs) {
            BatteryHistory.pauseJobs=it
            reschedule()
        }
        label("Pausing takes priority over the schedules below. Manual tasks stay available.",14)
        toggle("Only train Nora, download datasets and generate Nebula posts automatically while charging",BatteryHistory.chargeOnly) {
            BatteryHistory.chargeOnly=it
            reschedule()
        }
        toggle("Allow Nora to learn in the background",PrismSettings.getNoraAutoTrainEnabled()) {
            PrismSettings.setNoraAutoTrainEnabled(it)
            com.prism.launcher.nora.NoraAutoTrainWorker.schedule(ctx)
        }
        toggle("Allow automatic training data downloads",PrismSettings.getDatasetAutoDownloadEnabled()) {
            PrismSettings.setDatasetAutoDownloadEnabled(it)
            com.prism.launcher.messaging.DatasetDownloadWorker.schedule(ctx)
        }
        toggle("Slow down Nora and Aether activity displays",BatteryHistory.quietAnimations) { BatteryHistory.quietAnimations=it }
        toggle("Block mining jobs from other devices",BatteryHistory.blockPoolWork) {
            BatteryHistory.blockPoolWork=it
            if(it) com.prism.launcher.wallet.MeshPool.stopMember()
        }
        toggle("Allow other devices to use this device for AI jobs",PrismSettings.getComputeHostEnabled(),PrismSettings::setComputeHostEnabled)
        toggle("Look for nearby devices less often when alone",BatteryHistory.quietDiscovery) { BatteryHistory.quietDiscovery=it }
        toggle("Send shared location updates five times less often",BatteryHistory.quietLocation) { BatteryHistory.quietLocation=it }
        toggle("Refresh mirrored pages every five seconds",BatteryHistory.slowMirror) { BatteryHistory.slowMirror=it }
        choices("Refresh the search index",PrismSettings.getSearchCrawlIntervalHours(),listOf(0,2,6,12,24,48),"Manual only","hours",PrismSettings::setSearchCrawlIntervalHours)
        label("Fewer CPU threads can reduce heat but take longer. Changes apply to the next model load or mining session.",14)
        choices("Local AI",PrismSettings.getInferenceThreads(),listOf(0,1,2,4,6,8),"Automatic","threads") {
            PrismSettings.setInferenceThreads(it)
            com.prism.core.PrismCpu.applySettings(it)
        }
        choices("Mining",PrismSettings.getMiningThreads(),listOf(0,1,2,4,6,8),"Automatic","threads",PrismSettings::setMiningThreads)
        button("Stop mining now") {
            if(MiningService.State.running) MiningService.stop(ctx)
            else Toast.makeText(ctx,"Mining is already stopped",Toast.LENGTH_SHORT).show()
        }
        body.addView(IosUi.sectionHeader(context,"Battery details"))
        details = label("",16)
        com.prism.launcher.theme.ThemeSkin.apply(body)
    }

    private val refresh = object : Runnable {
        override fun run() {
            if(!isAttachedToWindow || windowVisibility!=VISIBLE) return
            update()
            postDelayed(this,30000)
        }
    }
    override fun onWindowVisibilityChanged(visibility:Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(refresh)
        if (visibility==VISIBLE) { post(refresh); loadApps() }
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(refresh)
        super.onDetachedFromWindow()
    }

    private fun update() {
        val i = context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val bm = context.getSystemService(BatteryManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val level = i.percent()
        val source = i.getIntExtra("plugged",0)
        val plugged = source!=0
        points = BatteryHistory.record(level,plugged)
        val status = when(i.getIntExtra("status",0)) {
            2 -> "Charging"; 3 -> "Discharging"; 4 -> "Not charging"; 5 -> "Full"; else -> "Unknown"
        }
        val current = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeUnless { it==Int.MIN_VALUE }
        title.text = (if(level<0) "Battery" else "$level%") + " · " + status
        graph.contentDescription = "Last 24 hours, " + points.size + " readings. " + title.text
        graph.invalidate()
        legend.text = "24 hours ago      ·      Plugged in      ·      Now\n" +
            (if(points.size<2) "History starts when Prism runs." else "Gaps indicate missing readings.") +
            (if(plugged && current!=null && current<0) "\nThe battery reports a net loss while plugged in." else "")
        val caption=android.text.SpannableString(legend.text)
        val index=caption.indexOf("Plugged in")
        if(index>=0) caption.setSpan(android.text.style.ForegroundColorSpan(mode.palette.accentAlt.toInt()),index,index+10,0)
        legend.text=caption
        val charge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it>0 }?.div(1000.0)
        fun value(v:Number?,units:String) = if(v==null) "Unavailable" else "%.1f %s".format(v.toDouble(),units)
        val full = if(level in 5..100 && charge!=null) charge*100/level else null
        val voltage = i.getIntExtra("voltage",0).takeIf { it>0 }?.div(1000.0)
        val time = if(Build.VERSION.SDK_INT>=28) bm.computeChargeTimeRemaining().takeIf { it>0 }?.div(60000) else null
        details.text = listOf(
            "Full capacity (estimated)" to value(full,"mAh"),
            "Remaining charge" to value(charge,"mAh"),
            "Power source" to when(source) { 0->"Battery";1->"AC";2->"USB";4->"Wireless";8->"Dock";else->"Other" },
            "Health" to when(i.getIntExtra("health",0)) { 2->"Good";3->"Overheated";4->"Dead";5->"Overvoltage";6->"Failure";7->"Cold";else->"Unknown" },
            "Chemistry" to i.getStringExtra("technology"),
            "Temperature" to value(i.getIntExtra("temperature",Int.MIN_VALUE).takeUnless { it==Int.MIN_VALUE }?.div(10.0),"°C"),
            "Voltage" to value(voltage,"V"),
            "Current" to value(current?.div(1000.0),"mA"),
            "Average current" to value(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE).takeUnless { it==Int.MIN_VALUE }?.div(1000.0),"mA"),
            "Net power" to value(if (current!=null && voltage!=null) voltage*current/1e6 else null,"W"),
            "Remaining energy" to value(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER).takeIf { it>0 }?.div(1e9),"Wh"),
            "Time to full" to value(time,"min"),
            "Charge cycles" to if (Build.VERSION.SDK_INT>=34) i.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT,-1).takeIf { it>=0 } else null,
            "System power saver" to if(power.isPowerSaveMode) "On" else "Off",
            "Prism exempt from battery limits" to if(power.isIgnoringBatteryOptimizations(context.packageName)) "Yes" else "No",
            "Mining" to if(MiningService.State.running) "Running" else "Off"
        ).joinToString("\n\n") { it.first+"    "+(it.second ?: "Unavailable") }
    }

    private fun reschedule() {
        com.prism.launcher.nora.NoraAutoTrainWorker.schedule(context)
        com.prism.launcher.messaging.DatasetDownloadWorker.schedule(context)
        com.prism.launcher.social.SocialBotWorker.schedule(context)
    }

    private fun drops():List<Pair<String,String>> {
        val now=System.currentTimeMillis()
        val samples=BatteryHistory.record(-1,false,now)
        if(samples.size<2) return emptyList()
        val usage=context.getSystemService(UsageStatsManager::class.java)
        val events=usage.queryEvents(now-BatteryHistory.DAY,now)
        val e=android.app.usage.UsageEvents.Event()
        val timeline=mutableListOf<Pair<Long,String?>>()
        while(events.hasNextEvent()) {
            events.getNextEvent(e)
            when(e.eventType) {
                1 -> timeline.add(e.timeStamp to e.packageName) // MOVE_TO_FOREGROUND / ACTIVITY_RESUMED
                2 -> if(timeline.lastOrNull()?.second==e.packageName) timeline.add(e.timeStamp to null)
                15, 26 -> timeline.add(e.timeStamp to null) // SCREEN_NON_INTERACTIVE / DEVICE_SHUTDOWN
            }
        }
        return BatteryHistory.foregroundDrops(samples,timeline).map { it.first to "%.2f pp".format(it.second) }
    }

    private fun loadApps() {
        thread(isDaemon=true,name="Battery usage") {
            val pm = context.packageManager
            val report = runCatching {
                if(ShizukuShell.permitted()) ShizukuShell.run("dumpsys batterystats --charged | grep 'Uid .*: '",15000) else null
            }.getOrNull()
            val energy = BatteryHistory.consumers(report.orEmpty()).mapNotNull { (uid,mah) ->
                runCatching { pm.getPackagesForUid(uid)?.firstOrNull() }.getOrNull()?.let { it to "%.2f mAh".format(mah) }
            }
            val estimated = if(energy.isEmpty()) runCatching { drops() }.getOrDefault(emptyList()) else emptyList()
            val entries = energy.ifEmpty { estimated }.ifEmpty {
                runCatching {
                    val now = System.currentTimeMillis()
                    context.getSystemService(UsageStatsManager::class.java)
                        .queryAndAggregateUsageStats(now-BatteryHistory.DAY,now).values
                        .filter { it.totalTimeInForeground>0 }.sortedByDescending { it.totalTimeInForeground }
                        .map { it.packageName to "%.1f min".format(it.totalTimeInForeground/60000.0) }
                }.getOrDefault(emptyList())
            }
            val apps = entries.asSequence().mapNotNull { (pkg,amount) ->
                runCatching {
                    val app = pm.getApplicationInfo(pkg,0)
                    Triple(app.loadLabel(pm).toString(),amount,app.loadIcon(pm))
                }.getOrNull()
            }.take(20).toList()
            post {
                if(!isAttachedToWindow) return@post
                ranking.text = when {
                    energy.isNotEmpty() -> "Battery use since charge"
                    estimated.isNotEmpty() -> "Battery drop during app use · 24 hours"
                    else -> "Most screen time · last day"
                }
                info.text = when {
                    energy.isNotEmpty() -> "Android estimates by UID. Apps sharing an ID share the charge shown."
                    estimated.isNotEmpty() -> "Percentage points (pp) lost while unplugged, split by time on screen. Background work can contribute."
                    apps.isEmpty() -> "Open system battery usage for energy estimates. Usage access enables a screen-time comparison."
                    else -> "Screen time is not energy use. See system battery usage for energy estimates."
                }
                icons.removeAllViews()
                apps.forEach { (name,amount,icon) ->
                    val card = LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER }
                    card.addView(ImageView(context).apply { setImageDrawable(icon) },dp(44),dp(44))
                    label(name,13,card).apply { maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END }
                    label(amount,12,card)
                    icons.addView(card,dp(108),-2)
                }
            }
        }
    }
}
