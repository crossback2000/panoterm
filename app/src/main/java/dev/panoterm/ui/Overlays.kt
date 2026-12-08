package dev.panoterm.ui

import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.panoterm.term.ApprovalPrompt
import dev.panoterm.term.PortForward
import dev.panoterm.term.TermSession
import androidx.core.net.toUri

private val Bg @Composable @ReadOnlyComposable get() = pano.bg
private val Panel @Composable @ReadOnlyComposable get() = pano.panel

/** D2Coding loaded from the app's assets (same font as the terminal). */
@Composable
fun d2Coding(): FontFamily {
    val ctx = LocalContext.current
    return remember {
        runCatching {
            FontFamily(
                Font("fonts/D2Coding-Regular.ttf", ctx.assets, FontWeight.Normal),
                Font("fonts/D2Coding-Bold.ttf", ctx.assets, FontWeight.Bold),
            )
        }.getOrDefault(FontFamily.Monospace)
    }
}

// ------------------------------------------------------------------ approval bar

@Composable
fun ApprovalBar(prompt: ApprovalPrompt, onChoose: (String) -> Unit, onEsc: () -> Unit, onNext: () -> Unit) {
    val choice = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = pano.primarySoft, contentColor = pano.onPrimarySoft)
    // The first choice (Claude's "Yes") is the filled primary; a refusal ("No, …") is neutral, so
    // the two never look alike at a glance.
    val first = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = pano.primary, contentColor = pano.onPrimary)
    // Light: the bar itself is white like the keys, so a refusal takes the panel grey to keep its shape.
    val refuse = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = if (pano.dark) pano.key else pano.panel, contentColor = pano.fg)
    val pad = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp)
    // A decision has a feel: a firm tick for going ahead, the reject pattern for no/Esc.
    val view = androidx.compose.ui.platform.LocalView.current
    fun buzz(ok: Boolean) = view.performHapticFeedback(
        if (ok) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.REJECT,
    )
    Column(Modifier.fillMaxWidth().background(pano.attention)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(Brand.Waiting))
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(Brand.Waiting)
                Spacer(Modifier.width(8.dp))
                Text(
                    prompt.question, color = pano.fg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                prompt.options.forEachIndexed { i, (n, label) ->
                    val colors = when {
                        prompt.multi -> choice
                        isRefusal(label) -> refuse
                        i == 0 -> first
                        else -> choice
                    }
                    Button(onClick = { buzz(prompt.multi || !isRefusal(label)); onChoose(n) }, colors = colors, contentPadding = pad, modifier = Modifier.height(40.dp)) {
                        Text("$n. ${label.take(28)}", maxLines = 1)
                    }
                }
                // Checkbox menu: numbers toggle; → goes on to Claude's "Submit answers" step.
                if (prompt.multi) {
                    Button(onClick = { buzz(true); onNext() }, contentPadding = pad, modifier = Modifier.height(40.dp)) { Text(stringResource(R.string.approval_next)) }
                }
                OutlinedButton(
                    onClick = { buzz(false); onEsc() }, contentPadding = pad, modifier = Modifier.height(40.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, pano.grid),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = pano.fgMuted),
                ) { Text("Esc") }
            }
        }
    }
}

// ------------------------------------------------------------------ port forwards

@Composable
fun PortsDialog(session: TermSession, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val forwards by session.forwards.collectAsState()
    var port by remember { mutableStateOf("3000") }
    var host by remember { mutableStateOf("localhost") }
    var busy by remember { mutableStateOf(false) }

    fun open(f: PortForward) = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, "http://127.0.0.1:${f.localPort}/".toUri()))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ports_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.ports_desc),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(host, { host = it }, label = { Text(stringResource(R.string.ports_host)) }, singleLine = true, modifier = Modifier.weight(1.4f))
                    OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.port)) }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Button(
                    enabled = !busy && (port.toIntOrNull() ?: 0) in 1..65535,
                    onClick = {
                        busy = true
                        session.forward(host.ifBlank { "localhost" }, port.toInt()) { r ->
                            busy = false
                            r.onSuccess { open(it) }
                                .onFailure { Toast.makeText(ctx, res.getString(R.string.failed_with, it.message ?: it.toString()), Toast.LENGTH_LONG).show() }
                        }
                    },
                ) { Text(stringResource(R.string.ports_connect_open)) }
                forwards.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${f.remoteHost}:${f.remotePort} → 127.0.0.1:${f.localPort}", Modifier.weight(1f), fontSize = 13.sp)
                        TextButton(onClick = { open(f) }) { Text(stringResource(R.string.open)) }
                        TextButton(onClick = { session.stopForward(f) }) { Text(stringResource(R.string.stop)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

// ------------------------------------------------------------------ command palette

@Composable
fun CommandPalette(items: List<dev.panoterm.data.Snippet>, onDismiss: () -> Unit, onPick: (dev.panoterm.data.Snippet) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = items.filter { q.isBlank() || it.label.contains(q, true) || it.text.contains(q, true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.palette_title)) },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, placeholder = { Text(stringResource(R.string.search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    shown.forEach { s ->
                        Column(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(vertical = 8.dp)) {
                            Text(s.label, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp)
                            if (s.text != s.label || !s.submit) {
                                Text(
                                    s.text.replace('\n', ' ') + if (s.submit) "" else stringResource(R.string.palette_no_enter),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (shown.isEmpty()) Text(stringResource(R.string.palette_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
fun Spacer8() = Spacer(Modifier.height(8.dp))

/** "No", "No, and tell Claude…", "아니요": a choice that declines. */
internal fun isRefusal(label: String): Boolean {
    val t = label.trim().lowercase()
    return t == "no" || t.startsWith("no,") || t.startsWith("no ") || t.startsWith("아니") || t.startsWith("거절")
}
