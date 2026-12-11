package dev.panoterm

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.panoterm.data.HostRepository
import dev.panoterm.data.KeyRepository
import dev.panoterm.data.KnownHosts
import dev.panoterm.data.Settings
import dev.panoterm.net.TailscaleManager
import dev.panoterm.term.SessionManager
import java.io.File
import kotlinx.coroutines.launch

class App : Application() {
    lateinit var hosts: HostRepository
    lateinit var keys: KeyRepository
    lateinit var knownHosts: KnownHosts
    lateinit var settings: Settings
    lateinit var tailscale: TailscaleManager
    lateinit var sessions: SessionManager
    lateinit var snippets: dev.panoterm.data.Snippets
    lateinit var drafts: dev.panoterm.data.Drafts
    lateinit var updates: dev.panoterm.net.UpdateChecker

    /** True while any activity is started (visible). */
    @Volatile var isForeground = false
        private set

    /** Session currently shown on the terminal screen, if any. */
    @Volatile var visibleSessionId: String? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        removeDiagnostics()
        Notifier.createChannels(this)
        hosts = HostRepository(File(filesDir, "hosts.json"))
        keys = KeyRepository(File(filesDir, "keys"))
        knownHosts = KnownHosts(File(filesDir, "known_hosts"))
        settings = Settings(this)
        snippets = dev.panoterm.data.Snippets(this)
        drafts = dev.panoterm.data.Drafts(this)
        updates = dev.panoterm.net.UpdateChecker(this)
        tailscale = TailscaleManager(this)
        sessions = SessionManager(this)
        tailscale.onNetworkAvailable = { sessions.onNetworkAvailable() }
        hosts.onChanged = { sessions.onHostChanged(it) }
        tailscale.init()
        // The node starts when it is needed: now if Tailscale is set up or a host uses it, else
        // when the user turns it on or a tailnet host connects (TermSession.waitForTailscale).
        if (tailscale.wasUsed || hosts.hosts.value.any { it.useTailnet }) tailscale.start()


        // A downloaded update waits until the last SSH session is closed.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            sessions.sessions.collect { if (it.isEmpty()) updates.maybeAuto() }
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: Activity) {
                started++; isForeground = true
                if (settings.current.updateCheck) updates.check()
            }
            override fun onActivityStopped(a: Activity) {
                started--; isForeground = started > 0
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }


    /** The diagnostic log and bug report are gone: remove what earlier versions left behind. */
    private fun removeDiagnostics() {
        val dir = File(filesDir, "diag")
        if (!dir.exists()) return
        dir.deleteRecursively()
        File(cacheDir, "diag").deleteRecursively()
        deleteSharedPreferences("diag")
        deleteSharedPreferences("bug_report")
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
