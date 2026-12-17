package io.github.dl4p1n.waypoint.data.budget

import io.github.dl4p1n.waypoint.budget.BankProfiles
import io.github.dl4p1n.waypoint.data.sync.PrivateSyncRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The PC's bank profiles on the phone (docs/design/sync-design.md 1.9). The PC sends the text of its bank-profiles.json as the
 * synced preference bank_profiles, and the phone keeps it apart from its database, in [PrivateSyncRows], out of
 * Android's backups. The phone only reads it: nothing here changes it, so it never goes back to the PC. Never logged.
 */
class BankProfilesSource(private val rows: PrivateSyncRows) {
  private val state = MutableStateFlow(BankProfiles.NONE)

  /** The profiles in use, again each time a sync brings new ones. */
  val profiles: StateFlow<BankProfiles> get() = state

  /** Uses the profiles the PC sent from now on, and the new ones each sync brings. */
  fun follow(scope: CoroutineScope) {
    scope.launch(Dispatchers.IO) {
      rows.changes.collect {
        val profiles = read(rows)
        BankProfiles.adopt(profiles)
        state.value = profiles
      }
    }
  }

  companion object {
    const val TABLE = "preferences"
    const val UID = "pref:bank_profiles"

    /** The profiles the PC sent, or [BankProfiles.NONE] before it has, or when they can't be read. */
    fun read(rows: PrivateSyncRows): BankProfiles = (rows.row(TABLE, UID)?.get("value") as? String)?.let(BankProfiles::parse) ?: BankProfiles.NONE
  }
}
