package dev.panoterm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.panoterm.App
import dev.panoterm.R
import dev.panoterm.data.Host
import dev.panoterm.term.TerminalView

/** What the host form is editing; the screen and the render test both drive it. */
class HostForm(base: Host, keyId: String?, usePassword: Boolean) {
    var name by mutableStateOf(base.name)
    var address by mutableStateOf(base.address)
    var port by mutableStateOf(base.port.toString())
    var user by mutableStateOf(base.user)
    var keyId by mutableStateOf(keyId)
    var usePassword by mutableStateOf(usePassword)
    // Secure field: no copy/cut, password keyboard, nothing learned by the IME.
    val password = TextFieldState()
    var useTailnet by mutableStateOf(base.useTailnet)
    var tmux by mutableStateOf(base.tmux)
    var tmuxSession by mutableStateOf(base.tmuxSession)
    var fontSize by mutableIntStateOf(base.fontSize.coerceIn(TerminalView.FONT_MIN, TerminalView.FONT_MAX))
    var autoReconnect by mutableStateOf(base.autoReconnect)
    var legacyAlgorithms by mutableStateOf(base.legacyAlgorithms)
}

/** A key as the form lists it. */
data class KeyChoice(val id: String, val name: String, val type: String, val fingerprint: String)

@Composable
fun HostEditScreen(app: App, hostId: String?, prefill: Host?, onDone: () -> Unit) {
    val base = remember(hostId) { hostId?.let { app.hosts.get(it) } ?: prefill ?: Host() }
    val keys by app.keys.keys.collectAsState()
    // New hosts start with a password login when there is no key yet.
    val form = remember(hostId) {
        HostForm(
            base,
            keyId = base.keyId ?: keys.firstOrNull()?.id,
            usePassword = if (hostId == null && prefill?.keyId == null && keys.isEmpty()) true else base.usePassword,
        )
    }
    val savedPassword = remember(hostId) { hostId != null && app.hosts.hasPassword(hostId) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Key management opens over the form, so nothing typed here is lost on the way.
    var keysOpen by remember { mutableStateOf(false) }

    // A key made or imported while away is picked when none was.
    LaunchedEffect(keys) {
        if (form.keyId == null || keys.none { it.id == form.keyId }) form.keyId = keys.firstOrNull()?.id
    }

    if (keysOpen) {
        androidx.activity.compose.BackHandler { keysOpen = false }
        KeysScreen(app = app, onBack = { keysOpen = false })
        return
    }

    HostEditContent(
        form = form,
        keys = keys.map { KeyChoice(it.id, it.name, it.type, it.fingerprint) },
        isNew = hostId == null,
        savedPassword = savedPassword,
        onBack = onDone,
        onManageKeys = { keysOpen = true },
        onSave = {
            // Save the password before the host, so an open session that reconnects
            // on the change already finds it. A key login drops a stored password.
            if (!form.usePassword) {
                app.hosts.setPassword(base.id, null)
            } else if (form.password.text.isNotEmpty()) {
                val bytes = form.password.text.toString().toByteArray()
                try { app.hosts.setPassword(base.id, bytes) } finally { bytes.fill(0) }
            }
            app.hosts.upsert(
                base.copy(
                    name = form.name.trim(),
                    address = form.address.trim(),
                    port = form.port.toIntOrNull() ?: 22,
                    user = form.user.trim(),
                    keyId = form.keyId,
                    usePassword = form.usePassword,
                    useTailnet = form.useTailnet,
                    tmux = form.tmux,
                    tmuxSession = form.tmuxSession.trim().ifBlank { "main" },
                    fontSize = form.fontSize,
                    autoReconnect = form.autoReconnect,
                    legacyAlgorithms = form.legacyAlgorithms,
                )
            )
            onDone()
        },
        onPin = { hostId?.let { app.hosts.get(it) }?.let { dev.panoterm.Shortcuts.pin(ctx, it) } },
        onDelete = { hostId?.let { app.hosts.delete(it) }; onDone() },
    )
}

/** The host form: connection, login, options and (for a saved host) manage, each on its own card. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostEditContent(
    form: HostForm,
    keys: List<KeyChoice>,
    isNew: Boolean,
    savedPassword: Boolean,
    onBack: () -> Unit,
    onManageKeys: () -> Unit,
    onSave: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
) {
    val authOk = if (form.usePassword) form.password.text.isNotEmpty() || savedPassword else form.keyId != null
    val valid = form.address.isNotBlank() && form.user.isNotBlank() && (form.port.toIntOrNull() ?: 0) in 1..65535 && authOk
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (isNew) R.string.host_add else R.string.host_edit)) },
                navigationIcon = { BackButton(onBack) },
                // Save stays in reach however far the form is scrolled.
                actions = {
                    androidx.compose.material3.Button(
                        onClick = onSave, enabled = valid, modifier = Modifier.padding(end = 8.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                    ) { Text(stringResource(R.string.save)) }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
        ) {
            // ---------------------------------------------------------------- connection
            Group(stringResource(R.string.host_group_connection), Icons.Rounded.Dns) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(form.name, { form.name = it }, label = { Text(stringResource(R.string.host_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        form.address, { form.address = it }, label = { Text(stringResource(R.string.host_address)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                    )
                    Row {
                        OutlinedTextField(
                            form.user, { form.user = it }, label = { Text(stringResource(R.string.host_user)) }, singleLine = true,
                            modifier = Modifier.weight(2f),
                        )
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            form.port, { form.port = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.port)) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = (form.port.toIntOrNull() ?: 0) !in 1..65535,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // ---------------------------------------------------------------- login
            Group(
                stringResource(R.string.host_auth), Icons.Rounded.VpnKey,
                footer = if (form.usePassword) stringResource(R.string.host_password_note) else null,
            ) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    SegmentedButton(
                        selected = !form.usePassword, onClick = { form.usePassword = false },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text(stringResource(R.string.ssh_key)) }
                    SegmentedButton(
                        selected = form.usePassword, onClick = { form.usePassword = true },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text(stringResource(R.string.password)) }
                }
                if (form.usePassword) {
                    androidx.compose.material3.OutlinedSecureTextField(
                        form.password,
                        label = { Text(stringResource(if (savedPassword) R.string.host_password_keep else R.string.password)) },
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                } else {
                    if (keys.isEmpty()) {
                        Text(
                            stringResource(R.string.host_no_keys_short), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    keys.forEach { k ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        KeyRow(k, selected = form.keyId == k.id, single = keys.size == 1) { form.keyId = k.id }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavRow(stringResource(if (keys.isEmpty()) R.string.host_keys_add else R.string.host_keys_manage), Icons.Rounded.Add, onClick = onManageKeys)
                }
            }

            // ---------------------------------------------------------------- options
            Group(stringResource(R.string.host_group_options), Icons.Rounded.Tune) {
                Toggle(stringResource(R.string.host_tailnet), stringResource(R.string.host_tailnet_sub), form.useTailnet) { form.useTailnet = it }
                Toggle(stringResource(R.string.host_tmux), stringResource(R.string.host_tmux_sub), form.tmux) { form.tmux = it }
                AnimatedVisibility(form.tmux, enter = expandVertically(motionSpring()) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    OutlinedTextField(
                        form.tmuxSession, { form.tmuxSession = it }, label = { Text(stringResource(R.string.host_tmux_session)) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    )
                }
                Toggle(stringResource(R.string.host_auto_reconnect), stringResource(R.string.host_auto_reconnect_sub), form.autoReconnect) { form.autoReconnect = it }
                Toggle(stringResource(R.string.host_legacy_algos), stringResource(R.string.host_legacy_algos_sub), form.legacyAlgorithms) { form.legacyAlgorithms = it }
                FontSizeRow(form.fontSize) { form.fontSize = it }
            }

            // ---------------------------------------------------------------- manage
            if (!isNew) {
                Group(stringResource(R.string.host_group_manage), Icons.Rounded.Settings) {
                    NavRow(stringResource(R.string.host_add_home), Icons.Rounded.AddToHomeScreen, onClick = onPin)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DangerRow(stringResource(R.string.host_delete), Icons.Rounded.DeleteOutline) { confirmDelete = true }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.host_delete_title)) },
            text = { Text(stringResource(R.string.host_delete_text, form.name.ifBlank { form.address })) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** One SSH key: name and a short fingerprint. A lone key shows a check instead of a radio. */
@Composable
private fun KeyRow(k: KeyChoice, selected: Boolean, single: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(
            Icons.Rounded.Key, container = MaterialTheme.colorScheme.primaryContainer,
            tint = MaterialTheme.colorScheme.primary, size = 36.dp,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(k.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                k.type + " · " + shortFingerprint(k.fingerprint), style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
        if (single) {
            if (selected) Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        } else {
            RadioButton(selected = selected, onClick = null)
        }
    }
}

/** "SHA256:oJ1p4efs3FzLCXmNI…" → "SHA256:oJ1p…xmNI": both ends, the part people compare. */
internal fun shortFingerprint(fp: String): String {
    val colon = fp.indexOf(':')
    val head = if (colon >= 0) fp.substring(0, colon + 1) else ""
    val body = fp.substring(head.length)
    return if (body.length <= 12) fp else head + body.take(6) + "…" + body.takeLast(6)
}

/** Font size with − / + steps: only valid sizes can be chosen. */
@Composable
private fun FontSizeRow(size: Int, onChange: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.host_font_size), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.host_font_range, TerminalView.FONT_MIN, TerminalView.FONT_MAX),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalIconButton(onClick = { onChange(size - 1) }, enabled = size > TerminalView.FONT_MIN) {
            Icon(Icons.Rounded.Remove, contentDescription = stringResource(R.string.font_smaller))
        }
        Text(
            size.toString(), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"), textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 40.dp),
        )
        FilledTonalIconButton(onClick = { onChange(size + 1) }, enabled = size < TerminalView.FONT_MAX) {
            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.font_larger))
        }
    }
}

/** A destructive action row, in the error color. */
@Composable
internal fun DangerRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
