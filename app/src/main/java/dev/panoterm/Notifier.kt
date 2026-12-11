package dev.panoterm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import dev.panoterm.term.ApprovalPrompt
import dev.panoterm.term.NotifyActionReceiver

object Notifier {
    const val CH_SESSION = "session"
    const val CH_AGENT = "agent"
    const val ID_SERVICE = 1
    const val EXTRA_SESSION = "sessionId"
    const val EXTRA_HOST = "hostId"

    /** Android shows at most three action buttons on a notification. */
    private const val MAX_ACTIONS = 3
    private const val LABEL_MAX = 24

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SESSION, ctx.getString(R.string.ch_session), NotificationManager.IMPORTANCE_LOW).apply {
                description = ctx.getString(R.string.ch_session_desc)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_AGENT, ctx.getString(R.string.ch_agent), NotificationManager.IMPORTANCE_HIGH).apply {
                description = ctx.getString(R.string.ch_agent_desc)
            }
        )
    }

    fun openSessionIntent(ctx: Context, sessionId: String?): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (sessionId != null) IntentToken.add(ctx, i.putExtra(EXTRA_SESSION, sessionId))
        return PendingIntent.getActivity(
            ctx, sessionId?.hashCode() ?: 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** One notification per session (a newer one replaces the older). */
    fun agentId(sessionId: String) = 0x1000 + (sessionId.hashCode() and 0xfff)

    fun isShowing(ctx: Context, sessionId: String): Boolean = runCatching {
        ctx.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == agentId(sessionId) }
    }.getOrDefault(false)

    fun cancelAgent(ctx: Context, sessionId: String) =
        NotificationManagerCompat.from(ctx).cancel(agentId(sessionId))

    /**
     * Posts (or replaces) the session's notification.
     * [actions]: add buttons that answer from the notification: the choices of [prompt] when an
     * approval prompt is on screen, otherwise a reply box. [silent]: update without sound or
     * vibration (adding buttons to a notification that was just shown).
     */
    fun agent(
        ctx: Context,
        sessionId: String,
        title: String,
        body: String,
        prompt: ApprovalPrompt? = null,
        actions: Boolean = false,
        silent: Boolean = false,
    ) {
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val b = NotificationCompat.Builder(ctx, CH_AGENT)
            .setSmallIcon(R.drawable.ic_stat_panoterm)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openSessionIntent(ctx, sessionId))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
        if (actions) {
            // A checkbox menu needs toggling and then submitting: answer it in the app.
            if (prompt != null) { if (!prompt.multi) addChoices(ctx, b, sessionId, prompt) } else addReply(ctx, b, sessionId)
        }
        NotificationManagerCompat.from(ctx).notify(agentId(sessionId), b.build())
    }

    private fun addChoices(ctx: Context, b: NotificationCompat.Builder, sessionId: String, p: ApprovalPrompt) {
        val choices = p.options.take(MAX_ACTIONS)
        choices.forEachIndexed { i, (n, label) ->
            b.addAction(action(ctx, sessionId, i, "$n. ${short(label)}", NotifyActionReceiver.KIND_CHOOSE, n, p.key))
        }
        // Room left (a two-choice prompt): Esc to cancel, as on the in-app approval bar.
        if (choices.size < MAX_ACTIONS) {
            b.addAction(action(ctx, sessionId, choices.size, "Esc", NotifyActionReceiver.KIND_ESC, "\u001b", p.key))
        }
    }

    private fun action(ctx: Context, sessionId: String, slot: Int, label: String, kind: String, value: String, key: String) =
        NotificationCompat.Action.Builder(0, label, broadcast(ctx, sessionId, slot, kind, mutable = false) {
            putExtra(NotifyActionReceiver.EXTRA_VALUE, value)
            putExtra(NotifyActionReceiver.EXTRA_PROMPT, key)
        })
            // Answering sends keys to a server: never from a locked phone.
            .setAuthenticationRequired(true)
            .build()

    private fun addReply(ctx: Context, b: NotificationCompat.Builder, sessionId: String) {
        val input = RemoteInput.Builder(NotifyActionReceiver.EXTRA_REPLY)
            .setLabel(ctx.getString(R.string.notify_reply_hint))
            .build()
        // RemoteInput fills the intent in: this PendingIntent has to be mutable (explicit target).
        val pi = broadcast(ctx, sessionId, MAX_ACTIONS, NotifyActionReceiver.KIND_REPLY, mutable = true) {}
        b.addAction(
            NotificationCompat.Action.Builder(0, ctx.getString(R.string.notify_reply), pi)
                .addRemoteInput(input)
                .setAllowGeneratedReplies(false)
                .setAuthenticationRequired(true)
                .build()
        )
    }

    private fun broadcast(
        ctx: Context, sessionId: String, slot: Int, kind: String, mutable: Boolean, extras: Intent.() -> Unit,
    ): PendingIntent {
        val i = Intent(ctx, NotifyActionReceiver::class.java)
            .setAction(NotifyActionReceiver.ACTION)
            .putExtra(EXTRA_SESSION, sessionId)
            .putExtra(NotifyActionReceiver.EXTRA_KIND, kind)
            .apply(extras)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(ctx, agentId(sessionId) * 8 + slot, i, flags)
    }

    private fun short(s: String): String = s.trim().let { if (it.length <= LABEL_MAX) it else it.take(LABEL_MAX - 1) + "…" }
}
