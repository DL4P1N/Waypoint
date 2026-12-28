package io.github.dl4p1n.waypoint.sync.engine

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.dl4p1n.waypoint.backup.BackupChoice
import io.github.dl4p1n.waypoint.backup.FileBackupDisk
import io.github.dl4p1n.waypoint.backup.PhoneBackups
import io.github.dl4p1n.waypoint.budget.BudgetPeriod
import io.github.dl4p1n.waypoint.budget.BudgetStore
import io.github.dl4p1n.waypoint.core.ListEntry
import io.github.dl4p1n.waypoint.core.prefs.MemoryKeyValues
import io.github.dl4p1n.waypoint.data.DatabasePlace
import io.github.dl4p1n.waypoint.data.ItemEntity
import io.github.dl4p1n.waypoint.data.NoteEntity
import io.github.dl4p1n.waypoint.data.Sync
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncJson
import io.github.dl4p1n.waypoint.data.waypointDatabaseBuilder
import io.github.dl4p1n.waypoint.doses.DoseStore
import io.github.dl4p1n.waypoint.lists.ListsStore
import io.github.dl4p1n.waypoint.lists.RemovedListEntry
import io.github.dl4p1n.waypoint.notes.NoteStore
import io.github.dl4p1n.waypoint.notes.NotesInFolder
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCode
import io.github.dl4p1n.waypoint.sync.PairRead
import io.github.dl4p1n.waypoint.sync.TlsConnector
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import io.github.dl4p1n.waypoint.todo.DeletedTodo
import io.github.dl4p1n.waypoint.todo.TodoStore
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Long runs of ordinary use on one PC and two phones, made from a seed: adding, editing, finishing, undoing and
 * deleting To do items, repeating ones and doses, lists, notes and folders, purchases and categories, and settings,
 * with syncs in any order, syncs cut off partway, a phone away for weeks, clocks set ahead, restored backups, and
 * unpairing and pairing again, each pairing asking whose settings to keep when they differ. Once everything has
 * synced, every device must hold the same records, nothing the person made may be gone or there twice, one more sync
 * must send nothing, and Done and its undo must still work.
 *
 * The PC is its real listener and data layer (tests/SyncInteropHost, FuzzCommands), each phone the real SyncEngine and
 * RoomSyncStore on the bundled SQLite with the shared stores the iPhone uses, over real TLS on 127.0.0.1. It runs only
 * when -PsyncInteropHost names the built host, as LiveInteropTest does (scripts/sync-interop.ps1). Every value is made up.
 *
 * A run is a script: one JSON line a step, written out when a run fails, so it can be run again as it was
 * (WAYPOINT_FUZZ_SCRIPT) and cut down by deleting lines. WAYPOINT_FUZZ_SEEDS ("1-40" or "3,9"), WAYPOINT_FUZZ_STEPS and
 * WAYPOINT_FUZZ_OUT (a folder for failing scripts) widen it beyond the few fixed seeds a normal run takes.
 */
class SyncFuzzTest {
  private val host: String? =
    System.getProperty("waypoint.syncInteropHost")?.takeIf { it.isNotBlank() } ?: System.getenv("WAYPOINT_SYNC_INTEROP_HOST")?.takeIf { it.isNotBlank() }

