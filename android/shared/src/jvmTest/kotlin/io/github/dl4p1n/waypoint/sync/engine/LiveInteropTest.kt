package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.databaseTestPlace
import io.github.dl4p1n.waypoint.data.inMemoryWaypointDatabaseBuilder
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCode
import io.github.dl4p1n.waypoint.sync.PairRead
import io.github.dl4p1n.waypoint.sync.TlsConnector
import io.github.dl4p1n.waypoint.sync.TypedCode
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The phone's real engine against the PC's real listener, live: the PC side is tests/SyncInteropHost (Waypoint.Core's
 * SyncService on 127.0.0.1, over a temp database of made-up rows), the phone side is SyncEngine with RoomSyncStore on
 * the bundled SQLite and Android's own TlsConnector, pinning the SHA-256 of the leaf certificate. Pairing by QR and by
 * typed code, syncs both ways, a relay from one phone to another, the never_keys that must stay where they are, and
 * "Which settings do you want to keep?" answered each way.
 *
 * Runs only when -PsyncInteropHost (or WAYPOINT_SYNC_INTEROP_HOST) names the built host; scripts/sync-interop.ps1
 * builds it and runs this. Every value is made up.
 */
class LiveInteropTest {
  private val host: String? =
    System.getProperty("waypoint.syncInteropHost")?.takeIf { it.isNotBlank() } ?: System.getenv("WAYPOINT_SYNC_INTEROP_HOST")?.takeIf { it.isNotBlank() }

  /** The PC host process: one JSON line out per command in. */
  private class PcHost(path: String) : AutoCloseable {
    private val process: Process =
      ProcessBuilder(if (path.endsWith(".dll")) listOf("dotnet", path) else listOf(path)).redirectErrorStream(false).start()
    private val out = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
    private val errors = StringBuffer()
    val ready: JsonObject

    init {
      thread(isDaemon = true, name = "pc-host-stderr") {
        process.errorStream.bufferedReader().forEachLine {
          errors.appendLine(it)
          System.err.println("[pc] $it")
        }
      }
      ready = line()
    }

    /** The next JSON line from the host, skipping anything that isn't one. */
    private fun line(): JsonObject {
      while (true) {
        val text = out.readLine() ?: fail("The PC host ended early. Its log:\n$errors")
        if (text.startsWith("{")) return Json.parseToJsonElement(text).jsonObject
        System.err.println("[pc out] $text")
      }
    }

    fun ask(command: String): JsonObject {
      process.outputStream.write((command + "\n").toByteArray(Charsets.UTF_8))
      process.outputStream.flush()
      return line()
    }

    fun dump(): Dump = Dump(ask("dump"))

