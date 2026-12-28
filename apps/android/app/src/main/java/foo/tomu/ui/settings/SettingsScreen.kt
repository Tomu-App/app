// apps/web/src/routes/settings/+page.svelte.
package foo.tomu.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import foo.tomu.BuildConfig
import foo.tomu.R
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.MAX_LABEL_NAME
import foo.tomu.core.protocol.MAX_OWNER
import foo.tomu.core.protocol.jsTrim
import foo.tomu.core.store.VIEW_SIZES
import foo.tomu.currentLanguage
import foo.tomu.model.canRename
import foo.tomu.model.labelText
import foo.tomu.model.legalLinks
import foo.tomu.setLanguage
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.Choice
import foo.tomu.ui.components.ConfirmDialog
import foo.tomu.ui.components.DashedRule
import foo.tomu.ui.components.DeleteButton
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.Hint
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageNote
import foo.tomu.ui.components.RadioMark
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TitleField
import foo.tomu.ui.components.TomuDialog
import foo.tomu.ui.theme.TomuTheme
import kotlin.math.roundToInt

/** The label or folder a dialog is about. */
private data class Target(val isLabel: Boolean, val id: String)

@Composable
fun SettingsScreen(state: TomuState, ui: Ui, scroll: ScrollState) {
    // Retained, not saved: an open dialog survives a rotation.
    var renaming by retain { mutableStateOf<Target?>(null) }
    var removing by retain { mutableStateOf<Target?>(null) }
    val title = stringResource(R.string.settings_title)

    var searching by retain { mutableStateOf(false) }
    val search = retain { TextFieldState() }
    fun closeSearch() {
        searching = false
        search.clearText()
    }
    // Back closes the search first. Not on the screen that slides out, which would take the press of the next one.
    BackHandler(enabled = searching && ui.nav.current == Screen.Settings, onBack = ::closeSearch)

    val query = jsTrim(search.text.toString())
    var found = false

    /** A section stays when the search is in its heading, one of its texts or one of the names in it. */
    @Composable
    fun Filtered(
        @StringRes heading: Int,
        vararg texts: Int,
        names: List<String> = emptyList(),
        content: @Composable () -> Unit,
    ) {
        val words = texts.map { stringResource(it) } + stringResource(heading) + names
        if (query.isNotEmpty() && words.none { it.contains(query, ignoreCase = true) }) return
        found = true
        Section(heading, content)
    }

    Page(title, ui, back = R.string.back_to_lists, scroll = scroll) {
        SearchHeader(title, searching, search, onOpen = { searching = true }, onClose = ::closeSearch)
        Filtered(R.string.settings_name_heading, R.string.settings_name_hint, R.string.settings_name_field) {
            Name(state, ui)
        }
        Filtered(R.string.settings_size_heading, R.string.settings_size_label, *sizeNames.toIntArray()) { ViewSize(state.viewSize, ui) }
        Filtered(R.string.settings_delete_buttons_heading, R.string.settings_delete_buttons_label) {
            DeleteText(state.deleteText, ui)
        }
        Filtered(R.string.settings_bin_heading, R.string.settings_bin_hint) { Wastebin(state, ui) }
        Filtered(
            R.string.labels_heading,
            R.string.settings_label_new_field,
            names = state.labels.map { labelText(it) },
        ) {
            if (state.labels.isEmpty()) Hint(stringResource(R.string.labels_none))
            for (label in state.labels) {
                val target = Target(isLabel = true, label.id)
                Item(
                    labelText(label),
                    // Others still use a shared label, so it stays.
                    onRename = if (canRename(label)) ({ renaming = target }) else null,
                    onDelete = if (canRename(label) && !label.shared) ({ removing = target }) else null,
                ) { LabelTag(label) }
            }
            NewName(R.string.settings_label_new_field, ui) { createLabel(it) }
        }
        Filtered(
            R.string.folder_heading,
            R.string.settings_folder_new_field,
            names = state.folders.map { it.name },
        ) {
            if (state.folders.isEmpty()) Hint(stringResource(R.string.settings_folders_none))
            for (folder in state.folders) {
                val target = Target(isLabel = false, folder.id)
                Item(folder.name, onRename = { renaming = target }, onDelete = { removing = target }) {
                    Text(folder.name, style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold))
                }
            }
            NewName(R.string.settings_folder_new_field, ui) { createFolder(it) }
        }
        Filtered(R.string.settings_language_heading, names = listOf("Deutsch", "English")) { Language() }
        Filtered(
            R.string.backup_heading,
            R.string.backup_hint,
            R.string.backup_about_title,
            R.string.backup_password,
            R.string.backup_save,
            R.string.backup_restore,
            R.string.backup_restore_button,
        ) { BackupSection(state, ui) }
        Filtered(
            R.string.settings_about_heading,
            R.string.settings_about_text,
            R.string.settings_imprint,
            R.string.settings_privacy,
            R.string.settings_licences,
        ) { About(ui) }
        if (!found) PageNote(stringResource(R.string.settings_search_none))
    }

    renaming?.let { target ->
        val name = state.nameOf(target)
        if (name == null) {
            SideEffect { renaming = null }
        } else {
            Rename(target, name, ui) { renaming = null }
        }
    }
    removing?.let { target ->
        if (state.nameOf(target) == null) {
            SideEffect { removing = null }
        } else {
            ConfirmDialog(
                title = stringResource(
                    if (target.isLabel) {
                        R.string.settings_delete_label_title
                    } else {
                        R.string.settings_delete_folder_title
                    },
                ),
                body = stringResource(
                    if (target.isLabel) R.string.settings_delete_label_body else R.string.settings_delete_folder_body,
                ),
                confirm = stringResource(R.string.item_delete),
                onConfirm = { remove(target, ui) },
                onClose = { removing = null },
                deletes = true,
            )
        }
    }
}

