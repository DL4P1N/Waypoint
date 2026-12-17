package io.github.dl4p1n.waypoint.core.money

/**
 * Whole cents from an amount in dollars, typed into a money box or read from a bank file. An amount past [MAX] either
 * way is turned away (null) instead of overflowing a Long: no real amount comes near it, and seventeen typed digits
 * would otherwise crash the app.
 */
object Cents {
  /** A trillion dollars, in cents. */
  const val MAX: Long = 100_000_000_000_000L

  private val max = Decimal.of(MAX)

  /** [dollars] in cents, rounded by [halves] (HALF_UP as the PC's forms round, HALF_EVEN as its imports do). */
  fun of(dollars: Decimal, halves: RoundingMode): Long? {
    require(halves == RoundingMode.HALF_UP || halves == RoundingMode.HALF_EVEN || halves == RoundingMode.HALF_DOWN) { "A half-way rounding" }
    // Below ten to the power of this: far past the most, or under a tenth of a cent, without writing all its digits out.
    val size = dollars.precision().toLong() - dollars.scale
    if (size > 15) return null
    if (size < -2) return 0
    val cents = dollars.movePointRight(2).setScale(0, halves)
    return if (cents.abs() > max) null else cents.toLong()
  }
}
