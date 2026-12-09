package dev.panoterm.net

import dev.panoterm.str
import dev.panoterm.R
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.panoterm.App
import dev.panoterm.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import androidx.core.content.edit

/**
 * Self-updater for GitHub-distributed builds.
 *
 *  check()  → GET releases/latest (anonymous, nothing about the user is sent)
 *  download → APK into cacheDir, verify SHA-256 (GitHub asset digest) and that the APK is
 *             signed with the SAME certificate as the installed app
 *  install  → PackageInstaller session with USER_ACTION_NOT_REQUIRED: after the first
 *             confirmed self-update Android 12+ lets the app update itself silently.
 *
 * Installing kills the app (Android does not reopen it) and drops SSH sessions, so
 * automatic installs wait until no session is open.
 *
 * download() and install() are single-flight: several triggers (the user's tap, the
 * auto-update check on start, the "sessions closed" watcher) can fire at once, and two
 * downloads into the same file delete each other's result.
 */
class UpdateChecker(private val ctx: Context) {
    data class Update(val version: String, val url: String, val apkUrl: String = "", val apkSize: Long = 0, val sha256: String = "")

    sealed interface State {
        data object Idle : State
        data class Available(val u: Update) : State
        data class Downloading(val u: Update, val percent: Int, val done: Long = 0, val total: Long = 0) : State
        data class Ready(val u: Update, val file: File) : State
        data class NeedsPermission(val u: Update, val file: File) : State
        data class Installing(val u: Update) : State
        data class Failed(val u: Update?, val message: String) : State
    }

    private val prefs = ctx.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(ctx.cacheDir, "updates")
    private val lock = Any()
    private var downloadJob: Job? = null // guarded by lock
    /** The user cancelled the system's confirm dialog: wait for their tap instead of asking again. */
    @Volatile private var autoInstallHeld = false

    init {
        // Off the main thread: verify() hashes the whole APK, and this runs during App.onCreate.
        scope.launch {
            val u = cached()
            // Keep only the APK of the pending update (exact name: "1.3.1" must not keep "1.3.10").
            val keep = u?.let { apkFile(it).name }
            dir.listFiles()?.forEach { if (it.name != keep) it.delete() }
            if (u != null) {
                val f = apkFile(u)
                val st = if (f.exists() && verify(u, f) == null) State.Ready(u, f) else State.Available(u)
                _state.compareAndSet(State.Idle, st)
            }
        }
    }

    private fun apkFile(u: Update) = File(dir, "PanoTerm-${u.version}.apk")

    private fun cached(): Update? {
        val v = prefs.getString("version", null) ?: return null
        if (!isNewer(v, BuildConfig.VERSION_NAME)) return null
        return Update(
            v, prefs.getString("url", RELEASES)!!, prefs.getString("apkUrl", "")!!,
            prefs.getLong("apkSize", 0), prefs.getString("sha256", "")!!,
        )
    }

    private val settings get() = App.instance.settings.current

