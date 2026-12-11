package dev.panoterm.ui

import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.panoterm.term.HostKeyPrompt

@Composable
fun HostKeyDialog(p: HostKeyPrompt) {
    // A changed key takes two taps: the first only arms the button, so a reflexive tap on a
    // dialog that looks like the usual one can't replace a key by itself.
    var armed by remember(p) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { p.result.complete(false) },
        title = { Text(stringResource(if (p.changed) R.string.hostkey_changed else R.string.hostkey_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.hostPort)
                if (p.changed && p.oldFingerprint != null) {
                    Text(stringResource(R.string.hostkey_old_label), style = MaterialTheme.typography.labelMedium)
                    Text(p.oldFingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.hostkey_new_label), style = MaterialTheme.typography.labelMedium)
                }
                Text(p.keyType, style = MaterialTheme.typography.bodySmall)
                Text(p.fingerprint, fontFamily = FontFamily.Monospace)
                if (p.changed) {
                    Text(
                        stringResource(R.string.hostkey_changed_warn),
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(stringResource(R.string.hostkey_verify_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (p.changed && !armed) armed = true else p.result.complete(true) }) {
                Text(
                    stringResource(
                        when {
                            !p.changed -> R.string.hostkey_trust
                            armed -> R.string.hostkey_replace_confirm
                            else -> R.string.hostkey_replace
                        },
                    ),
                    color = if (p.changed) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                )
            }
        },
        dismissButton = { TextButton(onClick = { p.result.complete(false) }) { Text(stringResource(R.string.cancel)) } },
    )
}
