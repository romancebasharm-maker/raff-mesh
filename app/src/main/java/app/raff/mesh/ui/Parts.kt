@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.raff.mesh.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.valentinilk.shimmer.shimmer

/** Room under a list for the floating bar. */
val BarSpace = 116.dp

private val People = listOf(
    Wine to Color.White, Color(0xFFD8C39A) to Color(0xFF3B2A12), Color(0xFF5E4636) to Color.White,
    Color(0xFFBFD6C6) to Color(0xFF16402F), DeepRose to Color(0xFF5A1420), Color(0xFFC9D3DC) to Color(0xFF22313D),
)

/** A person keeps the same shape and colour everywhere, picked from their key. */
@Composable
fun Avatar(name: String, key: String, size: Dp, modifier: Modifier = Modifier) {
    val pick = key.hashCode().mod(People.size * 6)
    val shape = when (pick / People.size) {
        0 -> MaterialShapes.Cookie9Sided
        1 -> MaterialShapes.Clover4Leaf
        2 -> MaterialShapes.Square
        3 -> MaterialShapes.Sunny
        4 -> MaterialShapes.Cookie7Sided
        else -> MaterialShapes.Cookie12Sided
    }.toShape()
    val (color, ink) = People[pick % People.size]
    Badge(name.trim().take(1), size, shape, color, ink, modifier)
}

@Composable
fun Badge(text: String, size: Dp, shape: Shape, color: Color, ink: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(color, shape).clearAndSetSemantics { }, Alignment.Center) {
        Text(text, color = ink, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp, lineHeight = (size.value * 0.5f).sp)
    }
}

/** A floating pane that shows what scrolls beneath it. Without blur (Android 11 and older) it is nearly solid. */
fun Modifier.glass(backdrop: Backdrop, radius: Dp): Modifier = drawBackdrop(
    backdrop,
    shape = { RoundedCornerShape(radius) },
    effects = {
        vibrancy()
        blur(6.dp.toPx())
        lens(14.dp.toPx(), 22.dp.toPx())
    },
    onDrawSurface = { drawRect(Color(0xFFFFFDF8).copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.74f else 0.96f)) },
)

@Composable
fun ScreenTitle(title: String, text: String) = Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 14.dp)) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Mute)
}

@Composable
fun Section(text: String) = Text(
    text, Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 10.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = Wine,
)

/** Rows of one group: round outside, nearly square where they meet. */
fun groupShape(index: Int, count: Int, outer: Dp = 26.dp, inner: Dp = 6.dp): RoundedCornerShape {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(top, top, bottom, bottom)
}

@Composable
fun GroupRow(
    index: Int,
    count: Int,
    leading: @Composable () -> Unit,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = Mute,
    color: Color = Color.White,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val shapes = ListItemDefaults.shapes(shape = groupShape(index, count))
    val place = modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = if (index == count - 1) 0.dp else 3.dp).heightIn(min = 72.dp)
    val colors = ListItemDefaults.segmentedColors(containerColor = color)
    val body = @Composable { Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1) }
    val under = @Composable { Text(text, style = MaterialTheme.typography.bodyMedium, color = textColor, maxLines = 2) }
    if (onClick == null) {
        SegmentedListItem(shapes, place, leadingContent = leading, trailingContent = trailing, supportingContent = under, verticalAlignment = Alignment.CenterVertically, colors = colors, content = body)
    } else {
        SegmentedListItem(onClick, shapes, place, leadingContent = leading, trailingContent = trailing, supportingContent = under, verticalAlignment = Alignment.CenterVertically, colors = colors, content = body)
    }
}

@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, quiet: Boolean = false, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = 48.dp), enabled, RoundedCornerShape(10.dp),
    if (quiet) ButtonDefaults.buttonColors(containerColor = Rose, contentColor = Wine) else ButtonDefaults.buttonColors(),
    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
) { Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1) }

/** The picture of an empty or broken screen: three of the shapes people have here, around one icon. */
@Composable
fun Art(icon: ImageVector) = Box(Modifier.size(196.dp, 150.dp), Alignment.Center) {
    Box(Modifier.offset((-58).dp, (-22).dp).size(68.dp).background(Color(0xFFD8C39A), MaterialShapes.Clover4Leaf.toShape()))
    Box(Modifier.offset(60.dp, 28.dp).size(58.dp).background(Color(0xFFBFD6C6), MaterialShapes.Sunny.toShape()))
    Box(Modifier.size(112.dp).background(Wine, MaterialShapes.Cookie9Sided.toShape()), Alignment.Center) {
        Icon(icon, null, Modifier.size(44.dp), tint = Color.White)
    }
}

@Composable
fun Notice(title: String, text: String, art: @Composable () -> Unit, button: (@Composable ColumnScope.() -> Unit)? = null) = Column(
    Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    art()
    Spacer(Modifier.height(18.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    Spacer(Modifier.height(6.dp))
    Text(text, Modifier.widthIn(max = 320.dp), style = MaterialTheme.typography.bodyLarge, color = Mute, textAlign = TextAlign.Center)
    if (button != null) {
        Spacer(Modifier.height(20.dp))
        button()
    }
}

/** What a list looks like while it opens. */
@Composable
fun LoadingRows(count: Int = 6) = Column {
    LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp))
    Column(Modifier.shimmer().padding(horizontal = 12.dp), Arrangement.spacedBy(3.dp)) {
        repeat(count) { i ->
            Row(Modifier.fillMaxWidth().background(Color.White, groupShape(i, count)).padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(Low, MaterialShapes.Cookie9Sided.toShape()))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width((90 + i % 3 * 24).dp).height(13.dp).clip(RoundedCornerShape(7.dp)).background(Low))
                    Box(Modifier.width((170 - i % 3 * 22).dp).height(11.dp).clip(RoundedCornerShape(6.dp)).background(Low))
                }
            }
        }
    }
}