    /** Checks at most every 6 hours unless [force]. */
    fun check(force: Boolean = false) {
        // Back from the "install unknown apps" settings screen: continue the install.
        (_state.value as? State.NeedsPermission)?.let { if (ctx.packageManager.canRequestPackageInstalls()) install() }
        val last = prefs.getLong("checkedAt", 0)
        if (!force && System.currentTimeMillis() - last < 6 * 3600_000L) { maybeAuto(); return }
        scope.launch {
            try {
                val c = URL(BuildConfig.UPDATE_API).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "PanoTerm")
                val o = JSONObject(c.inputStream.use { it.readBytes().decodeToString() })
                val tag = o.optString("tag_name").removePrefix("v")
                var apkUrl = ""; var size = 0L; var sha = ""
                o.optJSONArray("assets")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url")
                            size = a.optLong("size")
                            sha = a.optString("digest").removePrefix("sha256:")
                            break
                        }
                    }
                }
                prefs.edit {
                    putLong("checkedAt", System.currentTimeMillis())
                    putString("version", tag)
                    putString("url", o.optString("html_url", RELEASES))
                    putString("apkUrl", apkUrl)
                    putLong("apkSize", size)
                    putString("sha256", sha)
                }
                val u = cached()
                synchronized(lock) {
                    val cur = _state.value
                    when {
                        u == null -> { if (cur !is State.Installing) _state.value = State.Idle; return@launch }
                        // Already downloading, downloaded or installing this version: keep it.
                        cur.inFlight() && cur.version() == u.version -> {}
                        else -> _state.value = State.Available(u)
                    }
                }
                maybeAuto()
            } catch (e: Exception) {
                if (force) _state.value = State.Failed(null, str(R.string.upd_check_failed, e.message ?: e.toString()))
            }
        }
    }

    /** Auto mode: download (Wi-Fi only if configured), then install when no session is open. */
    fun maybeAuto() {
        if (!settings.autoUpdate) return
        when (val s = _state.value) {
            is State.Available -> if (!settings.updateWifiOnly || onUnmeteredNetwork()) download()
            is State.Ready -> if (App.instance.sessions.sessions.value.isEmpty()) install(auto = true)
            else -> {}
        }
    }

    private fun onUnmeteredNetwork(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun download(): Unit = synchronized(lock) {
        if (downloadJob?.isActive == true) return
        val u = when (val s = _state.value) {
            is State.Available -> s.u
            is State.Failed -> s.u ?: return
            else -> return
        }
        if (u.apkUrl.isBlank()) { _state.value = State.Failed(u, str(R.string.upd_no_apk)); return }
        // Claim the download before any I/O so a second trigger sees it is already running.
        _state.value = State.Downloading(u, 0, 0, u.apkSize)
        downloadJob = scope.launch {
            val f = apkFile(u)
            // Already downloaded and intact (e.g. found again after a restart): no need to fetch it again.
            if (f.exists() && verify(u, f) == null) { _state.value = State.Ready(u, f); maybeAuto(); return@launch }
            val tmp = File(dir, f.name + ".part")
            try {
                dir.mkdirs()
                val c = URL(u.apkUrl).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 30000
                c.setRequestProperty("User-Agent", "PanoTerm")
                val total = c.contentLengthLong.takeIf { it > 0 } ?: u.apkSize
                // Never write more than the release says (or 300 MB without a size): a broken or
                // hostile response must not fill the phone's storage.
                val limit = if (u.apkSize > 0) u.apkSize else 300L shl 20
                c.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done > limit) throw java.io.IOException(str(R.string.upd_too_big))
                            val pct = if (total > 0) (done * 100 / total).toInt() else 0
                            if (pct != lastPct) { lastPct = pct; _state.value = State.Downloading(u, pct, done, total) }
                        }
                    }
                }
                f.delete()
                if (!tmp.renameTo(f)) throw java.io.IOException(str(R.string.upd_save_failed))
                verify(u, f)?.let { err -> f.delete(); _state.value = State.Failed(u, err); return@launch }
                _state.value = State.Ready(u, f)
                maybeAuto()
            } catch (e: Exception) {
                tmp.delete()
                _state.value = State.Failed(u, str(R.string.upd_download_failed, e.message ?: e.toString()))
            }
        }
    }

    /** Returns an error message, or null when the APK is safe to install. */
    private fun verify(u: Update, f: File): String? {
        if (u.sha256.isNotBlank()) {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(u.sha256, ignoreCase = true)) return str(R.string.upd_bad_hash)
        }
        val pm = ctx.packageManager
        val archive = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return str(R.string.upd_bad_apk)
        if (archive.packageName != ctx.packageName) return str(R.string.upd_other_app)
        val mine = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        // Compare SHA-256 digests of the whole certificates (not a 32-bit hashCode).
        fun certs(info: android.content.pm.PackageInfo) = info.signingInfo?.apkContentsSigners
            ?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { x -> "%02x".format(x) } }
            ?.toSet()?.takeIf { it.isNotEmpty() }
        val a = certs(archive)
        val b = certs(mine)
        if (a == null || b == null || a != b) return str(R.string.upd_bad_sig)
        return null
    }

    /** [auto]: started by auto-update rather than the user's tap. */
    fun install(auto: Boolean = false) {
        if (auto && autoInstallHeld) return
        if (!auto) autoInstallHeld = false
        val (u, f) = synchronized(lock) {
            val (u, f) = when (val s = _state.value) {
                is State.Ready -> s.u to s.file
                is State.NeedsPermission -> s.u to s.file
                else -> return
            }
            if (!ctx.packageManager.canRequestPackageInstalls()) {
                _state.value = State.NeedsPermission(u, f)
                return
            }
            // Claimed before the session is created: a second tap or trigger does nothing.
            _state.value = State.Installing(u)
            u to f
        }
        scope.launch {
            try {
                val installer = ctx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(ctx.packageName)
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    setSize(f.length())
                }
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("base.apk", 0, f.length()).use { out ->
                        f.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val pi = PendingIntent.getBroadcast(
                        ctx, id, Intent(ctx, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_STATUS),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(pi.intentSender)
                }
            } catch (e: Exception) {
                _state.value = State.Failed(u, str(R.string.upd_install_failed, e.message ?: e.toString()))
            }
        }
    }

    /** Called by [UpdateReceiver] with a failed or cancelled install. */
    internal fun onInstallResult(status: Int, message: String?): Unit = synchronized(lock) {
        val u = (_state.value as? State.Installing)?.u
        val f = u?.let { apkFile(it) }
        _state.value = when {
            // The user closed the system's confirm dialog: the download is still good, offer it again.
            status == PackageInstaller.STATUS_FAILURE_ABORTED && f != null && f.exists() -> {
                autoInstallHeld = true
                State.Ready(u, f)
            }
            else -> State.Failed(u, str(R.string.upd_install_failed, message ?: str(R.string.unknown_error)))
        }
    }

    fun dismiss() { _state.value = State.Idle }

    companion object {
        /** Whether a download, a downloaded file or an install for this state's version is under way. */
        internal fun State.inFlight() =
            this is State.Downloading || this is State.Ready || this is State.NeedsPermission || this is State.Installing

        internal fun State.version(): String? = when (this) {
            is State.Available -> u.version
            is State.Downloading -> u.version
            is State.Ready -> u.version
            is State.NeedsPermission -> u.version
            is State.Installing -> u.version
            is State.Failed -> u?.version
            State.Idle -> null
        }

        const val REPO = "crossback2000/panoterm"
        const val RELEASES = "https://github.com/$REPO/releases"

        /**
         * Semver-ish comparison of "1.2.3" strings. A pre-release ("1.3.10-rc1", a test build)
         * is older than the same version without a suffix, so it updates to the final release.
         */
        fun isNewer(remote: String, local: String): Boolean {
            fun parts(s: String) = s.substringBefore('-').split('.').mapNotNull { it.toIntOrNull() }
            val r = parts(remote); val l = parts(local)
            for (i in 0 until maxOf(r.size, l.size)) {
                val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
                if (a != b) return a > b
            }
            return !remote.contains('-') && local.contains('-')
        }
    }
}
