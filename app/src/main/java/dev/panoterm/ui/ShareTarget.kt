package dev.panoterm.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.panoterm.App
import dev.panoterm.R
import dev.panoterm.data.Host
import dev.panoterm.term.TermSession

/**
 * Where a file shared from another app goes. With exactly one open session it goes there
 * without asking; otherwise the user picks an open session (last viewed first) or a host to
 * connect to.
 */
@Composable
fun ShareTarget(
    app: App,
    lastSessionId: String?,
    onSession: (TermSession) -> Unit,
    onHost: (Host) -> Unit,
    onDismiss: () -> Unit,
) {
    val sessions by app.sessions.sessions.collectAsState()
    val hosts by app.hosts.hosts.collectAsState()
    // Extra sessions (one-off commands) aren't places to send to.
    val targets = sessions.filter { it.label == null }.sortedByDescending { it.id == lastSessionId }
    val open = targets.map { it.host.id }.toSet()
    val others = hosts.filter { it.hasAuth && it.id !in open }

    if (targets.size == 1) {
        LaunchedEffect(Unit) { onSession(targets[0]) }
        return
    }
    if (targets.isEmpty() && others.isEmpty()) {
        val ctx = LocalContext.current
        val msg = stringResource(R.string.share_no_hosts)
        LaunchedEffect(Unit) {
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            onDismiss()
        }
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_title)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                if (targets.isNotEmpty()) {
                    item { Section(stringResource(R.string.hosts_open_sessions)) }
                    items(targets, key = { "s-" + it.id }) { s -> SessionTarget(s) { onSession(s) } }
                }
                if (others.isNotEmpty()) {
                    item { Section(stringResource(R.string.share_connect)) }
                    items(others, key = { "h-" + it.id }) { h ->
                        Row(Modifier.fillMaxWidth().clickable { onHost(h) }.padding(vertical = 10.dp)) {
                            Spacer(Modifier.width(18.dp))
                            Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun SessionTarget(s: TermSession, onClick: () -> Unit) {
    val agent by s.agent.collectAsState()
    val st by s.state.collectAsState()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        // Same colors as the status tabs: working, waiting for input, idle.
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (st == TermSession.State.CONNECTED) agentColor(agent) else Color(0xFF9E9E9E)))
        Spacer(Modifier.width(8.dp))
        Text(
            s.host.title + (s.tmuxName()?.let { " · tmux $it" } ?: ""),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}
