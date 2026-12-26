package foo.tomu

import android.content.Intent
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The share link this intent asks to open, or null. It is read once: not by a recreated activity, and not when the app
 * comes back from recents. An old link would bring back a list that was removed meanwhile.
 */
fun linkOf(intent: Intent, restored: Boolean): String? {
    if (restored || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return intent.dataString
}

/** The link that waits to be stored. It holds a key, so it lives in memory only, never in saved instance state. */
class LinkInbox : ViewModel() {
    val pending = MutableStateFlow<String?>(null)
}
