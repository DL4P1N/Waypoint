package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.sync.HeldRecord
import io.github.dl4p1n.waypoint.data.sync.KnownRecord
import io.github.dl4p1n.waypoint.data.sync.MergeOutcome
import io.github.dl4p1n.waypoint.data.sync.SyncField
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.data.sync.SyncTable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What a merge was decided from, and what it decided. */
class Decided(val known: Map<String, KnownRecord>, val held: Map<String, HeldRecord>, val outcome: MergeOutcome)

/**
 * Reads, of everything the phone holds, only the records one merge can read or change (docs/design/sync-design.md 2.6), so
 * taking one changed row from the PC doesn't read ten thousand.
 *
 * The merge itself ([SyncMerger]) is the same and still works on plain records. This hands it the records that came in
 * and the ones they name, lets it decide, then works out what else its rules could have read given what it decided,
 * reads that, and lets it decide again, until nothing more is asked for. Beyond the records that came in, the rules read:
 *  - every record a record names (its parents, the close it undoes), which decides what waits and what's held whole;
 *  - the children of a record that is deleted or comes back, or that starts or stops being one this phone shows
 *    (rule 5, and what sync_held keeps);
 *  - the records with the same join key as any record in hand, and the children of those that join (rule 7); for
 *    join_near, the ones its key, its also and its amount lead to;
 *  - the other History rows of the same item and due date, and the rows that undo a row in hand (rule 4);
 *  - an item's History, when its schedule came in changed on both sides (rule 3).
 * Every lookup may give more than was asked for, never less; the merge checks. Records come in [PhoneCodec.readAll]'s
 * order, so the merge sees them as it would with all of them.
 */
class MergeNeeds(private val schema: SyncSchema, private val merger: SyncMerger, private val codec: PhoneCodec, private val db: PhoneDb, private val sql: SyncSql) {
  private class Row(val place: Long, val record: KnownRecord)

  private class Kept(val place: Long, val record: HeldRecord)

  private val asked = HashSet<String>()
  private val rows = HashMap<String, Row>()
  private val kept = HashMap<String, Kept>()
  private val askedParents = HashSet<String>()
  private val askedFinds = HashSet<String>()
  private val wholeTables = HashSet<String>()
  private val ids = HashMap<String, Long?>()

  /** Text to look for in held values and held records: uids and join keys that a column can't be asked for. */
  private val needles = LinkedHashSet<String>()
  private val scanned = HashSet<String>()

  /** For each table, the tables and fields that can name one of its records. */
  private val referrers: Map<String, List<Pair<SyncTable, SyncField>>> =
    LinkedHashMap<String, MutableList<Pair<SyncTable, SyncField>>>().apply {
      for (table in schema.tables) for (field in table.references) for (target in targets(field)) getOrPut(target) { ArrayList() } += table to field
    }

  /** How many records have been read. */
  val read: Int get() = rows.size

  /**
   * Lets [merge] decide from what it needs, read a round at a time. [prepare] is run on each round's records first
   * ([io.github.dl4p1n.waypoint.data.sync.SyncAdopt]); [first] names records to read whatever came in.
   */
  suspend fun decide(
    incoming: List<SyncRecord>,
    first: Collection<String>,
    prepare: (Map<String, KnownRecord>, Map<String, HeldRecord>) -> Pair<Map<String, KnownRecord>, Map<String, HeldRecord>>,
    merge: (Map<String, KnownRecord>, Map<String, HeldRecord>) -> MergeOutcome,
  ): Decided {
    readWaiting()
    ask(incoming.map(SyncMerger::key) + kept.keys + first)
    while (true) {
      val (known, held) = prepare(known(), held())
      val outcome = merge(known, held)
      if (outcome.refused != null) return Decided(known, held, outcome)
      val more = wanted(known, held, incoming, outcome)
      if (more.isEmpty()) return Decided(known, held, outcome)
      ask(more)
    }
  }

  private fun known(): Map<String, KnownRecord> = rows.entries.sortedBy { it.value.place }.associateTo(LinkedHashMap()) { it.key to it.value.record }

