// apps/web/src/lib/app/components/Onboarding.svelte, without the install step.
package foo.tomu.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.MAX_OWNER
import foo.tomu.core.protocol.jsTrim
import foo.tomu.currentLanguage
import foo.tomu.model.legalLinks
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.Hint
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.components.SheetBody
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TitleField
import foo.tomu.ui.settings.DeleteText
import foo.tomu.ui.settings.LargeView
import foo.tomu.ui.settings.Language
import foo.tomu.ui.settings.Link
import foo.tomu.ui.settings.Section
import foo.tomu.ui.settings.Status
import foo.tomu.ui.theme.TomuTheme

private const val STEPS = 4

/** The first start: language, name, large view, delete buttons. It goes away once the client is onboarded. */
@Composable
fun Onboarding(state: TomuState, ui: Ui, offline: Boolean) {
    // Saved: switching the language recreates the activity.
    var step by rememberSaveable { mutableIntStateOf(1) }
    val name = rememberTextFieldState(state.displayName)
    var nameEmpty by rememberSaveable { mutableStateOf(false) }
    // A save is running: Next and Done ignore further taps until it ends.
    var busy by remember { mutableStateOf(false) }
    val failed by ui.failed.collectAsState()

    // A note about a failed save belongs to the step it happened on.
    LaunchedEffect(step) { ui.clearFailed() }

    // Who restored has their name and lists: on to the last question, which a backup does not answer.
    LaunchedEffect(ui.backup.restoredAtStart) {
        if (!ui.backup.restoredAtStart) return@LaunchedEffect
        ui.backup.restoredAtStart = false
        name.setTextAndPlaceCursorAtEnd(ui.tomu.state.value.displayName)
        nameEmpty = false
        step = STEPS
    }

    fun save(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        ui.run {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    fun next() {
        if (step != 2) {
            step++
            return
        }
        val typed = name.text.toString()
        nameEmpty = jsTrim(typed).isEmpty()
        if (nameEmpty) return
        save {
            ui.tomu.setDisplayName(typed)
            // As it was stored, without the blanks around it.
            name.setTextAndPlaceCursorAtEnd(ui.tomu.state.value.displayName)
            step = 3
        }
    }

    Column(Modifier.fillMaxSize().testTag("onboarding")) {
        Board()
        Sheet(offline) {
            // Each step starts at the top.
            val scroll = key(step) { rememberScrollState() }
            SheetBody(scroll) {
                PageTitle(stringResource(R.string.onboarding_welcome))
                Text(
                    stringResource(R.string.onboarding_step, step, STEPS),
                    // Read out when the step changes.
                    Modifier.padding(bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = TomuTheme.colors.inkSoft,
                    style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
                )
                when (step) {
                    1 -> {
                        Section(R.string.settings_language_heading) { Language() }
                        Section(R.string.backup_heading) {
                            GhostButton(stringResource(R.string.backup_restore), ui.backup::chooseFile)
                        }
                    }
                    2 -> Section(R.string.settings_name_heading) {
                        Hint(stringResource(R.string.settings_name_hint))
                        TitleField(
                            name,
                            ::next,
                            Modifier.semantics { contentType = ContentType.PersonFirstName },
                            label = stringResource(R.string.settings_name_field),
                            maxLength = MAX_OWNER,
                            capitalization = KeyboardCapitalization.Words,
                        )
                        if (nameEmpty) Status(stringResource(R.string.settings_name_empty))
                    }
                    3 -> Section(R.string.settings_large_heading) { LargeView(state.largeView, ui) }
                    else -> Section(R.string.settings_delete_buttons_heading) {
                        DeleteExamples()
                        DeleteText(state.deleteText, ui)
                    }
                }
                if (failed) Status(stringResource(R.string.save_failed))
                if (step == STEPS) Privacy(ui)
                // Back on the left, forward on the right. They wrap when large type needs two lines.
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val button = Modifier.weight(1f).heightIn(min = 66.dp)
                    if (step > 1) GhostButton(stringResource(R.string.onboarding_back), { step-- }, button)
                    if (step < STEPS) {
                        SolidButton(stringResource(R.string.onboarding_next), ::next, button)
                    } else {
                        // The screen follows `state.onboarded` by itself.
                        SolidButton(
                            stringResource(R.string.onboarding_done),
                            { save { ui.tomu.completeOnboarding() } },
                            button,
                        )
                    }
                }
                Hint(stringResource(R.string.onboarding_later))
            }
        }
    }
}

/** The two choices side by side, the icon and the text. Only a picture: nothing to tap or read out. */
@Composable
private fun DeleteExamples() {
    val red = TomuTheme.colors.danger
    FlowRow(
        Modifier.padding(bottom = 8.dp).clearAndSetSemantics { testTag = "deleteExamples" },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val frame = Modifier.border(3.dp, red, RoundedCornerShape(6.dp))
        Box(frame.size(54.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(26.dp), tint = red)
        }
        Box(
            frame.heightIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.item_delete), color = red, style = TomuTheme.type.button)
        }
    }
}

@Composable
private fun Privacy(ui: Ui) {
    val browser = LocalUriHandler.current
    val privacy = legalLinks(currentLanguage(LocalContext.current)).second
    Column(Modifier.padding(top = 8.dp)) {
        Text(stringResource(R.string.onboarding_privacy), style = TomuTheme.type.body)
        // Without a browser this fails, which `run` says.
        Link(stringResource(R.string.settings_privacy)) { ui.run { browser.openUri(privacy) } }
    }
}
