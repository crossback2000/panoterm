package dev.panoterm.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import dev.panoterm.App
import dev.panoterm.R
import dev.panoterm.data.Host
import dev.panoterm.net.TailscaleManager
import dev.panoterm.term.AgentState
import dev.panoterm.term.TermSession

/** An open session as the host list shows it. */
data class SessionItem(val id: String, val title: String, val state: TermSession.State, val agent: AgentState)

@Composable
fun HostListScreen(
    app: App,
    onOpenSession: (TermSession) -> Unit,
    onConnectHost: (Host) -> Unit,
    onEdit: (id: String?, prefill: Host?) -> Unit,
    onKeys: () -> Unit,
    onLicenses: () -> Unit,
) {
    val update by app.updates.state.collectAsState()
    val hosts by app.hosts.hosts.collectAsState()
    val sessions by app.sessions.sessions.collectAsState()
    val tsState by app.tailscale.state.collectAsState()
    val authUrl by app.tailscale.authUrl.collectAsState()
    val peers by app.tailscale.peers.collectAsState()
    val lastLog by app.tailscale.lastLog.collectAsState()
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current

    val items = sessions.map { s ->
        key(s.id) {
            val st by s.state.collectAsState()
            val ag by s.agent.collectAsState()
            SessionItem(s.id, s.host.title + (s.label?.let { " · $it" } ?: ""), st, ag)
        }
    }

    HostListContent(
        hosts = hosts,
        sessions = items,
        tsState = tsState,
        authUrl = authUrl,
        tsError = lastLog,
        peers = peers,
        updateCard = if (update !is dev.panoterm.net.UpdateChecker.State.Idle) ({ UpdateCard(app) }) else null,
        onOpenSession = { id -> sessions.firstOrNull { it.id == id }?.let(onOpenSession) },
        onConnect = { h ->
            val ready = if (h.usePassword) app.hosts.hasPassword(h.id)
            else h.keyId != null && app.keys.get(h.keyId) != null
            if (!ready) {
                Toast.makeText(ctx, res.getString(R.string.hosts_need_key), Toast.LENGTH_SHORT).show()
                onEdit(h.id, null)
            } else {
                onConnectHost(h)
            }
        },
        onEdit = onEdit,
        onKeys = onKeys,
        onSettings = onLicenses,
        onTsLogin = { url -> ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) },
        onTsRefresh = { app.tailscale.refreshPeers() },
        onTsLogout = { app.tailscale.logout() },
        onTsStart = { app.tailscale.start() },
    )
}

