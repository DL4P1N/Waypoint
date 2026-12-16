package io.github.dl4p1n.waypoint.composeapp.sync

import io.github.dl4p1n.waypoint.composeapp.CrashLog
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.sync.SyncSchema
import io.github.dl4p1n.waypoint.sync.engine.BonjourFinder
import io.github.dl4p1n.waypoint.sync.engine.IosNetworkReach
import io.github.dl4p1n.waypoint.sync.engine.KeychainBox
import io.github.dl4p1n.waypoint.sync.engine.MergeSummary
import io.github.dl4p1n.waypoint.sync.engine.NwConnector
import io.github.dl4p1n.waypoint.sync.engine.PairFlow
import io.github.dl4p1n.waypoint.sync.engine.PairState
import io.github.dl4p1n.waypoint.sync.engine.RoomSyncStore
import io.github.dl4p1n.waypoint.sync.engine.StoredPrivateRows
import io.github.dl4p1n.waypoint.sync.engine.SyncData
import io.github.dl4p1n.waypoint.sync.engine.SyncEngine
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import io.github.dl4p1n.waypoint.sync.engine.iosSyncFolder
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.Foundation.NSBundle
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIDevice

/**
 * The iPhone's side of PC sync, wired up (docs/sync-design.md): the shared [SyncEngine] on the app's database, with
 * the iPhone's pinned TLS (NwConnector), Bonjour (BonjourFinder), Keychain (KeychainBox) and network reach. Its two
 * small files, the identity and the private rows (the PC's bank profiles), are in Application Support/Sync, kept out
 * of backups. Nothing is read or made until it's first needed, and never before the phone's first unlock after a
 * restart, when iOS keeps the app's files shut (see [ready]). While the phone isn't paired it makes no socket and
 * never looks on the network.
 *
 * A paired phone syncs when the app opens, when it comes back to the front, 5 seconds after a change here (a burst of
 * changes is one sync, and what a sync merged in doesn't start another; a change made during a sync or just after it
 * is sent once that sync's quiet is over), and in the app's background refresh, as a
 * job on WaypointPhone's one BGAppRefreshTask ([syncIfPaired]). [afterSync] runs after a sync merged something in, so
 * the notifications are set again from what came over. [pairingChanged] runs once paired and after Stop syncing, so
 * the background refresh can be asked for sooner or later.
 */
