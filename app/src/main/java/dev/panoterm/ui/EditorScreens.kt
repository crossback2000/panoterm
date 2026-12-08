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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import dev.panoterm.term.TermSession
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

    // The order as it is while a row is dragged, for the preview.
    var order by remember(enabled) { mutableStateOf(enabled) }
    var dragging by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EditorTopBar(stringResource(R.string.keybar_edit_title), stringResource(R.string.defaults), { confirmDefaults = true }, onBack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState(), enabled = !dragging)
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
                ReorderList(
                    items = enabled, keyOf = { it }, onCommit = onSave, onOrder = { order = it }, onDragging = { dragging = it },
                ) { id ->
                    Checkbox(
                        checked = true, enabled = enabled.size > 1,
                        onCheckedChange = { onSave(enabled - id) },
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    KeyGlyph(byId.getValue(id)) // enabled holds known ids only
                    Spacer(Modifier.width(12.dp))
                    KeyHelp(KEY_HELP_RES[id]?.let { stringResource(it) }, Modifier.weight(1f))
                }
            }

            // ---------------------------------------------------------------- hidden keys, by group
            val hidden = byId.keys.filter { it !in enabled }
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
                                AddRow(onAdd = { onSave(enabled + id) }) {
                                    KeyGlyph(byId.getValue(id))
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
        DefaultsDialog(
            stringResource(R.string.keybar_defaults_title), stringResource(R.string.keybar_defaults_text),
            onConfirm = { onSave(emptyList()) }, onDismiss = { confirmDefaults = false },
        )
    }
}

/**
 * Rows reordered by dragging their ≡ handle; screen readers get "move up / down" actions instead.
 * [onOrder] follows every swap while dragging (for a live preview); [onCommit] gets the new order
 * once, when the finger lifts. [row] fills the row before the handle.
 */
