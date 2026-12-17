package com.prism.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import com.prism.launcher.sam.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Composable
internal fun SamBrainPanel(settings:Boolean=false) {
    var cfg by remember { mutableStateOf(SamBrain.config) }
    var menu by remember { mutableStateOf(false) }
    var memories by remember { mutableStateOf(false) }
    fun save(c:BrainConfig) { SamBrain.config=c;cfg=c }
    val local=SamBrain.local
    val enabled=cfg.enabled
    val c=LocalPrismColors.current
    val name=if(cfg.mode==BrainMode.NONE) "SNN or LoRA" else cfg.name
    @Composable fun option(title:String,checked:Boolean,onChange:(Boolean)->Unit) {
        HorizontalDivider(color=c.divider)
        Row(Modifier.fillMaxWidth().clickable(enabled=enabled) { onChange(!checked) }
            .padding(start=16.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),fontSize=14.sp,color=if(enabled) c.onSurface else c.faint)
            Checkbox(checked,onChange,enabled=enabled,colors=CheckboxDefaults.colors(
                checkedColor=c.accent,uncheckedColor=c.muted,disabledUncheckedColor=c.faint,disabledCheckedColor=c.faint))
        }
    }
    Card {
        Box(Modifier.fillMaxWidth().alpha(if(local) 1f else .45f)) {
            Row(Modifier.fillMaxWidth().clickable(enabled=local) { menu=true }
                .padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Filled.Tune,null,Modifier.size(18.dp),tint=c.accent)
                Spacer(Modifier.width(12.dp))
                Text("Brain on top",Modifier.weight(1f),color=c.onSurface,fontSize=14.sp)
                Text(cfg.mode.label+" ▾",Modifier.weight(1.3f),color=c.muted,fontSize=12.sp,
                    textAlign=androidx.compose.ui.text.style.TextAlign.End)
            }
            DropdownMenu(menu && local,{menu=false},containerColor=c.card,shape=RoundedCornerShape(c.cardRadius)) {
                for(mode in listOf(BrainMode.SNN,BrainMode.LORA,BrainMode.NONE))
                    DropdownMenuItem(text={Text(mode.label,color=if(mode==cfg.mode)c.accent else c.onSurface)},
                        trailingIcon={if(mode==cfg.mode) Text("✓",color=c.accent)},
                        onClick={save(cfg.copy(mode=mode));menu=false})
            }
        }
        option("Use same parameter count for $name as local model",cfg.scaled) { save(cfg.copy(scaled=it)) }
        if(cfg.scaled) Text("Uses full embedding width and sparse storage. Only learned factors occupy space.",
            Modifier.padding(horizontal=16.dp,vertical=6.dp),color=c.muted,fontSize=12.sp)
        option("Sandwich local model between $name",cfg.sandwich) { save(cfg.copy(sandwich=it)) }
        HorizontalDivider(color=c.divider)
        Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)) {
            Text("Consolidation target · "+cfg.target+"%",fontSize=14.sp,color=if(enabled)c.onSurface else c.faint)
            Slider(cfg.target.toFloat(),{save(cfg.copy(target=(it/5).roundToInt()*5))},
                enabled=enabled,valueRange=0f..100f,steps=19,
                colors=SliderDefaults.colors(thumbColor=c.accent,activeTrackColor=c.accent,inactiveTrackColor=c.divider))
            if(enabled) Text("Local GGUF only. Sam saves prompts and replies on this device. Confidence does not verify facts.",
                color=c.muted,fontSize=12.sp)
        }
        if(settings && enabled) {
            HorizontalDivider(color=c.divider)
            SamRow(Icons.Filled.History,"Memories","",onClick={memories=true})
        }
    }
    if(memories && enabled) BrainMemories { memories=false }
}

@Composable
private fun BrainMemories(close:()->Unit) {
    val c=LocalPrismColors.current
    val store=remember { SamBrain.store() }
    var rows by remember { mutableStateOf<List<BrainMemory>>(emptyList()) }
    var selected by remember { mutableStateOf<BrainMemory?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    fun update(action:()->Unit) {
        busy=true
        scope.launch {
            try {
                rows=withContext(Dispatchers.IO) { action();store.list().asReversed() }
                selected=null;error=""
            } catch(e:Exception) { error=e.message ?: "Memory unavailable" }
            finally { busy=false }
        }
    }
    LaunchedEffect(Unit) { update {} }
    Window(onCloseRequest=close,title="Sam · Memories") {
        PrismTheme {
        Column(Modifier.fillMaxSize().background(c.background).padding(c.pagePadding)) {
            Text("Memories",style=MaterialTheme.typography.headlineMedium,color=c.onSurface)
            if(error.isNotEmpty()) Text(error,color=c.destructive)
            if(rows.isEmpty()) Text(if(busy) "Loading…" else "No saved replies for this model.",color=c.muted)
            Spacer(Modifier.height(c.gap))
            Card {
            LazyColumn {
                items(rows,key={it.id}) { r ->
                    Text(r.answer,Modifier.fillMaxWidth().clickable { selected=r }.padding(16.dp),color=c.onSurface)
                    HorizontalDivider(color=c.divider)
                }
            }
        }
        }
        selected?.let { r ->
            var edit by remember(r.id) { mutableStateOf(false) }
            var prompt by remember(r.id) { mutableStateOf(r.prompt) }
            var answer by remember(r.id) { mutableStateOf(r.answer) }
            AlertDialog(containerColor=c.card,shape=RoundedCornerShape(c.cardRadius),onDismissRequest={selected=null},title={Text("Memory")},text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if(edit) {
                        OutlinedTextField(prompt,{prompt=it},label={Text("Prompt")})
                        OutlinedTextField(answer,{answer=it},label={Text("Response")})
                    } else {
                        Text("Prompt",color=c.muted,fontSize=12.sp)
                        Text(prompt,color=c.onSurface)
                        Spacer(Modifier.height(12.dp))
                        Text("Response",color=c.muted,fontSize=12.sp)
                        Text(answer,color=c.onSurface)
                    }
                    Text(error)
                }
            },confirmButton={
                Row(Modifier.fillMaxWidth()) {
                    if(!edit) TextButton({edit=true}) {Text("Edit")}
                    else TextButton({update { check(store.change(r.id,prompt,answer)) }},
                        enabled=!busy && prompt.isNotBlank() && answer.isNotBlank()) { Text("Save") }
                    Spacer(Modifier.weight(1f))
                    TextButton({update {check(store.change(r.id,delete=true))}},enabled=!busy) { Text("Delete",color=c.destructive) }
                    TextButton({selected=null}) { Text("Close") }
                }
            })
        }
        }
    }
}
