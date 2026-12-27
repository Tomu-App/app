package foo.tomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import foo.tomu.core.FakeTransport
import foo.tomu.core.Tomu
import foo.tomu.data.RoomStore
import foo.tomu.data.openTomuDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class AppStartTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `a database that cannot be read gives no client, stays as it is and is logged without content`() = runBlocking {
        val file = context.getDatabasePath("broken.db")
        file.parentFile!!.mkdirs()
        val bytes = "Einkauf, not a database. ".repeat(200).toByteArray()
        file.writeBytes(bytes)

        val tomu = startOrNull {
            Tomu.start(RoomStore(openTomuDatabase(context, "broken.db")), FakeTransport(), "http://example.test")
        }

        assertNull(tomu)
        assertArrayEquals(bytes, file.readBytes())
        val entry = ShadowLog.getLogsForTag("Tomu").single()
        assertEquals("start failed: SQLException", entry.msg)
        assertNull(entry.throwable)
    }

    @Test
    fun `without a client the app's lifecycle is not observed`() = runBlocking {
        var observed = false
        launchAppLifecycle(CompletableDeferred<Tomu?>(null as Tomu?)) { observed = true }.join()
        assertFalse(observed)
    }
}
