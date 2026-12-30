package io.github.dl4p1n.waypoint.data.sync

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A record this device knows, and the peer it came from while it's unchanged here since (null when it's changed). */
data class KnownRecord(val record: SyncRecord, val via: String?)

/**
 * A record kept in sync_held: one this app can't show yet ([waitingFor] null), or one waiting. [waitingFor] is the uid
 * of a parent that hasn't arrived, value:<field> for a value this app needs that the record hasn't brought, or
 * write:<SQLite error code> when the database wouldn't take it. A waiting record is tried again after each merge.
 */
data class HeldRecord(val record: SyncRecord, val waitingFor: String?)

/**
 * What one merge leaves behind: every record the device knows, what sync_held holds, the table/uid of each record
 * whose result differs from what the peer sent (so it goes back), each row of the user's own tables inserted,
 * changed or deleted, and the clock. [refused] is "clocks" when nothing was merged.
 */
data class MergeOutcome(
  val records: Map<String, KnownRecord>,
  val held: Map<String, HeldRecord>,
  val sendBack: Set<String>,
  val written: Set<String>,
  val clock: HlcClock,
  val refused: String? = null,
)

/** Rule 3: whether a schedule's due date is one a close moved the item on to, and whether it only moved on by itself. */
private enum class Moved {
  NO,
  BY_ITSELF,
  FINISHED,
}

/** Which app is merging: the PC shows every table, the phone holds some records whole (sync/schema.json). */
enum class SyncApp {
  PC,
  PHONE,
}

/**
 * The merge of docs/design/sync-design.md 2.6 and 2.7 on records alone, with no database: the newest group wins, plus rules
 * 3 to 7. The phone's Room store loads what it knows as records, runs this, and writes back what changed, so the
 * JVM tests and the device run the very same rules.
 *
 * [kindOf] names the kind of device ("phone" or "pc") behind a stamp's 8 hex device part, for a note copy's title.
 */
class SyncMerger(private val schema: SyncSchema, private val app: SyncApp, private val kindOf: (String) -> String?) {

  fun merge(peer: String, now: Long, clock: HlcClock, local: Map<String, KnownRecord>, held: Map<String, HeldRecord>, incoming: List<SyncRecord>): MergeOutcome {
    // A preference that doesn't sync is refused before anything reads it, deletes and stamps too, so it can't stop the rest.
    val taken = incoming.filter { schema.syncs(it.table, it.uid) }
    val stamps = taken.flatMap(SyncJson::stamps)
    if (stamps.any { Hlc.ahead(it, now) }) return MergeOutcome(local, held, emptySet(), emptySet(), clock, refused = "clocks")
    val run = Run(peer, local, held)
    run.mergeAll(taken)
    return run.outcome(clock.mergeReceive(stamps, now))
  }

