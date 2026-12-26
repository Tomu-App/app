// What the screens derive from the client's state; apps/web/src/lib/app/lists.ts and legal.ts.
package foo.tomu.model

import androidx.annotation.StringRes
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.ListInfo
import foo.tomu.core.merge.ListView
import foo.tomu.core.store.Folder
import foo.tomu.core.store.Origin
import java.text.BreakIterator
import java.text.Collator
import java.util.Locale

private const val DAY_MS = 86_400_000L
private const val SITE = "https://tomu.foo"

/** One block of the overview; `folder` is null for the lists without one. */
data class ListGroup(val folder: Folder?, val lists: List<ListInfo>)

/** Number of entries not yet checked off; 0 while the list content is unknown. */
fun openCount(view: ListView?): Int = view?.items?.count { !it.checked } ?: 0

/**
 * Lists without folder first, then folders by name; empty groups are dropped. Lists keep the order they come in
 * (`TomuState.lists` is sorted by rank), so the overview order is the user's own.
 */
fun groupLists(lists: List<ListInfo>, folders: List<Folder>, locale: Locale): List<ListGroup> {
    val collator = Collator.getInstance(locale)
    val known = folders.mapTo(HashSet()) { it.id }
    val byFolder = lists.groupBy { list -> list.folderId?.takeIf { it in known } }
    val sorted = folders.sortedWith { a, b -> collator.compare(a.name, b.name) }
    return (listOf(null) + sorted).mapNotNull { folder -> byFolder[folder?.id]?.let { ListGroup(folder, it) } }
}

/** The question before a list goes for good; the three are string resources. */
data class RemovalText(@StringRes val title: Int, @StringRes val body: Int, @StringRes val confirm: Int)

/**
 * Own lists are deleted for everyone, lists from others only leave this device. Shared by the list menu and the
 * wastebin.
 */
fun finalRemovalText(origin: Origin): RemovalText = if (origin == Origin.OWN) {
    RemovalText(R.string.delete_list_title, R.string.delete_list_body, R.string.delete_list_confirm)
} else {
    val body = if (origin == Origin.LABEL) R.string.remove_list_body_label else R.string.remove_list_body_link
    RemovalText(R.string.remove_list_title, body, R.string.remove_list_confirm)
}

/** "Lisa / Familie" for foreign shared labels, else the plain name. */
fun labelText(label: LabelInfo): String = if (label.owner != null) "${label.owner} / ${label.name}" else label.name

/** Only own labels can be renamed. */
fun canRename(label: LabelInfo): Boolean = label.owner == null

/** Whole days until the wastebin purges a list, rounded up and never below 1. */
fun daysLeft(binUntil: Long, now: Long): Int =
    Math.floorDiv(binUntil - now + DAY_MS - 1, DAY_MS).toInt().coerceAtLeast(1)

/**
 * `text` cut to at most `max` UTF-16 units. What reads as one character but takes several of them (an emoji, a
 * flag, a family) is dropped whole.
 */
fun limited(text: String, max: Int): String {
    if (text.length <= max) return text
    val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
    val end = if (characters.isBoundary(max)) max else characters.preceding(max)
    return text.substring(0, end)
}

/** Imprint and privacy policy on the website, in this order. */
fun legalLinks(language: String): Pair<String, String> =
    if (language == "en") {
        "$SITE/en/legal-notice" to "$SITE/en/privacy"
    } else {
        "$SITE/impressum" to "$SITE/datenschutz"
    }

/**
 * The ids before and after `moved` in `ids`; null at an end. Both are null too when `moved` is not in `ids`, so
 * the caller checks that first.
 */
fun neighbours(ids: List<String>, moved: String): Pair<String?, String?> {
    val at = ids.indexOf(moved)
    if (at < 0) return null to null
    return ids.getOrNull(at - 1) to ids.getOrNull(at + 1)
}
