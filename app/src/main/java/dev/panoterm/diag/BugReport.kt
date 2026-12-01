package dev.panoterm.diag

import android.content.Context
import android.os.Build
import dev.panoterm.App
import dev.panoterm.BuildConfig
import dev.panoterm.net.UpdateChecker
import java.net.URLEncoder

/** Builds the bug report the user previews and sends (always passed through [Redact]). */
object BugReport {
    data class Report(val environment: String, val state: String, val crash: String?, val logs: String) {
        /** The whole report, as saved to a file or copied. */
        fun full(): String = buildString {
            append("## Environment\n").append(environment).append("\n\n")
            append("## App state\n").append(state).append("\n\n")
            if (crash != null) append("## Crash\n").append(crash).append("\n\n")
            append("## Log\n").append(logs.ifBlank { "(empty)\n" })
        }
    }

    fun build(app: App, includeLogs: Boolean, includeCrash: Boolean): Report {
        val known = knownValues(app)
        fun r(s: String) = Redact.apply(s, known)
        val crash = if (includeCrash) DiagLog.pendingCrash()?.let(::r) else null
        return Report(
            environment = environment(app),
            state = r(state(app)),
            crash = crash,
            logs = if (includeLogs) r(DiagLog.read()) else "",
        )
    }

    /** Everything the app knows that names the user's servers, to hide wherever it shows up. */
    private fun knownValues(app: App): List<Redact.Known> = buildList {
        app.hosts.hosts.value.forEach { h ->
            add(Redact.Known(h.address, Redact.Kind.HOST))
            add(Redact.Known(h.name, Redact.Kind.NAME))
            add(Redact.Known(h.user, Redact.Kind.USER))
            add(Redact.Known(h.tmuxSession, Redact.Kind.NAME))
        }
        app.tailscale.peers.value.forEach { p ->
            add(Redact.Known(p.dns.trimEnd('.'), Redact.Kind.HOST))
            add(Redact.Known(p.name, Redact.Kind.HOST))
            add(Redact.Known(p.ip, Redact.Kind.HOST))
        }
    }