  /** One merge's working state. */
  private inner class Run(private val peer: String, private val before: Map<String, KnownRecord>, held: Map<String, HeldRecord>) {
    val state = LinkedHashMap<String, SyncRecord>().apply { before.forEach { (k, v) -> put(k, v.record) } }
    val waiting = LinkedHashMap<String, HeldRecord>()
    private val heldBefore = held

    /** What the peer sent, per key, with records released from waiting counted as sent. */
    val sent = LinkedHashMap<String, SyncRecord>()
    private val schedules = LinkedHashMap<String, Pair<SyncGroup, SyncGroup>>()
    private val copies = ArrayList<SyncRecord>()

    fun mergeAll(incoming: List<SyncRecord>) {
      // Records that were waiting for a parent are tried again with this set. One that doesn't sync is dropped.
      val released = heldBefore.values.filter { it.waitingFor != null }.map { it.record }.filter { schema.syncs(it.table, it.uid) }
      for (r in (released + incoming).sortedBy { schema.order(it.table) }) {
        val k = key(r)
        sent[k] = sent[k]?.let { combine(it, r, collect = false) } ?: r
      }
      for ((k, r) in sent) state[k] = state[k]?.let { combine(it, r, collect = true) } ?: r
      for (copy in copies) state[key(copy)] = state[key(copy)]?.let { combine(it, copy, collect = false) } ?: copy
      deletes()
      folderLoops()
      joins()
      joinsNear()
      duplicateCloses()
      repointUndoes()
      finishedOccurrences()
    }

    // The general rule, rule 2, rule 5's delete against a change, and the parts of rules 3 and 6 that need both sides.
    // Whenever the two copies are put together, born is the later of the two, as on the PC (vectors/merge/born.json),
    // so it ends the same everywhere. A copy here that stays whole stays as it is.
    fun combine(l: SyncRecord, i: SyncRecord, collect: Boolean): SyncRecord {
      val born = maxOf(l.born, i.born)
      if (l.gone != null && i.gone != null) return l.copy(born = born, gone = maxOf(l.gone, i.gone), groups = emptyMap())
      if (i.gone != null) return if (i.gone > SyncJson.newest(l)) l.copy(born = born, gone = i.gone, groups = emptyMap()) else l
      if (l.gone != null) return if (SyncJson.newest(i) > l.gone) i.copy(born = born) else l
      val groups = LinkedHashMap(l.groups)
      var lostText: SyncGroup? = null
      for ((name, ig) in i.groups) {
        val lg = l.groups[name]
        if (lg == null) {
          groups[name] = ig
          continue
        }
        if (ig.stamp == lg.stamp) continue
        val incomingWins = ig.stamp > lg.stamp
        groups[name] = if (incomingWins) keepMissing(ig, lg) else lg
        if (!collect || l.table != "items" || !concurrent(lg, ig)) continue
        if (name == "schedule") schedules[key(l)] = lg to ig
        if (name == "text" && kindOf(l, i) == "Note" && lg.value["body"] != ig.value["body"]) lostText = if (incomingWins) lg else ig
      }
      val result = l.copy(born = born, groups = groups)
      lostText?.let { copies += noteCopy(result, it) }
      return result
    }

    /** A field the sender left out of a group keeps the receiver's value. */
    private fun keepMissing(winner: SyncGroup, other: SyncGroup): SyncGroup {
      val missing = other.value.filterKeys { it !in winner.value }
      return if (missing.isEmpty()) winner else winner.copy(value = JsonObject(winner.value + missing))
    }

    private fun kindOf(l: SyncRecord, i: SyncRecord): String? = text(l.groups["kind"]?.value?.get("kind")) ?: text(i.groups["kind"]?.value?.get("kind"))

    /** Rule 6: the losing text becomes a new note, the same on every device. */
    private fun noteCopy(note: SyncRecord, losing: SyncGroup): SyncRecord {
      val device = losing.stamp.substringAfterLast('-')
      val from = if (kindOf(device) == "phone") " (from your phone)" else " (from your PC)"
      val title = (text(losing.value["title"]) ?: "") + from
      val groups = note.groups.mapValues { (_, g) -> SyncGroup(losing.stamp, null, g.value) }.toMutableMap()
      groups["text"] = SyncGroup(losing.stamp, null, JsonObject(losing.value + ("title" to JsonPrimitive(title))))
      return SyncRecord(note.table, SyncJson.noteCopyUid(note.uid, losing.stamp), losing.stamp, null, groups)
    }

    // Rule 5: deletes reach children, a newer child keeps its parent, and a child waits for a parent it can't find.
    private fun deletes() {
      var changed = true
      while (changed) {
        changed = false
        // By key, not by entry: on the iPhone an entry can't be read once anything has been taken out of its map.
        for (k in state.keys.toList()) {
          val parent = state[k] ?: continue
          // A parent that was live here and is deleted now.
          val wasLive = before[k]?.record?.takeIf { it.gone == null } ?: continue
          if (parent.gone == null) continue
          val children = liveChildren(k)
          if (children.isEmpty()) continue
          if (parent.table == NOTE_FOLDERS) {
            for (child in children) state[key(child)] = takenOut(child, parent)
            changed = true
            continue
          }
          if (children.any { SyncJson.newest(it) > parent.gone }) {
            val stamp = Hlc.derived(listOf(parent.gone) + SyncJson.stamps(wasLive) + children.map(SyncJson::newest))
            state[k] = wasLive.copy(gone = null, groups = wasLive.groups.mapValues { (_, g) -> SyncGroup(stamp, parent.gone, g.value) })
          } else {
            for (child in children) state[key(child)] = child.copy(gone = Hlc.derived(listOf(parent.gone, SyncJson.newest(child))), groups = emptyMap())
          }
          changed = true
        }
        for (k in state.keys.toList()) {
          val child = state[k] ?: continue
          if (child.gone != null || k !in sent) continue
          for ((_, parentKey) in parents(child)) {
            val parent = state[parentKey]
            val gone = parent?.gone
            if (parent != null && gone == null) continue
            if (parent != null && parent.table == NOTE_FOLDERS) {
              state[k] = takenOut(child, parent)
              changed = true
              break
            }
            // A child older than its parent's delete goes with it. A newer one, or one whose parent hasn't come yet,
            // waits in sync_held: its parent's values are gone here, so it can't bring the parent back itself.
            if (gone != null && SyncJson.newest(child) < gone) state[k] = child.copy(gone = Hlc.derived(listOf(gone, SyncJson.newest(child))), groups = emptyMap())
            else wait(k, child, parentKey)
            changed = true
            break
          }
          // A row going in without a value this app needs waits for a copy that has it, keeping its stamps.
          val now = state[k]?.takeIf { it.gone == null } ?: continue
          val missing = missingValue(now) ?: continue
          if (!shows(now) { state[it] }) continue
          state.remove(k)
          waiting[k] = HeldRecord(now, VALUE + missing)
          changed = true
        }
      }
    }

    /**
     * Deleting a notes folder keeps its notes, but the device that deleted it could only move out the ones it knew of.
     * The rest go to Unfiled here, and a subfolder to the top, each with the merge's own stamp.
     */
    private fun takenOut(child: SyncRecord, folder: SyncRecord): SyncRecord {
      val name = if (child.table == NOTE_FOLDERS) "parent" else "folder"
      val stamp = Hlc.derived(SyncJson.stamps(folder) + SyncJson.stamps(child))
      return child.copy(groups = child.groups + (name to SyncGroup(stamp, null, JsonObject(child.groups.getValue(name).value + (name to JsonNull)))))
    }

    /**
     * Rule 11: notes folders never end up inside each other. A move is checked where it's made, but two moves made
     * apart can each be fine and together put each folder inside the other, where neither can be reached. The move
     * made first is the one undone: of the folders in the ring, the one whose parent has the oldest stamp goes to the
     * top, with the merge's own stamp, so every device that sees the ring makes the same change.
     */
    private fun folderLoops() {
      for (k in state.keys.filter { it.startsWith("$NOTE_FOLDERS/") }.sorted()) {
        while (true) {
          val loop = folderLoop(k) ?: break
          val first = loop.minWith(compareBy({ it.groups.getValue("parent").stamp }, { it.uid }))
          val parent = first.groups.getValue("parent")
          val stamp = Hlc.derived(loop.map { it.groups.getValue("parent").stamp })
          state[key(first)] = first.copy(groups = first.groups + ("parent" to SyncGroup(stamp, null, JsonObject(parent.value + ("parent" to JsonNull)))))
        }
      }
    }

    /** The folders that are each inside the next and the last inside the first, reached by going up from [start], or null. */
    private fun folderLoop(start: String): List<SyncRecord>? {
      val path = ArrayList<SyncRecord>()
      var k = start
      while (true) {
        val at = state[k]?.takeIf { it.gone == null } ?: return null
        val parent = text(at.groups["parent"]?.value?.get("parent")) ?: return null
        val again = path.indexOfFirst { it.uid == at.uid }
        if (again >= 0) return path.subList(again, path.size).toList()
        path += at
        k = "$NOTE_FOLDERS/$parent"
      }
    }

    /**
     * The first field this app keeps in its own table for the record that the record has no value for: one
     * sync/schema.json says is required, with no default to fall back on.
     */
    private fun missingValue(r: SyncRecord): String? {
      val table = schema.table(r.table) ?: return null
      val values = flat(r)
      val route = if (app == SyncApp.PHONE) table.androidRoutes.firstOrNull { text(values["kind"]) in it.kinds } else null
      for ((_, field) in table.fields) {
        if (!field.required || field.default != null) continue
        val place =
          when {
            app == SyncApp.PC -> !field.pcHasNone
            route != null -> field.name in route.columns
            else -> field.androidColumn != null
          }
        if (place && (values[field.name] == null || values[field.name] is JsonNull)) return field.name
      }
      return null
    }

    private fun wait(k: String, child: SyncRecord, parentKey: String) {
      state.remove(k)
      waiting[k] = HeldRecord(child, parentKey.substringAfter('/'))
    }

    /** Live records here that name [parentKey] in a reference other than undoes. */
    private fun liveChildren(parentKey: String): List<SyncRecord> = state.values.filter { it.gone == null && parents(it).any { (_, p) -> p == parentKey } }

    /** Each reference of a record to a parent, as (field, table/uid). A uid is looked for in each table it may name. */
    fun parents(r: SyncRecord): List<Pair<String, String>> {
      val table = schema.table(r.table) ?: return emptyList()
      val values = flat(r)
      return table.references.filter { it.name != "undoes" }.mapNotNull { field ->
        val uid = text(values[field.name]) ?: return@mapNotNull null
        val targets = field.targets(values)
        val found = targets.firstOrNull { "$it/$uid" in state } ?: targets.firstOrNull() ?: return@mapNotNull null
        field.name to "$found/$uid"
      }
    }

    // Rule 7: live records with the same name (or other join key) join, and the lower uid stays.
    private fun joins() {
      for (table in schema.tables.filter { it.joins.isNotEmpty() }) {
        val byKey = state.values.filter { it.table == table.name && it.gone == null }.groupBy { joinKey(table, it) }
        for ((joinKey, members) in byKey) {
          if (joinKey == null || members.size < 2) continue
          join(table, members.sortedBy { it.uid })
        }
      }
    }

    /**
     * Joins [sorted], lowest uid first, into that one: group by group the newer, except that a group the table's
     * join_keeps prefers beats one it doesn't, stamped by the join. With join_near's also, the joined record keeps the
     * other kind's key it took (or else the newest also a member has), stamped by the join. The others are deleted and
     * whatever pointed at them moves, all with the merge's own stamp.
     */
    private fun join(table: SyncTable, sorted: List<SyncRecord>) {
      val survivor = sorted.first()
      val memberKeys = sorted.map(::key).toSet()
      val children = state.values.filter { it.gone == null && key(it) !in memberKeys && parents(it).any { (_, p) -> p in memberKeys } }
      val stamp = Hlc.derived(sorted.map(SyncJson::newest) + children.map(SyncJson::newest))
      val groups = LinkedHashMap<String, SyncGroup>()
      for (member in sorted) for ((name, g) in member.groups) if (groups[name].let { it == null || g.stamp > it.stamp }) groups[name] = g
      // An answered copy beats one still waiting, whichever is newer, and keeps the join's stamp so it stays.
      table.joinKeeps?.let { keeps ->
        fun kept(g: SyncGroup): Boolean? = text(g.value[keeps.field])?.let { it != keeps.over }
        val newest = groups[keeps.group] ?: return@let
        if (kept(newest) != false) return@let
        val best = sorted.mapNotNull { it.groups[keeps.group] }.filter { kept(it) == true }.maxByOrNull { it.stamp } ?: return@let
        groups[keeps.group] = SyncGroup(stamp, null, best.value)
      }
      // A join of both kinds keeps the other read's key, so it never takes a second like payment as that read.
      table.nearJoin?.let { near ->
        val also = near.also ?: return@let
        val (groupSpec, _) = table.fields.firstOrNull { it.second.name == near.apartField } ?: return@let
        val g = groups[groupSpec.name] ?: return@let
        val keptKind = apartKind(near, text(g.value[near.apartField]))
        val otherRead = sorted.mapNotNull { text(flat(it)[near.apartField]) }.firstOrNull { apartKind(near, it).let { k -> k != null && k != keptKind } }
        val took = otherRead ?: sorted.mapNotNull { it.groups[groupSpec.name] }.filter { text(it.value[also]) != null }.maxByOrNull { it.stamp }?.let { text(it.value[also]) }
        if (took != null && took != text(g.value[also])) groups[groupSpec.name] = SyncGroup(stamp, null, JsonObject(g.value + (also to JsonPrimitive(took))))
      }
      state[key(survivor)] = survivor.copy(groups = groups)
      for (loser in sorted.drop(1)) state[key(loser)] = loser.copy(gone = stamp, groups = emptyMap())
      val loserKeys = memberKeys - key(survivor)
      for (child in children) {
        val moved = child.groups.toMutableMap()
        val tableOf = schema.table(child.table) ?: continue
        for (field in tableOf.references) {
          val uid = text(flat(child)[field.name]) ?: continue
          if (loserKeys.none { it == "${table.name}/$uid" }) continue
          val (groupSpec, _) = tableOf.fields.first { it.second === field }
          val g = moved[groupSpec.name] ?: continue
          moved[groupSpec.name] = SyncGroup(stamp, null, JsonObject(g.value + (field.name to JsonPrimitive(survivor.uid))))
        }
        state[key(child)] = child.copy(groups = moved)
      }
    }

    /**
     * Rule 7's near join (join_near). First, a record whose key is exactly one other record's also (the other read it
     * took) joins that one: the same money read again. Then two live records a read saw a day or two apart join when
     * each is the other's only such record, among those with no also, since one with an also has its other read and a
     * like record near it is another payment. Pairs are found before any joins, so the order records are looked at in
     * never matters.
     */
    private fun joinsNear() {
      for (table in schema.tables) {
        val near = table.nearJoin ?: continue
        val live = state.values.filter { it.table == table.name && it.gone == null && nearKind(near, it) != null }
        val pairs = ArrayList<Pair<SyncRecord, SyncRecord>>()
        near.also?.let { also ->
          for (record in live.sortedBy { it.uid }) {
            val took = text(flat(record)[also]) ?: continue
            if (live.count { text(flat(it)[also]) == took } != 1) continue
            val other = live.filter { it.uid != record.uid && text(flat(it)[near.apartField]) == took }.singleOrNull() ?: continue
            if (pairs.any { (a, b) -> a.uid in setOf(record.uid, other.uid) || b.uid in setOf(record.uid, other.uid) }) continue
            pairs += record to other
          }
        }
        val paired = pairs.flatMap { (a, b) -> listOf(a.uid, b.uid) }.toSet()
        val open = live.filter { it.uid !in paired && (near.also == null || text(flat(it)[near.also]) == null) }
        for (record in open) {
          val other = nearOnly(near, record, open) ?: continue
          if (nearOnly(near, other, open)?.uid != record.uid || pairs.any { (a, b) -> a.uid == record.uid || b.uid == record.uid }) continue
          pairs += record to other
        }
        for ((a, b) in pairs) join(table, listOf(a, b).sortedBy { it.uid })
      }
    }

    /** The only record [record] could be by join_near, or null when there's none or more than one. */
    private fun nearOnly(near: SyncTable.NearJoin, record: SyncRecord, live: List<SyncRecord>): SyncRecord? {
      val kind = nearKind(near, record) ?: return null
      val values = flat(record)
      val day = dayNumber(text(values[near.day])) ?: return null
      val found = live.filter { other ->
        if (other.uid == record.uid) return@filter false
        val theirs = nearKind(near, other)
        val otherValues = flat(other)
        val otherDay = dayNumber(text(otherValues[near.day]))
        theirs != null && theirs != kind && otherDay != null && kotlin.math.abs(otherDay - day) in 1..near.days &&
          near.same.all { f -> otherValues[f] != null && otherValues[f] !is JsonNull && otherValues[f] == values[f] }
      }
      return found.singleOrNull()
    }

    /** Which of join_near's kinds a key is, or null. */
    private fun apartKind(near: SyncTable.NearJoin, key: String?): String? = key?.let { k -> near.apartKinds.firstOrNull { k.startsWith(it) } }

    /** Which of join_near's kinds a record is, or null when it can't join that way. */
    private fun nearKind(near: SyncTable.NearJoin, r: SyncRecord): String? {
      val values = flat(r)
      if (text(values[near.prefixField])?.startsWith(near.prefix) != true) return null
      val apart = text(values[near.apartField]) ?: return null
      return near.apartKinds.firstOrNull { apart.startsWith(it) }
    }

    /** Days since 1970 for a yyyy-MM-dd date, or null when it isn't one. */
    private fun dayNumber(date: String?): Long? = date?.let { runCatching { LocalDate.parse(it).toEpochDays().toLong() }.getOrNull() }

    // Rule 4: two current closes of one occurrence become one.
    private fun duplicateCloses() {
      val closes = currentCloses()
      for ((_, group) in closes.groupBy { text(it.entry["item"]) to text(it.entry["due_date"]) }) {
        if (group.size < 2) continue
        val actions = group.map { text(it.entry["action"]) }
        val candidates =
          when {
            "Done" in actions && "Past" in actions -> group.filter { text(it.entry["action"]) != "Past" }
            // Past written on the day itself is Skip, the user's word: it beats one written after, when the day went by unanswered.
            actions.all { it == "Past" } -> group.filter { onItsDay(it) }.takeIf { it.isNotEmpty() && it.size < group.size } ?: group
            else -> group
          }
        val winner = candidates.sortedWith(compareByDescending<Close> { it.stamp }.thenBy { it.record.uid }).first()
        val stamp = Hlc.derived(group.map { SyncJson.newest(it.record) })
        for (loser in group - winner) state[key(loser.record)] = loser.record.copy(gone = stamp, groups = emptyMap())
      }
    }

    /**
     * Rule 4's last part: a live History row that undoes a close the merge deleted as a duplicate (in this merge or an
     * earlier one, so its delete is stamped by device 00000000) is pointed at the close that stayed. That's the current
     * close of the same source, item and due date, the lowest uid when there are several. The entry group is stamped
     * as derived over the undoing row, the deleted close and the close that stayed. Only rows this merge touched, or
     * that undo a close it touched, are looked at.
     */
    private fun repointUndoes() {
      val touched = state.keys.filter { it in sent || state[it] != before[it]?.record }
      val undoers = LinkedHashMap<String, SyncRecord>()
      for (k in touched) {
        val row = state[k]?.takeIf { it.table == "item_history" } ?: continue
        val gone = row.gone
        if (gone == null) {
          if (row.groups["entry"]?.value?.get("undoes")?.let(::text) != null) undoers[k] = row
        } else if (gone.substringAfterLast('-') == Stamp.MERGE_DEVICE) {
          for (r in state.values) if (r.table == "item_history" && r.gone == null && text(r.groups["entry"]?.value?.get("undoes")) == row.uid) undoers[key(r)] = r
        }
      }
      for ((k, row) in undoers) {
        val entry = row.groups["entry"] ?: continue
        val target = text(entry.value["undoes"]) ?: continue
        val gone = state["item_history/$target"]?.takeIf { it.gone != null && it.gone.substringAfterLast('-') == Stamp.MERGE_DEVICE } ?: continue
        val item = text(entry.value["item"]) ?: continue
        val source = text(entry.value["source"]) ?: "Capture"
        val due = text(entry.value["due_date"])
        val stays =
          currentCloses()
            .filter { (text(it.entry["source"]) ?: "Capture") == source && text(it.entry["item"]) == item }
            .filter { text(it.entry["due_date"]) == due && it.record.uid != row.uid }
            .minByOrNull { it.record.uid }
            ?.record ?: continue
        val stamp = Hlc.derived(SyncJson.stamps(row) + SyncJson.stamps(gone) + SyncJson.stamps(stays))
        state[k] = row.copy(groups = row.groups + ("entry" to SyncGroup(stamp, null, JsonObject(entry.value + ("undoes" to JsonPrimitive(stays.uid))))))
      }
    }

    private fun onItsDay(close: Close): Boolean {
      val at = text(close.entry["happened_at"])?.takeIf { it.length >= 10 } ?: return false
      val due = text(close.entry["due_date"]) ?: return false
      return at.take(10) <= due
    }

    private inner class Close(val record: SyncRecord) {
      val entry: JsonObject = record.groups.getValue("entry").value
      val stamp: String = record.groups.getValue("entry").stamp
    }

    /** Live History closes, not hidden, that no live row undoes. */
    private fun currentCloses(): List<Close> {
      val history = state.values.filter { it.table == "item_history" && it.gone == null && it.groups["entry"] != null }
      val undone = history.mapNotNull { text(it.groups.getValue("entry").value["undoes"]) }.toSet()
      return history
        .filter { text(it.groups.getValue("entry").value["action"]) in CLOSES }
        .filter { (it.groups["shown"]?.value?.get("hidden") as? JsonPrimitive)?.booleanOrNull != true }
        .filter { it.uid !in undone }
        .map(::Close)
    }

    /**
     * Rule 3: Done beats a concurrent change to the same occurrence. A repeating item that only moved on by itself
     * (SyncSettle stamps its schedule before the Past it logged) doesn't beat one, but of two that both moved on, by
     * Done or by themselves, the one further along stays.
     */
    private fun finishedOccurrences() {
      if (schedules.isEmpty()) return
      val closes = currentCloses()
      for ((k, pair) in schedules) {
        val r = state[k]?.takeIf { it.gone == null } ?: continue
        val (lg, ig) = pair
        val mine = closes.filter { text(it.entry["item"]) == r.uid }
        val local = movedOn(lg, mine)
        val incoming = movedOn(ig, mine)
        val localWins =
          when {
            local == incoming && local != Moved.BY_ITSELF -> continue
            local == Moved.NO || incoming == Moved.NO -> if (local == Moved.FINISHED) true else if (incoming == Moved.FINISHED) false else continue
            else -> (text(lg.value["due_date"]) ?: "").compareTo(text(ig.value["due_date"]) ?: "").let { if (it == 0) continue else it > 0 }
          }
        state[k] = r.copy(groups = r.groups + ("schedule" to if (localWins) lg else keepMissing(ig, lg)))
      }
    }

    /** How a schedule came to its due date: a current close of the item moved it there, or none did. */
    private fun movedOn(schedule: SyncGroup, closes: List<Close>): Moved {
      val due = text(schedule.value["due_date"]) ?: return Moved.NO
      val led = closes.filter { text(it.entry["next_due_date"]) == due }
      return when {
        led.any { text(it.entry["action"]) != "Past" || schedule.stamp >= it.stamp } -> Moved.FINISHED
        led.isNotEmpty() -> Moved.BY_ITSELF
        else -> Moved.NO
      }
    }

    fun outcome(clock: HlcClock): MergeOutcome {
      val records = LinkedHashMap<String, KnownRecord>()
      val sendBack = LinkedHashSet<String>()
      val written = LinkedHashSet<String>()
      val find = { k: String -> state[k] }
      val findBefore = { k: String -> before[k]?.record }
      for ((k, r) in state) {
        val s = sent[k]
        val b = before[k]
        val via =
          when {
            s != null && r == s -> peer
            b != null && r == b.record -> b.via
            else -> null
          }
        records[k] = KnownRecord(r, via)
        if (if (s != null) r != s else b == null || r != b.record) sendBack += k
        val shownBefore = b?.record?.takeIf { it.gone == null && shows(it, findBefore) }
        val shownAfter = r.takeIf { it.gone == null && shows(it, find) }
        if ((shownBefore == null) != (shownAfter == null) || (shownBefore != null && values(shownBefore) != values(shownAfter!!))) written += k
      }
      val held = LinkedHashMap<String, HeldRecord>()
      for ((k, r) in state) if (r.gone == null && !shows(r, find)) held[k] = HeldRecord(r, null)
      held.putAll(waiting)
      return MergeOutcome(records, held, sendBack, written, clock)
    }
  }

