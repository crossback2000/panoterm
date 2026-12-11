package dev.panoterm.ui

import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.panoterm.App
import dev.panoterm.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    app: App,
    biometricAvailable: Boolean,
    onLicenses: () -> Unit,
    onKeyBar: () -> Unit,
    onTopBar: () -> Unit,
    onSnippets: () -> Unit,
    onBack: () -> Unit,
) {
    val v by app.settings.values.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    var backupMode by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) } // "export" | "import"
    var pendingUri by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<android.net.Uri?>(null) }

    val exportPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) { pendingUri = uri; backupMode = "export" } }
    val importPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) { pendingUri = uri; backupMode = "import" } }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (android.os.Build.VERSION.SDK_INT >= 33) LanguagePicker()

            Group(stringResource(R.string.settings_theme), Icons.Rounded.Palette, footer = stringResource(R.string.settings_theme_note)) {
                Settings.ThemeMode.entries.forEach { t ->
                    ChoiceRow(stringResource(t.label), v.theme == t) { app.settings.update { it.copy(theme = t) } }
                }
            }

            Group(stringResource(R.string.settings_security), Icons.Rounded.Fingerprint) {
                Toggle(
                    stringResource(R.string.settings_bio_app), if (biometricAvailable) stringResource(R.string.settings_bio_app_sub) else stringResource(R.string.settings_bio_unavailable),
                    v.biometricLock && biometricAvailable, enabled = biometricAvailable,
                ) { b -> app.settings.update { it.copy(biometricLock = b) } }
                Toggle(
                    stringResource(R.string.settings_bio_connect), stringResource(R.string.settings_bio_connect_sub),
                    v.keyAuth && biometricAvailable, enabled = biometricAvailable,
                ) { b -> app.settings.update { it.copy(keyAuth = b) } }
                Toggle(stringResource(R.string.settings_secure_screen), stringResource(R.string.settings_secure_screen_sub), v.secureScreen) { b ->
                    app.settings.update { it.copy(secureScreen = b) }
                }
            }

            Group(stringResource(R.string.settings_backup), Icons.Rounded.Backup, footer = stringResource(R.string.settings_backup_desc)) {
                NavRow(stringResource(R.string.settings_export), Icons.Rounded.Upload) { exportPicker.launch("panoterm-backup.ptbak") }
                NavRow(stringResource(R.string.settings_import), Icons.Rounded.Download) { importPicker.launch(arrayOf("*/*")) }
            }

            Group(stringResource(R.string.settings_keyboard), Icons.Rounded.Keyboard) {
                NavRow(stringResource(R.string.settings_edit_keybar), onClick = onKeyBar)
                NavRow(stringResource(R.string.settings_edit_topbar), onClick = onTopBar)
                NavRow(stringResource(R.string.settings_edit_snippets), onClick = onSnippets)
                Toggle(stringResource(R.string.settings_caps_ctrl), stringResource(R.string.settings_caps_ctrl_sub), v.capsAsCtrl) { b ->
                    app.settings.update { it.copy(capsAsCtrl = b) }
                }
                Toggle(stringResource(R.string.settings_vol_ctrl), stringResource(R.string.settings_vol_ctrl_sub), v.volumeAsCtrl) { b ->
                    app.settings.update { it.copy(volumeAsCtrl = b) }
                }
                Toggle(stringResource(R.string.settings_two_finger_esc), stringResource(R.string.settings_two_finger_esc_sub), v.twoFingerEsc) { b ->
                    app.settings.update { it.copy(twoFingerEsc = b) }
                }
                Toggle(
                    stringResource(R.string.settings_app_hangul),
                    stringResource(R.string.settings_app_hangul_sub),
                    v.appHangul,
                ) { b -> app.settings.update { it.copy(appHangul = b) } }
            }
            if (v.appHangul) {
                Group(stringResource(R.string.settings_hangul_toggle), Icons.Rounded.Translate, footer = stringResource(R.string.settings_hangul_toggle_note)) {
                    Settings.HangulToggle.entries.forEach { t ->
                        ChoiceRow(stringResource(t.label), v.hangulToggle == t) { app.settings.update { it.copy(hangulToggle = t) } }
                    }
                }
            }

            Group("Claude Code", Icons.Rounded.AutoAwesome) {
                Toggle(stringResource(R.string.settings_autocomplete), stringResource(R.string.settings_autocomplete_sub), v.autocomplete) { b ->
                    app.settings.update { it.copy(autocomplete = b) }
                }
                Toggle(stringResource(R.string.settings_agent_tabs), stringResource(R.string.settings_agent_tabs_sub), v.agentTabs) { b ->
                    app.settings.update { it.copy(agentTabs = b) }
                }
                Toggle(stringResource(R.string.settings_approval), stringResource(R.string.settings_approval_sub), v.approvalOverlay) { b ->
                    app.settings.update { it.copy(approvalOverlay = b) }
                }
                Toggle(stringResource(R.string.settings_bell), stringResource(R.string.settings_bell_sub), v.notifyOnBell) { b ->
                    app.settings.update { it.copy(notifyOnBell = b) }
                }
                Toggle(stringResource(R.string.settings_notify_done), stringResource(R.string.settings_notify_done_sub), v.notifyOnDone) { b ->
                    app.settings.update { it.copy(notifyOnDone = b) }
                }
                Toggle(stringResource(R.string.settings_notify_actions), stringResource(R.string.settings_notify_actions_sub), v.notifyActions) { b ->
                    app.settings.update { it.copy(notifyActions = b) }
                }
                Toggle(stringResource(R.string.settings_remote_clip), stringResource(R.string.settings_remote_clip_sub), v.remoteClipboard) { b ->
                    app.settings.update { it.copy(remoteClipboard = b) }
                }
                Toggle(stringResource(R.string.settings_keep_screen), null, v.keepScreenOn) { b ->
                    app.settings.update { it.copy(keepScreenOn = b) }
                }
            }

            GroupHeader(stringResource(R.string.settings_updates), Icons.Rounded.SystemUpdate)
            UpdateCard(app)
            Group(null, null, footer = stringResource(R.string.settings_update_note)) {
                InfoRow(stringResource(R.string.settings_version, dev.panoterm.BuildConfig.VERSION_NAME))
                Toggle(stringResource(R.string.settings_check_updates), stringResource(R.string.settings_check_updates_sub), v.updateCheck) { b ->
                    app.settings.update { it.copy(updateCheck = b) }
                }
                Toggle(
                    stringResource(R.string.settings_auto_update), stringResource(R.string.settings_auto_update_sub),
                    v.autoUpdate && v.updateCheck, enabled = v.updateCheck,
                ) { b -> app.settings.update { it.copy(autoUpdate = b) } }
                Toggle(
                    stringResource(R.string.settings_wifi_only), stringResource(R.string.settings_wifi_only_sub),
                    v.updateWifiOnly, enabled = v.autoUpdate && v.updateCheck,
                ) { b -> app.settings.update { it.copy(updateWifiOnly = b) } }
                NavRow(stringResource(R.string.settings_check_now), Icons.Rounded.Refresh) {
                    app.updates.check(force = true)
                    android.widget.Toast.makeText(ctx, res.getString(R.string.settings_checking), android.widget.Toast.LENGTH_SHORT).show()
                }
            }

            Group(stringResource(R.string.settings_about), Icons.Rounded.Info) {
                NavRow(stringResource(R.string.settings_licenses), onClick = onLicenses)
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    val mode = backupMode
    val uri = pendingUri
    val scope = rememberCoroutineScope()
    if (mode != null && uri != null) {
        BackupPasswordDialog(
            export = mode == "export",
            onDismiss = { backupMode = null; pendingUri = null },
            onConfirm = { pw ->
                backupMode = null; pendingUri = null
                // Argon2id (256 MiB) and file I/O off the main thread. The password is wiped
                // there too, so leaving the screen mid-way (scope cancelled) still clears it.
                scope.launch {
                    val msg = withContext(Dispatchers.IO) {
                        try {
                            runCatching {
                                if (mode == "export") {
                                    val (blob, s) = dev.panoterm.data.Backup.export(app.hosts, app.keys, app.knownHosts.path, app.snippets, pw)
                                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(blob) }
                                    res.getString(R.string.backup_done, res.getQuantityString(R.plurals.count_hosts, s.hosts, s.hosts), res.getQuantityString(R.plurals.count_keys, s.keys, s.keys)) +
                                        if (s.skippedHardwareKeys > 0) res.getQuantityString(R.plurals.backup_skipped_hw, s.skippedHardwareKeys, s.skippedHardwareKeys) else ""
                                } else {
                                    val blob = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                                    val s = dev.panoterm.data.Backup.import(blob, pw, app.hosts, app.keys, app.knownHosts, app.snippets)
                                    res.getString(R.string.import_done, res.getQuantityString(R.plurals.count_hosts, s.hosts, s.hosts), res.getQuantityString(R.plurals.count_keys, s.keys, s.keys))
                                }
                            }.getOrElse { res.getString(R.string.failed_with, it.message ?: it.toString()) }
                        } finally {
                            pw.fill(' ')
                        }
                    }
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}

@Composable
private fun BackupPasswordDialog(export: Boolean, onDismiss: () -> Unit, onConfirm: (CharArray) -> Unit) {
    // Secure fields: no copy/cut, password keyboard, nothing learned by the IME.
    val p1 = androidx.compose.foundation.text.input.rememberTextFieldState()
    val p2 = androidx.compose.foundation.text.input.rememberTextFieldState()
    val ok = if (export) p1.text.length >= 8 && p1.text.contentEquals(p2.text) else p1.text.isNotEmpty()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (export) R.string.backup_pw_set else R.string.backup_pw_enter)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (export) Text(stringResource(R.string.backup_pw_note), style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.OutlinedSecureTextField(p1, label = { Text(stringResource(R.string.password)) })
                if (export) androidx.compose.material3.OutlinedSecureTextField(p2, label = { Text(stringResource(R.string.password_confirm)) })
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = {
                // Straight into a CharArray (no immutable String copy); the caller wipes it.
                val t = p1.text
                onConfirm(CharArray(t.length) { t[it] })
            }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Settings are grouped like the rest of the app's cards: a small icon + label above, the rows on
 * one rounded card, a footnote under it. One look for every section.
 */
@Composable
internal fun GroupHeader(title: String, icon: ImageVector?) {
    Row(Modifier.padding(start = 4.dp, top = 18.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
internal fun Group(title: String?, icon: ImageVector?, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) GroupHeader(title, icon) else Spacer(Modifier.height(8.dp))
    CardSurface {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
    if (footer != null) {
        Text(
            footer,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
        )
    }
}

/** A row that opens another screen or runs an action: optional icon, title and a chevron. */
@Composable
internal fun NavRow(title: String, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(14.dp))
        }
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Plain text row (e.g. the installed version). */
@Composable
internal fun InfoRow(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 14.dp),
    )
}

/** One option of a single choice: the whole row is the touch target. */
@Composable
internal fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun Toggle(title: String, sub: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val alpha = if (enabled) 1f else 0.45f
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** App language: follow the system, English or Korean (per-app locale, Android 13+). */
@androidx.annotation.RequiresApi(33)
@Composable
private fun LanguagePicker() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lm = ctx.getSystemService(android.app.LocaleManager::class.java)
    val current = lm.applicationLocales.takeIf { !it.isEmpty }?.get(0)?.language ?: ""
    Group(stringResource(R.string.settings_language), Icons.Rounded.Language) {
        listOf(
            "" to stringResource(R.string.lang_system),
            "en" to "English",
            "ko" to "한국어",
        ).forEach { (tag, label) ->
            ChoiceRow(label, current == tag) {
                if (tag != current) lm.applicationLocales = if (tag.isEmpty()) android.os.LocaleList.getEmptyLocaleList() else android.os.LocaleList.forLanguageTags(tag)
            }
        }
    }
}
