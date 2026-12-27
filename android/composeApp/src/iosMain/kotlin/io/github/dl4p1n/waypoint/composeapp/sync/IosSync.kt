package io.github.dl4p1n.waypoint.composeapp.sync

import io.github.dl4p1n.waypoint.composeapp.CrashLog
import io.github.dl4p1n.waypoint.composeapp.StartupSteps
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
import io.github.dl4p1n.waypoint.sync.engine.SyncOnChange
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
 * The iPhone's side of PC sync, wired up (docs/design/sync-design.md): the shared [SyncEngine] on the app's database, with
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
 * the notifications are set again from what came over, and those of To do items the merge finished or deleted
 * ([MergeSummary.itemsClosed]) leave the phone's list, as Android cancels them. [pairingChanged] runs once paired and after Stop syncing, so
 * the background refresh can be asked for sooner or later.
 */
class IosSync(
  private val db: WaypointDatabase,
  private val scope: CoroutineScope,
  private val afterSync: suspend (MergeSummary) -> Unit,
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

  /** sync/schema.json, for a restore from a backup, which applies sync's restore rule as Android's does. */
  fun schemaForRestore(): SyncSchema = schema

  /** The id this phone is paired under, for a restore, or null when it isn't paired (or before the first unlock). */
  fun pairedDevice(): String? = if (identityFile.exists && ready()) identity.pairedDevice else null

  /**
   * After a restore from a backup, as on Android: the pairing and this phone's sync id stay (neither is in a backup),
   * and the PC's place in this phone's changes starts over, since the restore made a new epoch. Unpaired, or before
   * the first unlock, there's nothing to reset.
   */
  fun afterRestore() {
    if (identityFile.exists && ready()) identity.resetCursors()
  }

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

        override suspend fun localChangeSeq(): Long = store.localChangeSeq()

        override suspend fun fixClockAhead(now: Instant): Boolean = store.fixClockAhead(now)
      }
    SyncEngine(
      identity = identity,
      data = data,
      connector = NwConnector(),
      finder = { BonjourFinder() },
      reach = { reach.current() },
      now = { Clock.System.now() },
      // UIKit is only read on the main thread.
      phoneName = { withContext(Dispatchers.Main) { UIDevice.currentDevice.name } },
      app = appVersion(),
      onPaired = pairingChanged,
      onStopped = {
        reach.stop()
        pairingChanged()
      },
    )
  }

  /**
   * A short Bonjour look when Pair with your PC opens, so iOS asks about Local Network now, before the person scans,
   * rather than while the first connection waits. Asked once per launch; iOS itself only ever asks once.
   */
  fun askForLocalNetwork() {
    if (askedForLocalNetwork) return
    askedForLocalNetwork = true
    scope.launch(Dispatchers.Default) { BonjourFinder().askForLocalNetwork() }
  }

  private var askedForLocalNetwork = false

  /** The pairing screens' steps, run in the app's scope so pairing finishes even if the screen is left. */
  val pairFlow: PairFlow by lazy { PairFlow(engine::pair, engine::pairTyped, scope) { Clock.System.now().epochSeconds } }

  private suspend fun merged(summary: MergeSummary) {
    runCatching { afterSync(summary) }
  }

  /** Whether the phone was paired when it last looked (no file is read for it). */
  fun pairedNow(): Boolean = opened && engine.status.value.state == PairState.PAIRED

  /** One sync, when the phone is paired and its files can be read. Returns whether it was paired. */
  suspend fun syncIfPaired(): Boolean =
    withContext(Dispatchers.Default) {
      StartupSteps.step("sync: looking at the files")
      if (!ready()) return@withContext false.also { StartupSteps.step("sync: files not readable yet") }
      StartupSteps.step("sync: reading the pairing")
      val state = engine.refresh().state
      StartupSteps.step("sync: $state")
      if (state != PairState.PAIRED) return@withContext false
      engine.syncNow()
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

  private var watching = false
  private var soon: Job? = null

  /** A change here syncs soon; one seen in a sync's quiet is checked again after it (shared with Android). */
  private val onChange: SyncOnChange by lazy { SyncOnChange(scope, engine, ::syncSoon, soonWaiting = { soon?.isActive == true }) }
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
            onChange.changed()
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Throwable) {
          CrashLog.record("Sync couldn't look at a change", e)
        }
      }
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
  StartupSteps.step("sync: asking for background time")
  task =
    app.beginBackgroundTaskWithName("Waypoint sync") {
      StartupSteps.step("sync: background time ran out")
      if (task != UIBackgroundTaskInvalid) app.endBackgroundTask(task)
      task = UIBackgroundTaskInvalid
    }
  StartupSteps.step("sync: background time $task")
  try {
    return block()
  } finally {
    if (task != UIBackgroundTaskInvalid) app.endBackgroundTask(task)
    task = UIBackgroundTaskInvalid
    StartupSteps.step("sync: background time ended")
  }
}
