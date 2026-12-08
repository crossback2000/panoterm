package dev.panoterm.ui

import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.panoterm.App
import dev.panoterm.data.Snippet

/** Choose and order the keys of the bottom key row. */
@Composable
fun KeyBarEditorScreen(app: App, onBack: () -> Unit) {
    val v by app.settings.values.collectAsState()
    KeyBarEditorContent(v.keyBar, onSave = { list -> app.settings.update { it.copy(keyBar = list) } }, onBack = onBack)
}

private val RowHeight = 64.dp

/**
 * Key row editor: a live preview, the shown keys (drag the handle to reorder, uncheck to hide)
 * and the hidden keys by group (tap to add at the end).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyBarEditorContent(saved: List<String>, onSave: (List<String>) -> Unit, onBack: () -> Unit) {
    val byId = ALL_KEYS.associateBy { it.id }
    val enabled = saved.ifEmpty { DEFAULT_KEY_IDS }.distinct().filter { it in byId }
    var confirmDefaults by remember { mutableStateOf(false) }

    // Local order while dragging; written back once the drag ends.
    var order by remember(enabled) { mutableStateOf(enabled) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val rowPx = with(LocalDensity.current) { RowHeight.toPx() }
    val view = LocalView.current

    fun move(id: String, by: Int) {
        val i = order.indexOf(id); val j = i + by
        if (i < 0 || j !in order.indices) return
        order = order.toMutableList().apply { add(j, removeAt(i)) }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.keybar_edit_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = { TextButton(onClick = { confirmDefaults = true }) { Text(stringResource(R.string.defaults)) } },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState(), enabled = dragId == null)
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            // ---------------------------------------------------------------- preview
            Group(stringResource(R.string.keybar_preview), Icons.Rounded.Visibility) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))) {
                    KeyBar(keys = order.mapNotNull { byId[it] }, showTmux = false, ctrlOn = false, altOn = false) {}
                }
            }

            // ---------------------------------------------------------------- shown keys
            Group(stringResource(R.string.keybar_shown), Icons.Rounded.Keyboard, footer = stringResource(R.string.keybar_edit_desc)) {
                order.forEach { id ->
                    key(id) {
                        val dragging = dragId == id
                        val k = byId.getValue(id) // order holds known ids only
                        val up = stringResource(R.string.move_up)
                        val down = stringResource(R.string.move_down)
                        Row(
                            Modifier.fillMaxWidth().height(RowHeight)
                                .zIndex(if (dragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (dragging) dragOffset else 0f
                                    shadowElevation = if (dragging) 12f else 0f
                                    shape = RoundedCornerShape(12.dp)
                                    clip = dragging
                                }
                                .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHighest else androidx.compose.ui.graphics.Color.Transparent)
                                // Screen readers get move up/down instead of the drag.
                                .semantics {
                                    customActions = listOf(
                                        CustomAccessibilityAction(up) { move(id, -1); onSave(order); true },
                                        CustomAccessibilityAction(down) { move(id, 1); onSave(order); true },
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = true, enabled = order.size > 1,
                                onCheckedChange = { onSave(order - id) },
                                modifier = Modifier.padding(start = 4.dp),
                            )
                            KeyGlyph(k)
                            Spacer(Modifier.width(12.dp))
                            KeyHelp(KEY_HELP_RES[id]?.let { stringResource(it) }, Modifier.weight(1f))
                            Icon(
                                Icons.Rounded.DragHandle, contentDescription = null,
                                tint = if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(48.dp).padding(12.dp).pointerInput(id, enabled) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragId = id; dragOffset = 0f
                                            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.LONG_PRESS)
                                        },
                                        onDrag = { ch, d ->
                                            ch.consume()
                                            dragOffset += d.y
                                            // Past half a row: swap with the neighbour and keep the finger's place.
                                            val i = order.indexOf(id)
                                            if (dragOffset > rowPx / 2 && i < order.lastIndex) {
                                                move(id, 1); dragOffset -= rowPx
                                                view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
                                            } else if (dragOffset < -rowPx / 2 && i > 0) {
                                                move(id, -1); dragOffset += rowPx
                                                view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
                                            }
                                        },
                                        onDragEnd = { dragId = null; dragOffset = 0f; onSave(order) },
                                        onDragCancel = { dragId = null; dragOffset = 0f; onSave(order) },
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // ---------------------------------------------------------------- hidden keys, by group
            val hidden = byId.keys.filter { it !in order }
            if (hidden.isNotEmpty()) {
                Text(
                    stringResource(R.string.keybar_hidden), style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(start = 4.dp, top = 24.dp),
                )
                val grouped = KEY_GROUPS.flatMap { it.second }.toSet()
                KEY_GROUPS.forEach { (title, ids) ->
                    val keys = ids.filter { it in hidden } + if (title == R.string.keygroup_control) hidden.filter { it !in grouped } else emptyList()
                    if (keys.isNotEmpty()) {
                        Group(stringResource(title), null) {
                            keys.forEach { id ->
                                val k = byId.getValue(id)
                                Row(
                                    Modifier.fillMaxWidth().height(RowHeight)
                                        .toggleable(value = false, role = Role.Checkbox) { onSave(order + id) },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = false, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp, end = 12.dp))
                                    KeyGlyph(k)
                                    Spacer(Modifier.width(12.dp))
                                    KeyHelp(KEY_HELP_RES[id]?.let { stringResource(it) }, Modifier.weight(1f).padding(end = 16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDefaults) {
        AlertDialog(
            onDismissRequest = { confirmDefaults = false },
            title = { Text(stringResource(R.string.keybar_defaults_title)) },
            text = { Text(stringResource(R.string.keybar_defaults_text)) },
            confirmButton = { TextButton(onClick = { confirmDefaults = false; onSave(emptyList()) }) { Text(stringResource(R.string.keybar_defaults_ok)) } },
            dismissButton = { TextButton(onClick = { confirmDefaults = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The key as it looks on the key row: a small cap with its label or icon. */