  /**
   * Whether this app keeps the record in its own table. The PC keeps every one it has a table for, and holds the rest
   * whole (a table only the phone has so far, such as regular_schedule). The phone holds a record whole when it has no
   * table for it, its kind or source isn't one the phone shows, a reference it keeps names a held record, or it's a
   * note deleted on the PC.
   */
  fun shows(r: SyncRecord, find: (String) -> SyncRecord?): Boolean = hasTableFor(r, find) && !(app == SyncApp.PHONE && deletedNote(r))

  /**
   * A note deleted on the PC, which keeps it canceled for Undo. The phone's notes have no canceled. Words typed on a
   * phone after the delete still show there, rather than going from under whoever typed them. Its History rows aren't
   * held with it.
   */
  private fun deletedNote(r: SyncRecord): Boolean {
    if (r.table != "items" || text(r.groups["kind"]?.value?.get("kind")) != "Note") return false
    val close = r.groups["close"] ?: return false
    return (close.value["canceled"] as? JsonPrimitive)?.booleanOrNull == true && close.stamp >= (r.groups["text"]?.stamp ?: "")
  }

  /**
   * Whether a record that points at [r] is held whole because of it: [r] is live and this app has no table for it.
   * A record that starts or stops being one changes what its children show as, though they didn't change themselves.
   */
  fun keepsOut(r: SyncRecord, find: (String) -> SyncRecord?): Boolean = r.gone == null && !hasTableFor(r, find)