/** The host list itself, from plain values (also drawn by the render test). */
@Composable
fun HostListContent(
    hosts: List<Host>,
    sessions: List<SessionItem>,
    tsState: String,
    authUrl: String?,
    tsError: String,
    peers: List<TailscaleManager.Peer>,
    updateCard: (@Composable () -> Unit)?,
    onOpenSession: (String) -> Unit,
    onConnect: (Host) -> Unit,
    onEdit: (id: String?, prefill: Host?) -> Unit,
    onKeys: () -> Unit,
    onSettings: () -> Unit,
    onTsLogin: (String) -> Unit,
    onTsRefresh: () -> Unit,
    onTsLogout: () -> Unit,
    onTsStart: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    // Expanded at the top of the list; while scrolled it folds to its icon and covers less.
    val fabExpanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            // With no hosts the empty-state card carries the same button.
            if (hosts.isNotEmpty()) ExtendedFloatingActionButton(
                onClick = { onEdit(null, null) },
                expanded = fabExpanded,
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.host_add)) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Header(hosts.size, sessions.size, onKeys, onSettings) }
            if (updateCard != null) item { updateCard() }
            item { TailscaleCard(tsState, authUrl, tsError, onTsLogin, onTsRefresh, onTsLogout, onTsStart) }

            if (sessions.isNotEmpty()) {
                item(key = "h-sessions") { SectionHeader(stringResource(R.string.hosts_open_sessions), Modifier.animateItem()) }
                // One card, one row per session (as the settings groups and the tailnet list).
                item(key = "sessions") {
                    CardSurface(Modifier.animateItem(placementSpec = itemSpring)) {
                        Column(Modifier.animateContentSize(sizeSpring)) {
                            sessions.forEachIndexed { i, s ->
                                key(s.id) {
                                    if (i > 0) HorizontalDivider(Modifier.padding(start = 38.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                    SessionRow(s) { onOpenSession(s.id) }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "h-hosts") {
                Row(Modifier.animateItem(), verticalAlignment = Alignment.Bottom) {
                    SectionHeader(stringResource(R.string.hosts_saved), Modifier.weight(1f))
                    // Editing moved off every row into a long press; this says where it went.
                    if (hosts.isNotEmpty()) {
                        Text(
                            stringResource(R.string.hosts_hold_hint), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 4.dp, bottom = 6.dp),
                        )
                    }
                }
            }
            if (hosts.isEmpty()) {
                item(key = "empty") { EmptyHosts(Modifier.animateItem(), onAdd = { onEdit(null, null) }, onKeys = onKeys) }
            }
            items(hosts, key = { it.id }) { h ->
                HostRow(h, Modifier.animateItem(placementSpec = itemSpring), onConnect = { onConnect(h) }, onEdit = { onEdit(h.id, null) })
            }

            if (peers.isNotEmpty()) {
                item(key = "h-tailnet") { SectionHeader(stringResource(R.string.hosts_tailnet), Modifier.animateItem()) }
                item(key = "tailnet") {
                    CardSurface(Modifier.animateItem(placementSpec = itemSpring)) {
                        Column {
                            peers.forEachIndexed { i, p ->
                                if (i > 0) HorizontalDivider(Modifier.padding(start = 40.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                PeerRow(p) { onEdit(null, Host(name = p.name, address = p.dns.ifBlank { p.ip })) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(hostCount: Int, sessionCount: Int, onKeys: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("PanoTerm", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
            Text(
                pluralStringResource(R.plurals.count_hosts, hostCount, hostCount) + " · " + pluralStringResource(R.plurals.count_open, sessionCount, sessionCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onKeys) {
            Icon(Icons.Rounded.Key, contentDescription = stringResource(R.string.ssh_keys), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onSettings) {
            Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.settings_title), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A rounded card on the screen background (white in the light theme). */
@Composable
fun CardSurface(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val c = MaterialTheme.colorScheme
    val borderColor = c.outlineVariant
    if (onClick != null && onLongClick != null) {
        @OptIn(ExperimentalFoundationApi::class)
        Surface(
            modifier = modifier.fillMaxWidth().clip(shape)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel),
            shape = shape, color = c.surfaceContainerLow,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderColor), content = content,
        )
    } else if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, color = c.surfaceContainerLow,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderColor), content = content)
    } else {
        Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = c.surfaceContainerLow,
            border = androidx.compose.foundation.BorderStroke(1.dp, borderColor), content = content)
    }
}

@Composable
private fun TailscaleCard(
    state: String,
    authUrl: String?,
    error: String,
    onLogin: (String) -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onStart: () -> Unit,
) {
    val running = state == "Running"
    val color = when (state) {
        "Running" -> Brand.Ok
        "Error" -> Brand.Danger
        else -> Brand.Waiting
    }
    CardSurface {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The same leading tile as the update card; its tint carries the state.
                IconTile(
                    Icons.Rounded.VpnLock,
                    container = color.copy(alpha = 0.16f),
                    tint = if (pano.dark) color else androidx.compose.ui.graphics.lerp(color, Color.Black, 0.45f),
                )
                Spacer(Modifier.width(14.dp))
                Text("Tailscale", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(8.dp))
                Pill(stateLabel(state), color)
                Spacer(Modifier.weight(1f))
                if (running) {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.ts_refresh), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onLogout) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = stringResource(R.string.logout), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (state == "Off") {
                Button(onClick = onStart, modifier = Modifier.padding(start = 54.dp, top = 8.dp, end = 12.dp)) { Text(stringResource(R.string.ts_start)) }
            }
            if (authUrl != null) {
                Button(onClick = { onLogin(authUrl) }, modifier = Modifier.padding(start = 54.dp, top = 8.dp, end = 12.dp)) { Text(stringResource(R.string.ts_login)) }
            }
            if (state == "Error" && error.isNotBlank()) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 54.dp, top = 6.dp, end = 12.dp))
            }
        }
    }
}

/** A small colored label, e.g. "Connected". */
@Composable
internal fun Pill(text: String, color: Color) {
    // The status colors are bright; on the light theme's white the text needs a darker shade.
    val fg = if (pano.dark) color else androidx.compose.ui.graphics.lerp(color, Color.Black, 0.5f)
    Text(
        text,
        color = fg,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** A neutral tag next to a host's address ("tailnet", "tmux · main"). */
@Composable
private fun Tag(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
        maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

@Composable
private fun stateLabel(s: String) = when (s) {
    "Running" -> stringResource(R.string.state_connected)
    "NeedsLogin" -> stringResource(R.string.ts_needs_login)
    "NeedsMachineAuth" -> stringResource(R.string.ts_needs_auth)
    "Starting" -> stringResource(R.string.ts_starting)
    "Stopped" -> stringResource(R.string.ts_stopped)
    "Error" -> stringResource(R.string.ts_error)
    "Off" -> stringResource(R.string.ts_off)
    else -> s
}

@Composable
private fun SessionRow(s: SessionItem, onClick: () -> Unit) {
    val (color, label) = when (s.state) {
        TermSession.State.CONNECTED -> agentColor(s.agent) to stringResource(R.string.state_connected)
        TermSession.State.CONNECTING, TermSession.State.IDLE -> Brand.Waiting to stringResource(R.string.state_connecting)
        TermSession.State.CLOSED -> Brand.Offline to stringResource(R.string.state_closed)
    }
    run {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (s.state == TermSession.State.CONNECTED) StateDot(s.agent, 10) else StatusDot(color, size = 10.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                s.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // Connected: say what the agent is doing (the reason to open this session now).
            when {
                s.state == TermSession.State.CONNECTED && s.agent == AgentState.WAITING ->
                    Pill(stringResource(R.string.agent_state_waiting), Brand.Waiting)
                s.state == TermSession.State.CONNECTED && s.agent == AgentState.WORKING ->
                    Pill(stringResource(R.string.agent_state_working), Brand.Working)
                else -> Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HostRow(h: Host, modifier: Modifier = Modifier, onConnect: () -> Unit, onEdit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    Box(modifier) {
    CardSurface(
        onClick = onConnect,
        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
        onLongClickLabel = stringResource(R.string.edit),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val hue = hostHue(h.id)
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(hue.copy(alpha = if (pano.dark) 0.18f else 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    h.title.trim().take(1).uppercase().ifEmpty { "?" },
                    color = if (pano.dark) hue else androidx.compose.ui.graphics.lerp(hue, Color.Black, 0.5f),
                    fontSize = 19.sp, fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(h.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${h.user}@${h.address}" + if (h.port != 22) ":${h.port}" else "",
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (h.useTailnet || h.tmux) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (h.useTailnet) Tag("tailnet")
                        if (h.tmux) Tag("tmux · ${h.tmuxSession}")
                    }
                }
            }
        }
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, offset = androidx.compose.ui.unit.DpOffset(56.dp, 0.dp)) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.host_menu_connect)) },
            leadingIcon = { Icon(Icons.Rounded.Terminal, contentDescription = null) },
            onClick = { menu = false; onConnect() },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.edit)) },
            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
            onClick = { menu = false; onEdit() },
        )
    }
    }
}

/** Spring for list items moving (a card added, removed or reordered). */
private val itemSpring = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
private val sizeSpring = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

/** No hosts yet (first launch): what to do next, with the two actions that do it. */
@Composable
private fun EmptyHosts(modifier: Modifier = Modifier, onAdd: () -> Unit, onKeys: () -> Unit) {
    CardSurface(modifier) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            IconTile(
                Icons.Rounded.Terminal, container = MaterialTheme.colorScheme.primaryContainer,
                tint = MaterialTheme.colorScheme.primary, size = 56.dp,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.hosts_empty_title), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.hosts_empty), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onKeys) { Text(stringResource(R.string.ssh_keys)) }
                Button(onClick = onAdd) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.host_add))
                }
            }
        }
    }
}

@Composable
private fun PeerRow(p: TailscaleManager.Peer, onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(if (p.online) Brand.Ok else Brand.Offline, size = 10.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${p.ip} · ${p.os}", fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.add), tint = MaterialTheme.colorScheme.primary)
    }
}

/** Tile colors for hosts: one per host, kept across launches (from its id), so a long list scans by color. */
private val HostHues = listOf(
    Brand.Teal, Color(0xFF60A5FA), Color(0xFFA78BFA), Color(0xFFFBBF24), Color(0xFFF472B6), Color(0xFF34D399),
)

internal fun hostHue(id: String): Color = HostHues[Math.floorMod(id.hashCode(), HostHues.size)]
