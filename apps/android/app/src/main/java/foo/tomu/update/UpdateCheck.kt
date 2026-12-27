package foo.tomu.update

import android.content.SharedPreferences
import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

private const val DAY_MS = 24 * 60 * 60 * 1000L

/** Whether a newer version is out. Asks `latest` for its version code at most once a day. */
class UpdateCheck(
    private val prefs: SharedPreferences,
    private val versionCode: Int,
    private val now: () -> Long,
    private val latest: suspend () -> Int,
) {
    private val _hint = MutableStateFlow(newer())

    /** The newer version's code, unless that one was dismissed. */
    val hint: StateFlow<Int?> = _hint.asStateFlow()

    suspend fun check() {
        val time = now()
        // Also when the last time lies ahead: the clock was set back.
        if (prefs.contains("askedAt") && time - prefs.getLong("askedAt", 0) in 0 until DAY_MS) return
        val code = try {
            latest()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Tomu", "update check failed: ${e.javaClass.simpleName}")
            return
        }
        prefs.edit().putLong("askedAt", time).putInt("latest", code).apply()
        _hint.value = newer()
    }

    fun dismiss() {
        prefs.edit().putInt("dismissed", _hint.value ?: return).apply()
        _hint.value = null
    }

    private fun newer(): Int? =
        prefs.getInt("latest", 0).takeIf { it > versionCode && it != prefs.getInt("dismissed", 0) }
}

/** The version code in the answer of the release endpoint; 0 when there is no release. */
fun latestCodeOf(status: Int, body: String): Int = when (status) {
    200 -> Json.parseToJsonElement(body).jsonObject.getValue("versionCode").jsonPrimitive.int
    404 -> 0
    else -> error("status $status")
}

suspend fun fetchLatestCode(client: OkHttpClient, url: String): Int = withContext(Dispatchers.IO) {
    client.newCall(Request.Builder().url(url).build()).execute().use { latestCodeOf(it.code, it.body.string()) }
}

fun downloadUrl(language: String): String =
    if (language == "de") "https://tomu.foo/download" else "https://tomu.foo/en/download"
