package dev.panoterm.diag

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The app's own activity log, for bug reports. Kept on the device only, in two rotating files.
 *
 * Basic records ([i], [w], [e]) are state changes and errors: connect / disconnect / reconnect,
 * Tailscale state, terminal emulator errors, notifications. Detailed records ([d], and tailscaled's
 * backend log) are written while detailed logging is on: the default for now, while the app is
 * young and every report should carry as much as possible. The user can switch it off.
 *
 * Never log terminal output, typed input, passwords or keys. Host names and addresses are
 * hidden again by [Redact] before a report leaves the device, but don't rely on that: log a
 * session's short id ([tag]) instead of its address.
 */
object DiagLog {
    /** Total size of the two files. */
    private const val BASIC_MAX = 1L shl 20
    private const val VERBOSE_MAX = 8L shl 20
    const val VERBOSE_DEFAULT = true

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-log").apply { isDaemon = true } }
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var dir: File? = null
    private var prefs: android.content.SharedPreferences? = null

    // io thread only: the open log file, its size, and lines not yet flushed.
    private var out: java.io.Writer? = null
    private var size = 0L
    private val queued = java.util.concurrent.atomic.AtomicInteger()

    /** Detailed logging (persists; on by default). */
    @Volatile var verbose = VERBOSE_DEFAULT
        private set
    /** Called when detailed logging is switched on or off. */
    @Volatile var onVerboseChanged: ((Boolean) -> Unit)? = null

    fun init(ctx: Context) {
        val d = File(ctx.filesDir, "diag").apply { mkdirs() }
        dir = d
        prefs = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE)
        verbose = prefs!!.getBoolean("verbose", VERBOSE_DEFAULT)
    }

    fun setVerbose(on: Boolean) {
        if (verbose == on) return
        verbose = on
        prefs?.edit { putBoolean("verbose", on) }
        i("diag", if (on) "detailed logging on" else "detailed logging off")
        onVerboseChanged?.invoke(on)
    }

    fun i(tag: String, msg: String) = write('I', tag, msg)
    fun w(tag: String, msg: String) = write('W', tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) =
        write('E', tag, if (t == null) msg else "$msg: ${t.javaClass.simpleName}: ${t.message}")

    /** Detailed record: dropped unless detailed logging is on. [msg] is built only when it is. */
    inline fun d(tag: String, msg: () -> String) { if (verbose) write('D', tag, msg()) }

    /** Short, stable label for a session in the log (never its address). */
    fun tag(id: String) = id.take(4)

    private fun stamp() = synchronized(time) { time.format(Date()) }

    fun write(level: Char, tag: String, msg: String) {
        val line = "${stamp()} $level/$tag: ${msg.replace('\n', ' ')}\n"
        if (dev.panoterm.BuildConfig.DEBUG) android.util.Log.println(android.util.Log.INFO, "Pano/$tag", msg)
        if (dir == null) return
        queued.incrementAndGet()
        io.execute {
            runCatching { append(line) }
            // Flush once the burst is written (Tailscale logs come in bursts), not per line.
            if (queued.decrementAndGet() == 0) runCatching { out?.flush() }
        }
    }

    /** io thread. Appends to log.txt, rotating it to log.1.txt at half the size limit. */
    private fun append(line: String) {
        val d = dir ?: return
        val max = if (verbose) VERBOSE_MAX else BASIC_MAX
        if (out == null) {
            val f = File(d, "log.txt")
            size = f.length()
            out = java.io.BufferedWriter(java.io.FileWriter(f, true), 16 shl 10)
        }
        if (size > max / 2) {
            closeOut()
            File(d, "log.txt").renameTo(File(d, "log.1.txt"))
            size = 0
            out = java.io.BufferedWriter(java.io.FileWriter(File(d, "log.txt"), true), 16 shl 10)
        }
        out!!.write(line)
        size += line.length // chars, close enough to bytes for a size limit
    }

    private fun closeOut() {
        runCatching { out?.close() }
        out = null
    }

    /** Everything recorded, oldest first. Blocks until earlier writes are on disk. */
    fun read(): String {
        val d = dir ?: return ""
        runCatching { io.submit { runCatching { out?.flush() } }.get() }
        return listOf("log.1.txt", "log.txt").joinToString("") { runCatching { File(d, it).readText() }.getOrDefault("") }
    }

    fun clear() {
        val d = dir ?: return
        io.execute {
            closeOut()
            File(d, "log.txt").delete()
            File(d, "log.1.txt").delete()
        }
    }

    // ---- crashes ----

    private val crashFile get() = dir?.let { File(it, "crash.txt") }

    /** Saves the stack trace of an uncaught exception, then lets the app die as usual. */
    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, ex ->
            runCatching {
                val text = buildString {
                    append(synchronized(time) { time.format(Date()) }).append(" thread=").append(th.name).append('\n')
                    append("version=").append(dev.panoterm.BuildConfig.VERSION_NAME).append('\n')
                    append(ex.stackTraceToString())
                }
                crashFile?.writeText(text)
                // The process is about to end: write the last line and flush, waiting briefly.
                val line = "${stamp()} E/crash: ${ex.javaClass.name}: ${ex.message?.replace('\n', ' ')}\n"
                io.submit { runCatching { append(line); out?.flush() } }.get(1, java.util.concurrent.TimeUnit.SECONDS)
            }
            prev?.uncaughtException(th, ex)
        }
    }

    /** The last crash not yet reported or dismissed, or null. */
    fun pendingCrash(): String? = crashFile?.takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    fun clearCrash() { crashFile?.delete() }
}
