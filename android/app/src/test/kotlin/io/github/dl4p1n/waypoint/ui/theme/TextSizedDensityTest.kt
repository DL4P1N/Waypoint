package io.github.dl4p1n.waypoint.ui.theme

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/** The picked text size multiplies the phone's own rather than taking its place, and only for words. */
class TextSizedDensityTest {
  @Test
  fun it_multiplies_the_phones_text_size_and_leaves_dp_alone() {
    val sized = TextSizedDensity(Density(2f, 1.5f), 1.3f)
    assertEquals(1.95f, sized.fontScale, 0.001f)
    with(sized) {
      assertEquals(39f, 10.sp.toPx(), 0.01f)
      assertEquals(20f, 10.dp.toPx(), 0.01f)
      assertEquals(10f, 10.sp.toDp().toSp().value, 0.001f)
    }
  }

  /** As Android 14 scales: big words grow less than small ones. */
  private object Gentler : Density {
    override val density = 1f
    override val fontScale = 2f

    override fun TextUnit.toDp(): Dp = if (value >= 30f) value.dp else (value * 2).dp

    override fun Dp.toSp(): TextUnit = value.sp
  }

  @Test
  fun words_the_phone_leaves_alone_grow_only_by_the_picked_size() {
    with(TextSizedDensity(Gentler, 1.15f)) {
      assertEquals(23f, 10.sp.toPx(), 0.01f)
      assertEquals(34.5f, 30.sp.toPx(), 0.01f)
    }
  }
}
