package com.prism.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.launcher.stereo.Stereoscopy
import com.prism.launcher.stereo.StereoscopyStore

/**
 * The controller map, on a desktop.
 *
 * The same twelve controls and the same catalogue the headset shows, over the same store: a map
 * edited here is already in effect on the phone and in the headset, because [StereoscopyStore] is the
 * only thing any of them reads. The custom actions are written here too — a desktop keyboard and a
 * window that can hold fifty lines is a better place to write code than a virtual keyboard in a
 * headset, and an action written here is usable by a headset that binds it.
 */
@Composable
fun ControllerMapDialog(onDismiss: () -> Unit) {
    val colors = LocalPrismColors.current
    // Bumped after every edit so the rows re-read the store instead of caching one snapshot.
    var revision by remember { mutableStateOf(0) }
    var picking by remember { mutableStateOf<Stereoscopy.ControllerInput?>(null) }
    var editing by remember { mutableStateOf<Stereoscopy.CustomAction?>(null) }
    val repaint: () -> Unit = { revision += 1 }
    val map = remember(revision) { StereoscopyStore.map() }
    val customs = remember(revision) { StereoscopyStore.actions() }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Controller mapping") },
        text = {
            Column(Modifier.width(520.dp).heightIn(max = 560.dp)) {
                Text(
                    "What a headset control does to the device in a stereoscopic wireless display. " +
                        "In landscape the left stick drives the left half of that screen and the " +
                        "right stick the right half; in portrait both sticks scroll.",
                    fontSize = 12.sp,
                    color = colors.faint,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 330.dp)) {
                    items(Stereoscopy.ControllerInput.entries) { input ->
                        val binding = map.binding(input)
                        val label = when (val ref = binding.action) {
                            is Stereoscopy.ActionRef.None -> "Nothing"
                            is Stereoscopy.ActionRef.Prebuilt ->
                                Stereoscopy.action(ref.id)?.label ?: ref.id
                            is Stereoscopy.ActionRef.Custom ->
                                customs.firstOrNull { it.id == ref.id }?.name ?: "Custom action"
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(input.label, fontSize = 13.sp, color = colors.onSurface)
                                Text(label, fontSize = 11.sp, color = colors.faint)
                            }
                            TextButton(onClick = { picking = input }) { Text("Change") }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val action = Stereoscopy.newCustomAction(
                            "custom_" + System.currentTimeMillis().toString(36),
                            "New action",
                            Stereoscopy.Language.PYTHON,
                        )
                        StereoscopyStore.upsert(action)
                        editing = action
                        repaint()
                    }) { Text("New custom action", fontSize = 12.sp) }
                    TextButton(onClick = {
                        StereoscopyStore.reset()
                        repaint()
                    }) { Text("Reset defaults", fontSize = 12.sp) }
                }
                if (customs.isNotEmpty()) {
                    Text("Custom actions", fontSize = 11.sp, color = colors.faint)
                    for (action in customs) {
                        Text(
                            action.name + "  (" + action.language.label + ")",
                            fontSize = 12.sp,
                            color = colors.accent,
                            modifier = Modifier.padding(vertical = 2.dp).clickableRow { editing = action },
                        )
                    }
                }
                Text(
                    "A custom action's code is only sent to a device this one has paired with. " +
                        "Anywhere else the controller sends the prebuilt action chosen as its fallback.",
                    fontSize = 11.sp,
                    color = colors.faint,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
    )

    picking?.let { input ->
        ActionPicker(
            title = "What does ${input.label} do?",
            colors = colors,
            customs = customs,
            onDismiss = { picking = null },
            onPick = { ref ->
                StereoscopyStore.save(map.with(input, ref))
                picking = null
                repaint()
            },
        )
    }

    editing?.let { action ->
        CustomActionEditor(
            initial = action,
            colors = colors,
            onDismiss = { editing = null },
            onSave = { saved ->
                StereoscopyStore.upsert(saved)
                editing = null
                repaint()
            },
            onDelete = {
                StereoscopyStore.remove(action.id)
                editing = null
                repaint()
            },
        )
    }
}

