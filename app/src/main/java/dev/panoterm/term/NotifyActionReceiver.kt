package dev.panoterm.term

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import dev.panoterm.App
import dev.panoterm.Notifier
import dev.panoterm.R

/**
 * Buttons on a session's notification: answer an approval prompt (1 / 2 / 3 / Esc) or reply with
 * a prompt, without opening the app. Not exported; only the app's own PendingIntents reach it.
 */
class NotifyActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val sessionId = intent.getStringExtra(Notifier.EXTRA_SESSION) ?: return
        val app = ctx.applicationContext as App
        val s = app.sessions.get(sessionId)
        val title = s?.host?.title ?: "PanoTerm"
        fun fail(msg: Int) = Notifier.agent(app, sessionId, title, app.getString(msg), silent = true)

        if (s == null || s.state.value != TermSession.State.CONNECTED) return fail(R.string.notify_not_connected)
        when (intent.getStringExtra(EXTRA_KIND)) {
            KIND_CHOOSE, KIND_ESC -> {
                val value = intent.getStringExtra(EXTRA_VALUE) ?: return
                // The screen may have moved on (answered elsewhere, a new prompt): a "1" meant for
                // the old prompt must not approve a different one.
                if (s.prompt?.key != intent.getStringExtra(EXTRA_PROMPT)) return fail(R.string.notify_prompt_gone)
                s.send(value)
            }
            KIND_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(EXTRA_REPLY)?.toString()?.trim()
                if (text.isNullOrEmpty()) return Notifier.cancelAgent(app, sessionId)
                // Typed text would land in the choice list instead of the input box.
                if (s.prompt != null) return fail(R.string.notify_prompt_open)
                s.submit(text)
            }
            else -> return
        }
        s.activity.seen()
        Notifier.cancelAgent(app, sessionId)
    }

    companion object {
        const val ACTION = "dev.panoterm.NOTIFY_ACTION"
        const val EXTRA_KIND = "kind"
        const val EXTRA_VALUE = "value"
        const val EXTRA_PROMPT = "prompt"
        const val EXTRA_REPLY = "reply"
        const val KIND_CHOOSE = "choose"
        const val KIND_ESC = "esc"
        const val KIND_REPLY = "reply"
    }
}
