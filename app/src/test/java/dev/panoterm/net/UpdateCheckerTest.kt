package dev.panoterm.net

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInstaller
import com.sun.net.httpserver.HttpServer
import dev.panoterm.App
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The self-updater must run one download and one install at a time, however many triggers
 * fire together (the user's tap, the start-up check, the "sessions closed" watcher). Two
 * downloads into the same file used to delete each other's result ("Can't read the APK").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class UpdateCheckerTest {
    private lateinit var server: HttpServer
    private val requests = AtomicInteger()
    private val body = ByteArray(2 shl 20) { (it % 251).toByte() }

    @Before
    fun setUp() {
        // str() resolves messages through App.instance; give it the test application's resources.
        val app = App()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(app, RuntimeEnvironment.getApplication())
        App::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/a.apk") { ex ->
            requests.incrementAndGet()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { out ->
                // Slow enough that every trigger below lands while the first download runs.
                body.toList().chunked(64 * 1024).forEach { out.write(it.toByteArray()); out.flush(); Thread.sleep(5) }
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
    }

    @After
    fun tearDown() = server.stop(0)

    private fun update() = UpdateChecker.Update(
        version = "99.0.0", url = "",
        apkUrl = "http://127.0.0.1:${server.address.port}/a.apk", apkSize = body.size.toLong(),
    )

    @Suppress("UNCHECKED_CAST")
    private fun UpdateChecker.force(s: UpdateChecker.State) {
        val f = UpdateChecker::class.java.getDeclaredField("_state").apply { isAccessible = true }
        (f.get(this) as MutableStateFlow<UpdateChecker.State>).value = s
    }

    private fun UpdateChecker.awaitSettled(): UpdateChecker.State {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) {
            val s = state.value
            if (s is UpdateChecker.State.Failed || s is UpdateChecker.State.Ready) return s
            Thread.sleep(20)
        }
        error("download did not finish: ${state.value}")
    }

    @Test
    fun concurrentTriggersRunOneDownload() {
        val ctx = RuntimeEnvironment.getApplication()
        val up = UpdateChecker(ctx)
        up.force(UpdateChecker.State.Available(update()))

        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        repeat(16) { pool.execute { go.await(); up.download() } }
        go.countDown()
        pool.shutdown()

        // Downloading is claimed before any network I/O.
        Thread.sleep(50)
        assertTrue("state: ${up.state.value}", up.state.value is UpdateChecker.State.Downloading)

        val end = up.awaitSettled()
        assertEquals("one request for 16 triggers", 1, requests.get())
        // The test APK is not a real package, so verification rejects it; the point is that
        // the whole file arrived intact and nothing else touched it.
        assertTrue("$end", end is UpdateChecker.State.Failed)
        val leftovers = File(ctx.cacheDir, "updates").listFiles()?.map { it.name }.orEmpty()
        assertTrue("no partial files: $leftovers", leftovers.none { it.endsWith(".part") })
    }

    @Test
    fun downloadAfterFailureStartsAgain() {
        val up = UpdateChecker(RuntimeEnvironment.getApplication())
        up.force(UpdateChecker.State.Available(update()))
        up.download()
        up.awaitSettled()
        up.download() // "Download again" from the Failed card
        assertTrue(up.state.value is UpdateChecker.State.Downloading)
        up.awaitSettled()
        assertEquals(2, requests.get())
    }

    @Test
    fun cancelledConfirmDialogKeepsTheDownload() {
        val ctx = RuntimeEnvironment.getApplication()
        val u = update()
        // As in the app: the pending version is recorded, so start-up cleanup keeps its APK.
        ctx.getSharedPreferences("update", Context.MODE_PRIVATE).edit().putString("version", u.version).commit()
        val f = File(ctx.cacheDir, "updates/PanoTerm-${u.version}.apk").apply { parentFile!!.mkdirs(); writeBytes(body) }
        val up = UpdateChecker(ctx)
        Thread.sleep(300) // let start-up cleanup run before checking the file is still there
        up.force(UpdateChecker.State.Installing(u))
        up.onInstallResult(PackageInstaller.STATUS_FAILURE_ABORTED, null)
        val s = up.state.value
        assertTrue("$s", s is UpdateChecker.State.Ready && s.file == f)
        // Auto-update must not pop the dialog again right after the user closed it.
        up.install(auto = true)
        assertEquals(s, up.state.value)

        up.force(UpdateChecker.State.Installing(u))
        up.onInstallResult(PackageInstaller.STATUS_FAILURE_STORAGE, "no space")
        assertTrue(up.state.value is UpdateChecker.State.Failed)
    }

    @Test
    fun secondInstallTapIsIgnored() {
        val up = UpdateChecker(RuntimeEnvironment.getApplication())
        val u = update()
        up.force(UpdateChecker.State.Installing(u))
        up.install()
        assertEquals(UpdateChecker.State.Installing(u), up.state.value)
    }
}