@Composable
private fun KeyGlyph(k: BarKey) {
    Box(
        Modifier.widthIn(min = 52.dp).height(34.dp).clip(RoundedCornerShape(8.dp)).background(pano.key)
            .border(1.dp, pano.grid, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (k) {
            is BarKey.Palette -> Icon(Icons.Rounded.Bolt, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
            is BarKey.Pad -> Row {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
            }
            else -> Text(k.label, color = pano.fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
private fun KeyHelp(help: String?, modifier: Modifier = Modifier) {
    Text(
        help ?: "", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier,
    )
}

/** Add / remove / reorder command palette entries. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetsEditorScreen(app: App, onBack: () -> Unit) {
    val items by app.snippets.items.collectAsState()
    var editing by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.snippets_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = { TextButton(onClick = { editing = true }) { Text(stringResource(R.string.add)) } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(12.dp)) {
            item {
                Text(
                    stringResource(R.string.snippets_desc),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            itemsIndexed(items) { i, s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.label)
                        Text(s.text + if (s.submit) "  ⏎" else "", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                    TextButton(enabled = i > 0, onClick = { app.snippets.move(i, -1) }) { Text("▲") }
                    TextButton(enabled = i < items.size - 1, onClick = { app.snippets.move(i, 1) }) { Text("▼") }
                    TextButton(onClick = { app.snippets.remove(i) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    if (editing) {
        var label by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        var submit by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.snippet_add_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(label, { label = it }, label = { Text(stringResource(R.string.snippet_name)) }, singleLine = true)
                    OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.snippet_text)) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.snippet_submit), Modifier.weight(1f))
                        Switch(checked = submit, onCheckedChange = { submit = it })
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = {
                    app.snippets.add(Snippet(label.ifBlank { text.lines().first().take(30) }, text, submit))
                    editing = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
