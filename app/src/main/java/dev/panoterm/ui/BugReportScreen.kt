package dev.panoterm.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.panoterm.App
import dev.panoterm.R
import dev.panoterm.diag.Attachments
import dev.panoterm.diag.BugReport
import dev.panoterm.diag.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lines of the log shown in the preview; the saved file has all of it. */
private const val PREVIEW_LINES = 300

/**
 * Bug report: the user sees exactly what will be sent (already redacted), then opens a GitHub
 * issue with it filled in. The whole report and the screenshot can't go through the link, so
 * they are saved to Downloads / Pictures and the issue's attachment field names them.
 *
 * [screenshot]: opened from the terminal, which captured itself just before (see [Attachments]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BugReportScreen(app: App, screenshot: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val hasCrash = remember { DiagLog.pendingCrash() != null }
    var includeLogs by remember { mutableStateOf(true) }
    var includeCrash by remember { mutableStateOf(hasCrash) }
    var verbose by remember { mutableStateOf(DiagLog.verbose) }
    var report by remember { mutableStateOf<BugReport.Report?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var shot by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var includeShot by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }

    LaunchedEffect(screenshot) {
        if (screenshot) shot = withContext(Dispatchers.IO) {
            runCatching { android.graphics.BitmapFactory.decodeFile(Attachments.screenshotFile(ctx).path) }.getOrNull()
        }
    }

    LaunchedEffect(includeLogs, includeCrash, reload) {
        report = withContext(Dispatchers.IO) { BugReport.build(app, includeLogs, includeCrash) }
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
                    Text(stringResource(R.string.bug_verbose_sub), style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = verbose, onCheckedChange = { on ->
                    DiagLog.setVerbose(on)
                    verbose = on
                    reload++
                })
            }

            HorizontalDivider()
            CheckRow(stringResource(R.string.bug_include_logs), includeLogs) { includeLogs = it }
            if (hasCrash) CheckRow(stringResource(R.string.bug_include_crash), includeCrash) { includeCrash = it }

            val bmp = shot
            if (bmp != null) {
                CheckRow(stringResource(R.string.bug_include_screenshot), includeShot) { includeShot = it }
                Text(stringResource(R.string.bug_screenshot_warning), style = MaterialTheme.typography.bodySmall)
                if (includeShot) androidx.compose.foundation.Image(
                    bmp.asImageBitmap(), contentDescription = stringResource(R.string.bug_include_screenshot),
                    modifier = Modifier.height(220.dp),
                )
            }

            Button(enabled = report != null && !sending, onClick = {
                val r = report ?: return@Button
                sending = true
                scope.launch {
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                    val reportName = "panoterm-report-$stamp.txt"
                    val shotName = "panoterm-screenshot-$stamp.png"
                    val withShot = bmp != null && includeShot
                    // The whole report (the link can only carry the newest log lines) and the screenshot.
                    val (reportSaved, shotSaved) = withContext(Dispatchers.IO) {
                        val a = Attachments.saveToDownloads(ctx, reportName, "text/plain", r.full().toByteArray())
                        val b = withShot && runCatching { Attachments.screenshotFile(ctx).readBytes() }.getOrNull()
                            ?.let { Attachments.saveToPictures(ctx, shotName, it) } == true
                        a to b
                    }
                    val files = buildList {
                        if (reportSaved) add(res.getString(R.string.bug_attach_report, "${Attachments.FOLDER}/$reportName"))
                        if (shotSaved) add(res.getString(R.string.bug_attach_screenshot, "${Attachments.FOLDER}/$shotName"))
                    }
                    val hint = if (files.isEmpty()) null else res.getString(R.string.bug_attach_hint) + "\n" + files.joinToString("\n") { "- $it" }
                    val title = if (includeCrash) r.crash?.let { crashTitle(it) } else null
                    val link = BugReport.issueUrl(r, title, hint)
                    sending = false
                    runCatching { openInBrowser(ctx, link.url) }
                        .onSuccess {
                            if (includeCrash) DiagLog.clearCrash()
                            val msg = when {
                                files.isNotEmpty() -> res.getString(R.string.bug_files_saved)
                                !link.complete -> res.getString(R.string.bug_truncated)
                                else -> null
                            }
                            if (msg != null) Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                        }
                        .onFailure { Toast.makeText(ctx, res.getString(R.string.no_browser), Toast.LENGTH_LONG).show() }
                }
            }) { Text(stringResource(R.string.bug_open_issue)) }
            Text(stringResource(R.string.bug_attach_note), style = MaterialTheme.typography.bodySmall)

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

private const val GITHUB_APP = "com.github.android"

/**
 * Opens [url] in a web browser, never the GitHub app (it takes github.com links and drops the
 * filled-in fields). The browser is the one a plain web link opens in; with no default set, a
 * chooser of browsers only. (A MAIN + APP_BROWSER selector showed every app on Samsung.)
 */
private fun openInBrowser(ctx: Context, url: String) {
    val pm = ctx.packageManager
    val view = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    val probe = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    val browsers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
        .map { it.activityInfo.packageName }.distinct().filter { it != GITHUB_APP }
    // No default: this resolves to the system chooser ("android"), which isn't in [browsers].
    val default = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val pkg = default?.takeIf { it in browsers } ?: browsers.singleOrNull()
    when {
        pkg != null -> ctx.startActivity(Intent(view).setPackage(pkg))
        browsers.isNotEmpty() -> {
            val github = pm.queryIntentActivities(view, PackageManager.MATCH_ALL)
                .filter { it.activityInfo.packageName == GITHUB_APP }
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            ctx.startActivity(Intent.createChooser(view, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, github.toTypedArray()))
        }
        else -> ctx.startActivity(view)
    }
}
