package io.github.dl4p1n.waypoint.sync

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.sync.engine.Connector
import io.github.dl4p1n.waypoint.sync.engine.PairOutcome
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.data.sync.SyncRoomTesting
import io.github.dl4p1n.waypoint.ui.settings.SyncSectionContent
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.io.File
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sync on the phone itself: the Keystore, TLS against a stand-in PC listener in this process, a merge into Room,
 * mDNS through the phone's own NsdManager, and the background jobs. The PC's real listener isn't needed.
 */
@RunWith(AndroidJUnit4::class)
class SyncOnDeviceTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
  private val alias = "waypoint-sync-test-" + UUID.randomUUID()
  private lateinit var dir: File
  private lateinit var db: WaypointDatabase
  private lateinit var identity: SyncIdentityFile
  private lateinit var store: RoomSyncStore
  private lateinit var listener: FakeListener
  private val opened = AtomicInteger()
  private val finders = AtomicInteger()

  @Before
  fun setUp() {
    dir = File(context.cacheDir, "sync-test-" + UUID.randomUUID()).apply { mkdirs() }
    db = SyncRoomTesting.memory()
    identity = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), KeystoreBox(alias))
    store = RoomSyncStore(db, SyncRoomTesting.schema, identity, zone = { TimeZone.UTC })
    listener = FakeListener(testAssets.open("fake-listener.p12"))
  }

  @After
  fun tearDown() {
    listener.close()
    db.close()
    KeystoreBox(alias).forget()
    dir.deleteRecursively()
  }

  private fun engine(identity: SyncIdentityFile = this.identity, reach: NetworkReach = NetworkReach(lan = true, vpn = false)): SyncEngine {
    val tls = TlsConnector()
    return SyncEngine(
      identity = identity,
      data =
        object : SyncData {
          override val store = this@SyncOnDeviceTest.store

          override suspend fun turnOn(now: Instant) = this@SyncOnDeviceTest.store.turnOn(now)

          override suspend fun clockDevice() = this@SyncOnDeviceTest.store.clockDevice()

          override suspend fun localChangeSeq() = this@SyncOnDeviceTest.store.localChangeSeq()
        },
      connector = Connector { endpoint, pins, seen ->
        opened.incrementAndGet()
        tls.open(endpoint, pins, seen)
      },
      finder = {
        finders.incrementAndGet()
        NsdFinder(context)
      },
      reach = { reach },
      now = { Clock.System.now() },
      phoneName = { "Test phone" },
      app = "1.0",
      findMs = 1_000,
    )
  }

  private fun one(query: String): String? = db.openHelper.writableDatabase.query(query).use { if (it.moveToFirst()) it.getString(0) else null }

  @Test
  fun an_unpaired_phone_makes_no_socket_and_never_asks_for_nsd() = runBlocking {
    val status = engine().syncNow()
    assertEquals(PairState.UNPAIRED, status.state)
    assertEquals(0, opened.get())
    assertEquals(0, finders.get())
    assertEquals(0, listener.connections.get())
  }

  @Test
  fun pairing_over_pinned_tls_merges_both_ways_into_room() = runBlocking {
    db.openHelper.writableDatabase.execSQL("INSERT INTO items (kind, title, done, canceled, uid, changed_at) VALUES ('Task', 'Made up errand', 0, 0, '1a000000-0000-4000-8000-000000000001', '')")
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000001", "Made up thing from the PC", "1796742060000-0000-3f2a9c1b"))
    val outcome = engine().pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32)))
    assertEquals(PairOutcome.Paired("Desk PC"), outcome)
    assertTrue(listener.merged.any { it.uid == "1a000000-0000-4000-8000-000000000001" })
    assertEquals("Made up thing from the PC", one("SELECT title FROM items WHERE uid = '7a000000-0000-4000-8000-000000000001'"))
    assertEquals(identity.device!!.take(8), store.clockDevice())

    // The next sync logs in with the device key, from the address that worked.
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000002", "Another made up thing", "1796742120000-0000-3f2a9c1b"))
    val status = engine().syncNow()
    assertNull(status.problem)
    assertEquals("Another made up thing", one("SELECT title FROM items WHERE uid = '7a000000-0000-4000-8000-000000000002'"))
  }

  /** "Which settings do you want to keep?" (docs/design/sync-design.md 2.3), settled in Android's own SQLite. */
  @Test
  fun pairing_asks_whose_settings_to_keep_and_keeps_the_ones_chosen() = runBlocking {
    val sql = db.openHelper.writableDatabase
    sql.execSQL("INSERT INTO preferences (value, uid, changed_at) VALUES ('20.00', 'pref:hourly_rate', '')")
    sql.execSQL("INSERT INTO preferences (value, uid, changed_at) VALUES ('36', 'pref:wait_hours', '')")
    listener.addToFeed(madeUpSetting("hourly_rate", "11.25", "1796742060000-0000-3f2a9c1b"))
    listener.addToFeed(madeUpSetting("theme", "amber", "1796742060000-0000-3f2a9c1b"))
    listener.addToFeed(madeUpItem("7a000000-0000-4000-8000-000000000003", "Made up thing from the PC", "1796742060000-0000-3f2a9c1b"))
    val engine = engine()
    assertEquals(PairOutcome.Paired("Desk PC"), engine.pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))))

    // The pay rate is set differently on the two, so it asks. Meanwhile no setting moves, and everything else does.
    assertTrue(engine.status.value.settingsQuestion)
    assertEquals("20.00", one("SELECT value FROM preferences WHERE uid = 'pref:hourly_rate'"))
    assertNull(one("SELECT value FROM preferences WHERE uid = 'pref:theme'"))
    assertTrue(listener.merged.none { it.table == "preferences" })
    assertEquals("Made up thing from the PC", one("SELECT title FROM items WHERE uid = '7a000000-0000-4000-8000-000000000003'"))
    compose.setContent { WaypointTheme { SyncSectionContent(engine.status.value, ZoneOffset.UTC, {}, {}) } }
    compose.onNodeWithText("Your PC's settings").assertExists()
    compose.onNodeWithText("This phone's settings").assertExists()

    // The PC's: its pay rate and its look come here, and the one only this phone had is kept and sent.
    val status = engine.keepSettings(fromPc = true)
    assertNull(status.problem)
    assertTrue(!status.settingsQuestion)
    assertEquals("11.25", one("SELECT value FROM preferences WHERE uid = 'pref:hourly_rate'"))
    assertEquals("amber", one("SELECT value FROM preferences WHERE uid = 'pref:theme'"))
    assertEquals("36", one("SELECT value FROM preferences WHERE uid = 'pref:wait_hours'"))
    assertEquals(listOf("pref:wait_hours"), listener.merged.filter { it.table == "preferences" }.map { it.uid })
    assertEquals("0", one("SELECT count(*) FROM sync_rows WHERE born LIKE '0000000000000-%' OR hlc LIKE '0000000000000-%'"))
  }

  @Test
  fun the_keystore_seals_the_device_key_so_only_this_install_opens_it() {
    val key = PairCrypto.random(32)
    val sealed = KeystoreBox(alias).seal(key)
    assertTrue(sealed.size > key.size)
    assertArrayEquals(key, KeystoreBox(alias).open(sealed))
    // Another key, as on another phone or after the app's data was restored, can't open it.
    val other = KeystoreBox("$alias-other")
    other.seal(ByteArray(1))
    assertNull(other.open(sealed))
    other.forget()
  }

  /** The PC removed this phone, or Stop syncing: the Keystore key is deleted. Pairing again must seal and open a new one. */
  @Test
  fun after_the_key_is_forgotten_the_keystore_seals_and_opens_a_new_one() {
    val first = PairCrypto.random(32)
    val sealedFirst = KeystoreBox(alias).seal(first)
    identity.forget("removed")
    assertNull("The forgotten key opens nothing", KeystoreBox(alias).open(sealedFirst))
    assertEquals(PairState.UNPAIRED, runBlocking { engine().refresh() }.state)

    runBlocking { engine().pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) }
    val again = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), KeystoreBox(alias))
    assertNotNull("The new device key opens from the file, with the Keystore's new key", again.credentials())
    assertEquals(PairState.PAIRED, runBlocking { engine(again).refresh() }.state)
  }

  @Test
  fun a_restored_identity_that_cant_be_opened_asks_to_pair_again() {
    runBlocking { engine().pair(listener.invite(PairCrypto.random(8), PairCrypto.random(32))) }
    // The Keystore key is gone, as it is after a restore onto this or another phone. The file and database are back.
    KeystoreBox(alias).forget()
    val restored = SyncIdentityFile(fileTextStorage(File(dir, "sync-identity.json").path), KeystoreBox(alias))
    val engine = engine(restored)
    val status = runBlocking { engine.refresh() }
    assertEquals(PairState.RESTORED, status.state)
    val before = opened.get()
    runBlocking { engine.syncNow() }
    assertEquals("A restored phone doesn't try to log in", before, opened.get())
    compose.setContent { WaypointTheme { SyncSectionContent(status, ZoneOffset.UTC, {}, {}) } }
    compose.onNodeWithText("This phone was restored from a backup, so pair it with your PC again.").assertExists()
    compose.onNodeWithText("Pair with your PC").assertExists()
  }

  @Test
  fun nsd_finds_the_pc_by_its_group() = runBlocking {
    val group = PairCrypto.random(16)
    val nsd = context.getSystemService(NsdManager::class.java)
    val info =
      NsdServiceInfo().apply {
        serviceName = "Waypoint ${PairCrypto.hex(PairCrypto.random(2))}"
        serviceType = NsdFinder.TYPE
        port = listener.port
        setAttribute("v", "1")
        setAttribute("g", PairCrypto.groupHash(group))
      }
    val registered =
      object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(serviceInfo: NsdServiceInfo?) = Unit

        override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit

        override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) = Unit

        override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit
      }
    nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registered)
    try {
      val found = NsdFinder(context).find("g", PairCrypto.groupHash(group), 10_000)
      assertTrue("Found $found", found.any { it.port == listener.port })
      // Another group's hash finds nothing.
      assertTrue(NsdFinder(context).find("g", "00000000", 2_000).none { it.port == listener.port })
    } finally {
      nsd.unregisterService(registered)
    }
  }

  @Test
  fun background_syncs_wait_for_a_network_and_stop_with_sync() {
    val work = WorkManager.getInstance(context)
    SyncWork.schedule(context)
    SyncWork.soon(context, delaySeconds = 600)
    val periodic = work.getWorkInfosForUniqueWork(SyncWork.PERIODIC).get().single()
    assertEquals(WorkInfo.State.ENQUEUED, periodic.state)
    assertEquals(NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
    assertEquals(WorkInfo.State.ENQUEUED, work.getWorkInfosForUniqueWork(SyncWork.SOON).get().single().state)
    SyncWork.cancel(context)
    assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfosForUniqueWork(SyncWork.PERIODIC).get().single().state)
    assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfosForUniqueWork(SyncWork.SOON).get().single().state)
  }
}