  @Test
  fun random_use_on_a_pc_and_two_phones_ends_the_same_everywhere() {
    val path = host ?: return
    assertTrue(File(path).isFile, "The interop host isn't at $path; build tests/SyncInteropHost first")
    val out = System.getenv("WAYPOINT_FUZZ_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
    val steps = System.getenv("WAYPOINT_FUZZ_STEPS")?.toIntOrNull() ?: 60
    val failures = ArrayList<String>()
    val replay = System.getenv("WAYPOINT_FUZZ_SCRIPT")?.takeIf { it.isNotBlank() }
    val budgetMs = System.getenv("WAYPOINT_FUZZ_BUDGET_MS")?.toLongOrNull() ?: Long.MAX_VALUE
    val started = System.currentTimeMillis()
    var ran = 0
    if (replay != null) {
      val script = File(replay).readLines().filter { it.startsWith("{") }.map { Json.parseToJsonElement(it).jsonObject }
      val run = FuzzRun(path, script)
      val failure = run.run()
      failure?.let { failures += "script ${File(replay).name}: $it" }
      out?.let { File(it, "script.txt").writeText((failure ?: "ok") + "\n\n" + run.log.joinToString("\n")) }
      ran++
      // WAYPOINT_FUZZ_SHRINK=1 cuts a failing script down: lines go while it still fails the same way.
      if (failure != null && out != null && System.getenv("WAYPOINT_FUZZ_SHRINK") == "1") {
        val (short, tried) = shrink(path, script, kindOf(failure)) { System.currentTimeMillis() - started > budgetMs }
        File(out, "short.jsonl").writeText(short.joinToString("\n") { it.toString() } + "\n")
        val last = FuzzRun(path, short)
        File(out, "short.txt").writeText("${short.size} of ${script.size} lines after $tried tries\n" + (last.run() ?: "ok") + "\n\n" + last.log.joinToString("\n"))
      }
    } else {
      for (seed in seeds()) {
        if (System.currentTimeMillis() - started > budgetMs) break
        val script = FuzzScript(seed, steps, System.getenv("WAYPOINT_FUZZ_KINDS")).make()
        val run = FuzzRun(path, script)
        val failure = run.run()
        ran++
        out?.let { File(it, "summary.txt").appendText("seed $seed steps $steps: ${failure?.lineSequence()?.first() ?: "ok"} (${run.compared} merges compared, ${run.asked} settings questions)\n") }
        if (failure != null) {
          failures += "seed $seed: $failure"
          out?.let {
            File(it, "seed-$seed.jsonl").writeText(script.joinToString("\n") { line -> line.toString() } + "\n")
            File(it, "seed-$seed.txt").writeText(failure + "\n\n" + run.log.joinToString("\n"))
          }
        }
      }
    }
    out?.let { File(it, "summary.txt").appendText("ran $ran, failed ${failures.size}\n") }
    assertTrue(failures.isEmpty(), failures.joinToString("\n\n") { it.take(4000) })
  }

  /** What kind of failure this is: its first word, and for records that differ, their tables. */
  private fun kindOf(failure: String): String =
    failure.substringBefore(' ').substringBefore(':') + " " + failure.lineSequence().drop(1).filter { !it.startsWith(" ") && '/' in it }.map { it.substringBefore('/') }.toSortedSet()

  /** The shortest script found that fails as [kind], by leaving out runs of lines, then single lines, until none can go. */
  private fun shrink(path: String, script: List<JsonObject>, kind: String, outOfTime: () -> Boolean): Pair<List<JsonObject>, Int> {
    var best = script
    var tried = 0
    var chunk = (best.size / 2).coerceAtLeast(1)
    while (true) {
      var cut = false
      var at = 0
      while (at < best.size) {
        if (outOfTime()) return best to tried
        val without = best.subList(0, at) + best.subList((at + chunk).coerceAtMost(best.size), best.size)
        tried++
        if (FuzzRun(path, without).run()?.let(::kindOf) == kind) {
          best = without
          cut = true
        } else at += chunk
      }
      if (chunk == 1 && !cut) return best to tried
      chunk = if (cut && chunk == 1) 1 else (chunk / 2).coerceAtLeast(1)
    }
  }

  /**
   * A phone's first pairing with a PC that holds a lot (WAYPOINT_BIG="items,purchases,notes"): how long it takes, how
   * much memory, and what a pairing cut off partway leaves. Only measures; the numbers go to WAYPOINT_FUZZ_OUT/big.txt.
   */
  @Test
  fun first_pairing_with_a_large_database_is_measured() {
    val path = host ?: return
    val sizes = System.getenv("WAYPOINT_BIG")?.takeIf { it.isNotBlank() } ?: return
    val out = File(System.getenv("WAYPOINT_FUZZ_OUT") ?: ".").apply { mkdirs() }
    val report = File(out, "big.txt")
    fun say(text: String) {
      report.appendText(text + "\n")
      println(text)
    }
    val folder = Files.createTempDirectory("waypoint-sync-big").toFile()
    try {
      FuzzPc(path, listOf("--big", sizes)).use { pc ->
        say("sizes $sizes: the PC filled its database in ${pc.ready["fill_ms"]} ms and turned sync on in ${pc.ready["sync_on_ms"]} ms")
        val port = pc.ready.getValue("port").jsonPrimitive.int
        val sim = LocalDateTime(2026, 12, 10, 9, 0)
        val cuts = System.getenv("WAYPOINT_BIG_CUTS")?.takeIf { it.isNotBlank() }?.split(',')?.map { it.trim().toInt() } ?: emptyList()
        runBlocking {
          // A phone that pairs and is left alone.
          FuzzPhone("a", port, File(folder, "a")) { sim }.use { phone ->
            val heap = HeapWatch()
            val qr = pc.ask(buildJsonObject { put("op", "qr") })["qr"]!!.jsonPrimitive.content
            val invite = (PairCode.parse(qr, Clock.System.now().epochSeconds) as PairRead.Ok).invite
            phone.connector.reset()
            val started = System.currentTimeMillis()
            val outcome = phone.engine.pair(invite)
            val took = System.currentTimeMillis() - started
            val status = phone.engine.refresh()
            say("first pairing: $outcome in $took ms, problem=${status.problem}, pulled ${phone.connector.pulled} records, pushed ${phone.connector.pushed}, ${phone.connector.events} messages")
            say("  the phone's merge: ${phone.store.lastTimings}")
            say("  phone heap: ${heap.stop()}")
            say("  pc memory: ${pc.word("mem")}")
            say("  phone rows: " + listOf("items", "notes", "expenses", "item_history", "reminders", "list_entries", "sync_rows", "sync_fields", "sync_held").map { "$it=${phone.one("SELECT COUNT(*) FROM `$it`")}" }.joinToString())
            for (what in listOf("nothing new", "one phone change", "one PC change", "one PC change again")) {
              if (what == "one phone change") phone.todo.add(ItemEntity(kind = "Task", title = "Made up later errand"))
              if (what.startsWith("one PC change")) pc.ask(buildJsonObject { put("op", "addTask"); put("title", "Made up PC later errand $what"); put("now", sim.toString()) })
              val watch = HeapWatch()
              phone.connector.reset()
              val t = System.currentTimeMillis()
              val synced = phone.engine.syncNow()
              say("a later sync with $what: ${System.currentTimeMillis() - t} ms, problem=${synced.problem}, pushed ${phone.connector.pushed}, pulled ${phone.connector.pulled}; heap ${watch.stop()}")
            }
          }
          // Phones whose first pairing is cut off after so many messages, then try again.
          for (cut in cuts) {
            FuzzPhone("c$cut", port, File(folder, "c$cut")) { sim }.use { phone ->
              val qr = pc.ask(buildJsonObject { put("op", "qr") })["qr"]!!.jsonPrimitive.content
              val invite = (PairCode.parse(qr, Clock.System.now().epochSeconds) as PairRead.Ok).invite
              phone.connector.reset(cut)
              var t = System.currentTimeMillis()
              val outcome = phone.engine.pair(invite)
              val status = phone.engine.refresh()
              say("pairing cut off after $cut messages: $outcome in ${System.currentTimeMillis() - t} ms, state=${status.state} problem=${status.problem}, pulled ${phone.connector.pulled}, phone has ${phone.one("SELECT COUNT(*) FROM items")} items; PC members: ${pc.ask(buildJsonObject { put("op", "members") })["members"]}")
              phone.connector.reset()
              t = System.currentTimeMillis()
              val again = phone.engine.syncNow()
              say("  the next sync: ${System.currentTimeMillis() - t} ms, state=${again.state} problem=${again.problem}, pulled ${phone.connector.pulled}, pushed ${phone.connector.pushed}, phone has ${phone.one("SELECT COUNT(*) FROM items")} items, ${phone.one("SELECT COUNT(*) FROM sync_rows")} records")
            }
          }
        }
      }
    } finally {
      folder.deleteRecursively()
    }
  }

  /** The most heap in use while it watched, sampled, and what was in use before and after a collection. */
  private class HeapWatch {
    private val runtime = Runtime.getRuntime()
    private fun used() = (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576
    private val before = System.gc().let { used() }
    @Volatile private var peak = before
    @Volatile private var on = true
    private val watcher = thread(isDaemon = true) { while (on) { peak = maxOf(peak, used()); Thread.sleep(10) } }

    fun stop(): String {
      on = false
      watcher.join()
      System.gc()
      return "before $before MB, peak $peak MB (with garbage), after ${used()} MB, max ${runtime.maxMemory() / 1_048_576} MB"
    }
  }

  private fun seeds(): List<Long> {
    val text = System.getenv("WAYPOINT_FUZZ_SEEDS")?.takeIf { it.isNotBlank() } ?: return listOf(3L, 4L, 6L)
    return text.split(',').flatMap { part ->
      val ends = part.trim().split('-')
      if (ends.size == 2) (ends[0].toLong()..ends[1].toLong()).toList() else listOf(part.trim().toLong())
    }
  }
}

/** Makes a run's steps from its seed. Things are named by a token (T3, N7), which the title or text always carries. */
class FuzzScript(private val seed: Long, private val steps: Int, kinds: String?) {
  private val random = Random(seed)
  private val kinds = kinds?.takeIf { it.isNotBlank() }?.split(',')?.map { it.trim() }?.toSet()
  private var next = 0
  private val tasks = ArrayList<String>()
  private val repeats = ArrayList<String>()
  private val doses = ArrayList<String>()
  private val lists = ArrayList<String>()
  private val entries = ArrayList<Pair<String, String>>()
  private val notes = ArrayList<String>()
  private val folders = ArrayList<String>()
  private val expenses = ArrayList<String>()
  private val backups = HashMap<String, Int>()
  private var day = 0
  private val out = ArrayList<JsonObject>()

  private fun on(what: String) = kinds == null || what in kinds

  private fun token(prefix: String) = "$prefix${++next}"

  private fun device() = listOf("pc", "a", "b").random(random)

  private fun phone() = listOf("a", "b").random(random)

  private fun date() = LocalDate(2026, 12, 10).plus(day + random.nextInt(-1, 6), DateTimeUnit.DAY).toString()

  private fun time() = "%02d:%02d".format(random.nextInt(7, 22), listOf(0, 15, 30, 45).random(random))

  private fun step(d: String, op: String, build: MutableMap<String, JsonElement>.() -> Unit = {}) {
    out += JsonObject(LinkedHashMap<String, JsonElement>().apply { put("d", JsonPrimitive(d)); put("op", JsonPrimitive(op)); build() })
  }

  private fun MutableMap<String, JsonElement>.s(key: String, value: String?) { if (value != null) put(key, JsonPrimitive(value)) }

  private fun MutableMap<String, JsonElement>.n(key: String, value: Number) { put(key, JsonPrimitive(value)) }

  private fun MutableMap<String, JsonElement>.b(key: String, value: Boolean) { put(key, JsonPrimitive(value)) }

  fun make(): List<JsonObject> {
    // Both phones pair first, with a little made before either does.
    for (d in listOf("pc", "a", "b")) if (random.nextBoolean()) addTask(d)
    step("a", "pair")
    if (random.nextInt(4) > 0) step("b", "pair") else step("b", "pairLater")
    repeat(steps) { one() }
    return out
  }

  private fun addTask(d: String) {
    val t = token("T")
    tasks += t
    step(d, "addTask") { s("tok", t); s("date", if (random.nextInt(5) == 0) null else date()); s("time", if (random.nextInt(3) == 0) time() else null) }
  }

  private fun one() {
    val d = device()
    when (random.nextInt(100)) {
      in 0..17 -> step(phone(), "sync")
      in 18..21 -> if (on("cut")) step(phone(), "syncCut") { n("after", random.nextInt(0, 9)) } else step(phone(), "sync")
      in 22..29 -> addTask(d)
      in 30..33 ->
        if (on("repeat")) {
          val dose = on("dose") && random.nextInt(3) == 0
          val t = token(if (dose) "D" else "R")
          (if (dose) doses else repeats) += t
          step(d, "addRepeating") { s("tok", t); s("date", date()); s("time", time()); b("dose", dose); s("every", listOf("Day/1/", "Day/2/", "Week/1/").random(random)) }
        } else addTask(d)
      in 34..38 -> (tasks + repeats + doses).randomOrNull(random)?.let { t -> step(d, "rename") { s("tok", t); n("n", random.nextInt(1000)) } }
      in 39..42 -> (tasks + repeats + doses).randomOrNull(random)?.let { t -> step(d, "reschedule") { s("tok", t); s("date", date()); s("time", if (random.nextBoolean()) time() else null) } }
      in 43..49 -> (tasks + repeats + doses).randomOrNull(random)?.let { t -> step(d, "done") { s("tok", t) } }
      in 50..53 -> (tasks + repeats + doses).randomOrNull(random)?.let { t -> step(d, "reopen") { s("tok", t) } }
      in 54..56 -> (tasks + repeats + doses).randomOrNull(random)?.let { t ->
        step(d, "delete") { s("tok", t) }
        if (random.nextInt(3) == 0) step(d, "undoDelete") { s("tok", t) }
      }
      57 -> doses.randomOrNull(random)?.let { t -> step(d, "takeDose") { s("tok", t) } }
      in 58..59 ->
        if (on("time")) {
          val days = listOf(1, 1, 2, 3, 9, 25).random(random)
          day += days
          step("all", "time") { n("days", days) }
          for (each in listOf("pc", "a", "b").shuffled(random)) if (random.nextInt(4) > 0) step(each, "tick")
        }
      60 -> step(d, "tick")
      in 61..62 ->
        if (on("lists")) {
          val t = token("L")
          lists += t
          // Now and then the same name on two devices, which join.
          val shared = if (random.nextInt(3) == 0) "Shared ${random.nextInt(3)}" else null
          step(d, "listCreate") { s("tok", t); s("name", shared) }
        }
      in 63..67 -> if (on("lists")) lists.randomOrNull(random)?.let { l ->
        val e = token("E")
        entries += l to e
        step(d, "listAdd") { s("tok", l); s("etok", e) }
      }
      in 68..70 -> entries.randomOrNull(random)?.let { (_, e) -> step(d, "listCheck") { s("etok", e); b("done", random.nextBoolean()) } }
      71 -> entries.randomOrNull(random)?.let { (_, e) -> step(d, "listEdit") { s("etok", e); n("n", random.nextInt(1000)) } }
      72 -> entries.randomOrNull(random)?.let { (_, e) ->
        step(d, "listRemove") { s("etok", e) }
        if (random.nextBoolean()) step(d, "listRestore") { s("etok", e) }
      }
      73 -> lists.randomOrNull(random)?.let { l -> step(d, "listRename") { s("tok", l); n("n", random.nextInt(1000)) } }
      74 -> lists.randomOrNull(random)?.let { l ->
        if (random.nextBoolean()) step(d, "listDelete") { s("tok", l) }
        else {
          step(d, "listStartOver") { s("tok", l) }
          if (random.nextBoolean()) step(d, "listUndoStartOver") { s("tok", l) }
        }
      }
      in 75..78 ->
        if (on("notes")) {
          val t = token("N")
          notes += t
          step(d, "noteCreate") { s("tok", t); s("folder", if (random.nextBoolean()) folders.randomOrNull(random) else null) }
        }
      in 79..82 -> notes.randomOrNull(random)?.let { t -> step(d, "noteSave") { s("tok", t); n("n", random.nextInt(1000)) } }
      83 -> notes.randomOrNull(random)?.let { t ->
        step(d, "noteDelete") { s("tok", t) }
        if (random.nextBoolean()) step(d, "noteRestore") { s("tok", t) }
      }
      84 -> notes.randomOrNull(random)?.let { t -> step(d, "noteMove") { s("tok", t); s("folder", if (random.nextInt(4) == 0) null else folders.randomOrNull(random)) } }
      in 85..86 ->
        if (on("notes")) {
          val t = token("F")
          val parent = if (random.nextInt(3) == 0) folders.randomOrNull(random) else null
          folders += t
          step(d, "folderCreate") { s("tok", t); s("parent", parent) }
        }
      87 -> folders.randomOrNull(random)?.let { t ->
        if (random.nextBoolean()) step(d, "folderRename") { s("tok", t); n("n", random.nextInt(1000)) }
        else step(d, "folderDelete") { s("tok", t); b("toParent", random.nextBoolean()) }
      }
      in 88..90 ->
        if (on("money")) {
          val t = token("X")
          expenses += t
          step(d, "expenseAdd") { s("tok", t); n("cents", random.nextInt(100, 9000)); s("category", listOf(null, "Food", "Fun", "Made up").random(random)); s("date", date()) }
        }
      91 -> expenses.randomOrNull(random)?.let { t ->
        if (random.nextInt(3) == 0) step(d, "expenseDelete") { s("tok", t) } else step(d, "expenseCategorize") { s("tok", t); s("category", listOf("Food", "Fun", "Made up").random(random)) }
      }
      92 -> if (on("money")) step(d, "categoryAdd") { s("name", listOf("Fun", "Made up", "Made Up", "Hobby").random(random)); n("cents", random.nextInt(10, 400) * 100) }
      in 93..94 -> if (on("prefs")) step(d, "pref") { s("key", listOf("hourly_rate", "wait_hours", "theme", "work_commute_minutes", "bedtime_reminders").random(random)); s("value", random.nextInt(5, 60).toString()) }
      95 ->
        if (on("restore")) {
          if (backups[d] == null || random.nextBoolean()) {
            backups[d] = (backups[d] ?: 0) + 1
            step(d, "backup") { n("n", backups.getValue(d)) }
          } else step(d, "restore") { n("n", random.nextInt(if (d == "pc" && on("presync")) 0 else 1, backups.getValue(d) + 1)) }
        }
      96 ->
        if (on("pair")) {
          val p = phone()
          step(p, "unpair") { s("by", listOf("phone", "pc", "lost").random(random)) }
          if (random.nextBoolean()) step(p, "sync")
          if (random.nextInt(3) > 0) step(p, "pair")
        }
      97 -> step(phone(), "pair")
      98 -> if (on("clock")) step(d, "clockAhead") { n("ms", listOf(90_000L, 20 * 60_000L, 5 * 3_600_000L, 30 * 3_600_000L, 72 * 3_600_000L).random(random)) }
      else -> if (on("clock")) step(phone(), "clockWrong") { n("ms", listOf(0L, 0L, 5 * 60_000L, -5 * 60_000L, 3 * 3_600_000L, 48 * 3_600_000L).random(random)) }
    }
  }
}

/** The PC host process: one JSON line out per command in. */
private class FuzzPc(path: String, args: List<String> = emptyList()) : AutoCloseable {
  private val process: Process = ProcessBuilder((if (path.endsWith(".dll")) listOf("dotnet", path) else listOf(path)) + args).redirectErrorStream(false).start()
  private val out = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
  val errors = StringBuffer()
  val ready: JsonObject

  init {
    thread(isDaemon = true, name = "pc-host-stderr") { process.errorStream.bufferedReader().forEachLine { errors.appendLine(it) } }
    ready = line()
  }

  private fun line(): JsonObject {
    while (true) {
      val text = out.readLine() ?: fail("The PC host ended early. Its log:\n$errors")
      if (text.startsWith("{")) return Json.parseToJsonElement(text).jsonObject
    }
  }

  fun word(command: String): JsonObject {
    process.outputStream.write((command + "\n").toByteArray(Charsets.UTF_8))
    process.outputStream.flush()
    return line()
  }

  fun ask(command: JsonObject): JsonObject {
    process.outputStream.write((command.toString() + "\n").toByteArray(Charsets.UTF_8))
    process.outputStream.flush()
    val answer = line()
    answer["error"]?.let { fail("The PC host failed on $command:\n${it.jsonPrimitive.content}") }
    return answer
  }

  override fun close() {
    runCatching {
      process.outputStream.write("quit\n".toByteArray())
      process.outputStream.flush()
    }
    if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroyForcibly()
  }
}

/** A connection the test can cut off after so many messages, and that counts the records going each way. */
private class WatchedConnector(private val inner: Connector) : Connector {
  var cutAfter: Int? = null
  var events = 0
  var pushed = 0
  var pulled = 0
  val pushedKeys = ArrayList<String>()
  val pulledKeys = ArrayList<String>()

  fun reset(cut: Int? = null) {
    cutAfter = cut
    events = 0
    pushed = 0
    pulled = 0
    pushedKeys.clear()
    pulledKeys.clear()
  }

  override suspend fun open(endpoint: Endpoint, pins: List<ByteArray>, seen: (ByteArray) -> Unit): MessageChannel {
    val channel = inner.open(endpoint, pins, seen)
    return object : MessageChannel {
      override suspend fun send(message: JsonObject) {
        if (cut()) {
          channel.close()
          throw ConnectionError("cut off by the test before a send")
        }
        if ((message["type"] as? JsonPrimitive)?.content == "push") count(message, pushedKeys).also { pushed += it }
        channel.send(message)
      }

      override suspend fun receive(): JsonObject? {
        // The listener has acted on what was sent; only its answer is lost.
        val message = channel.receive()
        if (cut()) {
          channel.close()
          throw ConnectionError("cut off by the test before an answer")
        }
        if (message != null && (message["type"] as? JsonPrimitive)?.content == "changes") count(message, pulledKeys).also { pulled += it }
        return message
      }

      override fun close() = channel.close()
    }
  }

  private fun cut(): Boolean = cutAfter?.let { events++ >= it } ?: false

  private fun count(message: JsonObject, keys: MutableList<String>): Int {
    val records = message["records"]?.jsonArray ?: return 0
    for (r in records) keys += "${r.jsonObject["t"]?.jsonPrimitive?.content}/${r.jsonObject["u"]?.jsonPrimitive?.content}"
    return records.size
  }
}

/** One phone: its own database file, identity and engine, and the shared stores the iPhone's pages write through. */
/**
 * A phone's key store. Forgetting throws the old key away for good, and a key saved after that opens as usual: a phone
 * the PC removed can pair again. (The other tests' MemoryBox opens nothing once it has forgotten.)
 */
private class FuzzBox : KeyBox {
  private var era: Byte = 1

  override fun seal(plain: ByteArray) = byteArrayOf(era) + plain

  override fun open(sealed: ByteArray) = if (sealed.firstOrNull() == era) sealed.copyOfRange(1, sealed.size) else null

  override fun forget() {
    era++
  }
}

private class FuzzPhone(val name: String, private val port: Int, private val folder: File, private val simNow: () -> LocalDateTime) : AutoCloseable {
  val db: WaypointDatabase = waypointDatabaseBuilder(DatabasePlace(File(folder, "db").apply { mkdirs() }.path)).build()
  var identity = SyncIdentityFile(MemoryTextStorage(), FuzzBox())
  val connector = WatchedConnector(TlsConnector(connectMs = 3_000, readMs = 60_000))

  /** How far this phone's own clock is from the real one, for the sync messages and merges. */
  var clockWrongMs = 0L
  lateinit var store: RoomSyncStore
  lateinit var engine: SyncEngine

  val todo = TodoStore(db, simNow)
  val lists = ListsStore(db, simNow)
  val notes = NoteStore(db, simNow)
  val doses = DoseStore(db, simNow, todo)
  val budget = BudgetStore(db, simNow, TimeZone.UTC)
  private val driver = BundledSQLiteDriver()
  val backups =
    PhoneBackups(
      db = db,
      folder = File(folder, "copies").path,
      workFolder = File(folder, "work").path,
      disk = FileBackupDisk(),
      open = { driver.open(it) },
      prefs = MemoryKeyValues(),
      madeBy = "ios",
      appVersion = "0.1",
      now = { phoneNow() },
      zone = { TimeZone.UTC },
      syncSchema = { VectorSchema.schema },
      syncDevice = { identity.pairedDevice },
      afterRestore = { if (identity.exists) identity.resetCursors() },
    )

  /** How each merge decided from the records it read differed from deciding from all of them. */
  val differences = ArrayList<String>()
  var merges = 0

  val deleted = HashMap<String, DeletedTodo>()
  val removedEntries = HashMap<String, RemovedListEntry>()
  val deletedNotes = HashMap<String, NoteEntity>()
  val startedOver = HashMap<String, List<Long>>()
  val backupFiles = HashMap<Int, String>()

  init {
    wire()
  }

  fun phoneNow(): Instant = Clock.System.now() + clockWrongMs.milliseconds

  /** The engine and store over this phone's identity file, made again when the identity is replaced. */
  fun wire() {
    store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
    // Every merge is decided twice, from the records it asks for and from all of them (WAYPOINT_FUZZ_COMPARE=0 turns it off).
    if (System.getenv("WAYPOINT_FUZZ_COMPARE") != "0") store.comparedWithAll = { merges++; it?.let { d -> differences += d } }
    val held = store
    engine =
      SyncEngine(
        identity = identity,
        data =
          object : SyncData {
            override val store = held

            override suspend fun turnOn(now: Instant) = held.turnOn(now)

            override suspend fun clockDevice() = held.clockDevice()

            override suspend fun localChangeSeq() = held.localChangeSeq()

            override suspend fun fixClockAhead(now: Instant) = held.fixClockAhead(now)
          },
        connector = connector,
        finder = { Finder { _, _, _ -> emptyList() } },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { phoneNow() },
        phoneName = { "Made up phone $name" },
        app = "1.0",
        findMs = 200,
      )
  }

  suspend fun id(table: String, uid: String): Long? = db.write { it.rows("SELECT id FROM `$table` WHERE uid = ?", uid).firstOrNull()?.get("id") as Long? }

  suspend fun one(query: String, vararg args: Any?): Any? = db.write { it.rows(query, *args).firstOrNull()?.values?.firstOrNull() }

  /** Every record this phone would send a device it has never met, by table/uid. */
  suspend fun records(): Map<String, JsonObject> {
    // A phone that isn't paired has no feed to read, whether or not a change log is left in its data.
    if (!store.isOn() || identity.device == null) return emptyMap()
    val page = store.readFeed("ffffffffffffffffffffffffffffffff", SyncCursor("none", 0), Int.MAX_VALUE, Int.MAX_VALUE)
    return page.records.associate { "${it.table}/${it.uid}" to Json.parseToJsonElement(SyncJson.text(it)).jsonObject }
  }

  /** The uid of every row in this phone's synced tables, for when it has no feed to read. */
  suspend fun rowUids(): Set<String> = db.write { sql -> Sync.TABLES.flatMap { table -> sql.rows("SELECT uid FROM `$table` WHERE uid <> ''").map { it["uid"] as String } }.toSet() }

  /** How this phone's sync tables hold a record its feed doesn't give, for a failure's report. */
  suspend fun holds(key: String): String {
    if (!store.isOn()) return "sync is off"
    val (table, uid) = key.substringBefore('/') to key.substringAfter('/')
    return store.transaction { sql ->
      val row = sql.rows("SELECT born, gone, via, seq FROM sync_rows WHERE table_name = ? AND uid = ?", table, uid).firstOrNull()
      val held = sql.rows("SELECT waiting_for, record FROM sync_held WHERE table_name = ? AND uid = ?", table, uid).firstOrNull()
      "sync_rows ${row ?: "nothing"}, sync_held ${held?.let { "waiting_for=${it["waiting_for"]} ${it["record"].toString().take(300)}" } ?: "nothing"}"
    }
  }

  override fun close() = db.close()
}

/** Runs one script on a new PC and two new phones, then checks them. */
class FuzzRun(private val hostPath: String, private val script: List<JsonObject>) {
  val log = ArrayList<String>()
  private var sim = LocalDateTime(2026, 12, 10, 9, 0)
  private val uids = HashMap<String, String>()
  private val made = LinkedHashMap<String, String>() // token to table
  private val gone = HashSet<String>() // tokens the person deleted, or a restore took away for good

  /** How many merges on the phones were decided both ways and compared. */
  var compared = 0

  /** How many times a phone asked whose settings to keep. */
  var asked = 0
    private set
  private val entryList = HashMap<String, String>()
  private val notes = ArrayList<String>()

  /** The first thing that went wrong, or null. */
  fun run(): String? {
    val folder = Files.createTempDirectory("waypoint-sync-fuzz").toFile()
    try {
      FuzzPc(hostPath).use { pc ->
        val port = pc.ready.getValue("port").jsonPrimitive.int
        FuzzPhone("a", port, File(folder, "a")) { sim }.use { a ->
          FuzzPhone("b", port, File(folder, "b")) { sim }.use { b ->
            return try {
              runBlocking { withTimeout(600_000) { play(pc, mapOf("a" to a, "b" to b)) } }
            } catch (e: Throwable) {
              "THREW ${e::class.simpleName}: ${e.message}\n${e.stackTraceToString().lineSequence().take(25).joinToString("\n")}\nPC log:\n${pc.errors.toString().takeLast(3000)}"
            }
          }
        }
      }
    } finally {
      folder.deleteRecursively()
    }
  }

  private fun note(text: String) {
    log += text
  }

  private suspend fun play(pc: FuzzPc, phones: Map<String, FuzzPhone>): String? {
    devices = phones
    for ((index, step) in script.withIndex()) {
      sim = sim.toInstant(TimeZone.UTC).plus((3 + index % 7) * 60_000L, DateTimeUnit.MILLISECOND).toLocalDateTime(TimeZone.UTC)
      val d = step.getValue("d").jsonPrimitive.content
      val result = if (d == "pc") pcStep(pc, step) else if (d == "all") allStep(step) else phoneStep(pc, phones.getValue(d), step)
      note("$index $step -> $result")
      needsDiffer(phones)?.let { return it }
    }
    val failure = settleAndCheck(pc, phones)
    compared = phones.values.sumOf { it.merges }
    return failure ?: needsDiffer(phones)
  }

  /** A merge that read only what it needs and decided something else than it would have from every record. */
  private fun needsDiffer(phones: Map<String, FuzzPhone>): String? =
    phones.values.firstOrNull { it.differences.isNotEmpty() }?.let { "NEEDS: a merge on ${it.name} decided differently from the records it read than from all of them\n" + it.differences.first() }

  private fun allStep(step: JsonObject): String {
    if (step.s("op") == "time") sim = LocalDateTime(sim.date.plus(step.getValue("days").jsonPrimitive.int, DateTimeUnit.DAY), sim.time)
    return "now $sim"
  }

  private fun JsonObject.s(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

  private fun title(tok: String, n: Int? = null) =
    when (tok[0]) {
      'T' -> "$tok errand"
      'R' -> "$tok chore"
      'D' -> "$tok pill"
      'L' -> "$tok list"
      'E' -> "$tok entry"
      'N' -> "$tok note"
      'F' -> "$tok folder"
      else -> "$tok purchase"
    } + (n?.let { " r$it" } ?: "")

  private fun born(tok: String, table: String, uid: String?): String {
    if (uid == null) return "made, but no uid"
    uids[tok] = uid
    made[tok] = table
    return "ok $uid"
  }

  /** The PC's step: the same JSON with tokens swapped for uids and words. */
  private suspend fun pcStep(pc: FuzzPc, step: JsonObject): String {
    val op = step.s("op")!!
    val tok = step.s("tok")
    val etok = step.s("etok")
    val send = LinkedHashMap<String, JsonElement>()
    send["op"] = JsonPrimitive(op)
    send["now"] = JsonPrimitive(sim.toString())
    fun uidOf(t: String?): String? = t?.let { uids[it] }
    when (op) {
      "addTask", "addRepeating" -> {
        send["title"] = JsonPrimitive(title(tok!!))
        for (k in listOf("date", "time", "every", "dose")) step[k]?.let { send[k] = it }
      }
      "rename" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); send["title"] = JsonPrimitive(title(tok!!, step.getValue("n").jsonPrimitive.int)) }
      "reschedule" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); for (k in listOf("date", "time")) step[k]?.let { send[k] = it } }
      "done", "reopen", "delete", "undoDelete", "takeDose", "noteDelete", "noteRestore", "expenseDelete", "listDelete", "listStartOver", "listUndoStartOver" ->
        send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made")
      "tick", "backup" -> {}
      "listCreate" -> send["name"] = JsonPrimitive(step.s("name") ?: title(tok!!))
      "listAdd" -> {
        val list = uidOf(tok) ?: return "skip: not made"
        val name = pc.ask(sql("SELECT name FROM lists WHERE uid = '$list' AND archived_at IS NULL")).first() ?: return "skip: no list here"
        send["name"] = JsonPrimitive(name)
        send["text"] = JsonPrimitive(title(etok!!))
      }
      "listCheck" -> { send["uid"] = JsonPrimitive(uidOf(etok) ?: return "skip: not made"); send["done"] = step.getValue("done") }
      "listEdit" -> { send["uid"] = JsonPrimitive(uidOf(etok) ?: return "skip: not made"); send["text"] = JsonPrimitive(title(etok!!, step.getValue("n").jsonPrimitive.int)) }
      "listRemove", "listRestore" -> send["uid"] = JsonPrimitive(uidOf(etok) ?: return "skip: not made")
      "listRename" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); send["name"] = JsonPrimitive(title(tok!!, step.getValue("n").jsonPrimitive.int)) }
      "noteCreate" -> {
        send["title"] = JsonPrimitive(title(tok!!))
        send["body"] = JsonPrimitive("Words of $tok v0")
        uidOf(step.s("folder"))?.let { send["folder"] = JsonPrimitive(it) }
      }
      "noteSave" -> {
        send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made")
        send["title"] = JsonPrimitive(title(tok!!))
        send["body"] = JsonPrimitive("Words of $tok v${step.getValue("n").jsonPrimitive.int} from pc")
      }
      "noteMove" -> {
        send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made")
        step.s("folder")?.let { send["folder"] = JsonPrimitive(uidOf(it) ?: return "skip: folder not made") }
      }
      "folderCreate" -> { send["name"] = JsonPrimitive(title(tok!!)); uidOf(step.s("parent"))?.let { send["parent"] = JsonPrimitive(it) } }
      "folderRename" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); send["name"] = JsonPrimitive(title(tok!!, step.getValue("n").jsonPrimitive.int)) }
      "folderDelete" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); send["toParent"] = step.getValue("toParent") }
      "expenseAdd" -> { send["title"] = JsonPrimitive(title(tok!!)); for (k in listOf("cents", "category", "date")) step[k]?.let { send[k] = it } }
      "expenseCategorize" -> { send["uid"] = JsonPrimitive(uidOf(tok) ?: return "skip: not made"); send["category"] = step.getValue("category") }
      "categoryAdd" -> { send["name"] = step.getValue("name"); send["cents"] = step.getValue("cents") }
      "pref" -> { send["key"] = step.getValue("key"); send["value"] = step.getValue("value") }
      "clockAhead" -> send["ms"] = step.getValue("ms")
      // Backup 0 is the PC's copy from before sync was ever turned on.
      "restore" -> send["path"] = JsonPrimitive(step.getValue("n").jsonPrimitive.int.let { n -> if (n == 0) "before-sync" else pcBackups[n] ?: return "skip: no such backup" })
      else -> return "skip: not a PC step"
    }
    val before = if (op == "restore") liveUids(pcRecords(pc)) else null
    val answer = pc.ask(JsonObject(send))
    answer.s("skip")?.let { return "skip: $it" }
    when (op) {
      "addTask", "addRepeating", "noteCreate", "expenseAdd" -> return born(tok!!, "items", answer.s("uid"))
      "listCreate" -> return born(tok!!, "lists", answer.s("uid"))
      "listAdd" -> { entryList[etok!!] = tok!!; return born(etok, "list_entries", answer.s("uid")) }
      "folderCreate" -> return born(tok!!, "note_folders", answer.s("uid"))
      "backup" -> pcBackups[step.getValue("n").jsonPrimitive.int] = answer.s("path")!!
      "restore" -> afterRestore(before!!, liveUids(pcRecords(pc)), liveElsewhere(pc, null))
      "delete", "noteDelete", "expenseDelete", "listRemove" -> gone += (etok ?: tok)!!
      "listDelete" -> goneList(tok!!)
      "folderDelete" -> if (answer.s("result") == "Deleted") gone += tok!!
    }
    return answer.toString().take(200)
  }

  private val pcBackups = HashMap<Int, String>()

  private fun sql(query: String) = buildJsonObject { put("op", "sql"); put("query", query) }

  private fun JsonObject.first(): String? = this["rows"]?.jsonArray?.firstOrNull()?.jsonArray?.firstOrNull()?.let { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }

  private fun goneList(tok: String) {
    gone += tok
    for ((entry, list) in entryList) if (list == tok) gone += entry
  }

  /**
   * A restore takes nothing off the other devices: what the device knew and its backup doesn't hold comes back from
   * one that still has it ([elsewhere]). Only what no other device has is gone. It may bring back what was deleted since.
   */
  private fun afterRestore(before: Set<String>, after: Set<String>, elsewhere: Set<String>) {
    for ((tok, uid) in uids) {
      val key = "${made[tok]}/$uid"
      if (key in before && key !in after && key !in elsewhere) gone += tok
    }
  }

  private var devices: Map<String, FuzzPhone> = emptyMap()

  /** The live records of every device but the one restoring ([restoring], or null for the PC). */
  private suspend fun liveElsewhere(pc: FuzzPc, restoring: FuzzPhone?): Set<String> =
    (if (restoring == null) emptySet() else liveUids(pcRecords(pc))) + devices.values.filter { it !== restoring }.flatMap { liveUids(it.records()) }

  private fun liveUids(records: Map<String, JsonObject>): Set<String> = records.filter { it.value["gone"].let { g -> g == null || g is JsonNull } }.keys

  private fun pcRecords(pc: FuzzPc): Map<String, JsonObject> =
    pc.ask(buildJsonObject { put("op", "records") }).getValue("records").jsonArray.associate { "${it.jsonObject.s("t")}/${it.jsonObject.s("u")}" to it.jsonObject }

  private suspend fun phoneStep(pc: FuzzPc, p: FuzzPhone, step: JsonObject): String {
    val op = step.s("op")!!
    val tok = step.s("tok")
    val etok = step.s("etok")
    // A To do item deleted on this phone is off its pages, so nothing but Undo reaches it.
    suspend fun item(t: String?, table: String = "items"): Long? =
      t?.let { uids[it] }?.let { p.id(table, it) }?.takeIf { table != "items" || op == "undoDelete" || p.one("SELECT canceled FROM items WHERE id = ?", it) == 0L }
    when (op) {
      "pair", "pairLater" -> {
        if (op == "pairLater") return "later"
        if (p.engine.pairState() == PairState.PAIRED) return "skip: already paired"
        val qr = pc.ask(buildJsonObject { put("op", "qr") }).s("qr")!!
        val invite = (PairCode.parse(qr, Clock.System.now().epochSeconds) as? PairRead.Ok)?.invite ?: return "skip: the code didn't read"
        p.connector.reset()
        val outcome = p.engine.pair(invite)
        return "$outcome ${p.engine.refresh()} pushed=${p.connector.pushed} pulled=${p.connector.pulled}" + answerSettings(p)
      }
      "sync", "syncCut" -> {
        p.connector.reset(if (op == "syncCut") step.getValue("after").jsonPrimitive.int else null)
        val status = p.engine.syncNow()
        return "${status.state} problem=${status.problem} pushed=${p.connector.pushed} pulled=${p.connector.pulled}" + answerSettings(p)
      }
      "unpair" -> {
        when (step.s("by")) {
          "phone" -> { p.connector.reset(); p.engine.stop() }
          "pc" -> p.identity.device?.let { pc.ask(buildJsonObject { put("op", "remove"); put("device", it) }) }
          // Restored from the phone maker's own backup, or the app's files copied to a new phone: the database without its identity.
          else -> { p.identity = SyncIdentityFile(MemoryTextStorage(), FuzzBox()); p.wire() }
        }
        return "${p.engine.refresh().state}"
      }
      "clockAhead" -> {
        if (!p.store.isOn()) return "skip: sync is off"
        p.db.exec("UPDATE sync_clock SET wall = wall + ?", step.getValue("ms").jsonPrimitive.long)
        return "ok"
      }
      "clockWrong" -> { p.clockWrongMs = step.getValue("ms").jsonPrimitive.long; return "ok" }
      "addTask" -> return born(tok!!, "items", p.todo.add(ItemEntity(kind = "Task", title = title(tok), dueDate = step.s("date"), dueTime = step.s("time").takeIf { step.s("date") != null })).uid)
      "addRepeating" ->
        return born(tok!!, "items", p.todo.add(ItemEntity(kind = "Reminder", title = title(tok), dueDate = step.s("date"), dueTime = step.s("time"), recurrence = step.s("every"), dose = step["dose"]?.jsonPrimitive?.boolean == true)).uid)
      "rename" -> return (item(tok) ?: return "skip: not here").let { p.todo.rename(it, title(tok!!, step.getValue("n").jsonPrimitive.int))?.let { "ok" } ?: "skip: gone" }
      "reschedule" -> {
        val row = p.todo.find(item(tok) ?: return "skip: not here") ?: return "skip: gone"
        if (row.canceled) return "skip: deleted here"
        return p.todo.update(row.copy(dueDate = step.s("date"), dueTime = step.s("time")))?.let { "ok" } ?: "skip: gone"
      }
      "done" -> return (item(tok) ?: return "skip: not here").let { id -> if (p.todo.find(id)?.dose == true) p.doses.take(id)?.text ?: "skip" else p.todo.finish(id)?.let { "ok" } ?: "skip: closed" }
      "takeDose" -> return (item(tok) ?: return "skip: not here").let { p.doses.take(it)?.text ?: "skip: not a dose" }
      "reopen" -> return (item(tok) ?: return "skip: not here").let { p.todo.reopen(it)?.let { "ok" } ?: "skip: nothing to undo" }
      "delete" -> {
        val deleted = p.todo.delete(item(tok) ?: return "skip: not here") ?: return "skip: gone"
        p.deleted[tok!!] = deleted
        gone += tok
        return "ok"
      }
      "undoDelete" -> { p.todo.undoDelete(p.deleted.remove(tok!!) ?: return "skip: nothing to undo"); return "ok" }
      "tick" -> return "${p.doses.catchUp()} ${p.todo.moveOnMissed()}"
      "listCreate" -> {
        val edit = p.lists.createList(step.s("name") ?: title(tok!!))
        if (edit.problem != null) return "skip: ${edit.problem}"
        return born(tok!!, "lists", p.one("SELECT uid FROM lists WHERE name = ? COLLATE NOCASE", edit.name) as String?)
      }
      "listAdd" -> {
        val name = p.one("SELECT name FROM lists WHERE uid = ? AND archived_at IS NULL", uids[tok] ?: return "skip: not made") as String? ?: return "skip: no list here"
        p.lists.addEntry(name, title(etok!!))
        entryList[etok] = tok!!
        return born(etok, "list_entries", p.one("SELECT uid FROM list_entries WHERE text = ? ORDER BY id DESC LIMIT 1", title(etok)) as String?)
      }
      "listCheck", "listEdit", "listRemove" -> {
        val entry = entry(p, etok) ?: return "skip: not here"
        when (op) {
          "listCheck" -> p.lists.setDone(entry, step.getValue("done").jsonPrimitive.boolean)
          "listEdit" -> p.lists.editEntry(entry, title(etok!!, step.getValue("n").jsonPrimitive.int))
          else -> p.lists.deleteEntry(entry)?.let { p.removedEntries[etok!!] = it; gone += etok } ?: return "skip: already off"
        }
        return "ok"
      }
      "listRestore" -> { p.lists.restoreEntry(p.removedEntries.remove(etok!!) ?: return "skip: nothing to undo"); return "ok" }
      "listRename", "listDelete", "listStartOver", "listUndoStartOver" -> {
        val name = p.one("SELECT name FROM lists WHERE uid = ? AND archived_at IS NULL", uids[tok] ?: return "skip: not made") as String? ?: return "skip: no list here"
        when (op) {
          "listRename" -> p.lists.renameList(name, title(tok!!, step.getValue("n").jsonPrimitive.int)).problem?.let { return "skip: $it" }
          "listDelete" -> { p.lists.deleteList(name); goneList(tok!!) }
          "listStartOver" -> p.startedOver[tok!!] = p.lists.startOver(name).wasChecked
          else -> p.lists.undoStartOver(name, p.startedOver.remove(tok!!) ?: return "skip: nothing to undo")
        }
        return "ok"
      }
      "noteCreate" -> {
        val id = p.notes.create(title(tok!!), "Words of $tok v0", item(step.s("folder"), "note_folders"))
        return born(tok, "items", p.one("SELECT uid FROM notes WHERE id = ?", id) as String?)
      }
      "noteSave" -> return if (p.notes.save(item(tok, "notes") ?: return "skip: not here", title(tok!!), "Words of $tok v${step.getValue("n").jsonPrimitive.int} from ${p.name}")) "ok" else "skip: gone"
      "noteDelete" -> {
        p.deletedNotes[tok!!] = p.notes.delete(item(tok, "notes") ?: return "skip: not here") ?: return "skip: gone"
        gone += tok
        return "ok"
      }
      "noteRestore" -> { p.notes.restore(p.deletedNotes.remove(tok!!) ?: return "skip: nothing to undo"); return "ok" }
      "noteMove" -> {
        val folder = step.s("folder")?.let { item(it, "note_folders") ?: return "skip: folder not here" }
        return p.notes.move(item(tok, "notes") ?: return "skip: not here", folder)?.let { "ok" } ?: "skip: not moved"
      }
      "folderCreate" -> {
        val edit = p.notes.createFolder(title(tok!!), item(step.s("parent"), "note_folders"))
        if (edit.problem != null) return "skip: ${edit.problem}"
        return born(tok, "note_folders", p.one("SELECT uid FROM note_folders WHERE id = ?", edit.id) as String?)
      }
      "folderRename" -> return p.notes.renameFolder(item(tok, "note_folders") ?: return "skip: not here", title(tok!!, step.getValue("n").jsonPrimitive.int)).problem ?: "ok"
      "folderDelete" -> {
        val choice = if (step.getValue("toParent").jsonPrimitive.boolean) NotesInFolder.MoveToParent else NotesInFolder.MoveToUnfiled
        return p.notes.deleteFolder(item(tok, "note_folders") ?: return "skip: not here", choice)?.let { gone += tok!!; "ok" } ?: "skip: not deleted"
      }
      "expenseAdd" -> {
        val date = LocalDate.parse(step.s("date")!!)
        val reply = p.budget.change { addExpense(title(tok!!), step.getValue("cents").jsonPrimitive.long, step.s("category"), date) }
        val id = reply?.itemId ?: return "skip: ${reply?.text}"
        return born(tok!!, "items", p.one("SELECT uid FROM expenses WHERE id = ?", id) as String?)
      }
      "expenseCategorize" -> return (item(tok, "expenses") ?: return "skip: not here").let { id -> p.budget.change { categorizePurchase(id, step.s("category")!!) }?.text ?: "skip" }
      "expenseDelete" -> {
        val id = item(tok, "expenses") ?: return "skip: not here"
        val reply = p.budget.change { deletePurchase(id) } ?: return "skip: gone"
        gone += tok!!
        return reply.text
      }
      "categoryAdd" -> return p.budget.change { addCategory(step.s("name")!!, step.getValue("cents").jsonPrimitive.long, BudgetPeriod.Month) }?.text ?: "skip"
      "pref" -> {
        val uid = "pref:${step.s("key")}"
        if (p.one("SELECT id FROM preferences WHERE uid = ?", uid) == null) p.db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES (?, ?, '')", step.s("value"), uid)
        else p.db.exec("UPDATE preferences SET value = ? WHERE uid = ?", step.s("value"), uid)
        return "ok"
      }
      "backup" -> { p.backupFiles[step.getValue("n").jsonPrimitive.int] = File(p.backups.backUp()).let { made -> File(made.parentFile.parentFile, "kept-${made.name}").also { made.copyTo(it, overwrite = true) }.path }; return "ok" }
      "restore" -> {
        val file = p.backupFiles[step.getValue("n").jsonPrimitive.int] ?: return "skip: no such backup"
        val before = liveUids(p.records())
        val rows = if (before.isEmpty()) p.rowUids() else emptySet()
        val chosen = (p.backups.prepare(file) as? BackupChoice.Ready)?.chosen ?: return "skip: the backup wasn't taken"
        val said = p.backups.restore(chosen)
        p.deleted.clear(); p.removedEntries.clear(); p.deletedNotes.clear(); p.startedOver.clear()
        if (before.isNotEmpty()) afterRestore(before, liveUids(p.records()), liveElsewhere(pc, p))
        else {
          // A phone that isn't paired: what its tables held, the backup doesn't, and no other device has is gone.
          val left = p.rowUids()
          val elsewhere = liveElsewhere(pc, p)
          for ((tok, uid) in uids) if (uid in rows && uid !in left && "${made[tok]}/$uid" !in elsewhere) gone += tok
        }
        return said
      }
      else -> return "skip: not a phone step"
    }
  }

  /**
   * "Which settings do you want to keep?" is answered as soon as a phone asks it, as a person would, so a run can end
   * the same everywhere: phone a keeps the PC's and phone b its own, whatever the seed.
   */
  private suspend fun answerSettings(p: FuzzPhone): String {
    if (!p.engine.status.value.settingsQuestion) return ""
    val fromPc = p.name == "a"
    asked++
    p.connector.reset()
    val status = p.engine.keepSettings(fromPc)
    return " asked, kept ${if (fromPc) "the PC's" else "the phone's"} settings: problem=${status.problem} asking=${status.settingsQuestion} pushed=${p.connector.pushed} pulled=${p.connector.pulled}"
  }

  private suspend fun entry(p: FuzzPhone, etok: String?): ListEntry? {
    val uid = etok?.let { uids[it] } ?: return null
    val row = p.db.write { it.rows("SELECT e.id AS id, l.name AS name, e.text AS text, e.done AS done FROM list_entries e JOIN lists l ON l.id = e.list_id WHERE e.uid = ? AND l.archived_at IS NULL", uid).firstOrNull() } ?: return null
    return ListEntry(row["id"] as Long, row["name"] as String, row["text"] as String, (row["done"] as Long) == 1L)
  }

  // ---- The end of a run: everything syncs, then the checks.

  private suspend fun settleAndCheck(pc: FuzzPc, phones: Map<String, FuzzPhone>): String? {
    // The clocks are put right, and every phone pairs. One the PC removed hears of it at its next sync, so it syncs first.
    for (p in phones.values) {
      p.clockWrongMs = 0
      if (p.engine.pairState() == PairState.PAIRED) note("end ${p.name} sync -> " + phoneStep(pc, p, buildJsonObject { put("d", p.name); put("op", "sync") }))
      if (p.engine.pairState() != PairState.PAIRED) note("end ${p.name} pair -> " + phoneStep(pc, p, buildJsonObject { put("d", p.name); put("op", "pair") }))
    }
    settle(pc, phones, "settle")?.let { return it }
    check(pc, phones, "after the run")?.let { return it }

    // Done and its undo still work, from each device, and History still lists and reopens.
    for (d in listOf("pc", "a", "b")) {
      val open = openTask(pc) ?: break
      val done = buildJsonObject { put("d", d); put("op", "done"); put("tok", open) }
      val reopen = buildJsonObject { put("d", d); put("op", "reopen"); put("tok", open) }
      val did = if (d == "pc") pcStep(pc, done) else phoneStep(pc, phones.getValue(d), done)
      note("end $d done $open -> $did")
      if (!did.startsWith("ok") && !did.startsWith("{")) return "UNDO: Done on $d didn't take for $open: $did"
      settle(pc, phones, "after Done on $d")?.let { return it }
      val state = closeOf(pcRecords(pc), uids.getValue(open))
      if (state != "done") return "UNDO: $open was finished on $d, and after syncing the PC has it $state"
      val other = listOf("pc", "a", "b").first { it != d }
      val undid = if (other == "pc") pcStep(pc, reopen) else phoneStep(pc, phones.getValue(other), reopen)
      note("end $other reopen $open -> $undid")
      if (!undid.startsWith("ok") && !undid.startsWith("{")) return "UNDO: $open was finished on $d, and its undo on $other didn't take: $undid"
      settle(pc, phones, "after undo on $other")?.let { return it }
      val after = closeOf(pcRecords(pc), uids.getValue(open))
      if (after != "open") return "UNDO: $open was finished on $d and reopened on $other, and after syncing the PC has it $after"
    }
    return check(pc, phones, "after Done and undo")
  }

  private fun closeOf(records: Map<String, JsonObject>, uid: String): String {
    val r = records["items/$uid"] ?: return "missing"
    if (r["gone"].let { it != null && it !is JsonNull }) return "deleted"
    val close = r["g"]?.jsonObject?.get("close")?.jsonObject?.get("v")?.jsonObject ?: return "open"
    return if ((close["done"] as? JsonPrimitive)?.content == "true") "done" else "open"
  }

  /** A plain task that's open on the PC, never deleted and not repeating. */
  private fun openTask(pc: FuzzPc): String? {
    val records = pcRecords(pc)
    return made.keys.filter { it[0] == 'T' && it !in gone }.firstOrNull { closeOf(records, uids.getValue(it)) == "open" }
  }

  /** Syncs both phones in turn until a whole round sends nothing either way. */
  private suspend fun settle(pc: FuzzPc, phones: Map<String, FuzzPhone>, why: String): String? {
    val moved = ArrayList<String>()
    repeat(8) { round ->
      var quiet = true
      for (p in phones.values) {
        p.connector.reset()
        val status = p.engine.syncNow()
        note("$why round $round ${p.name}: ${status.state} problem=${status.problem} pushed=${p.connector.pushed} pulled=${p.connector.pulled}")
        if (status.state != PairState.PAIRED || (status.problem != null && status.problem != SyncProblems.CLOCK_FIXED)) return "SYNC: ${p.name} couldn't sync at the end ($why): state=${status.state} problem=${status.problem}"
        if (status.settingsQuestion) {
          quiet = false
          note("$why round $round ${p.name}:" + answerSettings(p))
        }
        if (p.connector.pushed > 0 || p.connector.pulled > 0) {
          quiet = false
          moved += "round $round ${p.name} pushed ${p.connector.pushedKeys.take(6)} pulled ${p.connector.pulledKeys.take(6)}"
        }
      }
      if (quiet) return null
    }
    return "BOUNCE: after 8 rounds of syncing both phones, records still move ($why):\n" + moved.takeLast(6).joinToString("\n")
  }

  private suspend fun check(pc: FuzzPc, phones: Map<String, FuzzPhone>, whenText: String): String? {
    val all = LinkedHashMap<String, Map<String, JsonObject>>()
    all["pc"] = pcRecords(pc)
    for (p in phones.values) all[p.name] = p.records()

    // The same records everywhere.
    val keys = all.values.flatMap { it.keys }.toSortedSet()
    val differences = ArrayList<String>()
    for (k in keys) {
      val shapes = all.mapValues { (_, records) -> records[k]?.let(::shape) }
      if (!same(shapes.values.toList())) {
        val lines = ArrayList<String>()
        for ((device, s) in shapes) lines += "    $device: " + (s?.entries?.joinToString(" | ") { g -> g.key + g.value } ?: "(none${phones[device]?.let { p -> ": " + p.holds(k) }.orEmpty()})")
        differences += "$k\n" + lines.joinToString("\n")
      }
    }
    if (differences.isNotEmpty()) return "DIFFER ($whenText): ${differences.size} record(s) aren't the same on every device\n" + differences.take(8).joinToString("\n")

    // Nothing is left waiting for a row that never comes.
    pc.ask(buildJsonObject { put("op", "records") }).getValue("held").jsonArray.filter { it.jsonObject.s("waiting") != null }.takeIf { it.isNotEmpty() }?.let { return "WAITING ($whenText): the PC still holds ${it.size} record(s) waiting: ${it.take(4)}" }
    for (p in phones.values) {
      val waiting = p.db.write { it.rows("SELECT table_name, uid, waiting_for FROM sync_held WHERE waiting_for IS NOT NULL") }
      if (waiting.isNotEmpty()) return "WAITING ($whenText): ${p.name} still holds ${waiting.size} record(s) waiting: ${waiting.take(4)}"
    }

    // Nothing the person made is gone, and nothing is there twice.
    for ((device, records) in all) {
      val live = records.filter { it.value["gone"].let { g -> g == null || g is JsonNull } }
      for ((tok, table) in made) {
        if (tok in gone || tok[0] == 'L') continue
        val record = live["$table/${uids[tok]}"] ?: return "LOST ($whenText): $tok (${title(tok)}) was never deleted, and $device has no live record of it"
        if (!text(record).contains(tok)) return "LOST ($whenText): $tok's record on $device no longer carries its words: ${text(record).take(120)}"
      }
      val words = live.values.filter { it.s("t") in setOf("items", "list_entries", "note_folders") }.map(::text)
      for (tok in made.keys) {
        if (tok[0] == 'L') continue
        val holders = words.filter { Regex("\\b$tok\\b").containsMatchIn(it) && "(from your" !in it }
        if (holders.size > 1) return "DOUBLED ($whenText): $tok is on $device ${holders.size} times: ${holders.take(3)}"
      }
      val titles = live.values.filter { it.s("t") == "items" }.map(::text).filter { "(from your" !in it }
      titles.groupBy { it }.filter { it.value.size > 1 }.keys.firstOrNull()?.let { return "DOUBLED ($whenText): $device has ${titles.count { t -> t == it }} live items titled \"$it\"" }
      val names = live.values.filter { it.s("t") == "lists" && !archived(it) }.map { text(it).lowercase() }
      names.groupBy { it }.filter { it.value.size > 1 }.keys.firstOrNull()?.let { return "DOUBLED ($whenText): two live lists named $it on $device" }
    }
    return null
  }

  private fun archived(record: JsonObject): Boolean = record["g"]?.jsonObject?.get("archived")?.jsonObject?.get("v")?.jsonObject?.get("archived_at").let { it != null && it !is JsonNull }

  /** The words a record shows: an item's title, an entry's text, a list's or folder's name. */
  private fun text(record: JsonObject): String {
    val groups = record["g"]?.jsonObject ?: return ""
    fun value(group: String, field: String) = (groups[group]?.jsonObject?.get("v")?.jsonObject?.get(field) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    return value("text", "title") ?: value("text", "text") ?: value("name", "name") ?: ""
  }

  /**
   * A record for comparing devices: its delete, or each group's stamp and values with their keys in order. A value
   * that is only the schema's default, or empty, reads as left out, as the merge treats a field a device has no
   * column for.
   */
  private fun shape(record: JsonObject): Map<String, String> {
    record["gone"]?.takeIf { it !is JsonNull }?.let { return mapOf("gone" to " ${it.jsonPrimitive.content}") }
    val groups = record["g"]?.jsonObject ?: return emptyMap()
    val table = VectorSchema.schema.table(record.s("t")!!)
    val defaults = table?.fields?.associate { it.second.name to it.second.default }.orEmpty()
    val out = sortedMapOf<String, String>("born" to " ${record.s("born")}")
    for (name in groups.keys) {
      val g = groups.getValue(name).jsonObject
      val values =
        g["v"]?.jsonObject.orEmpty().filter { (field, value) ->
          value !is JsonNull && value != JsonPrimitive(false) && !(value is JsonArray && value.isEmpty()) && value != defaults[field] && !(value is JsonPrimitive && value.content == "0" && !value.isString)
        }
      out[name] = "@${g.s("s")} " + values.keys.sorted().joinToString(",") { "$it=${values[it]}" }
    }
    return out
  }

  /**
   * Whether every device holds the same record. A phone keeps no group it has no column for until another device
   * sends it one (docs/design/sync-design.md 1.2: a column the sender doesn't have is left out), so a group some lack
   * is the same when the others agree on it, it was never changed since the record was born, and it says nothing but
   * when the row was made.
   */
  private fun same(shapes: List<Map<String, String>?>): Boolean {
    // A phone that put a backup in place no longer knows of what was made and deleted after it. The others keep it as
    // deleted, which shows the same: nothing.
    if (shapes.any { it == null }) return shapes.all { it == null || "gone" in it }
    val all = shapes.filterNotNull()
    for (name in all.flatMap { it.keys }.toSet()) {
      val held = all.mapNotNull { it[name] }.toSet()
      if (held.size > 1) return false
      if (all.all { name in it }) continue
      val born = all.first().getValue("born").trim()
      val only = held.single()
      if (!only.startsWith("@$born ") || only.substringAfter(' ').let { it.isNotEmpty() && !it.startsWith("created_at=") }) return false
    }
    return true
  }
}
