package com.prism.desktop

import com.prism.launcher.BatteryHistory
import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal object DesktopBattery {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private interface Power : StdCallLibrary {
        fun GetSystemPowerStatus(status: ByteArray): Int
    }
    private val api by lazy { Native.load("kernel32", Power::class.java) }
    data class Reading(val level:Int, val plugged:Boolean, val details:Map<String,String>)
    data class Consumer(val path:String, val value:Double)
    data class Ranking(val energy:Boolean, val apps:List<Consumer>)

    private fun command(vararg args:String):String {
        val process=ProcessBuilder(*args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        var result=""
        val reader=thread(isDaemon=true) { runCatching { result=process.inputStream.bufferedReader().use { it.readText() } } }
        try {
            if(!process.waitFor(25,TimeUnit.SECONDS) || process.exitValue()!=0) return ""
            reader.join(1000)
            return result
        } finally {
            if(process.isAlive) process.destroyForcibly()
        }
    }

    fun read():Reading? = runCatching {
        if(windows) {
            val bytes=ByteArray(12)
            if(api.GetSystemPowerStatus(bytes)==0) return null
            val flags=bytes[1].toInt() and 255
            val level=bytes[2].toInt() and 255
            if(level>100 || flags==128) return null
            val times=java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            Reading(level,bytes[0].toInt()==1,buildMap {
                put("Power source",when(bytes[0].toInt()){ 1->"AC";0->"Battery";else->"Unknown" })
                put("Power saver",if(bytes[3].toInt()==1) "On" else "Off")
                if(flags!=255) {
                    put("Charging",if(flags and 8!=0) "Yes" else "No")
                    put("Low charge",if(flags and 2!=0) "Yes" else "No")
                    put("Critical charge",if(flags and 4!=0) "Yes" else "No")
                }
                for((offset,name) in listOf(4 to "Time left",8 to "Runtime at full charge")) {
                    val seconds=times.getInt(offset)
                    if(seconds>0) put(name,""+seconds/60+" min")
                }
            })
        } else if(System.getProperty("os.name").startsWith("Mac")) {
            val text=command("pmset","-g","batt")
            val level=Regex("""(\d+)%""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            Reading(level,text.contains("AC Power"),mapOf("Status" to text.trim()))
        } else {
            val bat=File("/sys/class/power_supply").listFiles()?.firstOrNull {
                File(it,"type").readText().trim()=="Battery"
            } ?: return null
            fun field(key:String)=File(bat,key).takeIf { it.isFile }?.readText()?.trim()
            val state=field("status")
            Reading(field("capacity")?.toIntOrNull() ?: return null,state in listOf("Charging","Full"),buildMap {
                for(key in listOf("status","technology","manufacturer","model_name","cycle_count","health",
                    "energy_full_design","energy_full","energy_now","charge_full_design","charge_full","charge_now",
                    "current_now","power_now","voltage_now","temp")) {
                    val raw=field(key) ?: continue
                    val unit=when(key.substringBefore('_')) {
                        "energy"->"mWh";"charge"->"mAh";"current"->"mA";"power"->"mW";"voltage"->"mV";"temp"->"°C";else->null
                    }
                    put(key.replace('_',' '),if(unit==null) raw else ""+raw.toDouble()/(if(key=="temp") 10 else 1000)+" "+unit)
                }
            })
        }
    }.getOrNull()

    fun observe() {
        thread(isDaemon=true,name="Battery history") {
            while(true) {
                val sample=read()
                if(sample!=null) BatteryHistory.record(sample.level,sample.plugged)
                Thread.sleep(if(sample==null) 1800000L else 300000L)
            }
        }
    }

    private fun powershell(script:String)=command("powershell.exe","-NoProfile","-NonInteractive","-Command",
        "[Console]::OutputEncoding=[Text.UTF8Encoding]::new();"+script)

    fun capacity():Map<String,String> = runCatching {
        if(!windows) return emptyMap()
        val result=powershell("""
            ${'$'}s=Get-CimInstance -Namespace root/WMI -Class BatteryStatus | Select-Object -First 1
            ${'$'}f=Get-CimInstance -Namespace root/WMI -Class BatteryFullChargedCapacity | Select-Object -First 1
            ${'$'}d=Get-CimInstance -Namespace root/WMI -Class BatteryStaticData | Select-Object -First 1
            ${'$'}c=Get-CimInstance -Namespace root/WMI -Class BatteryCycleCount | Select-Object -First 1
            "Design capacity|${'$'}(${'$'}d.DesignedCapacity)|mWh"
            "Full capacity|${'$'}(${'$'}f.FullChargedCapacity)|mWh"
            "Remaining charge|${'$'}(${'$'}s.RemainingCapacity)|mWh"
            "Voltage|${'$'}(${'$'}s.Voltage)|mV"
            "Charging rate|${'$'}(${'$'}s.ChargeRate)|mW"
            "Discharge rate|${'$'}(${'$'}s.DischargeRate)|mW"
            "Charge cycles|${'$'}(${'$'}c.CycleCount)|"
        """.trimIndent())
        result.lines().mapNotNull { line ->
            val parts=line.split('|')
            if(parts.size==3 && (parts[1].toLongOrNull() ?: -1L) in 0L..4294967294L) parts[0] to parts[1]+" "+parts[2] else null
        }.toMap()
    }.getOrDefault(emptyMap())

    fun ranking():Ranking {
        val energy=runCatching {
            if(!windows) return@runCatching emptyList()
            // Ask the OS only on demand. Aggregate locally and discard the raw report.
            powershell("""
                ${'$'}p=[IO.Path]::GetTempFileName()
                try {
                  powercfg.exe /srumutil /output ${'$'}p /csv | Out-Null
                  if (${'$'}LASTEXITCODE -ne 0) { exit 1 }
                  Import-Csv -LiteralPath ${'$'}p | Group-Object AppId | ForEach-Object {
                    ${'$'}sum=(${'$'}_.Group | Measure-Object -Property TotalEnergy -Sum).Sum
                    if (${'$'}sum -gt 0) { [string]${'$'}sum + '|' + ${'$'}_.Name }
                  }
                } finally { [IO.File]::Delete(${'$'}p) }
            """.trimIndent()).lines().mapNotNull { line ->
                val value=line.substringBefore('|').toDoubleOrNull() ?: return@mapNotNull null
                val path=line.substringAfter('|',"")
                if(path.isBlank() || value<=0) null else Consumer(path,value)
            }
        }.getOrDefault(emptyList())
        if(energy.isNotEmpty()) return Ranking(true,energy.sortedByDescending { it.value }.take(20))
        // Use a short delta rather than lifetime CPU time, which favours long-running processes.
        fun sample()=ProcessHandle.allProcesses().use { stream ->
            stream.iterator().asSequence().mapNotNull {
                val info=it.info()
                val path=info.command().orElse(null) ?: return@mapNotNull null
                val cpu=info.totalCpuDuration().orElse(null) ?: return@mapNotNull null
                (it.pid() to path) to cpu.toMillis()
            }.toMap()
        }
        val start=sample()
        Thread.sleep(2000)
        val usage=sample().mapNotNull { (process,ms) ->
            val delta=ms-(start[process] ?: ms)
            if(delta>0) process.second to delta else null
        }.groupBy { it.first }.map { (path,items) -> Consumer(path,items.sumOf { it.second }.toDouble()) }
        return Ranking(false,usage.sortedByDescending { it.value }.take(20))
    }
}
