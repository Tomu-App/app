package foo.tomu.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private const val HOUR = 3_600_000L

@RunWith(RobolectricTestRunner::class)
class UpdateCheckTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("update-test", Context.MODE_PRIVATE)
    private var time = 1_700_000_000_000L
    private var answer: () -> Int = { 10100 }
    private var asked = 0

    private fun updates(versionCode: Int = 10000) = UpdateCheck(prefs, versionCode, { time }) {
        asked++
        answer()
    }

    private fun UpdateCheck.checked(): Int? {
        runBlocking { check() }
        return hint.value
    }

    @Test
    fun `a newer version shows the hint`() {
        assertEquals(10100, updates().checked())
    }

    @Test
    fun `the same or an older version shows none`() {
        for (code in listOf(10000, 9900, 0)) {
            answer = { code }
            time += 25 * HOUR
            assertNull(updates().checked())
        }
        assertEquals(3, asked)
    }

    @Test
    fun `asks at most once a day`() {
        val updates = updates()
        updates.checked()
        time += 23 * HOUR
        updates.checked()
        assertEquals(1, asked)
        time += HOUR
        updates.checked()
        assertEquals(2, asked)
    }

    @Test
    fun `a failure does not use up the day`() {
        val updates = updates()
        answer = { throw IOException("offline") }
        assertNull(updates.checked())
        answer = { 10100 }
        assertEquals(10100, updates.checked())
        assertEquals(2, asked)
    }

    @Test
    fun `a clock set back asks again`() {
        val updates = updates()
        updates.checked()
        time -= HOUR
        updates.checked()
        assertEquals(2, asked)
    }

    @Test
    fun `dismissing hides this version only`() {
        updates().apply {
            checked()
            dismiss()
            assertNull(hint.value)
        }
        assertNull(updates().hint.value)
        answer = { 10200 }
        time += 25 * HOUR
        assertEquals(10200, updates().checked())
    }

    @Test
    fun `the hint goes once the update is installed`() {
        updates().checked()

        assertEquals(10100, updates().hint.value)
        assertNull(updates(versionCode = 10100).hint.value)
    }

    @Test
    fun `reads the version code from the answer`() {
        assertEquals(10203, latestCodeOf(200, """{"versionCode":10203,"x":1}"""))
        assertEquals(0, latestCodeOf(404, ""))
        assertThrows(Exception::class.java) { latestCodeOf(500, "") }
        assertThrows(Exception::class.java) { latestCodeOf(200, "<html>") }
    }

    @Test
    fun `the download page follows the language`() {
        assertEquals("https://tomu.foo/download", downloadUrl("de"))
        assertEquals("https://tomu.foo/en/download", downloadUrl("en"))
    }
}
