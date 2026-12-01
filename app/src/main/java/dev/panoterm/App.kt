package dev.panoterm

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.panoterm.data.HostRepository
import dev.panoterm.data.KeyRepository
import dev.panoterm.data.KnownHosts
import dev.panoterm.data.Settings
import dev.panoterm.diag.DiagLog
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
        DiagLog.init(this)
        DiagLog.installCrashHandler()
        DiagLog.i("app", "start ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${android.os.Build.VERSION.RELEASE}")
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
        tailscale.start()
        DiagLog.onVerboseChanged = { tailscale.setDebugLogs(it) }

        // Update steps, for "the update never installs" reports.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            updates.state.collect { st ->
                when (st) {
                    is dev.panoterm.net.UpdateChecker.State.Downloading -> if (st.percent == 0) DiagLog.i("update", "downloading ${st.u.version}")
                    is dev.panoterm.net.UpdateChecker.State.Failed -> DiagLog.w("update", "failed: ${st.message}")
                    is dev.panoterm.net.UpdateChecker.State.Available -> DiagLog.i("update", "available ${st.u.version}")
                    is dev.panoterm.net.UpdateChecker.State.Ready -> DiagLog.i("update", "ready ${st.u.version}")
                    is dev.panoterm.net.UpdateChecker.State.NeedsPermission -> DiagLog.i("update", "needs install permission")
                    is dev.panoterm.net.UpdateChecker.State.Installing -> DiagLog.i("update", "installing ${st.u.version}")
                    dev.panoterm.net.UpdateChecker.State.Idle -> {}
                }
            }
        }

        // A downloaded update waits until the last SSH session is closed.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            sessions.sessions.collect { if (it.isEmpty()) updates.maybeAuto() }
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: Activity) {
                if (started == 0) DiagLog.d("app") { "foreground" }
                started++; isForeground = true
                if (settings.current.updateCheck) updates.check()
            }
            override fun onActivityStopped(a: Activity) {
                started--; isForeground = started > 0
                if (started == 0) DiagLog.d("app") { "background" }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DiagLog.d("app") { "trim memory level=$level" }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        DiagLog.w("app", "low memory")
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
