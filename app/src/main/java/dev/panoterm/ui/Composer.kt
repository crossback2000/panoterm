package dev.panoterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.panoterm.R
import dev.panoterm.data.Drafts

/**
 * Write a long prompt in a normal text box (move the cursor, fix a word, several lines), then
 * send it as one paste. The unsent text stays as the host's draft; sent prompts go to the history.
 * [onSend]: text and whether to press Enter after it.
 */
@Composable
fun ComposerDialog(drafts: Drafts, hostId: String, onDismiss: () -> Unit, onSend: (String, Boolean) -> Unit) {
    var value by remember {
        val d = drafts.draft(hostId)
        mutableStateOf(TextFieldValue(d, TextRange(d.length)))
    }
    var history by remember { mutableStateOf(drafts.history()) }
    var showHistory by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun set(text: String) {
        value = TextFieldValue(text, TextRange(text.length))
        drafts.saveDraft(hostId, text)
    }

    fun send(enter: Boolean) {
        val t = value.text.trimEnd()
        if (t.isBlank()) return
        drafts.addHistory(t)
        drafts.saveDraft(hostId, "")
        onSend(t, enter)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        title = { Text(stringResource(R.string.composer_title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it; drafts.saveDraft(hostId, it.text) },
                    placeholder = { Text(stringResource(R.string.composer_hint)) },
                    minLines = 6,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                        // Hardware keyboard: Ctrl+Enter sends (Enter alone is a new line).
                        if (e.type == KeyEventType.KeyDown && e.isCtrlPressed && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                            send(true); true
                        } else false
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = history.isNotEmpty(), onClick = { showHistory = !showHistory }) {
                        Text(stringResource(if (showHistory) R.string.composer_history_hide else R.string.composer_history))
                    }
                    TextButton(enabled = value.text.isNotEmpty(), onClick = { set("") }) {
                        Text(stringResource(R.string.composer_clear))
                    }
                }
                if (showHistory) {
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        history.forEach { h ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    h.replace('\n', ' '),
                                    color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).clickable { set(h); showHistory = false }.padding(vertical = 8.dp),
                                )
                                TextButton(onClick = { drafts.removeHistory(h); history = drafts.history() }) { Text("✕") }
                            }
                            HorizontalDivider()
                        }
                    }
                } else {
                    Text(stringResource(R.string.composer_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            Button(enabled = value.text.isNotBlank(), onClick = { send(true) }) { Text(stringResource(R.string.composer_send)) }
        },
        dismissButton = {
            TextButton(enabled = value.text.isNotBlank(), onClick = { send(false) }) { Text(stringResource(R.string.composer_insert)) }
        },
    )
}
