package foo.tomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

// Names with no web message, and the two that keep their Android wording although the web may use the name too.
private val androidOnly = setOf(
    "app_name", "start_failed", "change_order", "move_up", "move_down", "hint_hold", "settings_version",
    "settings_licences", "settings_delete_buttons_heading", "settings_delete_buttons_label",
    "settings_search", "settings_search_close", "settings_search_none", "update_hint", "update_open", "update_dismiss",
)

// Web messages for things the app does not have: installing, the second tab and the web's drag announcements.
private val webOnly = Regex("""(install_|blocked_|dnd_).*|onboarding_install_heading""")

private val placeholder = Regex("""\{(\w+)\}""")
private val numbers = setOf("count", "current", "total", "position")

@RunWith(RobolectricTestRunner::class)
class StringsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    @Config(qualifiers = "en")
    fun `the English texts are the web texts`() = assertWebTexts("en", "values")

    @Test
    @Config(qualifiers = "de")
    fun `the German texts are the web texts`() = assertWebTexts("de", "values-de")

    @Test
    fun `both languages define the same names`() {
        assertEquals(names("values"), names("values-de"))
    }

    private fun assertWebTexts(language: String, folder: String) {
        val english = messages("en")
        val web = messages(language)
        // Read from the file, because a text missing in German would silently show the English one.
        val names = names(folder)
        val expected = english.keys.filterNot { webOnly.matches(it) }.toSet() + androidOnly

        assertEquals("missing", emptyList<String>(), (expected - names).sorted())
        assertEquals("unknown", emptyList<String>(), (names - expected).sorted())
        val shared = names - androidOnly
        assertEquals(
            shared.associateWith { androidText(web.getValue(it), english.getValue(it)) },
            shared.associateWith { context.getString(R.string::class.java.getField(it).getInt(null)) },
        )
    }

    private fun messages(language: String): Map<String, String> {
        val json = javaClass.classLoader!!.getResource("$language.json")!!.readText()
        return Json.parseToJsonElement(json).jsonObject
            .filterKeys { it != "\$schema" }
            .mapValues { it.value.jsonPrimitive.content }
    }

    private fun names(folder: String): Set<String> {
        val file = File("src/main/res/$folder/strings.xml")
        val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("string")
        return (0 until strings.length).map { (strings.item(it) as Element).getAttribute("name") }.toSet()
    }

    // "{count} open" becomes "%1$d open". The English message numbers the arguments, so both languages take them alike.
    private fun androidText(text: String, english: String): String {
        val order = placeholder.findAll(english).map { it.groupValues[1] }.distinct().toList()
        return placeholder.replace(text) {
            val name = it.groupValues[1]
            "%${order.indexOf(name) + 1}$" + if (name in numbers) "d" else "s"
        }
    }
}
