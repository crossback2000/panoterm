package dev.panoterm.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.panoterm.R
import dev.panoterm.term.TermSession
import java.util.Locale

/** The picked document's file name and size (size -1 when the provider doesn't say). */
fun displayNameAndSize(ctx: Context, uri: Uri): Pair<String?, Long> =
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { c.getString(it) }
            val s = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { c.getLong(it) } ?: -1L
            n to s
        }
    }.getOrNull() ?: (null to -1L)

/** The type Android knows for the file name's extension, so "Save as" keeps the name as is. */
fun mimeForName(name: String): String =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
        ?: "application/octet-stream"

/** "Save as" with a suggested file name; the type follows the name (CreateDocument fixes it upfront). */
class SaveAsDocument : ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: Context, input: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeForName(input))
            .putExtra(Intent.EXTRA_TITLE, input)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

/** Uploads and downloads of this session in progress, each with a cancel button. */
@Composable
fun TransferBar(session: TermSession, modifier: Modifier = Modifier) {
    val list by session.transfers.collectAsState()
    if (list.isEmpty()) return
    val ctx = LocalContext.current
    Column(modifier.fillMaxWidth().background(Color(0xF01B1B22)).padding(horizontal = 12.dp, vertical = 4.dp)) {
        for (t in list) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (if (t.upload) "⬆ " else "⬇ ") + t.name,
                    color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val done = Formatter.formatShortFileSize(ctx, t.done)
                Text(
                    if (t.total > 0) "$done / ${Formatter.formatShortFileSize(ctx, t.total)}" else done,
                    color = Color(0xFF8A8A96), fontSize = 12.sp, maxLines = 1,
                )
                TextButton(onClick = { session.cancelTransfer(t.id) }) { Text(stringResource(R.string.cancel)) }
            }
            if (t.total > 0) {
                LinearProgressIndicator(progress = { (t.done.toFloat() / t.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
