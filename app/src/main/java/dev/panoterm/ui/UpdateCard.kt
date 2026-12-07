package dev.panoterm.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.panoterm.App
import dev.panoterm.BuildConfig
import dev.panoterm.R
import dev.panoterm.net.UpdateChecker
import dev.panoterm.net.UpdateChecker.State
import java.util.Locale

/** Update status card on the host list and in settings. Hidden when there is nothing to show. */
@Composable
fun UpdateCard(app: App) {
    val ctx = LocalContext.current
    val s by app.updates.state.collectAsState()
    val sessions by app.sessions.sessions.collectAsState()
    UpdatePanel(
        state = s,
        sessionsOpen = sessions.isNotEmpty(),
        onDownload = app.updates::download,
        onInstall = app.updates::install,
        onDismiss = app.updates::dismiss,
        onOpen = { url -> ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) },
        onAllow = {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${ctx.packageName}".toUri()))
        },
    )
}

/**
 * Stateless update card: one layout for every step so the card does not jump around.
 *
 *  [icon]  PanoTerm 1.7.1  (status)
 *          supporting line
 *          progress / verification row
 *                               secondary  [Primary]
 */
@Composable
fun UpdatePanel(
    state: State,
    sessionsOpen: Boolean,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: (url: String) -> Unit,
    onAllow: () -> Unit,
) {
    if (state is State.Idle) return
    val c = MaterialTheme.colorScheme
    val failed = state is State.Failed
    val version = when (state) {
        is State.Available -> state.u.version
        is State.Downloading -> state.u.version
        is State.Ready -> state.u.version
        is State.NeedsPermission -> state.u.version
        is State.Installing -> state.u.version
        is State.Failed -> state.u?.version
        State.Idle -> null
    }

    CardSurface(Modifier.animateContentSize()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                LeadingIcon(
                    when (state) {
                        is State.Available -> Icons.Rounded.SystemUpdate
                        is State.Downloading -> Icons.Rounded.Downloading
                        is State.Ready -> Icons.Rounded.VerifiedUser
                        is State.NeedsPermission -> Icons.Rounded.GppMaybe
                        is State.Installing -> Icons.Rounded.InstallMobile
                        else -> Icons.Rounded.ErrorOutline
                    },
                    container = if (failed) c.errorContainer else c.primaryContainer,
                    tint = if (failed) c.onErrorContainer else c.onPrimaryContainer,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (version != null) "PanoTerm $version" else stringResource(R.string.upd_title_failed),
                            style = MaterialTheme.typography.titleMedium,
                            color = c.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                        StatusPill(state)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        supporting(state, sessionsOpen),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (failed) c.error else c.onSurfaceVariant,
                    )
                }
            }

            // Progress or verification, aligned with the text column.
            Column(Modifier.padding(start = 54.dp)) {
                when (state) {
                    is State.Downloading -> {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { state.percent / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            strokeCap = StrokeCap.Round,
                            trackColor = c.surfaceContainerHighest,
                            drawStopIndicator = {},
                        )
                        Spacer(Modifier.height(6.dp))
                        Row {
                            Meta(sizeLine(state.done, state.total.takeIf { it > 0 } ?: state.u.apkSize), Modifier.weight(1f))
                            Meta("${state.percent}%")
                        }
                    }
                    is State.Installing -> {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            strokeCap = StrokeCap.Round,
                            trackColor = c.surfaceContainerHighest,
                        )
                    }
                    is State.Ready, is State.NeedsPermission -> {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.VerifiedUser, null, Modifier.size(14.dp), tint = okColor())
                            Spacer(Modifier.width(6.dp))
                            Meta(stringResource(R.string.upd_verified))
                        }
                    }
                    else -> {}
                }
            }

            // Actions: secondary text buttons, then one filled primary at the end.
            val actions: List<Pair<String, () -> Unit>> = when (state) {
                is State.Available -> listOf(
                    stringResource(R.string.upd_later) to onDismiss,
                    stringResource(R.string.upd_changes) to { onOpen(state.u.url) },
                    stringResource(R.string.upd_get) to onDownload,
                )
                is State.Ready -> listOf(
                    stringResource(R.string.upd_later) to onDismiss,
                    stringResource(R.string.upd_install_now) to onInstall,
                )
                is State.NeedsPermission -> listOf(
                    stringResource(R.string.upd_retry_install) to onInstall,
                    stringResource(R.string.upd_go_allow) to onAllow,
                )
                is State.Failed -> listOfNotNull(
                    stringResource(R.string.close) to onDismiss,
                    stringResource(R.string.upd_manual) to { onOpen(UpdateChecker.RELEASES) },
                    if (state.u != null) stringResource(R.string.upd_retry) to onDownload else null,
                )
                else -> emptyList()
            }
            if (actions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    actions.dropLast(1).forEach { (label, onClick) -> TextButton(onClick = onClick) { Text(label) } }
                    Spacer(Modifier.width(4.dp))
                    val (label, onClick) = actions.last()
                    Button(onClick = onClick) { Text(label) }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun LeadingIcon(icon: ImageVector, container: Color, tint: Color) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(container),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun StatusPill(state: State) {
    val (text, color) = when (state) {
        is State.Available -> stringResource(R.string.upd_badge_new) to Brand.Working
        is State.Downloading -> stringResource(R.string.upd_badge_downloading) to Brand.Working
        is State.Ready -> stringResource(R.string.upd_badge_ready) to Brand.Ok
        is State.NeedsPermission -> stringResource(R.string.upd_badge_permission) to Brand.Waiting
        is State.Installing -> stringResource(R.string.upd_badge_installing) to Brand.Working
        is State.Failed -> stringResource(R.string.upd_badge_failed) to Brand.Danger
        State.Idle -> return
    }
    Pill(text, color)
}

/** Small secondary text with even-width digits, so a ticking progress line does not wobble. */
@Composable
private fun Meta(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** The status green, darkened on the light theme's white like [Pill]. */
@Composable
private fun okColor() = if (pano.dark) Brand.Ok else lerp(Brand.Ok, Color.Black, 0.45f)

@Composable
private fun supporting(state: State, sessionsOpen: Boolean): String = when (state) {
    is State.Available -> stringResource(R.string.upd_available_sub, BuildConfig.VERSION_NAME, mb(state.u.apkSize))
    is State.Downloading -> stringResource(R.string.upd_downloading_sub)
    is State.Ready -> stringResource(if (sessionsOpen) R.string.upd_ready_note else R.string.upd_ready_sub)
    is State.NeedsPermission -> stringResource(R.string.upd_need_perm)
    is State.Installing -> stringResource(R.string.upd_installing_sub)
    is State.Failed -> state.message
    State.Idle -> ""
}

private fun mb(bytes: Long) = if (bytes > 0) String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0) else "—"

private fun sizeLine(done: Long, total: Long) =
    if (total > 0) String.format(Locale.ROOT, "%.1f / %.1f MB", done / 1_048_576.0, total / 1_048_576.0)
    else String.format(Locale.ROOT, "%.1f MB", done / 1_048_576.0)
