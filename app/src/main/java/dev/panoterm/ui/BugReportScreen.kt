package dev.panoterm.ui

import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.panoterm.App
import dev.panoterm.R
import dev.panoterm.diag.BugReport
import dev.panoterm.diag.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lines of the log shown in the preview; the saved file has all of it. */
private const val PREVIEW_LINES = 300

/**
 * Bug report: the user sees exactly what will be sent (already redacted), then opens a GitHub
 * issue with it filled in, or saves the whole report as a file to attach.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BugReportScreen(app: App, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val hasCrash = remember { DiagLog.pendingCrash() != null }
    var includeLogs by remember { mutableStateOf(true) }
    var includeCrash by remember { mutableStateOf(hasCrash) }
    var verboseUntil by remember { mutableStateOf(DiagLog.verboseUntilMs) }
    var report by remember { mutableStateOf<BugReport.Report?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(includeLogs, includeCrash, reload) {
        report = withContext(Dispatchers.IO) { BugReport.build(app, includeLogs, includeCrash) }
    }

    val savePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val r = report
        if (uri != null && r != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(r.full().toByteArray()) } }.isSuccess
            }
            Toast.makeText(ctx, res.getString(if (ok) R.string.bug_saved else R.string.bug_save_failed), Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.bug_title)) },
                navigationIcon = { TextButton(onClick = onBack) { Text("←") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.bug_intro), style = MaterialTheme.typography.bodyMedium)

            // Detailed logging
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.bug_verbose), style = MaterialTheme.typography.bodyLarge)
                    val sub = if (verboseUntil > 0) {
                        val at = android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(verboseUntil))
                        stringResource(R.string.bug_verbose_on, at)
                    } else stringResource(R.string.bug_verbose_sub)
                    Text(sub, style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = verboseUntil > 0, onCheckedChange = { on ->
                    DiagLog.setVerbose(on)
                    verboseUntil = DiagLog.verboseUntilMs
                    reload++
                })
            }

            HorizontalDivider()
            CheckRow(stringResource(R.string.bug_include_logs), includeLogs) { includeLogs = it }
            if (hasCrash) CheckRow(stringResource(R.string.bug_include_crash), includeCrash) { includeCrash = it }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = report != null, onClick = {
                    val r = report ?: return@Button
                    val title = if (includeCrash) r.crash?.let { crashTitle(it) } else null
                    val link = BugReport.issueUrl(r, title)
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, link.url.toUri())) }
                        .onSuccess {
                            if (includeCrash) DiagLog.clearCrash()
                            if (!link.complete) Toast.makeText(ctx, res.getString(R.string.bug_truncated), Toast.LENGTH_LONG).show()
                        }
                        .onFailure { Toast.makeText(ctx, res.getString(R.string.no_browser), Toast.LENGTH_LONG).show() }
                }) { Text(stringResource(R.string.bug_open_issue)) }
                OutlinedButton(enabled = report != null, onClick = {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
                    savePicker.launch("panoterm-report-$stamp.txt")
                }) { Text(stringResource(R.string.bug_save_file)) }
            }
            Text(stringResource(R.string.bug_screenshot_hint), style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            Text(stringResource(R.string.bug_preview), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            val r = report
            if (r == null) Text("…")
            else {
                val lines = r.logs.trimEnd('\n').lines()
                val shownLogs = if (lines.size > PREVIEW_LINES) lines.takeLast(PREVIEW_LINES).joinToString("\n") else r.logs
                val preview = r.copy(logs = shownLogs).full()
                if (lines.size > PREVIEW_LINES) {
                    Text(pluralStringResource(R.plurals.bug_preview_tail, lines.size, PREVIEW_LINES, lines.size), style = MaterialTheme.typography.bodySmall)
                }
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    SelectionContainer {
                        Text(
                            preview,
                            fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp, softWrap = false,
                            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                        )
                    }
                }
            }

            TextButton(onClick = {
                DiagLog.clear()
                reload++
                Toast.makeText(ctx, res.getString(R.string.bug_cleared), Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.bug_clear)) }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** "Crash: IllegalStateException" from a saved crash (its third line is the exception). */
private fun crashTitle(crash: String): String {
    val ex = crash.lines().firstOrNull { it.isNotBlank() && !it.startsWith(" ") && !it.contains("thread=") && !it.startsWith("version=") }
    val name = ex?.substringBefore(':')?.substringAfterLast('.') ?: "crash"
    return "Crash: $name"
}

/** Shown once after start when the app died last time. */
@Composable
fun CrashDialog(onReport: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.crash_title)) },
        text = { Text(stringResource(R.string.crash_body)) },
        confirmButton = { TextButton(onClick = onReport) { Text(stringResource(R.string.crash_report)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_dismiss)) } },
    )
}