  /** The join of [table] a record goes by (rule 7): the first whose when it meets, or null. */
  fun joinFor(table: SyncTable, r: SyncRecord): SyncTable.Join? {
    val values = flat(r)
    return table.joins.firstOrNull { join -> join.whenValues.all { (f, v) -> text(values[f]) in v } }
  }

  /** What a record joins by (rule 7): two live records of [table] with the same key are one thing. Null when it never joins. */
  fun joinKey(table: SyncTable, r: SyncRecord): String? {
    val join = joinFor(table, r) ?: return null
    val values = flat(r)
    // As the PC's JoinSameKeys: a record without its first key field, such as a typed purchase with no import key, never joins.
    if (text(values[join.key[0]]) == null) return null
    return "${table.joins.indexOf(join)}:" + join.key.joinToString("\u0000") { f -> text(values[f])?.let { if (join.noCase) it.lowercase() else it } ?: "\u0001" }
  }

  /** [above] is the records already being asked about on the way here, so folders inside each other don't go round for ever. */
  private fun hasTableFor(r: SyncRecord, find: (String) -> SyncRecord?, above: Set<String> = emptySet()): Boolean {
    if (app == SyncApp.PC) return schema.table(r.table)?.pc != null
    val table = schema.table(r.table) ?: return false
    if (table.android == null) return false
    val values = flat(r)
    if (table.androidRoutes.any { text(values["kind"]) in it.kinds }) return true
    val whenOk =
      table.androidWhen?.all { (field, allowed) ->
        val value = text(values[field]) ?: table.fields.firstOrNull { it.second.name == field }?.second?.default?.let(::text)
        value in allowed
      } ?: true
    if (!whenOk) return false
    for (field in table.references) {
      if (field.androidColumn == null || field.name == "undoes") continue
      val uid = text(values[field.name]) ?: continue
      val target = field.targets(values).firstNotNullOfOrNull { t -> find("$t/$uid") } ?: continue
      if (key(target) in above) continue
      if (target.gone == null && !hasTableFor(target, find, above + key(r))) return false
    }
    return true
  }

