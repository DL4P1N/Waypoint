package io.github.dl4p1n.waypoint.composeapp.theme

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

/**
 * [base] with text [scale] times as big, as Android's: the size picked in Settings, Look multiplies the iPhone's own
 * text size, up to twice the designed size in all (TextSize.onPhone). Dp stay as they are.
 */
internal data class TextSizedDensity(private val base: Density, private val scale: Float) : Density {
  override val density: Float
    get() = base.density

  override val fontScale: Float
    get() = base.fontScale * scale

  override fun TextUnit.toDp(): Dp = with(base) { this@toDp.toDp() } * scale

  override fun Dp.toSp(): TextUnit = with(base) { (this@toSp / scale).toSp() }
}
