package com.prism.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.desktop.DesktopBattery
import com.prism.desktop.DesktopStayAwake
import com.prism.launcher.BatteryHistory
import com.prism.launcher.PrismSettings
import kotlinx.coroutines.*
import java.io.File

private fun appIcon(path:String) = runCatching {
    val icon=javax.swing.filechooser.FileSystemView.getFileSystemView().getSystemIcon(File(path))
    val image=java.awt.image.BufferedImage(icon.iconWidth,icon.iconHeight,2)
    val g=image.createGraphics()
    try { icon.paintIcon(null,g,0,0) } finally { g.dispose() }
    val bytes=java.io.ByteArrayOutputStream()
    javax.imageio.ImageIO.write(image,"png",bytes)
    org.jetbrains.skia.Image.makeFromEncoded(bytes.toByteArray()).toComposeImageBitmap()
}.getOrNull()

@Composable
internal fun BatterySection(changed:()->Unit) {
    val colors=LocalPrismColors.current
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick={open=!open},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(colors.buttonRadius)) {
        Text(if(open) "Battery  −" else "Battery  ·  Charge history, app usage and power saving  +",color=colors.onSurface)
    }
    if(!open) return
    var reading by remember { mutableStateOf<DesktopBattery.Reading?>(null) }
    var history by remember { mutableStateOf(emptyList<BatteryHistory.Point>()) }
    var extra by remember { mutableStateOf(emptyMap<String,String>()) }
    var ranking by remember { mutableStateOf<DesktopBattery.Ranking?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        ranking=null
        launch { ranking=withContext(Dispatchers.IO) {
            runCatching { DesktopBattery.ranking() }.getOrDefault(DesktopBattery.Ranking(false,emptyList()))
        } }
        while(isActive) {
            val sample=withContext(Dispatchers.IO) { DesktopBattery.read() }
            reading=sample
            history=BatteryHistory.record(sample?.level ?: -1,sample?.plugged==true)
            if(sample!=null && System.getProperty("os.name").startsWith("Windows"))
                extra=withContext(Dispatchers.IO) { DesktopBattery.capacity() }
            delay(120000)
        }
    }
    BatteryContent(reading,history,extra,ranking,{refresh++},changed)
}