  companion object {
    val CLOSES = setOf("Done", "Past", "Canceled")

    private const val NOTE_FOLDERS = "note_folders"

    /** sync_held's waiting_for for a record without a value this app needs: value:<field>. */
    const val VALUE = "value:"

    fun key(r: SyncRecord) = "${r.table}/${r.uid}"

    /** Every group's values in one map. */
    fun flat(r: SyncRecord): Map<String, JsonElement> = r.groups.values.fold(emptyMap()) { acc, g -> acc + g.value }

    fun values(r: SyncRecord): Map<String, JsonObject> = r.groups.mapValues { it.value.value }

    fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    /**
     * Two values of a group are concurrent when neither change saw the other: their stamps differ, different devices
     * made them, and neither's base is the other's stamp or a later one by the device that made it.
     */
    fun concurrent(local: SyncGroup, incoming: SyncGroup): Boolean =
      local.stamp != incoming.stamp &&
        local.stamp.substringAfterLast('-') != incoming.stamp.substringAfterLast('-') &&
        !saw(incoming.base, local.stamp) &&
        !saw(local.base, incoming.stamp)

    /**
     * Whether a change made over [seen], its base, knew of [stamp]: the base is that stamp, or a later one by the same
     * device. A device's own changes to a group follow one another, so its later one was made knowing of its earlier
     * one, and a device that missed versions in between isn't told it has two edits made at once. The merge's own
     * stamps name no device, so they don't count.
     */
    private fun saw(seen: String?, stamp: String): Boolean {
      if (seen == null) return false
      if (seen == stamp) return true
      val device = seen.substringAfterLast('-')
      return device == stamp.substringAfterLast('-') && device != Stamp.MERGE_DEVICE && seen > stamp
    }
  }
}

/**
 * Records kept whole from before this phone had a table for them (docs/design/sync-design.md 1.2: "When a later version gains
 * the column, table or kind, it takes the held values in, with their stamps"). Each one the phone can show now waits
 * to be let out at this merge, so the merge writes it into its table like any record it had been waiting for.
 */
object SyncAdopt {
  const val WAITING = "adopt"

  fun wholeRecords(schema: SyncSchema, merger: SyncMerger, known: Map<String, KnownRecord>, held: Map<String, HeldRecord>): Pair<Map<String, KnownRecord>, Map<String, HeldRecord>> {
    val find = { k: String -> known[k]?.record }
    val adopt =
      held.filter { (_, h) -> h.waitingFor == null && h.record.gone == null && schema.table(h.record.table)?.android != null && merger.shows(h.record, find) }
    if (adopt.isEmpty()) return known to held
    return (known - adopt.keys) to (held + adopt.mapValues { it.value.copy(waitingFor = WAITING) })
  }
}