    private fun environment(ctx: Context): String {
        val webView = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.versionName }.getOrNull() ?: "?"
        val locale = ctx.resources.configuration.locales[0]?.toLanguageTag() ?: "?"
        return """
            PanoTerm ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})${if (BuildConfig.DEBUG) " debug" else ""}
            Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})
            Device: ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}
            WebView: $webView
            Locale: $locale
        """.trimIndent()
    }

    private fun state(app: App): String {
        val s = app.settings.current
        val ts = app.tailscale
        val peers = ts.peers.value
        val pm = app.getSystemService(android.os.PowerManager::class.java)
        val notif = androidx.core.app.NotificationManagerCompat.from(app).areNotificationsEnabled()
        return buildString {
            append("Tailscale: ${ts.state.value}, peers ${peers.size} (${peers.count { it.online }} online)\n")
            val sessions = app.sessions.sessions.value
            append("Sessions: ${sessions.size}\n")
            sessions.forEach { t ->
                val h = t.host
                append("  ${DiagLog.tag(t.id)}: ${t.state.value}")
                append(if (h.useTailnet) ", tailnet" else ", direct")
                append(if (h.usePassword) ", password" else ", key")
                if (h.tmux) append(", tmux") else append(", no tmux")
                if (t.noTmux.value) append(" (missing on server)")
                if (h.fixedCols > 0) append(", wide ${h.fixedCols} cols")
                t.reconnectIn.value?.let { append(", reconnect in ${it}s") }
                t.label?.let { append(", extra") }
                append('\n')
            }
            append("Hosts saved: ${app.hosts.hosts.value.size}\n")
            append("Notifications allowed: $notif\n")
            append("Battery optimization ignored: ${pm.isIgnoringBatteryOptimizations(app.packageName)}\n")
            append("Settings: renderer=${s.renderer}, appHangul=${s.appHangul}, hangulToggle=${s.hangulToggle}, ")
            append("approvalOverlay=${s.approvalOverlay}, notifyOnBell=${s.notifyOnBell}, notifyActions=${s.notifyActions}, ")
            append("autocomplete=${s.autocomplete}, agentTabs=${s.agentTabs}, remoteClipboard=${s.remoteClipboard}, ")
            append("capsAsCtrl=${s.capsAsCtrl}, volumeAsCtrl=${s.volumeAsCtrl}, twoFingerEsc=${s.twoFingerEsc}, ")
            append("biometricLock=${s.biometricLock}, keyAuth=${s.keyAuth}, autoUpdate=${s.autoUpdate}\n")
            append("Detailed logging: ${if (DiagLog.verbose) "on" else "off"}")
        }
    }

    const val ISSUE_TEMPLATE = "bug_report.yml"

    /** [complete]: the whole log fitted in the link (else only its newest lines did). */
    data class IssueLink(val url: String, val complete: Boolean)

    /**
     * New-issue link with the form's fields filled in. GitHub answers with a 500 ("Looks like
     * something went wrong!") when one request's link, Referer and cookies together pass about
     * 6,900 chars (measured 2026-12-01). A signed-in browser carries several KB of github.com
     * cookies, and a signed-out one goes through /login?return_to=<the link encoded again>
     * (2,000 chars became 2,800), whose address then rides along as the Referer when GitHub sends
     * the browser back after sign-in: a 2,000-char link failed there. So the link stays short —
     * the environment, then as many of the newest log lines as fit in [maxLength] — and the app
     * state, the whole log and where the saved files are go in the attached report.
     *
     * [attachHint] fills the form's Attachments field: a one-line pointer to the upload control
     * right where the user has to act (the field's own description is small grey text).
     */
    fun issueUrl(report: Report, title: String?, attachHint: String? = null, maxLength: Int = MAX_URL): IssueLink {
        val base = "https://github.com/${UpdateChecker.REPO}/issues/new?template=$ISSUE_TEMPLATE" +
            (if (title != null) "&title=" + enc(title.take(80)) else "") +
            "&environment=" + enc(report.environment) +
            (if (attachHint != null) "&attachments=" + enc(attachHint) else "")
        val room = maxLength - base.length - "&logs=".length
        // The crash's first lines come first (the exception), then the newest log lines.
        val crashPart = report.crash?.let { crashSummary(it, room) }.orEmpty()
        val tail = fitTail(report.logs, room - enc(crashPart).length)
        val logs = (crashPart + tail).trim()
        val complete = tail.length >= report.logs.length &&
            (report.crash == null || crashPart == crashSummary(report.crash, Int.MAX_VALUE) && report.crash.lines().size <= CRASH_LINES)
        return IssueLink(if (logs.isEmpty()) base else "$base&logs=${enc(logs)}", complete)
    }

    private const val CRASH_LINES = 14
    const val MAX_URL = 1000

    /** First lines of a stack trace (the exception and where it was thrown), as many as fit in [room]. */
    internal fun crashSummary(crash: String, room: Int): String {
        val head = "--- crash ---\n"
        val foot = "\n--- log ---\n"
        val out = mutableListOf<String>()
        var used = enc(head + foot).length
        for (line in crash.lines().take(CRASH_LINES)) {
            val cost = enc(line + "\n").length
            if (used + cost > room) break
            out += line
            used += cost
        }
        return if (out.isEmpty()) "" else head + out.joinToString("\n") + foot
    }

    /** The longest tail of [text] (whole lines) whose URL-encoded form fits in [room] chars. */
    internal fun fitTail(text: String, room: Int): String {
        if (room <= 0 || text.isEmpty()) return ""
        if (enc(text).length <= room) return text
        val lines = text.trimEnd('\n').lines()
        val out = ArrayDeque<String>()
        var used = enc("…\n").length
        for (line in lines.asReversed()) {
            val cost = enc(line + "\n").length
            if (used + cost > room) break
            out.addFirst(line)
            used += cost
        }
        return if (out.isEmpty()) "" else "…\n" + out.joinToString("\n")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
