package foo.tomu.ui.overview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.theme.TomuTheme

/** Says that a newer version is out, above the lists. */
@Composable
fun UpdateHint(onOpen: () -> Unit, onDismiss: () -> Unit) {
    Column {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.update_hint), style = TomuTheme.type.item)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SolidButton(stringResource(R.string.update_open), onOpen)
                GhostButton(stringResource(R.string.update_dismiss), onDismiss)
            }
        }
        HorizontalDivider(thickness = 1.5.dp, color = TomuTheme.colors.perf.copy(alpha = 0.45f))
    }
}
