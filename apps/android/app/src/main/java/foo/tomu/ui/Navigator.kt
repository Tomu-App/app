package foo.tomu.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue

/** The web's routes. Ids only: a screen is written to saved instance state, where keys and links must not be. */
sealed interface Screen {
    data object Overview : Screen
    data class ListDetail(val id: String) : Screen
    data class ListShare(val id: String) : Screen
    data object Labels : Screen
    data class LabelShare(val id: String) : Screen
    data object Settings : Screen
    data object Bin : Screen
    data object Licences : Screen

    /** A share link that is being opened; `docId` is empty for a link that does not parse. */
    data class Link(val docId: String) : Screen
}

/** The screens on top of each other, the overview at the bottom. */
class Navigator private constructor(initial: List<Screen>, viaShare: Boolean) {
    constructor() : this(listOf(Screen.Overview), false)

    private var stack by mutableStateOf(initial)

    /**
     * True from a share link on, for as long as its list or that list's share screen shows. The web's
     * `deferOnboarding`: who follows a link sees the list before anything else.
     */
    var viaShare by mutableStateOf(viaShare)
        private set

    /** Whether the last change went deeper or stayed on its level, not back: the direction screens move in. */
    var forward by mutableStateOf(true)
        private set

    val current: Screen get() = stack.last()

    /** The screen that back leads to; null on the overview alone. */
    val previous: Screen? get() = stack.getOrNull(stack.size - 2)

    /** False on the overview alone: then back is the system's, which closes the app. */
    val canGoBack: Boolean get() = stack.size > 1

    fun open(screen: Screen) = show(stack + screen)

    fun replace(screen: Screen) = show(stack.dropLast(1) + screen)

    fun back(): Boolean {
        if (!canGoBack) return false
        show(stack.dropLast(1))
        return true
    }

    fun home() = show(listOf(Screen.Overview))

    private fun show(next: List<Screen>) {
        forward = next.size >= stack.size
        stack = next
        viaShare = when (current) {
            is Screen.Link -> true
            is Screen.ListDetail, is Screen.ListShare -> viaShare
            else -> false
        }
    }

    companion object {
        val Saver: Saver<Navigator, Any> = listSaver(
            save = { nav -> listOf(nav.viaShare.toString()) + nav.stack.map(::encode) },
            restore = { saved -> Navigator(saved.drop(1).map(::decode), saved.first().toBoolean()) },
        )

        private fun encode(screen: Screen): String = when (screen) {
            Screen.Overview -> "overview"
            is Screen.ListDetail -> "list/${screen.id}"
            is Screen.ListShare -> "listShare/${screen.id}"
            Screen.Labels -> "labels"
            is Screen.LabelShare -> "labelShare/${screen.id}"
            Screen.Settings -> "settings"
            Screen.Bin -> "bin"
            Screen.Licences -> "licences"
            is Screen.Link -> "link/${screen.docId}"
        }

        private fun decode(saved: String): Screen {
            val id = saved.substringAfter('/', "")
            return when (saved.substringBefore('/')) {
                "list" -> Screen.ListDetail(id)
                "listShare" -> Screen.ListShare(id)
                "labels" -> Screen.Labels
                "labelShare" -> Screen.LabelShare(id)
                "settings" -> Screen.Settings
                "bin" -> Screen.Bin
                "licences" -> Screen.Licences
                "link" -> Screen.Link(id)
                else -> Screen.Overview
            }
        }
    }
}