@Composable
internal fun BatteryContent(reading:DesktopBattery.Reading?,history:List<BatteryHistory.Point>,
    extra:Map<String,String>,ranking:DesktopBattery.Ranking?,reload:()->Unit,changed:()->Unit) {
    val colors=LocalPrismColors.current
    Column(Modifier.fillMaxWidth().background(colors.card,RoundedCornerShape(colors.cardRadius))
        .padding(colors.pagePadding),verticalArrangement=Arrangement.spacedBy(colors.gap)) {
        Text(reading?.let { ""+it.level+"% · "+if(it.plugged) "Plugged in" else "On battery" }
            ?: if(ranking!=null) "No battery reported by this computer" else "Checking battery…",color=colors.onSurface,style=MaterialTheme.typography.titleLarge)
        if(history.isNotEmpty()) {
            Row {
                Column(Modifier.height(150.dp),verticalArrangement=Arrangement.SpaceBetween) {
                    for(n in listOf(100,50,0)) Text("$n%",color=colors.muted,fontSize=12.sp)
                }
                val pluggedColor=Color(LocalPrismTheme.current.palette.accentAlt.toInt())
                Canvas(Modifier.weight(1f).padding(8.dp).height(134.dp)) {
                    val now=System.currentTimeMillis()
                    fun point(p:BatteryHistory.Point)=Offset(size.width*(1f-(now-p.time).toFloat()/BatteryHistory.DAY),
                        size.height*(1f-p.level/100f))
                    for(y in listOf(0f,size.height/2,size.height)) drawLine(colors.divider,Offset(0f,y),Offset(size.width,y))
                    history.forEachIndexed { i,p ->
                        val tint=if(p.plugged) pluggedColor else colors.accent
                        val last=history.getOrNull(i-1)
                        if(last!=null && p.time-last.time<=3600000) drawLine(tint,point(last),point(p),3.dp.toPx())
                        drawCircle(tint,2.dp.toPx(),point(p))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("24 hours ago",color=colors.muted)
                Text("Plugged in",color=Color(LocalPrismTheme.current.palette.accentAlt.toInt()))
                Text("Now",color=colors.muted)
            }
        }
        val list=ranking
        if(list==null) Text("Checking app usage…",color=colors.muted) else {
            Text(if(list.energy) "Windows energy estimates · share of top apps" else
                "Energy estimates unavailable · CPU time over two seconds",color=colors.muted)
            if(list.apps.isEmpty()) Text("No active apps measured",color=colors.onSurface)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                list.apps.forEach { app ->
                    val icon by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null,app.path) {
                        value=withContext(Dispatchers.IO) { appIcon(app.path) }
                    }
                    val name=File(app.path).name
                    Column(Modifier.width(120.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        icon?.let { Image(it,name,Modifier.size(36.dp)) } ?: Text(name.take(1),color=colors.accent,fontSize=24.sp)
                        Text(name,maxLines=1,color=colors.onSurface,fontSize=12.sp)
                        Text(if(list.energy) "%.1f%%".format(app.value*100/list.apps.sumOf { it.value }) else
                            ""+app.value.toLong()+" ms",color=colors.muted,fontSize=12.sp)
                    }
                }
            }
            OutlinedButton(onClick=reload) { Text("Refresh usage") }
        }
        if(reading!=null) (reading?.details.orEmpty()+extra).forEach { (key,value) ->
            Text("$key    $value",color=colors.onSurface)
        }
        SectionHeader("Save power")
        BatteryCheck("Let the display sleep normally",!PrismSettings.getStayAwake()) {
            PrismSettings.setStayAwake(!it)
            DesktopStayAwake.sync()
            changed()
        }
        BatteryCheck("Slow down Nora’s activity display",BatteryHistory.quietAnimations) { BatteryHistory.quietAnimations=it }
        BatteryCheck("Allow other devices to use this computer for AI jobs",PrismSettings.getComputeHostEnabled()) {
            PrismSettings.setComputeHostEnabled(it)
            changed()
        }
        BatteryCheck("Look for nearby devices less often when alone",BatteryHistory.quietDiscovery) { BatteryHistory.quietDiscovery=it }
        BatteryCheck("Send shared location updates five times less often",BatteryHistory.quietLocation) { BatteryHistory.quietLocation=it }
        BatteryChoice("Search index refresh",PrismSettings.getSearchCrawlIntervalHours(),listOf(0,2,6,12,24,48),"Manual only","hours") {
            PrismSettings.setSearchCrawlIntervalHours(it); changed()
        }
        Text("Fewer threads can reduce heat. Applies on the next model load or mining session.",color=colors.muted)
        BatteryChoice("Local AI",PrismSettings.getInferenceThreads(),listOf(0,1,2,4,6,8),"Automatic","threads") {
            PrismSettings.setInferenceThreads(it); com.prism.core.PrismCpu.applySettings(it); changed()
        }
        BatteryChoice("Mining",PrismSettings.getMiningThreads(),listOf(0,1,2,4,6,8),"Automatic","threads") {
            PrismSettings.setMiningThreads(it); changed()
        }
    }
}

@Composable
private fun BatteryCheck(label:String,initial:Boolean,apply:(Boolean)->Unit) {
    var selected by remember(initial) { mutableStateOf(initial) }
    Row(Modifier.clickable { selected=!selected; apply(selected) },verticalAlignment=Alignment.CenterVertically) {
        Checkbox(selected,null)
        Text(label,color=LocalPrismColors.current.onSurface,modifier=Modifier.padding(start=8.dp))
    }
}

@Composable
private fun BatteryChoice(label:String,initial:Int,values:List<Int>,zero:String,unit:String,apply:(Int)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    var value by remember(initial) { mutableIntStateOf(initial) }
    fun format(n:Int)=if(n==0) zero else "$n $unit"
    Box {
        OutlinedButton(onClick={expanded=true},shape=RoundedCornerShape(LocalPrismColors.current.fieldRadius)) { Text(label+" · "+format(value)+" ▾") }
        DropdownMenu(expanded,{expanded=false}) {
            (values+initial).distinct().sorted().forEach { n ->
                DropdownMenuItem(text={Text(format(n))},onClick={expanded=false;value=n;apply(n)})
            }
        }
    }
}
