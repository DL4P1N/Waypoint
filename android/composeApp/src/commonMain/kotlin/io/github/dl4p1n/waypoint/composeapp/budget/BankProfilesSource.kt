package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.budget.BankProfiles
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Where the iPhone's Budget gets the bank profiles that change how purchases and balances read (the PC keeps the real
 * ones in its gitignored bank-profiles.json and sends them; nothing about a real bank is in the repo). The iPhone talks
 * to no bank: bank rows and these profiles only come through sync.
 *
 * For now there are none, so the budget reads with [BankProfiles.NONE], as a phone does before the PC has sent any.
 * TODO(sync): once sync brings the PC's profiles, return them from here (read from [db] as they change) — this is the
 * one line to swap; BudgetStore already re-reads the page whenever the flow gives new profiles.
 */
object BankProfilesSource {
  @Suppress("UNUSED_PARAMETER")
  fun profiles(db: WaypointDatabase): Flow<BankProfiles> = flowOf(BankProfiles.NONE)
}
