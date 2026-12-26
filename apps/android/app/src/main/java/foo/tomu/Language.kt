package foo.tomu

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.ConfigurationCompat
import androidx.core.os.LocaleListCompat

/**
 * Switches the app to "de" or "en". The choice is kept, and the screen is recreated in the new language.
 * Needs a live AppCompatActivity: without one, nothing happens on Android 13 and newer.
 */
fun setLanguage(tag: String) {
    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
}

/**
 * The language of the texts in [context]: "de" or "en". Pass the activity, because before Android 13 the chosen
 * language reaches only activities, not the application context.
 */
fun currentLanguage(context: Context): String {
    val locales = ConfigurationCompat.getLocales(context.resources.configuration)
    return if (locales.getFirstMatch(arrayOf("de", "en"))?.language == "de") "de" else "en"
}
