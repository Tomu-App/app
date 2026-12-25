// apps/web/src/lib/app/components/QrCode.svelte.
package foo.tomu.ui.share

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import foo.tomu.R
import io.nayuki.qrcodegen.QrCode
import io.nayuki.qrcodegen.QrSegment
import kotlin.math.roundToInt

/** Light modules around the code on each side, as the QR standard asks. */
private const val QUIET_ZONE = 4

/** The QR code of `text` with error correction M, as rows of modules; true is dark. Without the quiet zone. */
fun qrModules(text: String): Array<BooleanArray> {
    val code = QrCode.encodeSegments(
        QrSegment.makeSegments(text),
        QrCode.Ecc.MEDIUM,
        QrCode.MIN_VERSION,
        QrCode.MAX_VERSION,
        // Any mask, and M stays M even where a higher level would fit.
        -1,
        false,
    )
    return Array(code.size) { y -> BooleanArray(code.size) { x -> code.getModule(x, y) } }
}

/** Black on white in light and dark mode: scanners need the contrast. */
@Composable
internal fun QrImage(text: String, modifier: Modifier = Modifier) {
    val modules = remember(text) { qrModules(text) }
    val spoken = stringResource(R.string.share_qr_alt)
    Canvas(
        modifier
            .widthIn(max = 324.dp)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .semantics {
                contentDescription = spoken
                role = Role.Image
            },
    ) {
        drawRect(Color.White)
        val module = size.width / (modules.size + 2 * QUIET_ZONE)
        // Whole pixels, so that no light seam shows between modules.
        fun edge(at: Int) = ((at + QUIET_ZONE) * module).roundToInt().toFloat()
        modules.forEachIndexed { y, row ->
            var x = 0
            while (x < row.size) {
                if (!row[x]) {
                    x++
                    continue
                }
                val start = x
                while (x < row.size && row[x]) x++
                drawRect(
                    Color.Black,
                    Offset(edge(start), edge(y)),
                    Size(edge(x) - edge(start), edge(y + 1) - edge(y)),
                )
            }
        }
    }
}
