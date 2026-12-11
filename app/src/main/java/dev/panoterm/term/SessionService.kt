package dev.panoterm.term

import dev.panoterm.R
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.panoterm.Notifier
import android.annotation.SuppressLint

/**
 * Keeps the process (and the embedded Tailscale node) alive while SSH sessions
 * are open, so Claude keeps streaming and keepalives keep running in the background.
 */
class SessionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())

    // The lock is taken with a timeout as a safety net, then re-armed every hour for
    // as long as sessions are open. Previously it was acquired once for 6h and never
    // renewed, so after 6h the CPU slept with the screen off, keepalives stalled and
    // the session dropped with "keepalive timeout".
    private val renew = object : Runnable {
        override fun run() {
            wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
            main.postDelayed(this, WAKE_LOCK_RENEW_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // InlinedApi: FOREGROUND_SERVICE_TYPE_SPECIAL_USE is an API 34 constant. On 29-33
    // ServiceCompat passes it through to startForeground, and the system only checks that it
    // is a subset of the manifest's foregroundServiceType, which aapt compiled to the same bit.
    // Left as is: changing the type passed on Android 12-13 can't be verified without devices.
    @SuppressLint("InlinedApi")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val count = intent?.getIntExtra(EXTRA_COUNT, 1) ?: 1
        val n = NotificationCompat.Builder(this, Notifier.CH_SESSION)
            .setSmallIcon(dev.panoterm.R.drawable.ic_stat_panoterm)
            .setContentTitle("PanoTerm")
            .setContentText(getString(R.string.service_sessions, count))
            .setOngoing(true)
            .setContentIntent(Notifier.openSessionIntent(this, null))
            .build()
        ServiceCompat.startForeground(
            this, Notifier.ID_SERVICE, n,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
        )
        running = java.lang.ref.WeakReference(this)
        applyWakeLock()
        return START_NOT_STICKY
    }

    /**
     * Holds the partial wake lock only while a session is connected, connecting or waiting to
     * reconnect. Tabs whose connection is closed for good keep the service (and their scrollback)
     * but no longer keep the CPU awake: there is nothing to keep alive.
     */
    private fun applyWakeLock() {
        if (live) {
            if (wakeLock == null) {
                // Partial wake lock: keeps the CPU running for SSH keepalives while the screen is off.
                wakeLock = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PanoTerm:ssh")
                    .apply { setReferenceCounted(false) }
                renew.run()
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        main.removeCallbacks(renew)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        if (running?.get() === this) running = null
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_COUNT = "count"
        private const val WAKE_LOCK_TIMEOUT_MS = 2 * 60 * 60 * 1000L
        private const val WAKE_LOCK_RENEW_MS = 60 * 60 * 1000L

        /** The running service, if any. Main thread only. */
        private var running: java.lang.ref.WeakReference<SessionService>? = null
        /** Some session needs the CPU awake (see [applyWakeLock]). Main thread only. */
        private var live = false
        private var shownCount = -1

        /**
         * Main thread. [openSessions] is the number of tabs (shown in the notification), [anyLive]
         * whether one of them is connected, connecting or about to reconnect.
         */
        fun update(ctx: Context, openSessions: Int, anyLive: Boolean) {
            live = anyLive
            val i = Intent(ctx, SessionService::class.java)
            if (openSessions <= 0) {
                shownCount = -1
                ctx.stopService(i)
                return
            }
            val svc = running?.get()
            // A connection that drops or comes back only changes the wake lock: no new start
            // request, which Android 12+ may refuse while the app is in the background.
            if (svc != null && openSessions == shownCount) {
                svc.applyWakeLock()
                return
            }
            shownCount = openSessions
            i.putExtra(EXTRA_COUNT, openSessions)
            runCatching { ctx.startForegroundService(i) }
        }
    }
}
