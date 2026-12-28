package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.Hlc
import io.github.dl4p1n.waypoint.data.sync.HlcClock
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import kotlinx.serialization.json.JsonPrimitive

/**
 * "Which settings do you want to keep?" (docs/design/sync-design.md 2.3). A phone that pairs has settings of its own,
 * and so has the PC. Turning sync on stamps everything the phone holds as changed just then, so by the newest change
 * alone the phone's settings would replace the PC's without anyone having said so. So a new pairing holds the settings
 * a person sets (sync/schema.json's asked_keys) back, both ways, until it's known which side's to keep. Everything
 * else syncs meanwhile.
 *
 * Where that stands is kept in the identity file ([SyncIdentity.settingsChoice]), beside the database, so it outlasts
 * the app being closed:
 * - [CHECK]: just paired. The next merge has the PC's whole feed ([needsWholeFeed]), so it can tell whether any
 *   setting is set on both and differs. If none does there is nothing to ask and it settles at once; if one does it
 *   becomes [ASK].
 * - [ASK]: the phone is asking. The settings are neither sent nor taken in.
 * - [PC] or [PHONE]: answered. The phone reads the PC's feed from the start once more ([RoomSyncStore.cursorFor]), and
 *   that merge settles it.
 * - null: settled, or never asked. Settings sync like anything else: the newest change wins.
 *
 * Settling works on the settings the phone holds, each against the PC's record of it in that merge:
 * - The PC's stays where the phone has none set, where both are the same, and where they differ and the PC's were
 *   chosen. The phone's is stamped older than anything real, only for that merge, which then takes the PC's whole.
 * - The phone's stays where the PC has none set, and where they differ and the phone's were chosen. It's stamped
 *   anew, later than the PC's, and goes to the PC and on to every other device at the next sync.
 *
 * The savings goal is one setting in four parts ([GOAL]): a side with a goal has all four, so an empty date there means
 * no date, and one side's goal never takes the other's date.
 *
 * So a setting only one side has is kept either way, and nothing of the PC's protocol changes: an older PC sees a
 * phone whose settings arrive a sync later, already stamped to win or lose.
 */
object SettingsChoice {
  const val CHECK = "check"
  const val ASK = "ask"
  const val PC = "pc"
  const val PHONE = "phone"

  /** The synced table the settings are in. */
  const val TABLE = "preferences"

  /** The savings goal's amount, and the parts that only mean something with it. */
  private const val GOAL = "pref:savings_goal_cents"
  private val GOAL_PARTS = setOf(GOAL, "pref:savings_goal_by", "pref:savings_goal_set_on", "pref:savings_goal_start_cents")

  /** Whether [choice] has been answered and waits for the merge that settles it. */
  fun answered(choice: String?): Boolean = choice == PC || choice == PHONE

  /**
   * Whether the next merge has to see the PC's whole feed, not just what's new: the one that settles an answer, and
   * the one that finds out whether to ask. That one usually is the first sync, which reads it all anyway. It isn't
   * when the app was closed after that merge was written and before its outcome was noted here.
   */
  fun needsWholeFeed(choice: String?): Boolean = choice == CHECK || answered(choice)

  /** Whether the record is one a pairing asks about, held back while [choice] isn't settled. */
  fun holds(schema: SyncSchema, choice: String?, table: String, uid: String): Boolean =
    choice != null && table == TABLE && uid in schema.table(TABLE)?.askedUids.orEmpty()

  /** What a merge is to take in, and what the choice is once that merge has committed (null: settled). */
  class Step(val incoming: List<SyncRecord>, val next: String?)

  /**
   * Run inside a merge's write, before it reads anything: [incoming] is everything that came from the PC, and
   * [choice] isn't null. While the question is open the PC's settings are left out of the merge. Once it's settled
   * the phone's own are stamped to win or lose, and all of them are given a new change number, since the PC's place
   * in this phone's feed moved past them while they were held back.
   */
  suspend fun step(sql: SyncSql, schema: SyncSchema, choice: String, incoming: List<SyncRecord>, nowMs: Long): Step {
    val table = schema.table(TABLE)
    val asked = table?.askedUids.orEmpty()
    val phoneTable = table?.android
    if (asked.isEmpty() || phoneTable == null) return Step(incoming, null)
    // A stamp more than a day ahead stops the merge, so there is nothing for it to settle.
    if (incoming.any { record -> SyncJson.stamps(record).any { Hlc.ahead(it, nowMs) } }) return Step(incoming, choice)
    val theirs = incoming.filter { it.table == TABLE && it.uid in asked && it.gone == null }.associateBy { it.uid }
    val mine = sql.rows("SELECT uid, value FROM `$phoneTable`").associate { (it["uid"] as String) to (it["value"] as String?).orEmpty() }.filterKeys { it in asked }
    // Whether a side has the setting set. A part of the savings goal is set when that side has a goal.
    fun setHere(uid: String) = !mine[if (uid in GOAL_PARTS) GOAL else uid].isNullOrBlank()
    fun setThere(uid: String) = theirs[uid] != null && !valueOf(theirs[if (uid in GOAL_PARTS) GOAL else uid]).isNullOrBlank()
    val differs = mine.any { (uid, value) -> setHere(uid) && setThere(uid) && valueOf(theirs[uid]) != value }
    if (choice == ASK || (choice == CHECK && differs)) return Step(incoming.filter { it.table != TABLE || it.uid !in asked }, ASK)

    val clock = RoomSyncStore.clock(sql) ?: error("Sync is off")
    // Later than every stamp the PC has on these settings, whatever the two clocks say.
    val seen = theirs.values.flatMap(SyncJson::stamps).maxOrNull()
    val (next, newer) = (seen?.let { HlcClock(clock.wall, clock.counter).receive(it, nowMs) } ?: HlcClock(clock.wall, clock.counter)).tick(nowMs, clock.device)
    val older = Stamp.format(0, 0, clock.device)
    var seq = clock.seq
    for ((uid, value) in mine) {
      val their = theirs[uid]
      val pcStays = their != null && (!setHere(uid) || (setThere(uid) && (choice != PHONE || valueOf(their) == value)))
      val stamp = if (pcStays) older else newer
      sql.exec("INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES (?, ?, ?, ?, NULL, ?, NULL)", TABLE, uid, stamp, stamp, ++seq)
      sql.exec("DELETE FROM sync_fields WHERE table_name = ? AND uid = ? AND held IS NULL", TABLE, uid)
      sql.exec("UPDATE sync_fields SET stamp = ?, base = NULL WHERE table_name = ? AND uid = ?", stamp, TABLE, uid)
    }
    sql.exec("UPDATE sync_clock SET wall = ?, counter = ?, seq = ?", next.wall, next.counter, seq)
    return Step(incoming, null)
  }

  /** A setting's value in a record from the PC, or null when it has none. */
  private fun valueOf(record: SyncRecord?): String? = (record?.groups?.get("value")?.value?.get("value") as? JsonPrimitive)?.takeIf { it.isString }?.content
}
