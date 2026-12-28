package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.Stamp
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.SyncFiles
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.exec
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.one
import io.github.dl4p1n.waypoint.sync.engine.SyncDbTesting.write
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * "Which settings do you want to keep?" after pairing (docs/design/sync-design.md 2.3), on the real engine and store
 * against the stand-in PC: when it's asked, what waits meanwhile, both answers, and the ways it can be interrupted.
 * The change log's triggers read SQLite's own clock, so these run on the real time. Every value is made up.
 */
class SettingsChoiceTest {
  private val network = FakeNetwork()
  private val listener = FakeListener(FakeListener.fingerprintOf("desk")).also(network::add)
  private val nowMs = Clock.System.now().toEpochMilliseconds()

  /** A stamp the PC made [agoMs] before now. */
  private fun pcStamp(agoMs: Long, device: String = "3f2a9c1b") = Stamp.format(nowMs - agoMs, 0, device)

  private fun setting(key: String, value: String, stamp: String) =
    SyncRecord("preferences", "pref:$key", stamp, null, mapOf("value" to SyncGroup(stamp, null, buildJsonObject { put("value", value) })))

  /** One install of the app: its identity file and its database, with an engine made for each "launch". */
  private inner class Phone(val db: WaypointDatabase, val file: MemoryTextStorage = MemoryTextStorage(), val box: MemoryBox = MemoryBox()) {
    var identity = SyncIdentityFile(file, box)
    var engine = launch()

    /** The app opened again: nothing is carried over but the identity file and the database. */
    fun launch(): SyncEngine {
      identity = SyncIdentityFile(file, box)
      val store = RoomSyncStore(db, VectorSchema.schema, identity, zone = { TimeZone.UTC })
      engine =
        SyncEngine(
          identity = identity,
          data =
            object : SyncData {
              override val store = store

              override suspend fun turnOn(now: Instant) = store.turnOn(now)

              override suspend fun clockDevice() = store.clockDevice()

              override suspend fun localChangeSeq() = store.localChangeSeq()
            },
          connector = network.connector,
          finder = { Finder { _, _, _ -> emptyList() } },
          reach = { NetworkReach(lan = true, vpn = false) },
          now = { Clock.System.now() },
          phoneName = { "Test phone" },
          app = "1.0",
          findMs = 100,
        )
      return engine
    }

    suspend fun pair(): PairOutcome = engine.pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32)))

    /** Stop syncing. The key box forgets its key, and a real one makes another for the next pairing. */
    suspend fun stop() {
      engine.stop()
      box.forgotten = false
    }

    suspend fun set(key: String, value: String) {
      if (db.one("SELECT id FROM preferences WHERE uid = ?", "pref:$key") == null) db.exec("INSERT INTO preferences (value, uid, changed_at) VALUES (?, ?, '')", value, "pref:$key")
      else db.exec("UPDATE preferences SET value = ? WHERE uid = ?", value, "pref:$key")
    }

    suspend fun settings(): Map<String, String> =
      db.write { it.rows("SELECT uid, value FROM preferences").associate { r -> (r["uid"] as String).removePrefix("pref:") to r["value"] as String } }

    suspend fun titles(): List<String> = db.write { it.rows("SELECT title FROM items ORDER BY title").map { r -> r["title"] as String } }

    /** No stamp made only to lose a merge is left behind once that merge is over. */
    suspend fun assertNoMadeUpStamps() {
      assertEquals("0", db.one("SELECT count(*) FROM sync_rows WHERE born LIKE '0000000000000-%' OR hlc LIKE '0000000000000-%'"))
      assertEquals("0", db.one("SELECT count(*) FROM sync_fields WHERE stamp LIKE '0000000000000-%'"))
    }
  }

  /** Every value the phone has pushed to the PC for a setting, in order. */
  private fun pushed(key: String): List<SyncRecord> = listener.merged.filter { it.table == "preferences" && it.uid == "pref:$key" }

  private fun value(record: SyncRecord) = (record.groups.getValue("value").value["value"] as JsonPrimitive).content

  private fun pushedItems(): List<String> = listener.merged.filter { it.table == "items" }.map { (it.groups.getValue("text").value["title"] as JsonPrimitive).content }

  /** The PC as most of these tests find it: a pay rate and a look, something only it writes, and an errand. */
  private fun aPcWithSettings() {
    listener.addToFeed(setting("hourly_rate", "11.25", pcStamp(3_600_000)))
    listener.addToFeed(setting("theme", "amber", pcStamp(3_600_000)))
    listener.addToFeed(setting("bank_linked_accounts", """["Made up checking"]""", pcStamp(3_600_000)))
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000071", "Made up PC errand", pcStamp(3_600_000)))
  }

  /** A phone with a pay rate of its own, a setting only it has, and an errand, paired: it asks. */
  private suspend fun aPhoneThatAsks(db: WaypointDatabase): Phone {
    aPcWithSettings()
    val phone = Phone(db)
    phone.set("hourly_rate", "20.00")
    phone.set("wait_hours", "36")
    db.exec("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up phone errand', 0, 0, '7a000000-0000-4000-8000-000000000072', '')")
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertTrue(phone.engine.status.value.settingsQuestion, "A setting both have, set differently, is asked about")
    return phone
  }

  @Test
  fun every_synced_setting_is_either_asked_about_or_says_why_not() {
    val preferences = SyncFiles.schema.getValue("tables").jsonArray.single { it.jsonObject["name"]?.jsonPrimitive?.content == "preferences" }.jsonObject
    val only = preferences.getValue("only_keys").jsonArray.map { it.jsonPrimitive.content }.toSet()
    val asked = preferences.getValue("asked_keys").jsonArray.map { it.jsonPrimitive.content }.toSet()
    val never = preferences.getValue("asked_never").jsonObject.keys
    assertEquals(only, asked + never, "A synced setting is in neither asked_keys nor asked_never, or one of those isn't synced")
    assertEquals(emptySet(), asked intersect never)
    assertEquals(asked.map { "pref:$it" }.toSet(), VectorSchema.schema.table("preferences")!!.askedUids)
    // A setting the phone keeps outside its database is the PC's alone, so it can't be one a person chooses between.
    assertEquals(emptySet(), VectorSchema.schema.table("preferences")!!.androidPrivate intersect VectorSchema.schema.table("preferences")!!.askedUids)
  }

  @Test
  fun nothing_is_asked_when_no_setting_is_set_differently_and_the_pcs_apply() = SyncDbTesting.withDatabase { db ->
    aPcWithSettings()
    val phone = Phone(db)
    // The same pay rate as the PC's, one the PC doesn't have, and one that was cleared (an empty value is not set).
    phone.set("hourly_rate", "11.25")
    phone.set("wait_hours", "36")
    phone.set("theme", "")
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    val status = phone.engine.refresh()
    assertFalse(status.settingsQuestion)
    assertNull(status.problem)
    assertNull(phone.identity.settingsChoice, "Settled by the first sync")

    val settings = phone.settings()
    assertEquals("11.25", settings["hourly_rate"])
    assertEquals("amber", settings["theme"], "The PC's look applies where the phone had none set")
    assertEquals("36", settings["wait_hours"], "A setting only the phone has is kept")
    assertEquals(listOf("36"), pushed("wait_hours").map(::value), "And it reaches the PC as part of pairing, not at some later sync")
    assertTrue(pushed("hourly_rate").isEmpty() && pushed("theme").isEmpty(), "The PC isn't sent its own settings back")
    assertEquals(listOf("Made up PC errand"), phone.titles())
    phone.assertNoMadeUpStamps()

    // From here on a setting is like anything else: the newest change wins.
    phone.set("hourly_rate", "12.50")
    assertNull(phone.engine.syncNow().problem)
    assertEquals("12.50", pushed("hourly_rate").last().let(::value))
  }

  @Test
  fun a_setting_set_differently_is_asked_about_and_no_setting_moves_until_it_is_answered() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)
    assertEquals(SettingsChoice.ASK, phone.identity.settingsChoice)

    // Everything that isn't a setting went both ways, and so did what only the PC ever writes.
    assertEquals(listOf("Made up PC errand", "Made up phone errand"), phone.titles())
    assertEquals(listOf("Made up phone errand"), pushedItems())
    var settings = phone.settings()
    assertEquals("""["Made up checking"]""", settings["bank_linked_accounts"])
    // No setting moved, in either direction: not the one that differs, and not the ones only one side has.
    assertEquals("20.00", settings["hourly_rate"])
    assertNull(settings["theme"])
    assertTrue(listener.merged.none { it.table == "preferences" }, "The PC was sent ${listener.merged.filter { it.table == "preferences" }.map { it.uid }}")

    // Later syncs change none of that, whatever changes on either side meanwhile.
    listener.addToFeed(setting("theme", "teal", pcStamp(0)))
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000073", "Made up PC late errand", pcStamp(0)))
    phone.set("wait_hours", "48")
    val later = phone.engine.syncNow()
    assertNull(later.problem)
    assertTrue(later.settingsQuestion)
    settings = phone.settings()
    assertEquals("20.00", settings["hourly_rate"])
    assertNull(settings["theme"])
    assertTrue(listener.merged.none { it.table == "preferences" })
    assertTrue("Made up PC late errand" in phone.titles(), "Other records go on syncing while it waits")
  }

  @Test
  fun keeping_the_pcs_settings_takes_them_and_keeps_what_only_the_phone_has() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)
    // The PC's look changed while the question was open, after the phone's place in its feed.
    listener.addToFeed(setting("theme", "teal", pcStamp(0)))
    assertNull(phone.engine.syncNow().problem)

    val status = phone.engine.keepSettings(fromPc = true)
    assertFalse(status.settingsQuestion)
    assertNull(status.problem)
    assertNull(phone.identity.settingsChoice)
    val settings = phone.settings()
    assertEquals("11.25", settings["hourly_rate"], "The PC's value won")
    assertEquals("teal", settings["theme"], "As the PC has it now")
    assertEquals("36", settings["wait_hours"], "A setting only the phone has is kept")
    assertTrue(pushed("hourly_rate").isEmpty(), "The phone's own value never reached the PC: ${pushed("hourly_rate").map(::value)}")
    assertEquals(listOf("36"), pushed("wait_hours").map(::value))
    phone.assertNoMadeUpStamps()

    // Nothing is left to settle: another sync sends and changes nothing.
    listener.merged.clear()
    assertNull(phone.engine.syncNow().problem)
    assertTrue(listener.merged.isEmpty())
    assertEquals(settings, phone.settings())
  }

  @Test
  fun keeping_the_phones_settings_sends_them_newer_than_the_pcs_and_keeps_what_only_the_pc_has() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)
    // The PC's clock runs five minutes ahead, and its pay rate was changed again just now.
    val ahead = pcStamp(-5 * 60_000)
    listener.addToFeed(setting("hourly_rate", "11.75", ahead))
    assertNull(phone.engine.syncNow().problem)

    val status = phone.engine.keepSettings(fromPc = false)
    assertFalse(status.settingsQuestion)
    assertNull(status.problem)
    assertNull(phone.identity.settingsChoice)
    val settings = phone.settings()
    assertEquals("20.00", settings["hourly_rate"], "The phone's value stayed")
    assertEquals("amber", settings["theme"], "A setting only the PC has is kept")
    assertEquals("36", settings["wait_hours"])
    val rate = pushed("hourly_rate").single()
    assertEquals("20.00", value(rate))
    assertTrue(rate.groups.getValue("value").stamp > ahead, "It has to win on the PC and every other phone: ${rate.groups.getValue("value").stamp} against $ahead")
    assertEquals(listOf("36"), pushed("wait_hours").map(::value))
    assertTrue(pushed("theme").isEmpty())
    phone.assertNoMadeUpStamps()
  }

  private val goalKeys = listOf("savings_goal_cents", "savings_goal_by", "savings_goal_set_on", "savings_goal_start_cents")

  /** The PC and the phone each with a savings goal, or none, its four parts in the order of [goalKeys]. */
  private suspend fun twoGoals(db: WaypointDatabase, pc: List<String>, mine: List<String>): Phone {
    goalKeys.zip(pc).forEach { (key, value) -> listener.addToFeed(setting(key, value, pcStamp(3_600_000))) }
    val phone = Phone(db)
    goalKeys.zip(mine).forEach { (key, value) -> phone.set(key, value) }
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    return phone
  }

  private val undated = listOf("50000", "", "2026-11-01", "0")
  private val dated = listOf("80000", "2027-06-01", "2026-12-01", "2500")
  private val noGoal = listOf("", "", "", "")

  @Test
  fun a_goal_kept_from_the_pc_doesnt_take_the_phones_date() = SyncDbTesting.withDatabase { db ->
    val phone = twoGoals(db, undated, dated)
    assertTrue(phone.engine.status.value.settingsQuestion)
    phone.engine.keepSettings(fromPc = true)
    assertEquals(undated, goalKeys.map { phone.settings()[it] })
    assertTrue(goalKeys.all { pushed(it).isEmpty() })
  }

  @Test
  fun a_goal_kept_from_the_phone_doesnt_take_the_pcs_date() = SyncDbTesting.withDatabase { db ->
    val phone = twoGoals(db, dated, undated)
    assertTrue(phone.engine.status.value.settingsQuestion)
    phone.engine.keepSettings(fromPc = false)
    assertEquals(undated, goalKeys.map { phone.settings()[it] })
    assertEquals(undated, goalKeys.map { value(pushed(it).single()) })
  }

  @Test
  fun a_goal_that_differs_only_in_having_a_date_is_asked_about() = SyncDbTesting.withDatabase { db ->
    val phone = twoGoals(db, undated, listOf("50000", "2027-06-01", "2026-11-01", "0"))
    assertTrue(phone.engine.status.value.settingsQuestion)
  }

  @Test
  fun a_goal_only_one_side_has_is_kept_whole_without_asking() = SyncDbTesting.withDatabase { db ->
    val phone = twoGoals(db, noGoal, undated)
    assertFalse(phone.engine.status.value.settingsQuestion)
    assertEquals(undated, goalKeys.map { phone.settings()[it] })
    assertEquals(undated, goalKeys.map { value(pushed(it).single()) })
  }

  @Test
  fun the_question_comes_back_when_the_app_was_closed_while_it_was_up() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)

    // Closed and opened again: the question is still there, and still nothing of the settings has moved.
    var engine = phone.launch()
    assertTrue(engine.refresh().settingsQuestion)
    assertTrue(engine.syncNow().settingsQuestion)
    assertEquals("20.00", phone.settings()["hourly_rate"])
    assertTrue(listener.merged.none { it.table == "preferences" })

    // Answered, and closed again before any sync could run: the answer is kept, and nothing is asked twice.
    listener.close()
    assertFalse(engine.keepSettings(fromPc = true).settingsQuestion)
    assertEquals("20.00", phone.settings()["hourly_rate"], "Nothing is applied before a sync gets through")
    listener.closed = false
    engine = phone.launch()
    assertFalse(engine.refresh().settingsQuestion)
    assertEquals(SettingsChoice.PC, phone.identity.settingsChoice)
    assertNull(engine.syncNow().problem)
    assertEquals("11.25", phone.settings()["hourly_rate"])
    assertNull(phone.identity.settingsChoice)
  }

  @Test
  fun the_question_isnt_lost_when_the_app_was_closed_before_it_was_noted() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)
    // The first merge was written and the place in the PC's feed with it, and the app was closed before the file
    // said there was a question. The feed has moved past the PC's settings, so only reading it again can find them.
    phone.identity.setSettingsChoice(SettingsChoice.CHECK)
    val engine = phone.launch()
    assertFalse(engine.refresh().settingsQuestion)
    val status = engine.syncNow()
    assertNull(status.problem)
    assertTrue(status.settingsQuestion, "The settings still differ, so it still asks")
    assertEquals("20.00", phone.settings()["hourly_rate"])
    assertTrue(listener.merged.none { it.table == "preferences" }, "The phone's settings didn't go as if the PC had none")
    assertEquals(listOf("Made up PC errand", "Made up phone errand"), phone.titles(), "And nothing came twice")
  }

  @Test
  fun a_connection_that_drops_while_the_answer_is_applied_leaves_nothing_half_done() = SyncDbTesting.withDatabase { db ->
    val phone = aPhoneThatAsks(db)
    val before = phone.settings()

    // The PC can't be reached when the answer is given.
    listener.close()
    val away = phone.engine.keepSettings(fromPc = false)
    assertEquals("not_near", away.problem)
    assertFalse(away.settingsQuestion, "It was answered, so it isn't asked again")
    assertEquals(before, phone.settings())

    // It's back, and the connection breaks while its feed comes in again.
    listener.closed = false
    listener.cutAtPull = listener.heard.count { (it["type"] as JsonPrimitive).content == "pull" } + 1
    assertEquals("failed", phone.engine.syncNow().problem)
    assertEquals(SettingsChoice.PHONE, phone.identity.settingsChoice, "Still to be settled")
    assertEquals(before, phone.settings())
    assertTrue(listener.merged.none { it.table == "preferences" }, "No setting went ahead of the rest")

    // The next sync that gets through settles it, whole.
    val done = phone.engine.syncNow()
    assertNull(done.problem)
    assertNull(phone.identity.settingsChoice)
    assertEquals("20.00", phone.settings()["hourly_rate"])
    assertEquals("amber", phone.settings()["theme"])
    assertEquals(listOf("20.00"), pushed("hourly_rate").map(::value))
    assertEquals(listOf("36"), pushed("wait_hours").map(::value))
  }

  @Test
  fun a_second_phone_is_asked_about_settings_the_pc_got_from_the_first() = SyncDbTesting.withDatabase { db ->
    // What the PC holds came from another phone: one setting long ago, one in the last minute.
    val first = "aaaa1111"
    listener.addToFeed(setting("wait_hours", "48", pcStamp(40L * 24 * 3_600_000, first)))
    listener.addToFeed(setting("monthly_budget_cents", "150000", pcStamp(30_000, first)))
    val phone = Phone(db)
    phone.set("wait_hours", "36")
    phone.set("monthly_budget_cents", "90000")
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertTrue(phone.engine.status.value.settingsQuestion)

    assertNull(phone.engine.keepSettings(fromPc = true).problem)
    val settings = phone.settings()
    assertEquals("48", settings["wait_hours"], "However old the PC's value is, it's the one that was chosen")
    assertEquals("150000", settings["monthly_budget_cents"])
    assertTrue(listener.merged.none { it.table == "preferences" }, "Nothing of this phone's settings reached the PC or the first phone")
    phone.assertNoMadeUpStamps()
  }

  @Test
  fun a_second_phone_with_no_settings_of_its_own_is_not_asked() = SyncDbTesting.withDatabase { db ->
    aPcWithSettings()
    val phone = Phone(db)
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertFalse(phone.engine.status.value.settingsQuestion)
    assertNull(phone.identity.settingsChoice)
    assertEquals("11.25", phone.settings()["hourly_rate"])
    assertEquals("amber", phone.settings()["theme"])
    assertTrue(listener.merged.isEmpty())
  }

  @Test
  fun a_paired_phone_that_began_again_empty_is_not_asked_and_takes_the_pcs_settings() = SyncDbTesting.withDatabase { db ->
    aPcWithSettings()
    val phone = Phone(db)
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertNull(phone.identity.settingsChoice)

    // Its data was damaged, so Android deleted it and the app went on with an empty database, still paired. A look
    // was picked there before the next sync, other than the PC's.
    SyncDbTesting.withDatabase { empty ->
      val again = Phone(empty, phone.file, phone.box)
      again.set("theme", "blue")
      again.set("wait_hours", "36")
      val asked = ArrayList<Boolean>()
      val status = again.engine.syncNow()
      asked += status.settingsQuestion
      asked += again.engine.refresh().settingsQuestion
      assertEquals(listOf(false, false), asked, "It must not ask")
      assertNull(status.problem)
      assertNull(again.identity.settingsChoice)
      val settings = again.settings()
      assertEquals("amber", settings["theme"], "Everything comes from the PC")
      assertEquals("11.25", settings["hourly_rate"])
      assertEquals("36", settings["wait_hours"], "A setting the PC has none of is all there is to keep")
      assertTrue(pushed("theme").isEmpty(), "The PC's look was left alone: ${pushed("theme").map(::value)}")
      assertEquals(listOf("36"), pushed("wait_hours").map(::value))
      assertEquals(listOf("Made up PC errand"), again.titles())
      again.assertNoMadeUpStamps()
    }
  }

  @Test
  fun pairing_again_after_stop_syncing_asks_only_when_the_settings_have_come_apart() = SyncDbTesting.withDatabase { db ->
    aPcWithSettings()
    val phone = Phone(db)
    phone.set("wait_hours", "36")
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertFalse(phone.engine.status.value.settingsQuestion)

    // Stopped and paired again with nothing changed: the two still agree, so nothing is asked.
    phone.stop()
    assertFalse(phone.engine.status.value.settingsQuestion)
    assertNull(phone.identity.settingsChoice)
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertEquals(PairState.PAIRED, phone.engine.status.value.state)
    assertFalse(phone.engine.status.value.settingsQuestion)
    assertNull(phone.identity.settingsChoice)
    assertEquals("11.25", phone.settings()["hourly_rate"])

    // Stopped, and the pay rate changed on the phone while they were apart: now there is a choice to make.
    phone.stop()
    phone.set("hourly_rate", "20.00")
    assertEquals(PairOutcome.Paired("Desk PC"), phone.pair())
    assertTrue(phone.engine.status.value.settingsQuestion, "Not asked: ${phone.engine.status.value}, ${phone.identity.settingsChoice}, ${phone.settings()}")
    assertEquals("20.00", phone.settings()["hourly_rate"])
    assertTrue(pushed("hourly_rate").isEmpty(), "The PC was sent ${pushed("hourly_rate").map(::value)}")

    // Stop syncing while it's asking ends the question with the pairing.
    phone.stop()
    assertFalse(phone.engine.status.value.settingsQuestion)
    assertNull(phone.identity.settingsChoice)
    assertEquals("20.00", phone.settings()["hourly_rate"])
  }
}