/** The action catalogue, searchable, with the custom actions at the end. */
@Composable
private fun ActionPicker(
    title: String,
    colors: PrismColors,
    customs: List<Stereoscopy.CustomAction>,
    onDismiss: () -> Unit,
    onPick: (Stereoscopy.ActionRef) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val matches = remember(query) {
        Stereoscopy.ACTIONS.filter { query.isBlank() || it.label.contains(query, true) || it.group.contains(query, true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text(title) },
        text = {
            Column(Modifier.width(460.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("Search " + Stereoscopy.ACTIONS.size + " actions") },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    item {
                        Text(
                            "Nothing",
                            fontSize = 13.sp,
                            color = colors.onSurface,
                            modifier = Modifier.padding(vertical = 7.dp).clickableRow {
                                onPick(Stereoscopy.ActionRef.None)
                            },
                        )
                    }
                    items(matches) { action ->
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp).clickableRow {
                                onPick(Stereoscopy.ActionRef.Prebuilt(action.id))
                            },
                        ) {
                            Text(action.label, fontSize = 13.sp, color = colors.onSurface)
                            Text(action.group, fontSize = 11.sp, color = colors.faint)
                        }
                    }
                    if (customs.isNotEmpty()) {
                        item { Text("CUSTOM", fontSize = 10.sp, color = colors.faint) }
                        items(customs) { action ->
                            Text(
                                action.name + "  ·  " + action.language.label,
                                fontSize = 13.sp,
                                color = colors.accent,
                                modifier = Modifier.padding(vertical = 6.dp).clickableRow {
                                    onPick(Stereoscopy.ActionRef.Custom(action.id))
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

/** The editor: a name, a language, the code, and the fallback an unpaired device gets instead. */
@Composable
private fun CustomActionEditor(
    initial: Stereoscopy.CustomAction,
    colors: PrismColors,
    onDismiss: () -> Unit,
    onSave: (Stereoscopy.CustomAction) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var language by remember { mutableStateOf(initial.language) }
    var source by remember { mutableStateOf(initial.source) }
    var fallback by remember { mutableStateOf(initial.fallback) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onSave(initial.copy(name = name, language = language, source = source, fallback = fallback))
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text("Delete", color = Color(0xFFFF8A8A)) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        title = { Text("Custom action") },
        text = {
            Column(Modifier.width(520.dp).heightIn(max = 560.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                // The language choice is a dropdown-shaped control in the headset; here two radios in
                // a row say the same thing with fewer clicks.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = language == Stereoscopy.Language.PYTHON,
                        onClick = { language = Stereoscopy.Language.PYTHON },
                    )
                    Text("Python", fontSize = 13.sp, color = colors.onSurface)
                    Spacer(Modifier.width(12.dp))
                    RadioButton(
                        selected = language == Stereoscopy.Language.KOTLIN,
                        onClick = { language = Stereoscopy.Language.KOTLIN },
                    )
                    Text("Kotlin", fontSize = 13.sp, color = colors.onSurface)
                }
                Text(
                    if (language == Stereoscopy.Language.PYTHON) {
                        "Runs on the controlled device's shipped Python interpreter: scroll(…), " +
                            "tap(x, y), key(\"BACK\"), media(\"PLAY_PAUSE\"), toast(…), sleep(ms)."
                    } else {
                        "Kotlin runs as one helper call per line — scroll(-40), tap(0.5, 0.5), " +
                            "key(\"BACK\"), media(\"PLAY_PAUSE\"), toast(\"hi\"), sleep(200). " +
                            "There is no Kotlin compiler on the device that runs it."
                    },
                    fontSize = 11.sp,
                    color = colors.faint,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                OutlinedTextField(
                    value = source,
                    onValueChange = { source = it },
                    label = { Text("Code — runs on the device you are controlling") },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
                OutlinedTextField(
                    value = fallback,
                    onValueChange = { fallback = it },
                    singleLine = true,
                    label = { Text("Fallback prebuilt action id") },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Text(
                    "Fallback is what an unpaired device receives instead: " +
                        (Stereoscopy.action(fallback)?.label ?: "not a known action id"),
                    fontSize = 11.sp,
                    color = colors.faint,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
    )
}
