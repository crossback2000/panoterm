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
 * Basic records (always on) are state changes and errors: connect / disconnect / reconnect,
 * Tailscale state, renderer fallbacks, notifications. Detailed records ([d]) are written only
 * while the user has detailed logging on, which switches itself off after [VERBOSE_MS].
 *
 * Never log terminal output, typed input, passwords or keys. Host names and addresses are
 * hidden again by [Redact] before a report leaves the device, but don't rely on that: log a
 * session's short id ([tag]) instead of its address.
 */
object DiagLog {
    const val VERBOSE_MS = 24 * 60 * 60 * 1000L
    /** Total size of the two files: about a few days of basic records. */
    private const val BASIC_MAX = 1L shl 20
    private const val VERBOSE_MAX = 8L shl 20

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-log").apply { isDaemon = true } }
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var dir: File? = null
    private var prefs: android.content.SharedPreferences? = null

    @Volatile private var verboseUntil = 0L
    /** Called when detailed logging turns on or off (also when it expires). */
    @Volatile var onVerboseChanged: ((Boolean) -> Unit)? = null

    fun init(ctx: Context) {
        val d = File(ctx.filesDir, "diag").apply { mkdirs() }
        dir = d
        prefs = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE)
        verboseUntil = prefs!!.getLong("verboseUntil", 0L)
    }

    val verbose: Boolean
        get() {
            val until = verboseUntil
            if (until == 0L) return false
            if (System.currentTimeMillis() < until) return true
            setVerbose(false)
            return false
        }

    /** When detailed logging switches itself off (epoch ms), or 0 when it is off. */
    val verboseUntilMs: Long get() = if (verbose) verboseUntil else 0L

    fun setVerbose(on: Boolean) {
        val until = if (on) System.currentTimeMillis() + VERBOSE_MS else 0L
        val was = verboseUntil != 0L
        verboseUntil = until
        prefs?.edit { putLong("verboseUntil", until) }
        if (was != on) {
            i("diag", if (on) "detailed logging on (24h)" else "detailed logging off")
            onVerboseChanged?.invoke(on)
        }
    }

    fun i(tag: String, msg: String) = write('I', tag, msg)
    fun w(tag: String, msg: String) = write('W', tag, msg)
    fun e(tag: String, msg: String, t: Throwable? = null) =
        write('E', tag, if (t == null) msg else "$msg: ${t.javaClass.simpleName}: ${t.message}")

    /** Detailed record: dropped unless detailed logging is on. [msg] is built only when it is. */
    inline fun d(tag: String, msg: () -> String) { if (verbose) write('D', tag, msg()) }

    /** Short, stable label for a session in the log (never its address). */
    fun tag(id: String) = id.take(4)

    fun write(level: Char, tag: String, msg: String) {
        val line = "${synchronized(time) { time.format(Date()) }} $level/$tag: ${msg.replace('\n', ' ')}\n"
        if (dev.panoterm.BuildConfig.DEBUG) android.util.Log.println(android.util.Log.INFO, "Pano/$tag", msg)
        val d = dir ?: return
        val max = if (verboseUntil != 0L) VERBOSE_MAX else BASIC_MAX
        io.execute {
            runCatching {
                val f = File(d, "log.txt")
                if (f.length() > max / 2) f.renameTo(File(d, "log.1.txt"))
                f.appendText(line)
            }
        }
    }

    /** Everything recorded, oldest first. Blocks until earlier writes are on disk. */
    fun read(): String {
        val d = dir ?: return ""
        runCatching { io.submit {}.get() }
        return listOf("log.1.txt", "log.txt").joinToString("") { runCatching { File(d, it).readText() }.getOrDefault("") }
    }

    fun clear() {
        val d = dir ?: return
        io.execute {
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
                // Synchronous: the process is about to end.
                dir?.let { File(it, "log.txt").appendText("${synchronized(time) { time.format(Date()) }} E/crash: ${ex.javaClass.name}: ${ex.message?.replace('\n', ' ')}\n") }
            }
            prev?.uncaughtException(th, ex)
        }
    }

    /** The last crash not yet reported or dismissed, or null. */
    fun pendingCrash(): String? = crashFile?.takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    fun clearCrash() { crashFile?.delete() }
}