class IosSync(
  private val db: WaypointDatabase,
  private val scope: CoroutineScope,
  private val afterSync: suspend () -> Unit,
  private val pairingChanged: () -> Unit = {},
) {
  private val folder = iosSyncFolder()
  private val identityFile = fileTextStorage("$folder/$IDENTITY_FILE")

  /**
   * Whether sync's files can be read: false before the first unlock after a restart, when the identity file is there
   * but iOS won't open it yet. Reading it then would look unpaired, so nothing is made until this is true.
   */
  fun ready(): Boolean = opened || (!identityFile.exists || identityFile.read() != null).also { opened = it }

  /** Once the files could be read, they stay readable until the phone restarts, which ends the app too. */
  @Volatile private var opened = false

  /** sync/schema.json, the contract shared with the PC, as composeApp packs it (SyncSchemaFile). */
  private val schema: SyncSchema by lazy { SyncSchema.parse(SyncSchemaFile.SCHEMA_JSON) }

  private val identity: SyncIdentityFile by lazy { SyncIdentityFile(identityFile, KeychainBox()) }

  /** Synced rows kept out of the database and out of backups: the PC's bank profiles, for Budget to read. */
  val privateRows: StoredPrivateRows by lazy { StoredPrivateRows(fileTextStorage("$folder/$PRIVATE_FILE")) }

  private val store: RoomSyncStore by lazy { RoomSyncStore(db, schema, identity, privateRows = privateRows, afterMerge = ::merged) }

  private val reach = IosNetworkReach()

  /** The phone's side of PC sync, made the first time it's asked for. */
  val engine: SyncEngine by lazy {
    val data =
      object : SyncData {
        override val store get() = this@IosSync.store

        override suspend fun turnOn(now: Instant) = store.turnOn(now)

        override suspend fun clockDevice(): String? = store.clockDevice()
      }
    SyncEngine(
      identity = identity,
      data = data,
      connector = NwConnector(),
      finder = { BonjourFinder() },
      reach = { reach.current() },
      now = { Clock.System.now() },
      phoneName = { UIDevice.currentDevice.name },
      app = appVersion(),
      onPaired = pairingChanged,
      onStopped = {
        reach.stop()
        pairingChanged()
      },
    )
  }

  /** The pairing screens' steps, run in the app's scope so pairing finishes even if the screen is left. */
  val pairFlow: PairFlow by lazy { PairFlow(engine::pair, engine::pairTyped, scope) { Clock.System.now().epochSeconds } }

  private suspend fun merged(@Suppress("UNUSED_PARAMETER") summary: MergeSummary) {
    runCatching { afterSync() }
  }

  /** Whether the phone was paired when it last looked (no file is read for it). */
  fun pairedNow(): Boolean = opened && engine.status.value.state == PairState.PAIRED

  /** One sync, when the phone is paired and its files can be read. Returns whether it was paired. */
  suspend fun syncIfPaired(): Boolean =
    withContext(Dispatchers.Default) {
      if (!ready()) return@withContext false
      if (engine.refresh().state != PairState.PAIRED) return@withContext false
      // Every change here up to this one is in the feed this sync reads.
      val before = runCatching { store.localChangeSeq() }.getOrNull()
      engine.syncNow()
      if (before != null) sentThrough = before
      true
    }

  /**
   * [syncIfPaired] with iOS's extra seconds should the app go to the back meanwhile. A sync that fails is written down
   * ([CrashLog]) and tried again at the next chance; it never ends the app. Returns whether it was paired.
   */
  private suspend fun syncInForeground(): Boolean =
    try {
      withBackgroundTime { syncIfPaired() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Throwable) {
      CrashLog.record("Sync failed", e)
      false
    }

  /** The newest change here that the last sync could have sent ([RoomSyncStore.localChangeSeq]). */
  @Volatile private var sentThrough = 0L

  private var watching = false
  private var soon: Job? = null
  private var recheck: Job? = null
  private val observers = ArrayList<Any>()

  /**
   * Starts the foreground syncs, once, when the screen is up: one now, one each time the app comes back to the front,
   * and one 5 seconds after a change here. A change still waiting when the app goes to the back syncs then, in the
   * little time iOS gives an app that's leaving.
   */
  fun start() {
    if (watching) return
    watching = true
    // Paired: the background refresh is asked for sooner from now on.
    scope.launch { if (syncInForeground()) pairingChanged() }
    val center = NSNotificationCenter.defaultCenter
    observers +=
      center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        scope.launch { syncInForeground() }
      }
    observers +=
      center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
        if (soon?.isActive == true) {
          soon?.cancel()
          scope.launch { syncInForeground() }
        }
      }
    // The triggers write sync_rows for every change to synced data, so that's the one table to watch.
    scope.launch {
      db.invalidationTracker.createFlow("sync_rows", emitInitialState = false).collect {
        try {
          if (ready() && engine.status.value.state == PairState.PAIRED) {
            if (!engine.quiet()) syncSoon() else recheckAfterQuiet()
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Throwable) {
          CrashLog.record("Sync couldn't look at a change", e)
        }
      }
    }
  }

  /**
   * A change seen while a sync ran or just after it, when it may be what the sync merged in: once the quiet is over, a
   * sync only if a change made here is newer than what the last sync could send. What a merge wrote carries the PC's
   * via and never counts, so merged rows can't start sync after sync.
   */
  private fun recheckAfterQuiet() {
    // A newer change starts the wait again, so the check always reads after the last change seen.
    recheck?.cancel()
    recheck =
      scope.launch {
        do {
          delay(QUIET_CHECK_MS)
        } while (engine.quiet())
        val unsent = withContext(Dispatchers.Default) { runCatching { store.localChangeSeq() > sentThrough }.getOrDefault(false) }
        if (unsent && soon?.isActive != true) syncSoon()
      }
  }

  /** A sync 5 seconds from now. A newer change moves it on, so a burst of edits is one sync. */
  private fun syncSoon() {
    soon?.cancel()
    soon =
      scope.launch {
        delay(SOON_MS)
        syncInForeground()
      }
  }

  companion object {
    const val IDENTITY_FILE = "sync-identity.json"
    const val PRIVATE_FILE = "sync-private.json"
    private const val SOON_MS = 5_000L
    private const val QUIET_CHECK_MS = 1_000L

    /** The app's version, as the PC is told it ("0.1"). */
    fun appVersion(): String = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0.1"
  }
}

/**
 * Runs [block] with iOS's few extra seconds for an app that's going to the back, so a sync that started just before
 * isn't frozen halfway (it would only start again from the same cursors, but the change would wait).
 */
internal suspend fun <T> withBackgroundTime(block: suspend () -> T): T {
  val app = UIApplication.sharedApplication
  var task = UIBackgroundTaskInvalid
  task =
    app.beginBackgroundTaskWithName("Waypoint sync") {
      if (task != UIBackgroundTaskInvalid) app.endBackgroundTask(task)
      task = UIBackgroundTaskInvalid
    }
  try {
    return block()
  } finally {
    if (task != UIBackgroundTaskInvalid) app.endBackgroundTask(task)
    task = UIBackgroundTaskInvalid
  }
}
