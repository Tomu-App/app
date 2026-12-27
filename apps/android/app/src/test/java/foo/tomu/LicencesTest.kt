package foo.tomu

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import foo.tomu.ui.Screen
import foo.tomu.ui.UiHarness
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LicencesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun asset(name: String) =
        rule.activity.assets.open("licences/$name").bufferedReader().use { it.readText() }

    @Test
    fun `the licence screen names every bundled library and font`() {
        // Written by Gradle from the release build's classpath.
        val groups = javaClass.classLoader!!.getResource("library-groups.txt")!!.readText().lines()
        assertTrue("the classpath was read", "com.squareup.okhttp3" in groups && "io.nayuki" in groups)

        val libraries = asset("libraries.txt")
        val words = libraries.split(Regex("""[\s,()]+""")).toSet()
        assertEquals("groups not named", emptyList<String>(), groups.filterNot { it in words })

        // Each name stands for one thing that is bundled without a group of its own, or that people look for.
        val names = listOf("qrcodegen", "SQLite", "Public Suffix List", "Archivo", "Atkinson Hyperlegible Next")
        assertEquals("names missing", emptyList<String>(), names.filterNot { it in libraries })

        val fonts = File("src/main/res/font").list()!!.map { it.substringBeforeLast('.') }.sorted()
        assertEquals("a font without a licence text", listOf("archivo", "atkinson"), fonts)
    }

    @Test
    fun `the licence screen shows the list and the licence texts of the fonts`() {
        val harness = UiHarness(rule)
        try {
            harness.show(Screen.Licences)

            rule.onNodeWithText("qrcodegen", substring = true).assertExists()
            rule.onNodeWithText("The Archivo Project Authors", substring = true).assertExists()
            rule.onNodeWithText("The Atkinson Hyperlegible Next Project Authors", substring = true).assertExists()
        } finally {
            harness.close()
        }
    }
}
