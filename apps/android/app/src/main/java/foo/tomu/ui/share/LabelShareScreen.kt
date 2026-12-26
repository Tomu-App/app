// apps/web/src/routes/labels/[id]/share/+page.svelte.
package foo.tomu.ui.share

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.DisplayNameRequiredException
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.MAX_OWNER
import foo.tomu.core.protocol.jsTrim
import foo.tomu.ui.Ui
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageNote
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TitleField
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Where the sharing of a label stands. */
private sealed interface Step {
    /** Not asked for: a private label stays private until then. */
    data object Ask : Step
    data object Running : Step
    data object NeedName : Step
    data object Failed : Step

    /** Not a data class: its text must not hold the link. */
    class Ready(val link: String) : Step
}

/**
 * The link to all lists of one label. Sharing turns a private label into a shared one, so it only starts when the
 * person asks, or at once when the label is shared already.
 */
@Composable
fun LabelShareScreen(id: String, state: TomuState, ui: Ui) {
    val label = state.labels.find { it.id == id }
    // Retained, so that the name form and what was typed into it survive a rotation.
    var asksName by retain(id) { mutableStateOf(false) }
    val name = retain(id) { TextFieldState() }
    // The link holds the key: remembered only, never saved.
    var step by remember(id) { mutableStateOf(if (asksName) Step.NeedName else Step.Ask) }
    val scope = rememberCoroutineScope()

    // `first` runs before the label is shared.
    fun share(first: suspend Tomu.() -> Unit = {}) {
        if (step == Step.Running) return
        step = Step.Running
        scope.launch {
            step = try {
                ui.tomu.first()
                Step.Ready(ui.tomu.shareLabel(id))
            } catch (_: DisplayNameRequiredException) {
                Step.NeedName
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                Step.Failed
            }
            asksName = step == Step.NeedName
        }
    }

    LaunchedEffect(id, label?.shared) {
        if (label?.shared == true && step == Step.Ask) share()
    }

    Page(label?.name ?: stringResource(R.string.share_label_title), ui) {
        val at = step
        when {
            label == null -> PageNote(stringResource(R.string.label_missing))
            at is Step.Ready -> ShareView(at.link, label.name, stringResource(R.string.share_explain_label))
            at == Step.NeedName -> {
                PageTitle(stringResource(R.string.share_label_title))
                NameForm(name) {
                    val typed = name.text.toString()
                    if (jsTrim(typed).isNotEmpty()) share { setDisplayName(typed) }
                }
            }
            at == Step.Failed -> {
                PageTitle(label.name)
                PageNote(stringResource(R.string.share_label_failed))
                SolidButton(stringResource(R.string.start_retry), { share() })
            }
            // A shared label starts by itself.
            at == Step.Ask && !label.shared -> {
                PageTitle(label.name)
                Explain(stringResource(R.string.share_explain_label), Modifier.padding(bottom = 16.dp))
                SolidButton(stringResource(R.string.share_label_create), { share() })
            }
            else -> PageNote(stringResource(R.string.list_loading))
        }
    }
}

@Composable
private fun NameForm(name: TextFieldState, onDone: () -> Unit) {
    val spoken = stringResource(R.string.share_name_field)
    TitleField(
        name,
        onDone,
        Modifier.semantics {
            contentDescription = spoken
            contentType = ContentType.PersonFirstName
        },
        label = stringResource(R.string.share_name_prompt),
        maxLength = MAX_OWNER,
        capitalization = KeyboardCapitalization.Words,
    )
    SolidButton(
        stringResource(R.string.share_name_save),
        onDone,
        enabled = jsTrim(name.text.toString()).isNotEmpty(),
    )
}
