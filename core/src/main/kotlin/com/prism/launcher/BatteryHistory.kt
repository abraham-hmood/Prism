package com.prism.launcher

import com.prism.core.PrismPlatform

/** Five-minute buckets. No wakeup alarms, network requests or application identifiers. */
object BatteryHistory {
    const val DAY = 86_400_000L
    data class Point(val time: Long, val level: Int, val plugged: Boolean)
    private val prefs get() = PrismPlatform.host.prefs("battery")
    // Read once on the first frame. Never open preferences in a render loop.
    @Volatile private var animationLimit: Boolean? = null
    var quietAnimations: Boolean
        get() = animationLimit ?: prefs.getBoolean("quiet_animations", false).also { animationLimit=it }
        set(value) {
            prefs.edit().putBoolean("quiet_animations",value).apply()
            animationLimit=value
        }
    var blockPoolWork: Boolean
        get() = prefs.getBoolean("block_pool_work", false)
        set(value) = prefs.edit().putBoolean("block_pool_work", value).apply()
    var quietDiscovery: Boolean
        get() = prefs.getBoolean("quiet_discovery", false)
        set(value) = prefs.edit().putBoolean("quiet_discovery", value).apply()
    var quietLocation: Boolean
        get() = prefs.getBoolean("quiet_location", false)
        set(value) = prefs.edit().putBoolean("quiet_location", value).apply()
    var pauseJobs: Boolean
        get() = prefs.getBoolean("pause_jobs", false)
        set(value) = prefs.edit().putBoolean("pause_jobs",value).apply()
    var chargeOnly: Boolean
        get() = prefs.getBoolean("charge_only", false)
        set(value) = prefs.edit().putBoolean("charge_only", value).apply()
    var slowMirror: Boolean
        get() = prefs.getBoolean("slow_mirror", false)
        set(value) = prefs.edit().putBoolean("slow_mirror", value).apply()

    @Synchronized fun record(level: Int, plugged: Boolean, now: Long = System.currentTimeMillis()): List<Point> {
        val raw = prefs.getString("history", "").orEmpty()
        val points = raw.split(';').mapNotNull {
            val parts = it.split(',')
            val time = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val percent = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            if (time in (now-DAY)..now && percent in 0..100) Point(time,percent,parts.getOrNull(2)=="1") else null
        }.toMutableList()
        val last = points.lastOrNull()
        if (level in 0..100) {
            if (last != null && last.time / 300000 == now / 300000) {
                if (last.level == level && last.plugged == plugged) return points
                points.removeAt(points.lastIndex)
            }
            points.add(Point(now,level,plugged))
        }
        val encoded = points.joinToString(";") { it.time.toString()+","+it.level+","+(if(it.plugged) 1 else 0) }
        if (encoded != raw) prefs.edit().putString("history", encoded).apply()
        return points
    }

    /** Allocate observed drops by foreground duration. Unknown time stays unassigned. */
    fun foregroundDrops(samples:List<Point>, events:List<Pair<Long,String?>>):List<Pair<String,Double>> {
        val totals=mutableMapOf<String,Double>()
        var active:String?=null
        var next=0
        for ((a,b) in samples.zipWithNext()) {
            val length=b.time-a.time
            val loss=a.level-b.level
            if (length !in 1..3_600_000L || a.plugged || b.plugged || loss<=0) continue
            var cursor=a.time
            fun accumulate(end:Long) {
                val app=active
                if(app!=null && end>cursor) totals[app]=(totals[app] ?: 0.0)+loss*(end-cursor).toDouble()/length
                cursor=maxOf(cursor,end)
            }
            while(next<events.size && events[next].first<=b.time) {
                val event=events[next++]
                accumulate(event.first)
                active=event.second
            }
            accumulate(b.time)
        }
        return totals.toList().sortedByDescending { it.second }
    }

    // Android's charged battery report expresses power per UID, including shared UIDs.
    fun consumers(report: String): List<Pair<Int,Double>> {
        val pattern = Regex("""^\s*Uid\s+(?:u(\d+)([as]))?(\d+):\s+([\d.]+(?:[eE][+-]?\d+)?)""")
        return report.lineSequence().mapNotNull { line ->
            val (user,type,id,amount) = pattern.find(line)?.destructured ?: return@mapNotNull null
            val uid = (user.toIntOrNull() ?: 0)*100000 + (if(type=="a") 10000 else 0) + (id.toIntOrNull() ?: return@mapNotNull null)
            val value = amount.toDoubleOrNull() ?: return@mapNotNull null
            if (value > 0 && value.isFinite()) uid to value else null
        }.distinctBy { it.first }.sortedByDescending { it.second }.toList()
    }
}
