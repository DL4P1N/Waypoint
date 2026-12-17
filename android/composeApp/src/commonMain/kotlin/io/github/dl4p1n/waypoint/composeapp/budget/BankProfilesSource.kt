package io.github.dl4p1n.waypoint.composeapp.budget

import io.github.dl4p1n.waypoint.budget.BankProfiles
import io.github.dl4p1n.waypoint.sync.engine.PrivateRows
import io.github.dl4p1n.waypoint.sync.engine.StoredPrivateRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * The PC's bank profiles on the iPhone, as the Android app's BankProfilesSource (docs/design/sync-design.md 1.9). The PC sends
 * the text of its bank-profiles.json (gitignored there; nothing about a real bank is in the repo) as the synced
 * preference bank_profiles, and the phone keeps it apart from its database, in sync's private rows, out of backups.
 * The phone only reads it: nothing here changes it, so it never goes back to the PC. Never logged. The iPhone talks to
 * no bank: bank rows and these profiles only come through sync.
 */
object BankProfilesSource {
  const val TABLE = "preferences"
  const val UID = "pref:bank_profiles"

  /**
   * The profiles in use, read again each time a sync writes the private rows ([StoredPrivateRows.changes]), and
   * [BankProfiles.NONE] before the PC has sent any. [rows] is only asked for once the flow is collected, so sync's
   * files aren't opened while the app is still being put together; BudgetStore adopts each one as it comes.
   */
  fun profiles(rows: () -> StoredPrivateRows): Flow<BankProfiles> =
    flow {
      val private = rows()
      emitAll(private.changes.map { read(private) })
    }.flowOn(Dispatchers.Default)

  /** The profiles the PC sent, or [BankProfiles.NONE] before it has, or when they can't be read. */
  fun read(rows: PrivateRows): BankProfiles =
    runCatching { (rows.read()["$TABLE/$UID"]?.get("value") as? String)?.let(BankProfiles::parse) }.getOrNull() ?: BankProfiles.NONE
}
