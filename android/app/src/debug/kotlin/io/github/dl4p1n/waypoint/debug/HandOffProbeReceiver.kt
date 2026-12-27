package io.github.dl4p1n.waypoint.debug

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.dl4p1n.waypoint.alarms.HandOffLink
import io.github.dl4p1n.waypoint.alarms.HandOffNotices
import io.github.dl4p1n.waypoint.alarms.MemoryHandOffStore
import io.github.dl4p1n.waypoint.alarms.ReminderHandOff
import io.github.dl4p1n.waypoint.core.Item
import io.github.dl4p1n.waypoint.core.ItemKind
import io.github.dl4p1n.waypoint.core.StoredReminder
import io.github.dl4p1n.waypoint.data.FiredReminder
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncMergeResult
import io.github.dl4p1n.waypoint.data.sync.SyncPage
import io.github.dl4p1n.waypoint.data.sync.SyncRecord
import io.github.dl4p1n.waypoint.sync.engine.SyncStore
import io.github.dl4p1n.waypoint.sync.engine.Answer
import io.github.dl4p1n.waypoint.sync.B64
import io.github.dl4p1n.waypoint.sync.Endpoint
import io.github.dl4p1n.waypoint.sync.engine.KeyBox
import io.github.dl4p1n.waypoint.sync.engine.Member
import io.github.dl4p1n.waypoint.sync.engine.Members
import io.github.dl4p1n.waypoint.sync.NetworkReach
import io.github.dl4p1n.waypoint.sync.PairCrypto
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.RingReminder
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.SyncMessages
import io.github.dl4p1n.waypoint.sync.TlsConnector
import java.io.File
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import kotlin.time.Clock
import kotlin.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Debug builds only. Checks the reminder hand-off's ask in Doze, in the app's own process rather than a test's (a
 * process under instrumentation is never held back by Doze). It uses a made-up phone, paired in its own file in the
 * cache, with the stand-in PC listener on the host (HostListenerForDozeTest), so the app's own data and pairing are
 * never touched. Each try appends "<how> <quiet|ring>" to files/handoff-probe.txt: quiet means the PC was reached and
 * said pc.
 *
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.HandOffProbeReceiver --es mode arm --es pin <base64url> [--ei port 52811] [--ei seconds 20]
 *   sets an exact allow-while-idle alarm, as reminders use, that asks when it goes off ("alarm").
 * adb shell am broadcast -n io.github.dl4p1n.waypoint/.debug.HandOffProbeReceiver --es mode ask --es pin <base64url>
 *   asks at once ("broadcast"). A broadcast from adb gets a few seconds' allowance of its own, so this one isn't a
 *   check of Doze, only of the way to the listener.
 *
 * With Doze forced, dumpsys netpolicy shows the app's uid going from dozable-default to dozable-allow as the alarm
 * goes off, and back about 10 seconds later.
 */
class HandOffProbeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val prefs = context.getSharedPreferences("handoff-probe", Context.MODE_PRIVATE)
    when (intent.getStringExtra("mode")) {
      "arm" -> {
        prefs.edit().putString("pin", intent.getStringExtra("pin")).putInt("port", intent.getIntExtra("port", PORT)).commit()
        val alarm = PendingIntent.getBroadcast(context, 0, Intent(context, HandOffProbeReceiver::class.java).putExtra("mode", "alarm"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val at = SystemClock.elapsedRealtime() + intent.getIntExtra("seconds", 20) * 1000L
        context.getSystemService(AlarmManager::class.java).setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm)
      }
      "ask", "alarm" -> {
        val how = if (intent.getStringExtra("mode") == "alarm") "alarm" else "broadcast"
        val pin = intent.getStringExtra("pin") ?: prefs.getString("pin", null) ?: return
        val port = if (intent.hasExtra("port")) intent.getIntExtra("port", PORT) else prefs.getInt("port", PORT)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
          try {
            val said = ask(context, pin, port)
            File(context.filesDir, "handoff-probe.txt").appendText("$how $said\n")
          } finally {
            pending.finish()
          }
        }
      }
    }
  }

  private suspend fun ask(context: Context, pin: String, port: Int): String {
    val dir = File(context.cacheDir, "handoff-probe").apply { mkdirs() }
    val host = Endpoint("10.0.2.2", port)
    val identity = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), PlainBox)
    val members = Members(4, PC, listOf(Member(PC, "Desk PC", "pc", null, listOf(pin), listOf(host.address), host.port, false)))
    identity.savePairing(PHONE, PairCrypto.unhex(PHONE_KEY_HEX), B64.encode(PairCrypto.unhex("101112131415161718191a1b1c1d1e1f")), PC, members, host)
    val engine =
      SyncEngine(
        identity = identity,
        data =
          object : SyncData {
            override val store: SyncStore = ProbeStore

            override suspend fun turnOn(now: Instant) = Unit

            override suspend fun clockDevice() = PHONE.take(8)
          },
        connector = TlsConnector(),
        finder = { error("The hand-off never looks for the PC by mDNS") },
        reach = { NetworkReach(lan = true, vpn = false) },
        now = { Clock.System.now() },
        phoneName = { "Test phone" },
        app = "1.0",
      )
    var said = "nothing"
    val handOff =
      ReminderHandOff(
        link =
          object : HandOffLink {
            override suspend fun paired() = engine.pairState() == PairState.PAIRED

            override suspend fun record(itemId: Long): Pair<String, SyncRecord> = UID to madeUp()

            override suspend fun ring(reminders: List<SyncMessages.Ringing>) = engine.ring(reminders)

            override suspend fun check(pc: String, reminders: List<RingReminder>): Answer.Checked? = engine.check(pc, reminders)
          },
        notices =
          object : HandOffNotices {
            override suspend fun ring(fired: List<FiredReminder>, now: LocalDateTime) {
              said = "ring"
            }

            override suspend fun quiet(fired: List<FiredReminder>, now: LocalDateTime) {
              said = "quiet"
            }

            override suspend fun clear(itemIds: Collection<Long>) = Unit
          },
        store = MemoryHandOffStore(),
        openItem = { null },
      )
    val due = LocalDateTime.of(2026, 12, 8, 16, 0)
    handOff.deliver(listOf(FiredReminder(Item(1, ItemKind.Reminder, "Made up errand"), StoredReminder(1, 1, due), null)), due)
    return said
  }

  private fun madeUp(): SyncRecord {
    val stamp = "1796745600000-0000-77d0e1aa"
    return SyncRecord(
      "items",
      UID,
      stamp,
      null,
      mapOf(
        "kind" to SyncGroup(stamp, null, buildJsonObject { put("kind", "Reminder") }),
        "text" to SyncGroup(stamp, null, buildJsonObject {
          put("title", "Made up errand")
          put("body", JsonPrimitive(null as String?))
          put("edited_at", JsonPrimitive(null as String?))
        }),
      ),
    )
  }

  /** The made-up phone's key is made up too, so it's kept as it is. */
  private object PlainBox : KeyBox {
    override fun seal(plain: ByteArray) = plain

    override fun open(sealed: ByteArray) = sealed
  }

  /** Only what an ask reads: the feed's epoch and no cursor. */
  private object ProbeStore : SyncStore {
    override suspend fun device() = PHONE

    override suspend fun epoch() = "cGhvbmUgZmVlZCBlcG9jaA"

    override suspend fun readFeed(peer: String, since: SyncCursor, maxRecords: Int, maxBytes: Int, after: io.github.dl4p1n.waypoint.data.sync.SyncPlace?) = SyncPage(emptyList(), 0, more = false, reset = false)

    override suspend fun stage(peer: String, records: List<SyncRecord>) = Unit

    override suspend fun dropStaged(peer: String) = Unit

    override suspend fun mergeStaged(peer: String, through: SyncCursor, now: Instant) = SyncMergeResult(0, emptyList(), null)

    override suspend fun cursorFor(peer: String): SyncCursor? = null
  }

  private companion object {
    /** Made up, and the same in HostListenerForDozeTest. */
    const val PORT = 52811
    const val PC = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
    const val PHONE = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
    const val PHONE_KEY_HEX = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    const val UID = "1a000000-0000-4000-8000-000000000001"
  }
}