  private fun held(): Map<String, HeldRecord> = kept.entries.sortedBy { it.value.place }.associateTo(LinkedHashMap()) { it.key to it.value.record }

  /** Everything that waits is tried again by every merge. */
  private suspend fun readWaiting() {
    for (row in sql.rows("SELECT rowid AS place, record, waiting_for FROM sync_held WHERE waiting_for IS NOT NULL")) {
      val record = SyncJson.parse(row["record"] as String)
      kept[SyncMerger.key(record)] = Kept(row["place"] as Long, HeldRecord(record, row["waiting_for"] as String))
    }
  }

  private suspend fun ask(keys: Collection<String>) {
    for (k in keys) if (asked.add(k)) load(k.substringBefore('/'), k.substringAfter('/'))
  }

  /** One record, as [PhoneCodec.readAll] would give it. */
  private suspend fun load(table: String, uid: String) {
    val row = sql.rows("SELECT rowid AS place, via FROM sync_rows WHERE table_name = ? AND uid = ?", table, uid).firstOrNull()
    if (row != null) codec.read(table, uid)?.let { rows["$table/$uid"] = Row(row["place"] as Long, KnownRecord(it, row["via"] as String?)) }
    val whole = sql.rows("SELECT rowid AS place, record FROM sync_held WHERE table_name = ? AND uid = ? AND waiting_for IS NULL", table, uid).firstOrNull() ?: return
    val record = SyncJson.parse(whole["record"] as String)
    val k = SyncMerger.key(record)
    asked += k
    // Held records the change log doesn't list come after the ones it does.
    if (k !in rows) rows[k] = Row(HELD_FIRST + whole["place"] as Long, KnownRecord(record, null))
    kept[k] = Kept(whole["place"] as Long, HeldRecord(record, null))
  }

  /** The records the rules could have read to decide [outcome] that haven't been asked for yet. */
  private suspend fun wanted(known: Map<String, KnownRecord>, held: Map<String, HeldRecord>, incoming: List<SyncRecord>, outcome: MergeOutcome): Set<String> {
    val want = LinkedHashSet<String>()
    val came = (held.values.filter { it.waitingFor != null }.map { it.record } + incoming).groupBy(SyncMerger::key)
    // Every form of every record in hand: as it was here, as it came, as the two go together, and as it was left.
    val forms = ArrayList<SyncRecord>()
    known.values.mapTo(forms) { it.record }
    held.values.mapTo(forms) { it.record }
    forms += incoming
    for ((k, sent) in came) known[k]?.record?.let { forms += together(it, sent) }
    outcome.records.values.mapTo(forms) { it.record }
    outcome.held.values.mapTo(forms) { it.record }

    for (r in forms) {
      want += SyncMerger.key(r)
      want += named(r)
    }

    val parents = LinkedHashSet<String>()
    val before = { k: String -> known[k]?.record }
    val after = { k: String -> outcome.records[k]?.record }
    for (k in known.keys + outcome.records.keys + came.keys) {
      val was = known[k]?.record
      val now = outcome.records[k]?.record
      val sent = came[k].orEmpty()
      // Rule 5 reads the children of a record that goes, and of one a delete came for that stays.
      if (was != null && was.gone == null && (now == null || now.gone != null || sent.any { it.gone != null })) parents += k
      if ((was != null && merger.keepsOut(was, before)) != (now != null && merger.keepsOut(now, after))) parents += k
      // Rule 3 reads the item's closes when its schedule was changed on both sides.
      val schedule = was?.groups?.get("schedule")
      if (schedule != null && was.table == ITEMS && sent.any { it.groups["schedule"]?.let { g -> g.stamp != schedule.stamp } == true }) parents += k
    }

    for (table in schema.tables) {
      if (table.joins.isEmpty() && table.nearJoin == null) continue
      val mine = forms.filter { it.table == table.name && it.gone == null }
      if (mine.isEmpty()) continue
      val sameKey = HashMap<String, MutableSet<String>>()
      for (r in mine) {
        val join = merger.joinFor(table, r) ?: continue
        val value = SyncMerger.text(SyncMerger.flat(r)[join.key[0]]) ?: continue
        if (join.noCase) sameName(table, join.key[0], value, want) else find(table, join.key[0], JsonPrimitive(value), want)
        merger.joinKey(table, r)?.let { sameKey.getOrPut(it) { HashSet() } += r.uid }
      }
      // A join reads the children of every record it joins, to stamp itself after them and to move them.
      for (uids in sameKey.values) if (uids.size > 1) uids.mapTo(parents) { "${table.name}/$it" }
      table.nearJoin?.let { near ->
        for (r in mine) {
          val values = SyncMerger.flat(r)
          for (read in listOfNotNull(SyncMerger.text(values[near.apartField]), near.also?.let { SyncMerger.text(values[it]) })) {
            find(table, near.apartField, JsonPrimitive(read), want)
            near.also?.let { find(table, it, JsonPrimitive(read), want) }
          }
          values[near.same[0]]?.takeIf { it !is JsonNull }?.let { find(table, near.same[0], it, want) }
        }
        if (mine.mapTo(HashSet()) { it.uid }.size > 1) mine.mapTo(parents) { SyncMerger.key(it) }
      }
    }

    // Rule 4: the other closes of the same occurrence, and whatever undoes a row in hand.
    for (r in forms) {
      if (r.table != HISTORY || r.gone != null) continue
      r.groups["entry"]?.value?.let { sameOccurrence(it, want) }
      referrersOf(SyncMerger.key(r), undoes = true, want)
    }

    for (k in parents) referrersOf(k, undoes = false, want)
    scan(want)
    want.removeAll(asked)
    return want
  }

