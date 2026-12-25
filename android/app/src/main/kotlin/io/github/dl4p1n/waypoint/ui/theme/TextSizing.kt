package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.dl4p1n.waypoint.look.TextSize

/** The text size picked in Settings, Look. A dialog or menu reads it to size its own window ([TextSizedWindow]). */
val LocalTextSize = staticCompositionLocalOf { TextSize.Normal }

/**
 * [base] with text [scale] times as big. It asks [base] for every size and multiplies the answer, rather than only
 * raising fontScale, so it keeps Android 14's gentler scaling of words that are already big. Dp stay as they are.
 */
data class TextSizedDensity(private val base: Density, private val scale: Float) : Density {
  override val density: Float
    get() = base.density

  override val fontScale: Float
    get() = base.fontScale * scale

  override fun TextUnit.toDp(): Dp = with(base) { this@toDp.toDp() } * scale

  override fun Dp.toSp(): TextUnit = with(base) { (this@toSp / scale).toSp() }
}

/** [content] with its text at [size] times the phone's own text size. */
@Composable
fun TextSized(size: TextSize, content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalTextSize provides size) { TextSizedWindow(content) }
}

/**
 * Puts the picked text size on what's in a window of its own: a dialog, menu or picker opens with the phone's plain
 * size, not the page's. The ones in ui/common/Windows.kt do this already, so use those.
 */
@Composable
fun TextSizedWindow(content: @Composable () -> Unit) {
  val size = LocalTextSize.current
  val phone = LocalDensity.current
  // Provided at Normal too, so picking another size keeps what's on the page, such as how far it's scrolled.
  val sized = remember(phone, size) { if (size == TextSize.Normal) phone else TextSizedDensity(phone, size.scale) }
  CompositionLocalProvider(LocalDensity provides sized, content = content)
}
