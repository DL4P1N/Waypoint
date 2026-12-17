package io.github.dl4p1n.waypoint.composeapp.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import io.github.dl4p1n.waypoint.look.CalmMotion
import kotlinx.coroutines.launch

/**
 * What a press looks like on anything tappable: a fill of [color] fades in over 120 ms while the finger is down and
 * out over 200 ms after (docs/design/look.md, Motion). The app's theme gives the words colour, faint, so a press
 * lightens a black page and darkens a light one; the filled button gets its own words colour, so a press darkens it.
 * With Reduce Motion the fill simply shows and goes.
 */
data class CalmPress(val color: Color) : IndicationNodeFactory {
  override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource, color)
}

private class PressNode(private val source: InteractionSource, private val color: Color) : Modifier.Node(), DrawModifierNode {
  private val shown = Animatable(0f)

  override fun onAttach() {
    coroutineScope.launch {
      val presses = mutableListOf<PressInteraction.Press>()
      source.interactions.collect { interaction ->
        when (interaction) {
          is PressInteraction.Press -> presses += interaction
          is PressInteraction.Release -> presses -= interaction.press
          is PressInteraction.Cancel -> presses -= interaction.press
        }
        val down = presses.isNotEmpty()
        launch {
          shown.animateTo(if (down) 1f else 0f, Motion.calm(if (down) CalmMotion.PRESS_IN_MS else CalmMotion.PRESS_OUT_MS)) { invalidateDraw() }
          invalidateDraw()
        }
      }
    }
  }

  override fun ContentDrawScope.draw() {
    drawContent()
    val alpha = shown.value
    if (alpha > 0f) drawRect(color.copy(alpha = color.alpha * alpha))
  }
}