@Composable
internal fun <T> ReorderList(
    items: List<T>,
    keyOf: (T) -> Any,
    onCommit: (List<T>) -> Unit,
    onOrder: (List<T>) -> Unit = {},
    onDragging: (Boolean) -> Unit = {},
    rowHeight: Dp = RowHeight,
    row: @Composable RowScope.(T) -> Unit,
) {
    var order by remember(items) { mutableStateOf(items) }
    var dragKey by remember { mutableStateOf<Any?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var moved by remember { mutableStateOf(false) }
    // The gesture handlers outlive recompositions: they read the newest callbacks through these.
    val commit by rememberUpdatedState(onCommit)
    val follow by rememberUpdatedState(onOrder)
    val dragging by rememberUpdatedState(onDragging)
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    val view = LocalView.current
    val up = stringResource(R.string.move_up)
    val down = stringResource(R.string.move_down)

    fun move(k: Any, by: Int): Boolean {
        val i = order.indexOfFirst { keyOf(it) == k }; val j = i + by
        if (i < 0 || j !in order.indices) return false
        order = order.toMutableList().apply { add(j, removeAt(i)) }
        follow(order)
        return true
    }
    fun tick() = view.performHapticFeedback(
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK,
    )
    fun end() {
        dragKey = null; dragOffset = 0f; dragging(false)
        if (moved) { moved = false; commit(order) }
    }

    order.forEach { item ->
        val k = keyOf(item)
        key(k) {
            val isDragged = dragKey == k
            Row(
                Modifier.fillMaxWidth().height(rowHeight)
                    .zIndex(if (isDragged) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (isDragged) dragOffset else 0f
                        shadowElevation = if (isDragged) 12f else 0f
                        shape = RoundedCornerShape(12.dp)
                        clip = isDragged
                    }
                    .background(if (isDragged) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
                    .semantics(mergeDescendants = true) {
                        customActions = listOf(
                            CustomAccessibilityAction(up) { if (move(k, -1)) commit(order); true },
                            CustomAccessibilityAction(down) { if (move(k, 1)) commit(order); true },
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row(item)
                Icon(
                    Icons.Rounded.DragHandle, contentDescription = null,
                    tint = if (isDragged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp).padding(12.dp).pointerInput(k) {
                        detectDragGestures(
                            onDragStart = {
                                dragKey = k; dragOffset = 0f; moved = false; dragging(true)
                                view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.DRAG_START else HapticFeedbackConstants.LONG_PRESS)
                            },
                            onDrag = { ch, d ->
                                ch.consume()
                                dragOffset += d.y
                                // Past half a row: swap with the neighbour and keep the finger's place.
                                if (dragOffset > rowPx / 2 && move(k, 1)) { dragOffset -= rowPx; moved = true; tick() }
                                else if (dragOffset < -rowPx / 2 && move(k, -1)) { dragOffset += rowPx; moved = true; tick() }
                            },
                            onDragEnd = { end() },
                            onDragCancel = { end() },
                        )
                    },
                )
            }
        }
    }
}

/** A small cap like the keys of the key row, holding a label or an icon. */
@Composable
private fun Glyph(content: @Composable () -> Unit) {
    Box(
        Modifier.widthIn(min = 52.dp).height(34.dp).clip(RoundedCornerShape(8.dp)).background(pano.key)
            .border(1.dp, pano.grid, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** The key as it looks on the key row. */
@Composable
private fun KeyGlyph(k: BarKey) = Glyph {
    when (k) {
        is BarKey.Palette -> Icon(Icons.Rounded.Bolt, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
        is BarKey.Pad -> Row {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = pano.accent, modifier = Modifier.size(18.dp))
        }
        else -> Text(k.label, color = pano.fg, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun KeyHelp(help: String?, modifier: Modifier = Modifier) {
    Text(
        help ?: "", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier,
    )
}

/** A row that is not shown yet: tap anywhere to add it. Same look in every editor. */
@Composable
private fun AddRow(onAdd: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(RowHeight).toggleable(value = false, role = Role.Checkbox) { onAdd() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = false, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp, end = 12.dp))
        content()
    }
}

/** Shared top bar of the editors: back, title and one text action on the right. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorTopBar(title: String, action: String, onAction: () -> Unit, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = { BackButton(onBack) },
        actions = { TextButton(onClick = onAction) { Text(action) } },
        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

/** "Back to the defaults?" — asked before an editor throws the user's choice away. */
@Composable
private fun DefaultsDialog(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(stringResource(R.string.keybar_defaults_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ==================================================================================== top bar icons

/** Choose and order the terminal's top bar icons. Whatever isn't shown stays in the ⋮ menu. */
@Composable
fun TopBarEditorScreen(app: App, onBack: () -> Unit) {
    val v by app.settings.values.collectAsState()
    TopBarEditorContent(v.topBar, onSave = { list -> app.settings.update { it.copy(topBar = list) } }, onBack = onBack)
}

/** Top bar editor: a live preview, the shown icons (drag to reorder, uncheck to move to ⋮) and the rest. */
@Composable
fun TopBarEditorContent(saved: List<String>, onSave: (List<String>) -> Unit, onBack: () -> Unit) {
    val all = ALL_TOP_ACTIONS
    val byId = all.associateBy { it.id }
    val enabled = topActionsFor(saved).map { it.id }
    var order by remember(enabled) { mutableStateOf(enabled) }
    var dragging by remember { mutableStateOf(false) }
    var confirmDefaults by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EditorTopBar(stringResource(R.string.topbar_edit), stringResource(R.string.defaults), { confirmDefaults = true }, onBack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState(), enabled = !dragging)
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            Group(stringResource(R.string.keybar_preview), Icons.Rounded.Visibility) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))) {
                    TerminalTopBar(
                        title = "my-server", subtitle = "user@my-server", state = TermSession.State.CONNECTED,
                        hangulOn = false, switchable = false, pinned = order.mapNotNull { byId[it] }, tmuxShown = false,
                        onBack = {}, onTitle = {}, onAction = {}, onMore = {},
                    )
                }
            }

            Group(stringResource(R.string.topbar_shown), Icons.Rounded.PushPin, footer = stringResource(R.string.topbar_edit_desc)) {
                ReorderList(enabled, keyOf = { it }, onCommit = onSave, onOrder = { order = it }, onDragging = { dragging = it }) { id ->
                    // Saving an empty list would mean "defaults": keep at least one icon.
                    Checkbox(
                        checked = true, enabled = enabled.size > 1,
                        onCheckedChange = { onSave(enabled - id) },
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    TopGlyph(byId.getValue(id))
                    Spacer(Modifier.width(12.dp))
                    KeyHelp(byId.getValue(id).label, Modifier.weight(1f))
                }
            }

            val hidden = all.filter { it.id !in enabled }
            if (hidden.isNotEmpty()) {
                Group(stringResource(R.string.topbar_menu_only), Icons.Rounded.MoreVert) {
                    hidden.forEach { a ->
                        AddRow(onAdd = { onSave(enabled + a.id) }) {
                            TopGlyph(a)
                            Spacer(Modifier.width(12.dp))
                            KeyHelp(a.label, Modifier.weight(1f).padding(end = 16.dp))
                        }
                    }
                }
            }
        }
    }

    if (confirmDefaults) {
        DefaultsDialog(
            stringResource(R.string.topbar_defaults_title), stringResource(R.string.topbar_defaults_text),
            onConfirm = { onSave(emptyList()) }, onDismiss = { confirmDefaults = false },
        )
    }
}

@Composable
private fun TopGlyph(a: TopAction) = Glyph {
    Icon(a.icon, contentDescription = null, tint = pano.fg, modifier = Modifier.size(20.dp))
}

// ==================================================================================== commands

/** Add, edit, remove and reorder the command palette's entries. */
@Composable
fun SnippetsEditorScreen(app: App, onBack: () -> Unit) {
    val items by app.snippets.items.collectAsState()
    SnippetsEditorContent(items, onSet = app.snippets::set, onBack = onBack)
}

/** Command editor: one card of commands (tap to edit, drag the handle to reorder) and "+ Add". */
@Composable
fun SnippetsEditorContent(items: List<Snippet>, onSet: (List<Snippet>) -> Unit, onBack: () -> Unit) {
    // The command being edited: its index, -1 for a new one.
    var editing by remember { mutableStateOf<Int?>(null) }
    var dragging by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { EditorTopBar(stringResource(R.string.snippets_title), stringResource(R.string.add), { editing = -1 }, onBack) },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState(), enabled = !dragging)
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            Group(stringResource(R.string.snippets_list), Icons.Rounded.Bolt, footer = stringResource(R.string.snippets_desc)) {
                if (items.isEmpty()) {
                    Text(
                        stringResource(R.string.snippets_empty), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
                    )
                }
                // Keyed by position: two commands may be equal.
                ReorderList(
                    items.indices.toList(), keyOf = { it },
                    onCommit = { idx -> onSet(idx.map { items[it] }) }, onDragging = { dragging = it },
                ) { i ->
                    val s = items[i]
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clickable { editing = i }.padding(start = 16.dp, end = 8.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(s.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                s.text.lineSequence().first(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                            )
                            if (s.submit) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.KeyboardReturn, contentDescription = stringResource(R.string.snippet_submit),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp).size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { i ->
        SnippetDialog(
            initial = items.getOrNull(i),
            onDismiss = { editing = null },
            onSave = { s -> onSet(if (i in items.indices) items.toMutableList().also { it[i] = s } else items + s); editing = null },
            onDelete = if (i in items.indices) ({ onSet(items.filterIndexed { j, _ -> j != i }); editing = null }) else null,
        )
    }
}

/** Add ([initial] null) or edit one command. Editing also offers deleting it. */
@Composable
private fun SnippetDialog(initial: Snippet?, onDismiss: () -> Unit, onSave: (Snippet) -> Unit, onDelete: (() -> Unit)?) {
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var text by remember { mutableStateOf(initial?.text ?: "") }
    var submit by remember { mutableStateOf(initial?.submit ?: true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.snippet_add_title else R.string.snippet_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it }, label = { Text(stringResource(R.string.snippet_name)) }, singleLine = true)
                OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.snippet_text)) })
                Row(
                    Modifier.fillMaxWidth().toggleable(value = submit, role = Role.Switch) { submit = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.snippet_submit), Modifier.weight(1f))
                    Switch(checked = submit, onCheckedChange = null)
                }
                if (onDelete != null) {
                    TextButton(
                        onClick = onDelete,
                        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.snippet_delete))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                onSave(Snippet(label.ifBlank { text.lines().first().take(30) }, text, submit))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
