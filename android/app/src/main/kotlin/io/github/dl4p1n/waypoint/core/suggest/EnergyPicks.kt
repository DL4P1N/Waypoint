package io.github.dl4p1n.waypoint.core.suggest

import io.github.dl4p1n.waypoint.core.Item
import java.time.LocalDate
import kotlinx.datetime.toKotlinLocalDate
import io.github.dl4p1n.waypoint.suggest.EnergyPicks as SharedEnergyPicks

/** What the energy buttons on To do ask for: I have 15 minutes, or Low energy. */
typealias EnergyLevel = io.github.dl4p1n.waypoint.suggest.EnergyLevel

/** The one thing picked, and a short plain reason. [item] is a step when the step is what to do. */
data class EnergyPick(val item: Item, val reason: String)

/**
 * Picks one thing for a short or tired stretch from dates and sizes alone, as the PC's EnergyPicks does, so the
 * buttons work offline and give the same answer every time. The rules are the shared EnergyPicks'.
 */
object EnergyPicks {
  /** How far ahead a big item counts as worth opening when nothing small is left. */
  const val BIG_LOOK_AHEAD_DAYS = SharedEnergyPicks.BIG_LOOK_AHEAD_DAYS

  const val FIFTEEN = SharedEnergyPicks.FIFTEEN
  const val LOW_ENERGY = SharedEnergyPicks.LOW_ENERGY

  /** The start of the reply for a pick. */
  fun heading(level: EnergyLevel): String = SharedEnergyPicks.heading(level)

  /** What To do says once a pick has started: "For 15 minutes: Email the made-up club. It's a small one." */
  fun reply(level: EnergyLevel, pick: EnergyPick): String = SharedEnergyPicks.reply(level, pick.item.title, pick.reason)

  /** [declined] holds refs just turned down with Not now ([NotNowDeclines]), which are passed over. */
  fun pick(open: List<Item>, level: EnergyLevel, today: LocalDate, declined: Set<String> = emptySet()): EnergyPick? {
    val items = SuggestItems(open)
    val pick = SharedEnergyPicks.pick(items.shared, level, today.toKotlinLocalDate(), declined) ?: return null
    return EnergyPick(items.itemOf(pick.item), pick.reason)
  }
}