/** The name of the label or folder; null when it is gone. */
private fun TomuState.nameOf(target: Target): String? =
    if (target.isLabel) {
        labels.find { it.id == target.id }?.name
    } else {
        folders.find { it.id == target.id }?.name
    }

private fun remove(target: Target, ui: Ui) = ui.run {
    if (state.value.nameOf(target) == null) return@run
    if (target.isLabel) deleteLabel(target.id) else deleteFolder(target.id)
}

@Composable
internal fun Section(@StringRes heading: Int, content: @Composable () -> Unit) {
    HorizontalDivider(thickness = 3.dp, color = TomuTheme.colors.ink)
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp)) {
        Text(
            stringResource(heading),
            Modifier.padding(bottom = 8.dp).semantics { heading() },
            style = TomuTheme.type.item.copy(fontWeight = FontWeight.Bold),
        )
        content()
    }
}

/** Said below what was just done. */
@Composable
internal fun Status(text: String) {
    Text(
        text,
        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
private fun Name(state: TomuState, ui: Ui) {
    val field = retain { TextFieldState(state.displayName) }
    var empty by retain { mutableStateOf(false) }
    var saved by retain { mutableStateOf(false) }

    fun save() {
        val typed = field.text.toString()
        saved = false
        empty = jsTrim(typed).isEmpty()
        if (empty) return
        ui.run {
            setDisplayName(typed)
            // As it was stored, without the blanks around it.
            field.setTextAndPlaceCursorAtEnd(this.state.value.displayName)
            saved = true
        }
    }

    Hint(stringResource(R.string.settings_name_hint))
    TitleField(
        field,
        ::save,
        Modifier.semantics { contentType = ContentType.PersonFirstName },
        label = stringResource(R.string.settings_name_field),
        maxLength = MAX_OWNER,
        capitalization = KeyboardCapitalization.Words,
    )
    SolidButton(stringResource(R.string.item_save), ::save)
    if (empty) Status(stringResource(R.string.settings_name_empty))
    if (saved) Status(stringResource(R.string.settings_name_saved))
}

@Composable
internal fun ViewSize(size: Int, ui: Ui) {
    // Applying each step while dragging would be the obvious way, but it resizes the slider under the finger: the same
    // spot is then another step, which resizes it back, and the two argue until somebody lets go. So the handle
    // follows the finger and the screen follows on release.
    var dragged by remember { mutableStateOf<Int?>(null) }
    val step = dragged ?: VIEW_SIZES.indexOf(size)
    val label = stringResource(R.string.settings_size_label)
    val name = stringResource(sizeNames[step])
    val colors = TomuTheme.colors
    val slider = SliderDefaults.colors(
        thumbColor = colors.ink,
        activeTrackColor = colors.ink,
        activeTickColor = colors.sheet,
        inactiveTrackColor = colors.perf,
        inactiveTickColor = colors.ink,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        val letter = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold)
        Text("A", Modifier.clearAndSetSemantics {}, style = letter)
        Slider(
            value = step.toFloat(),
            onValueChange = { dragged = it.roundToInt() },
            modifier = Modifier.weight(1f).heightIn(min = 54.dp).semantics {
                contentDescription = label
                stateDescription = name
            },
            onValueChangeFinished = {
                dragged?.let { chosen ->
                    ui.run {
                        try {
                            setViewSize(VIEW_SIZES[chosen])
                        } finally {
                            // After a failed save the size is the old one again. A newer drag goes on.
                            if (dragged == chosen) dragged = null
                        }
                    }
                }
            },
            valueRange = 0f..VIEW_SIZES.lastIndex.toFloat(),
            steps = VIEW_SIZES.size - 2,
            colors = slider,
        )
        Text("A", Modifier.clearAndSetSemantics {}, style = letter.copy(fontSize = 36.sp))
    }
    Text(
        name,
        Modifier.fillMaxWidth().clearAndSetSemantics {},
        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
    )
}

/** In the order of [VIEW_SIZES]. */
private val sizeNames = listOf(
    R.string.settings_size_smallest,
    R.string.settings_size_small,
    R.string.settings_size_normal,
    R.string.settings_size_large,
    R.string.settings_size_largest,
)

@Composable
internal fun DeleteText(on: Boolean, ui: Ui) =
    Switch(R.string.settings_delete_buttons_label, on) { ui.run { setDeleteText(it) } }

/** A switch as DESIGN.md draws it: the knob's side says whether it is on, not the colour alone. */
@Composable
private fun Switch(@StringRes label: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = TomuTheme.colors
    val knob by animateDpAsState(if (on) 33.dp else 7.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(on, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 54.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(58.dp, 32.dp)
                .background(if (on) colors.ink else colors.sheet, CircleShape)
                .border(3.dp, colors.ink, CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.offset { IntOffset(knob.roundToPx(), 0) }.size(18.dp).background(if (on) colors.sheet else colors.ink, CircleShape))
        }
        Text(stringResource(label), Modifier.weight(1f), style = TomuTheme.type.body)
    }
}

@Composable
private fun Wastebin(state: TomuState, ui: Ui) {
    Hint(stringResource(R.string.settings_bin_hint))
    Column(Modifier.selectableGroup()) {
        for ((days, label) in listOf(
            0 to R.string.settings_bin_off,
            7 to R.string.settings_bin_7,
            30 to R.string.settings_bin_30,
        )) {
            Option(stringResource(label), state.binDays == days) { ui.run { setBinDays(days) } }
        }
    }
    if (state.bin.isNotEmpty()) {
        Link(stringResource(R.string.settings_bin_open, state.bin.size)) { ui.nav.open(Screen.Bin) }
    }
}

// The names of the languages are the same in both.
@Composable
internal fun Language() {
    val current = currentLanguage(LocalContext.current)
    Column(Modifier.selectableGroup()) {
        for ((tag, name) in listOf("de" to "Deutsch", "en" to "English")) {
            Option(name, current == tag) { if (current != tag) setLanguage(tag) }
        }
    }
}

@Composable
private fun About(ui: Ui) {
    val browser = LocalUriHandler.current
    val (imprint, privacy) = legalLinks(currentLanguage(LocalContext.current))
    Text(stringResource(R.string.settings_about_text), style = TomuTheme.type.body)
    Hint(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME))
    // Without a browser this fails, which `run` says.
    Link(stringResource(R.string.settings_imprint)) { ui.run { browser.openUri(imprint) } }
    Link(stringResource(R.string.settings_privacy)) { ui.run { browser.openUri(privacy) } }
    Link(stringResource(R.string.settings_licences)) { ui.nav.open(Screen.Licences) }
}

