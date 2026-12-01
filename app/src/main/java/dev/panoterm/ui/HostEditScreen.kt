package dev.panoterm.ui

import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.panoterm.App
import dev.panoterm.data.Host

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostEditScreen(app: App, hostId: String?, prefill: Host?, onDone: () -> Unit) {
    val base = remember(hostId) { hostId?.let { app.hosts.get(it) } ?: prefill ?: Host() }
    val keys by app.keys.keys.collectAsState()

    var name by remember { mutableStateOf(base.name) }
    var address by remember { mutableStateOf(base.address) }
    var port by remember { mutableStateOf(base.port.toString()) }
    var user by remember { mutableStateOf(base.user) }
    var keyId by remember { mutableStateOf(base.keyId ?: keys.firstOrNull()?.id) }
    // New hosts start with a password login when there is no key yet.
    var usePassword by remember { mutableStateOf(if (hostId == null && prefill?.keyId == null && keys.isEmpty()) true else base.usePassword) }
    val savedPassword = remember(hostId) { hostId != null && app.hosts.hasPassword(hostId) }
    // Secure field: no copy/cut, password keyboard, nothing learned by the IME.
    val password = androidx.compose.foundation.text.input.rememberTextFieldState()
    var useTailnet by remember { mutableStateOf(base.useTailnet) }
    var tmux by remember { mutableStateOf(base.tmux) }
    var tmuxSession by remember { mutableStateOf(base.tmuxSession) }
    var fontSize by remember { mutableStateOf(base.fontSize.toString()) }
    var fixedCols by remember { mutableStateOf(if (base.fixedCols > 0) base.fixedCols.toString() else "") }
    var autoReconnect by remember { mutableStateOf(base.autoReconnect) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    val authOk = if (usePassword) password.text.isNotEmpty() || savedPassword else keyId != null
    val valid = address.isNotBlank() && user.isNotBlank() && (port.toIntOrNull() ?: 0) in 1..65535 && authOk

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (hostId == null) R.string.host_add else R.string.host_edit)) },
                navigationIcon = { TextButton(onClick = onDone) { Text("←") } },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.host_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(address, { address = it }, label = { Text(stringResource(R.string.host_address)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row {
                OutlinedTextField(
                    user, { user = it }, label = { Text(stringResource(R.string.host_user)) }, singleLine = true,
                    modifier = Modifier.weight(2f),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.port)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Text(stringResource(R.string.host_auth), style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clickable { usePassword = false }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = !usePassword, onClick = { usePassword = false })
                    Text(stringResource(R.string.ssh_key))
                }
                Spacer(Modifier.width(16.dp))
                Row(Modifier.clickable { usePassword = true }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = usePassword, onClick = { usePassword = true })
                    Text(stringResource(R.string.password))
                }
            }
            if (usePassword) {
                androidx.compose.material3.OutlinedSecureTextField(
                    password,
                    label = { Text(stringResource(if (savedPassword) R.string.host_password_keep else R.string.password)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.host_password_note), style = MaterialTheme.typography.bodySmall)
            } else {
                if (keys.isEmpty()) {
                    Text(stringResource(R.string.host_no_keys), color = MaterialTheme.colorScheme.error)
                }
                keys.forEach { k ->
                    Row(Modifier.fillMaxWidth().clickable { keyId = k.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = keyId == k.id, onClick = { keyId = k.id })
                        Column {
                            Text(k.name)
                            Text("${k.type} ${k.fingerprint.take(24)}…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            SwitchRow(stringResource(R.string.host_tailnet), useTailnet) { useTailnet = it }
            SwitchRow(stringResource(R.string.host_tmux), tmux) { tmux = it }
            if (tmux) {
                OutlinedTextField(tmuxSession, { tmuxSession = it }, label = { Text(stringResource(R.string.host_tmux_session)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(
                fontSize, { fontSize = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.host_font)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                fixedCols, { fixedCols = it.filter(Char::isDigit).take(3) },
                label = { Text(stringResource(R.string.host_cols)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow(stringResource(R.string.host_auto_reconnect), autoReconnect) { autoReconnect = it }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = valid,
                    onClick = {
                        // Save the password before the host, so an open session that reconnects
                        // on the change already finds it. A key login drops a stored password.
                        if (!usePassword) {
                            app.hosts.setPassword(base.id, null)
                        } else if (password.text.isNotEmpty()) {
                            val bytes = password.text.toString().toByteArray()
                            try { app.hosts.setPassword(base.id, bytes) } finally { bytes.fill(0) }
                        }
                        app.hosts.upsert(
                            base.copy(
                                name = name.trim(),
                                address = address.trim(),
                                port = port.toIntOrNull() ?: 22,
                                user = user.trim(),
                                keyId = keyId,
                                usePassword = usePassword,
                                useTailnet = useTailnet,
                                tmux = tmux,
                                tmuxSession = tmuxSession.trim().ifBlank { "main" },
                                fontSize = (fontSize.toIntOrNull() ?: 14).coerceIn(8, 32),
                                fixedCols = (fixedCols.toIntOrNull() ?: 0).let { if (it == 0) 0 else it.coerceIn(40, 400) },
                                autoReconnect = autoReconnect,
                            )
                        )
                        onDone()
                    },
                ) { Text(stringResource(R.string.save)) }
                if (hostId != null) {
                    androidx.compose.material3.OutlinedButton(onClick = {
                        app.hosts.get(hostId)?.let { dev.panoterm.Shortcuts.pin(ctx, it) }
                    }) { Text(stringResource(R.string.host_add_home)) }
                }
                if (hostId != null) {
                    TextButton(onClick = { app.hosts.delete(hostId); onDone() }) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
