package com.prism.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.prism.core.PrismPlatform
import com.prism.desktop.DesktopMods
import com.prism.launcher.PrismMods
import kotlinx.coroutines.*
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

@Composable
internal fun ModsSection(changed:()->Unit) {
    val colors=LocalPrismColors.current
    val shape=RoundedCornerShape(colors.cardRadius)
    var expanded by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf(emptyList<DesktopMods.Item>()) }
    var pending by remember { mutableStateOf<PrismMods.Entry?>(null) }
    var message by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    OutlinedButton(onClick={expanded=!expanded},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(colors.buttonRadius)) {
        Text(if(expanded) "Mods  −" else "Mods  ·  Manage installed mods  +",color=colors.onSurface)
    }
    if(!expanded) return
    LaunchedEffect(revision) {
        items=withContext(Dispatchers.IO) { DesktopMods.discover() }
        PrismMods.reconcile(items.map { it.entry },PrismPlatform.host)
    }
    Column(Modifier.fillMaxWidth().background(colors.surface,shape).padding(colors.pagePadding),
        verticalArrangement=Arrangement.spacedBy(colors.gap)) {
        SectionHeader("Installed mods")
        Row(horizontalArrangement=Arrangement.spacedBy(colors.gap)) {
            Button(onClick={
                val picker=JFileChooser().apply { fileFilter=FileNameExtensionFilter("Prism mod (*.jar)","jar") }
                if(picker.showOpenDialog(null)==JFileChooser.APPROVE_OPTION) {
                    scope.launch {
                        message=withContext(Dispatchers.IO) {
                            runCatching { DesktopMods.install(picker.selectedFile); "Installed. Enable the mod to use it." }
                                .getOrElse { it.message ?: "Installation failed" }
                        }
                        revision++
                    }
                }
            }) { Text("Install JAR") }
            OutlinedButton(onClick={revision++;message=""}) { Text("Refresh") }
        }
        if(message.isNotBlank()) Text(message,color=colors.muted)
        Text(DesktopMods.directory().absolutePath,color=colors.muted)
        if(items.isEmpty()) Text("No mods installed",color=colors.onSurface)
        items.forEach { item ->
            val entry=item.entry
            val enabled=PrismMods.enabled(entry)
            val duplicate=items.count { it.entry.id==entry.id }>1
            ModRow(item,enabled,duplicate) {
                if(enabled) { PrismMods.disable(entry); revision++; changed() } else pending=entry
            }
        }
        Text("Reopen affected pages after changing mods.",color=colors.muted)
    }
    pending?.let { entry ->
        AlertDialog(onDismissRequest={pending=null},containerColor=colors.surface,shape=shape,
            title={ Text("Enable "+entry.name+"?",color=colors.onSurface) },
            text={ Text(entry.id+"\n\nThis mod runs inside Prism and can access Prism’s data and permissions. Only enable code you trust.",color=colors.onSurface) },
            confirmButton={ Button(onClick={
                PrismMods.enable(entry,PrismPlatform.host)
                pending=null;revision++;changed()
            }) { Text("Enable") } },
            dismissButton={ TextButton(onClick={pending=null}) { Text("Cancel") } })
    }
}

@Composable
internal fun ModRow(item:DesktopMods.Item,enabled:Boolean,duplicate:Boolean,toggle:()->Unit) {
    val colors=LocalPrismColors.current
    val shape=RoundedCornerShape(colors.cardRadius)
    val entry=item.entry
    val border=if(enabled) Color(0xff219653) else Color(0xffdf4040)
    Row(Modifier.fillMaxWidth().background(colors.card,shape).border(2.dp,border,shape)
        .clickable(enabled=!duplicate,onClick=toggle).padding(colors.pagePadding),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(colors.gap)) {
        val symbol=when(item.icon) {
            "games" -> Icons.Filled.SportsEsports
            "silent" -> Icons.AutoMirrored.Filled.VolumeOff
            else -> Icons.Filled.Extension
        }
        Box(Modifier.size(44.dp).background(colors.accent.copy(alpha=0.14f),RoundedCornerShape(colors.fieldRadius)),
            contentAlignment=Alignment.Center) {
            Icon(symbol,null,Modifier.size(28.dp),tint=colors.accent)
        }
        Column(Modifier.weight(1f)) {
            Text(entry.name,color=colors.onSurface,style=MaterialTheme.typography.titleMedium)
            Text(entry.id,color=colors.muted)
            if(duplicate) Text("Duplicate ID. Keep only one copy.",color=colors.destructive)
            PrismMods.error(entry.id)?.let { Text(it,color=colors.destructive) }
        }
        Text(if(enabled) "Active" else "Inactive",color=colors.onSurface)
        Switch(enabled,null,enabled=!duplicate)
    }
}