    override fun close() {
      runCatching {
        process.outputStream.write("quit\n".toByteArray())
        process.outputStream.flush()
      }
      if (!process.waitFor(15, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    fun quit(): Int {
      close()
      return process.exitValue()
    }
  }

  private class Dump(json: JsonObject) {
    val titles: List<String> = json.getValue("items").jsonArray.map { it.jsonObject.getValue("title").jsonPrimitive.content }

    /** The titles of the items that aren't deleted: the PC keeps a deleted one, canceled, for Undo. */
    val kept: List<String> = json.getValue("items").jsonArray.filter { it.jsonObject["canceled"]?.jsonPrimitive?.content != "true" }.map { it.jsonObject.getValue("title").jsonPrimitive.content }
    val prefs: Map<String, String> = json.getValue("prefs").jsonObject.mapValues { it.value.jsonPrimitive.content }
    val loggedPrefs: List<String> = json.getValue("logged_prefs").jsonArray.map { it.jsonPrimitive.content }
  }

  /**
   * One phone: its own in-memory database, identity and engine, connecting to 127.0.0.1 only. Given another phone's
   * [identity], it is that phone with a new, empty database: what's left once Android has deleted a damaged one.
   */
  private class Phone(val port: Int, val identity: SyncIdentityFile = SyncIdentityFile(MemoryTextStorage(), MemoryBox())) : AutoCloseable {
    /** The t= of the typed code this phone was given. */
    var find: String? = null

    val db: WaypointDatabase = inMemoryWaypointDatabaseBuilder(databaseTestPlace()!!).build()
    val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
    val engine =
      SyncEngine(
        identity = identity,
        data =
          object : SyncData {
            override val store = this@Phone.store

            override suspend fun turnOn(now: Instant) = this@Phone.store.turnOn(now)

            override suspend fun clockDevice() = this@Phone.store.clockDevice()

            override suspend fun localChangeSeq() = this@Phone.store.localChangeSeq()
          },
        connector = TlsConnector(connectMs = 3_000, readMs = 30_000),
        // No mDNS here: a typed code's t= is answered with the host's loopback port, and nothing else is found.
        finder = { Finder { key, value, _ -> if (key == "t" && value == find) listOf(Endpoint("127.0.0.1", port)) else emptyList() } },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { Clock.System.now() },
        phoneName = { "Made up phone" },
        app = "1.0",
        findMs = 1_000,
      )

    suspend fun item(uid: String, title: String) = db.exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', ?, 0, 0, ?, '')", title, uid)

    suspend fun pref(key: String, value: String) = db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES (?, ?, '')", value, "pref:$key")

    suspend fun titles(): List<String> = db.write { it.rows("SELECT title FROM items ORDER BY id").map { r -> r["title"] as String } }

    /** The titles of the items that aren't deleted, in order. */
    suspend fun kept(): List<String> = db.write { it.rows("SELECT title FROM items WHERE canceled = 0 ORDER BY title").map { r -> r["title"] as String } }

    suspend fun prefs(): Map<String, String> = db.write { it.rows("SELECT uid, value FROM preferences").associate { r -> (r["uid"] as String).removePrefix("pref:") to r["value"] as String } }

    override fun close() = db.close()
  }

  @Test
  fun the_phone_engine_pairs_and_syncs_both_ways_with_the_pcs_real_listener() {
    val path = host ?: return
    assertTrue(File(path).isFile, "The interop host isn't at $path; build tests/SyncInteropHost first")
    PcHost(path).use { pc ->
      val port = pc.ready.getValue("port").jsonPrimitive.content.toInt()
      Phone(port).use { phone ->
        Phone(port).use { second ->
          runBlocking { withTimeout(120_000) { run(pc, phone, second) } }
        }
      }
      assertEquals(0, pc.quit(), "The PC host ended badly")
    }
  }

  private suspend fun run(pc: PcHost, phone: Phone, second: Phone) {
    // Made-up rows on the phone before it pairs: an errand, a synced setting, and those that never leave.
    phone.item(PHONE_ITEM, "Made up phone errand")
    phone.pref("wait_hours", "36")
    // A background of its own, where the PC has another: that's a setting to ask about.
    phone.pref("theme_background", "midnight")
    for (key in NEVER_KEYS) phone.pref(key, "made-up-phone-$key")

    // Pair from the QR, and the first sync runs on the same connection.
    val read = PairCode.parse(pc.ready.getValue("qr").jsonPrimitive.content, Clock.System.now().epochSeconds)
    val invite = (read as? PairRead.Ok)?.invite ?: fail("The PC's QR didn't read on the phone: $read")
    assertEquals(listOf("127.0.0.1"), invite.addresses)
    assertEquals(PairOutcome.Paired("Made up desk PC"), phone.engine.pair(invite))
    val paired = phone.engine.refresh()
    assertEquals(PairState.PAIRED, paired.state)
    assertNull(paired.problem, "The first sync said ${paired.problem}")
    assertNotNull(paired.syncedAt, "The first sync didn't finish")

    // It asks whose settings to keep. Until that's answered no setting has moved either way, and everything else has.
    assertTrue(paired.settingsQuestion, "A background set differently on the two wasn't asked about")
    assertTrue(phone.titles().containsAll(listOf("Made up PC errand", "Made up PC library book")), "Phone has ${phone.titles()}")
    assertTrue("Made up phone errand" in pc.dump().titles, "PC has ${pc.dump().titles}")
    assertEquals("midnight", phone.prefs()["theme_background"])
    assertNull(phone.prefs()["hourly_rate"], "A setting came from the PC before the question was answered")
    assertEquals("sepia", pc.dump().prefs["theme_background"])
    assertNull(pc.dump().prefs["wait_hours"], "A setting went to the PC before the question was answered")
    // A plain sync meanwhile changes none of that.
    assertTrue(phone.engine.syncNow().settingsQuestion)
    assertEquals("midnight", phone.prefs()["theme_background"])
    assertEquals("sepia", pc.dump().prefs["theme_background"])

    // The PC's: its settings come here, and the one only the phone had is kept and reaches the PC.
    val answered = phone.engine.keepSettings(fromPc = true)
    assertNull(answered.problem, "Keeping the PC's settings said ${answered.problem}")
    assertFalse(answered.settingsQuestion)

    // The PC's rows arrived, and its never_keys didn't.
    val phonePrefs = phone.prefs()
    assertEquals("11.25", phonePrefs["hourly_rate"])
    // The look picked on the PC, under its own keys.
    assertEquals("sepia", phonePrefs["theme_background"])
    assertEquals("amber", phonePrefs["theme"])
    for (key in NEVER_KEYS) assertEquals("made-up-phone-$key", phonePrefs[key], "The PC's $key reached the phone")
    assertFalse(phonePrefs.values.any { it.startsWith("made-up-pc-") }, "A PC-only value reached the phone: $phonePrefs")

    // The phone's rows arrived on the PC, and its never_keys didn't.
    var dump = pc.dump()
    assertTrue("Made up phone errand" in dump.titles, "PC has ${dump.titles}")
    assertEquals("36", dump.prefs["wait_hours"])
    for (key in NEVER_KEYS) {
      assertEquals("made-up-pc-$key", dump.prefs[key], "The phone's $key reached the PC")
      assertFalse("pref:$key" in dump.loggedPrefs, "The PC's change log has pref:$key")
    }

    // A local edit, a new PC row and a never_key change, then a plain sync.
    phone.db.exec("UPDATE items SET title = 'Made up phone errand, edited' WHERE uid = ?", PHONE_ITEM)
    phone.db.exec("UPDATE preferences SET value = 'made-up-phone-teller_setup-changed' WHERE uid = 'pref:teller_setup'")
    // An accent picked on the phone, newer than the PC's.
    phone.db.exec("UPDATE preferences SET value = 'teal' WHERE uid = 'pref:theme'")
    assertEquals(true, pc.ask("item Made up PC late errand")["ok"]?.jsonPrimitive?.content?.toBoolean())
    val synced = phone.engine.syncNow()
    assertNull(synced.problem, "The second sync said ${synced.problem}")
    dump = pc.dump()
    assertTrue("Made up phone errand, edited" in dump.titles, "PC has ${dump.titles}")
    assertFalse("Made up phone errand" in dump.titles, "The edit made a second row on the PC: ${dump.titles}")
    assertEquals("made-up-pc-teller_setup", dump.prefs["teller_setup"])
    assertEquals("teal", dump.prefs["theme"], "The phone's accent didn't reach the PC")
    assertEquals("sepia", dump.prefs["theme_background"])
    assertTrue("Made up PC late errand" in phone.titles(), "Phone has ${phone.titles()}")

    // A second phone pairs with the typed code, and gets the first phone's edit through the PC. It has a pay rate of
    // its own, so it's asked too, and this one's settings are kept.
    second.pref("hourly_rate", "14.00")
    val typed = pc.ask("typed")
    second.find = typed.getValue("find").jsonPrimitive.content
    val code = TypedCode.parse(typed.getValue("typed").jsonPrimitive.content) ?: fail("The typed code didn't read")
    val outcome = second.engine.pairTyped(code)
    assertTrue(outcome is PairOutcome.Paired, "Typed pairing said $outcome")
    assertNull(second.engine.refresh().problem)
    val relayed = second.titles()
    assertTrue("Made up phone errand, edited" in relayed && "Made up PC late errand" in relayed, "Second phone has $relayed")
    assertTrue(second.engine.status.value.settingsQuestion, "A pay rate set differently on the second phone wasn't asked about")
    assertEquals("11.25", pc.dump().prefs["hourly_rate"])
    val kept = second.engine.keepSettings(fromPc = false)
    assertNull(kept.problem, "Keeping the phone's settings said ${kept.problem}")
    assertFalse(kept.settingsQuestion)
    assertEquals("14.00", pc.dump().prefs["hourly_rate"], "The second phone's pay rate didn't win on the PC")
    val secondPrefs = second.prefs()
    assertEquals("14.00", secondPrefs["hourly_rate"])
    // What only the PC had is kept on the phone, whichever was chosen.
    assertEquals("36", secondPrefs["wait_hours"])
    assertEquals("teal", secondPrefs["theme"])
    assertEquals("sepia", secondPrefs["theme_background"])
    // And the chosen pay rate goes on to the first phone like any other change.
    assertNull(phone.engine.syncNow().problem)
    assertEquals("14.00", phone.prefs()["hourly_rate"])
    for (key in NEVER_KEYS) assertNull(secondPrefs[key], "$key reached the second phone")

    // An item with a long History, synced, then deleted on the phone. The item and its History go as deleted under one
    // change number, in more records than the PC takes in a page, so they go in several.
    phone.item(HABIT, "Made up habit")
    val habit = phone.db.write { it.rows("SELECT id FROM items WHERE uid = ?", HABIT).single()["id"] as Long }
    for (n in 1..(PC_PAGE + 100)) {
      phone.db.exec(
        "INSERT INTO item_history (happened_at, action, item_id, kind, title, hidden, uid, changed_at) VALUES ('2026-12-08T10:00:00', 'Done', ?, 'Task', 'Made up habit', 0, ?, '')",
        habit,
        "1b000000-0000-4000-8000-" + n.toString().padStart(12, '0'),
      )
    }
    assertNull(phone.engine.syncNow().problem)
    assertTrue("Made up habit" in pc.dump().titles, "PC has ${pc.dump().titles}")
    phone.db.exec("UPDATE items SET canceled = 1 WHERE uid = ?", HABIT)
    val deleted = phone.engine.syncNow()
    assertNull(deleted.problem, "Deleting an item with a long History said ${deleted.problem}")
    assertFalse("Made up habit" in pc.dump().kept, "The deleted item is still on the PC: ${pc.dump().kept}")
    // And on from the PC to the second phone, which got the item first.
    assertNull(second.engine.syncNow().problem)
    assertEquals(0L, second.db.write { it.rows("SELECT count(*) AS n FROM items WHERE uid = ? AND canceled = 0", HABIT).single()["n"] }, "The deleted item is still on the second phone")

    // The first phone's data was damaged, so Android deleted it and the app went on with an empty database, still
    // paired. Its next sync sends nothing as deleted and brings everything back, what it had made itself included.
    val onThePc = pc.dump().kept.sorted()
    val before = phone.kept()
    Phone(phone.port, phone.identity).use { emptied ->
      assertEquals(emptyList(), emptied.titles())
      val back = emptied.engine.syncNow()
      assertNull(back.problem, "The sync after beginning again empty said ${back.problem}")
      assertEquals(PairState.PAIRED, back.state)
      // It isn't asked whose settings to keep: it has none, and the PC's come back.
      assertFalse(back.settingsQuestion)
      assertEquals("14.00", emptied.prefs()["hourly_rate"])
      assertEquals("sepia", emptied.prefs()["theme_background"])
      assertEquals(onThePc, pc.dump().kept.sorted(), "Something went from the PC")
      val titles = emptied.kept()
      assertTrue("Made up phone errand, edited" in titles && "Made up PC errand" in titles && "Made up PC late errand" in titles, "The emptied phone has $titles")
      assertEquals(before, titles, "Not everything came back")
      // And the second phone keeps everything too.
      val others = second.kept()
      assertNull(second.engine.syncNow().problem)
      assertEquals(others, second.kept())
    }
  }

  companion object {
    private const val PHONE_ITEM = "1a000000-0000-4000-8000-0000000000c1"
    private const val HABIT = "1a000000-0000-4000-8000-0000000000c2"

    /** The most records the PC takes in one push (SyncSession.PageRecords). */
    private const val PC_PAGE = 500
    private val NEVER_KEYS = listOf("teller_setup", "pay_proposal", "bank_profiles_copied", "ai.base_url")
  }
}
