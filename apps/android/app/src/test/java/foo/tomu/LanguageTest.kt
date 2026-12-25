package foo.tomu

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LanguageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun languageFor(tags: String): String {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags(tags))
        return currentLanguage(context.createConfigurationContext(configuration))
    }

    @Test
    fun `German in any region is German`() {
        assertEquals("de", languageFor("de-DE"))
        assertEquals("de", languageFor("de-AT"))
    }

    @Test
    fun `every other language is English`() {
        assertEquals("en", languageFor("en-GB"))
        assertEquals("en", languageFor("fr-FR"))
    }

    // As on the web: the first of the user's languages that Tomu has.
    @Test
    fun `the first supported of the system's languages counts`() {
        assertEquals("de", languageFor("fr-FR,de-DE,en-US"))
        assertEquals("en", languageFor("fr-FR,en-US,de-DE"))
    }
}