/** One of a set of which exactly one is chosen. */
@Composable
private fun Option(text: String, selected: Boolean, onSelect: () -> Unit) {
    Choice(
        Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect),
        mark = { RadioMark(selected) },
        content = { Text(text, style = TomuTheme.type.body) },
    )
}

@Composable
internal fun Link(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clickable(role = Role.Button, onClick = onClick).heightIn(min = 54.dp).wrapContentHeight(),
        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline),
    )
}

/** A label or folder with its buttons; a button is left out where `onRename` or `onDelete` is null. */
@Composable
private fun Item(name: String, onRename: (() -> Unit)?, onDelete: (() -> Unit)?, content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        // The gap belongs to the name, so that buttons on a line of their own start at the edge.
        Box(Modifier.padding(end = 16.dp)) { content() }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onRename != null) {
                val spoken = stringResource(R.string.settings_rename_item, name)
                GhostButton(
                    stringResource(R.string.menu_rename),
                    onRename,
                    Modifier.semantics { contentDescription = spoken },
                )
            }
            if (onDelete != null) {
                val spoken = stringResource(R.string.settings_delete_item, name)
                DeleteButton(stringResource(R.string.item_delete), onDelete, spoken = spoken)
            }
        }
    }
    DashedRule()
}

/** The field and button that make a new label or folder. */
@Composable
private fun NewName(@StringRes label: Int, ui: Ui, create: suspend Tomu.(String) -> Unit) {
    val field = retain { TextFieldState() }
    var busy by retain { mutableStateOf(false) }
    // Read when called, not taken from the last composition: a second tap can come before the next one.
    fun valid() = jsTrim(field.text.toString()).isNotEmpty() && !busy

    fun add() {
        if (!valid()) return
        busy = true
        val name = field.text.toString()
        ui.run {
            try {
                create(name)
                field.clearText()
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.padding(top = 16.dp)) {
        TitleField(field, ::add, label = stringResource(label), maxLength = MAX_LABEL_NAME)
        SolidButton(stringResource(R.string.settings_add), ::add, enabled = valid())
    }
}

/** Closes when the new name is saved; a failure keeps it open and says so. */
@Composable
private fun Rename(target: Target, current: String, ui: Ui, onClose: () -> Unit) {
    val field = retain(target) { TextFieldState(current) }
    var busy by retain(target) { mutableStateOf(false) }
    var tried by retain(target) { mutableStateOf(false) }
    val failed by ui.failed.collectAsState()
    fun valid() = jsTrim(field.text.toString()).isNotEmpty() && !busy

    fun save() {
        if (!valid()) return
        busy = true
        tried = true
        val name = field.text.toString()
        ui.run {
            var saved = false
            try {
                if (state.value.nameOf(target) != null) {
                    if (target.isLabel) renameLabel(target.id, name) else renameFolder(target.id, name)
                }
                saved = true
                onClose()
            } finally {
                if (!saved) busy = false
            }
        }
    }

    val heading = if (target.isLabel) R.string.settings_rename_label_title else R.string.settings_rename_folder_title
    TomuDialog(stringResource(heading), TomuTheme.viewSize, onClose) {
        TitleField(
            field,
            ::save,
            label = stringResource(R.string.settings_rename_name_field),
            maxLength = MAX_LABEL_NAME,
        )
        if (tried && failed) {
            Text(stringResource(R.string.save_failed), Modifier.padding(bottom = 8.dp), style = TomuTheme.type.body)
        }
        DialogActions {
            GhostButton(stringResource(R.string.confirm_cancel), onClose)
            SolidButton(stringResource(R.string.item_save), ::save, enabled = valid())
        }
    }
}