  /** A record here and the copies that came for it, group by group the newer: what the join rules see of it. */
  private fun together(here: SyncRecord, sent: List<SyncRecord>): SyncRecord {
    val groups = LinkedHashMap<String, SyncGroup>(here.groups)
    for (r in sent) for ((name, g) in r.groups) if (groups[name].let { it == null || g.stamp > it.stamp }) groups[name] = g
    return here.copy(gone = null, groups = groups)
  }

  /** Every record [r] names, in each table the name could be in. */
  private fun named(r: SyncRecord): List<String> {
    val table = schema.table(r.table) ?: return emptyList()
    if (table.references.isEmpty()) return emptyList()
    val values = SyncMerger.flat(r)
    return table.references.flatMap { field -> SyncMerger.text(values[field.name])?.let { uid -> targets(field).map { "$it/$uid" } }.orEmpty() }
  }

  private fun targets(field: SyncField): List<String> = field.refBy?.second?.values?.distinct() ?: field.refTables

  /** Where the phone keeps [field] of [table]'s records in columns: each phone table with its column. */
  private suspend fun places(table: SyncTable, field: SyncField): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    table.android?.let { phone -> if (field.embedded == null) field.androidColumn?.takeIf { c -> db.columns(phone).any { it.name == c } }?.let { out += phone to it } }
    for (route in table.androidRoutes) route.columns[field.name]?.takeIf { c -> db.columns(route.table).any { it.name == c } }?.let { out += route.table to it }
    return out
  }

  private suspend fun isText(phoneTable: String, column: String): Boolean = db.columns(phoneTable).first { it.name == column }.type.equals("TEXT", true)

  /** The id of a record's row in its table's own phone table, which is what a reference column holds. */
  private suspend fun idOf(table: String, uid: String): Long? =
    ids.getOrPut("$table/$uid") { schema.table(table)?.android?.let { phone -> sql.rows("SELECT id FROM `$phone` WHERE uid = ?", uid).firstOrNull()?.get("id") as Long? } }

  /** The records that name [parent]: its children, or with [undoes] the rows that undo it. */
  private suspend fun referrersOf(parent: String, undoes: Boolean, want: MutableSet<String>) {
    if (!askedParents.add("$undoes $parent")) return
    val table = parent.substringBefore('/')
    val uid = parent.substringAfter('/')
    for ((child, field) in referrers[table].orEmpty()) {
      if ((field.name == UNDOES) != undoes) continue
      for ((phoneTable, column) in places(child, field)) {
        val value: Any = if (isText(phoneTable, column)) uid else idOf(table, uid) ?: continue
        takeUids(child, sql.rows("SELECT uid FROM `$phoneTable` WHERE `$column` = ?", value), want)
      }
    }
    // A name the phone couldn't turn into a row's id is kept as the uid, in held values or a record held whole.
    needles += uid
  }

  /** The History rows about the same item and due date as [entry]. */
  private suspend fun sameOccurrence(entry: JsonObject, want: MutableSet<String>) {
    val item = SyncMerger.text(entry["item"]) ?: return
    val due = SyncMerger.text(entry["due_date"])
    if (!askedFinds.add("occurrence\u0000$item\u0000$due")) return
    val table = schema.table(HISTORY) ?: return
    val itemField = table.references.firstOrNull { it.name == "item" } ?: return
    val dueField = table.fields.firstOrNull { it.second.name == "due_date" }?.second
    for ((phoneTable, column) in places(table, itemField)) {
      val dueColumn = dueField?.let { places(table, it) }?.firstOrNull { it.first == phoneTable }?.second
      for (target in targets(itemField)) {
        val value: Any = if (isText(phoneTable, column)) item else idOf(target, item) ?: continue
        val found = if (dueColumn == null) sql.rows("SELECT uid FROM `$phoneTable` WHERE `$column` = ?", value) else sql.rows("SELECT uid FROM `$phoneTable` WHERE `$column` = ? AND `$dueColumn` IS ?", value, due)
        takeUids(table, found, want)
      }
    }
    needles += item
  }

  /** Records of [table] whose [name] may be [value]. */
  private suspend fun find(table: SyncTable, name: String, value: JsonElement, want: MutableSet<String>) {
    if (table.name in wholeTables || !askedFinds.add("${table.name}\u0000$name\u0000$value")) return
    val field = table.fields.firstOrNull { it.second.name == name }?.second ?: return wholeTable(table, want)
    val text = SyncMerger.text(value)
    if (field.isReference) {
      if (text != null) for (target in targets(field)) referrersOf("$target/$text", undoes = field.name == UNDOES, want)
      return
    }
    val places = places(table, field)
    // Held values and held records are looked through for text. Anything else needs a column wherever the record can be.
    if (text != null) needles += text else if (places.size < listOfNotNull(table.android).size + table.androidRoutes.size || table.android == null) return wholeTable(table, want)
    val stored = runCatching { WireValues.toDb(field.type, value) }.getOrNull() ?: return
    for ((phoneTable, column) in places) takeUids(table, sql.rows("SELECT uid FROM `$phoneTable` WHERE `$column` = ?", stored), want)
  }

  /** Records of [table] whose [name] is [value] whatever its case, as rule 7 joins names. */
  private suspend fun sameName(table: SyncTable, name: String, value: String, want: MutableSet<String>) {
    if (table.name in wholeTables || !askedFinds.add("${table.name}\u0000$name\u0000nocase\u0000${value.lowercase()}")) return
    val field = table.fields.firstOrNull { it.second.name == name }?.second
    val phone = table.android
    val column = field?.takeIf { !it.isReference && it.embedded == null }?.androidColumn?.takeIf { c -> phone != null && db.columns(phone).any { it.name == c } }
    // Only a table that keeps the name in a column of its one phone table can be asked for it.
    if (phone == null || column == null || table.androidRoutes.isNotEmpty()) return wholeTable(table, want)
    for (row in sql.rows("SELECT uid, `$column` AS name FROM `$phone`")) {
      if ((row["name"] as? String)?.lowercase() == value.lowercase()) (row["uid"] as String?)?.takeIf { it.isNotEmpty() }?.let { want += "${table.name}/$it" }
    }
    for (row in sql.rows("SELECT uid FROM sync_held WHERE table_name = ?", table.name)) want += "${table.name}/${row["uid"]}"
  }

  /** Every record of [table] the phone knows: for a small table, or a key no column or text search can find. */
  private suspend fun wholeTable(table: SyncTable, want: MutableSet<String>) {
    if (!wholeTables.add(table.name)) return
    for (log in listOf("sync_rows", "sync_held")) for (row in sql.rows("SELECT uid FROM $log WHERE table_name = ?", table.name)) want += "${table.name}/${row["uid"]}"
  }

  private fun takeUids(table: SyncTable, found: List<Map<String, Any?>>, want: MutableSet<String>) {
    for (row in found) (row["uid"] as String?)?.takeIf { it.isNotEmpty() }?.let { want += "${table.name}/$it" }
  }

  /** Looks through held values and held records for the text asked for since the last time, a few at once. */
  private suspend fun scan(want: MutableSet<String>) {
    val fresh = needles.filter { scanned.add(it) }
    for (some in fresh.chunked(SCAN_AT_ONCE)) {
      val args = some.map { JsonPrimitive(it).toString() }.toTypedArray()
      for ((log, text) in listOf("sync_fields" to "held", "sync_held" to "record")) {
        val any = some.joinToString(" OR ") { "instr($text, ?) > 0" }
        for (row in sql.rows("SELECT table_name, uid FROM $log WHERE $text IS NOT NULL AND ($any)", *args)) want += "${row["table_name"]}/${row["uid"]}"
      }
    }
  }

  companion object {
    private const val ITEMS = "items"
    private const val HISTORY = "item_history"
    private const val UNDOES = "undoes"
    private const val SCAN_AT_ONCE = 40

    /** Where records only sync_held has start in [PhoneCodec.readAll]'s order: after every sync_rows row. */
    private const val HELD_FIRST = Long.MAX_VALUE / 2

    /**
     * How deciding from every record ([full], from [allKnown] and [allHeld]) differs from deciding from only what was
     * read ([part]), or null when the two leave the phone the same: every record read ends the same, every record left
     * unread is left as it was, and the same records are sent back, written and held.
     */
    fun difference(part: Decided, allKnown: Map<String, KnownRecord>, allHeld: Map<String, HeldRecord>, full: MergeOutcome): String? {
      val out = ArrayList<String>()
      val mine = part.outcome
      if (mine.refused != full.refused) return "refused: ${mine.refused} with what was read, ${full.refused} with all"
      if (full.refused != null) return null
      val read = part.known.keys + mine.records.keys + part.held.keys + mine.held.keys
      for ((k, v) in part.known) if (allKnown[k] != v) out += "$k was read differently:\n      read $v\n      all  ${allKnown[k]}"
      for ((k, h) in part.held) if (allHeld[k] != h) out += "$k was read from sync_held differently:\n      read $h\n      all  ${allHeld[k]}"
      if (part.known.keys.toList() != allKnown.keys.filter { it in part.known }) out += "the records read aren't in the order all are in"
      for ((k, v) in full.records) {
        if (k in mine.records) {
          if (mine.records[k] != v) out += "$k ends different:\n      read ${mine.records[k]}\n      all  $v"
        } else if (k in read) out += "$k is known with all, and gone from what was read"
        else if (allKnown[k] != v) out += "$k wasn't read, and all changes it:\n      was ${allKnown[k]}\n      now $v"
      }
      for (k in mine.records.keys) if (k !in full.records) out += "$k is known from what was read, and not with all"
      for (k in allKnown.keys) if (k !in full.records && k !in read) out += "$k wasn't read, and all takes it out"
      if (mine.sendBack != full.sendBack) out += "sent back: read ${mine.sendBack - full.sendBack} only, all ${full.sendBack - mine.sendBack} only"
      if (mine.written != full.written) out += "written: read ${mine.written - full.written} only, all ${full.written - mine.written} only"
      for ((k, h) in full.held) {
        if (k in read) {
          if (mine.held[k] != h) out += "$k is held differently:\n      read ${mine.held[k]}\n      all  $h"
        } else if (allHeld[k] != h) out += "$k wasn't read, and all holds it anew: $h"
      }
      for (k in mine.held.keys) if (k !in full.held) out += "$k is held from what was read, and not with all"
      for (k in allHeld.keys) if (k !in full.held && k !in read) out += "$k wasn't read, and all lets it out of sync_held"
      if (mine.clock != full.clock) out += "clock: ${mine.clock} with what was read, ${full.clock} with all"
      return out.takeIf { it.isNotEmpty() }?.take(12)?.joinToString("\n")
    }
  }
}
