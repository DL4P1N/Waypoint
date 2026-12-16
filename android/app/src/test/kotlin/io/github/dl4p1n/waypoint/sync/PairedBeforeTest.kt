package io.github.dl4p1n.waypoint.sync

import android.content.SharedPreferences
import io.github.dl4p1n.waypoint.data.sync.PrivateSyncRows
import io.github.dl4p1n.waypoint.data.sync.SyncCursor
import io.github.dl4p1n.waypoint.sync.engine.SyncIdentityFile
import io.github.dl4p1n.waypoint.sync.engine.fileTextStorage
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * A phone paired before Android moved to the shared sync engine keeps syncing with no new pairing: the identity file
 * its own code wrote (in the no-backup folder, the key sealed by the Keystore) and the rows it kept in
 * sync_private.xml read back exactly as they were. The texts below are what that code wrote. Made-up values.
 */
class PairedBeforeTest {
  private lateinit var dir: File

  @Before fun setUp() {
    dir = Files.createTempDirectory("paired-before").toFile()
  }

  @After fun tearDown() {
    dir.deleteRecursively()
  }

  private val phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6"
  private val pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b"
  private val key = ByteArray(32) { it.toByte() }

  @Test
  fun the_identity_file_from_before_reads_as_the_same_pairing() {
    val sealed = B64.encode(MemoryBox().seal(key))
    val pin = B64.encode(ByteArray(32) { 7 })
    val old =
      """{"device":"$phone","key":"$sealed","group":"EBESExQVFhcYGRobHB0eHw","peer":"$pc",""" +
        """"members":{"version":3,"admin":"$pc","devices":[{"id":"$pc","name":"Desk PC","kind":"pc","verifier":null,"pins":["$pin"],"addresses":["192.0.2.10"],"port":52810,"removed":false},""" +
        """{"id":"$phone","name":"Test phone","kind":"phone","verifier":"dmVyaWZpZXI","pins":[],"addresses":[],"port":null,"removed":false}]},""" +
        """"last_good":"192.0.2.10:52810","synced_at":1796745600000,"synced_with":"$pc","clock_note":null,"problem":null,""" +
        """"cursors":{"$pc":{"epoch":"QEFCQ0RFRkdISUpLTE1OTw","seq":41}}}"""
    val file = File(dir, "sync-identity.json").apply { writeText(old) }

    val identity = SyncIdentityFile(fileTextStorage(file.path), MemoryBox())
    assertEquals(phone, identity.device)
    assertArrayEquals(key, identity.deviceKey())
    assertEquals(phone, identity.credentials()!!.device)
    assertEquals(pc, identity.peer)
    assertEquals("EBESExQVFhcYGRobHB0eHw", identity.group)
    assertEquals(3, identity.members!!.version)
    assertEquals(listOf(Endpoint("192.0.2.10", 52810)), identity.members!!.listeners.single().endpoints)
    assertEquals(Endpoint("192.0.2.10", 52810), identity.lastGood)
    assertEquals(1796745600000L, identity.syncedAt)
    assertNull(identity.problem)
    assertEquals(SyncCursor("QEFCQ0RFRkdISUpLTE1OTw", 41), identity.cursor(pc))
  }

  @Test
  fun the_private_rows_from_before_read_back_and_new_ones_are_written_the_same_way() {
    val prefs = MemoryPrefs()
    prefs.edit().putString("preferences/pref:bank_profiles", """{"key":"bank_profiles","value":"{\"banks\":[]}","changed_at":"2026-12-08T16:00:00"}""").commit()
    val rows = PrivateSyncRows(prefs)
    assertEquals(mapOf("key" to "bank_profiles", "value" to "{\"banks\":[]}", "changed_at" to "2026-12-08T16:00:00"), rows.row("preferences", "pref:bank_profiles"))

    rows.write(mapOf("preferences/pref:made_up" to mapOf("key" to "made_up", "value" to "1", "count" to 2L, "on" to true, "gone" to null)))
    assertEquals("""{"key":"made_up","value":"1","count":2,"on":true,"gone":null}""", prefs.getString("preferences/pref:made_up", null))
    assertEquals(2, rows.read().size)
    assertEquals(1, rows.changes.value)
    rows.write(mapOf("preferences/pref:made_up" to null))
    assertEquals(setOf("preferences/pref:bank_profiles"), rows.read().keys)
  }

  /** SharedPreferences in memory: only what PrivateSyncRows uses. */
  private class MemoryPrefs : SharedPreferences {
    val values = LinkedHashMap<String, Any?>()

    override fun getAll(): Map<String, *> = LinkedHashMap(values)

    override fun getString(key: String?, defValue: String?): String? = values[key] as String? ?: defValue

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues

    override fun getInt(key: String?, defValue: Int) = defValue

    override fun getLong(key: String?, defValue: Long) = defValue

    override fun getFloat(key: String?, defValue: Float) = defValue

    override fun getBoolean(key: String?, defValue: Boolean) = defValue

    override fun contains(key: String?) = key in values

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor =
      object : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private val removes = HashSet<String>()

        override fun putString(key: String, value: String?) = apply { puts[key] = value }

        override fun putStringSet(key: String, values: MutableSet<String>?) = this

        override fun putInt(key: String, value: Int) = this

        override fun putLong(key: String, value: Long) = this

        override fun putFloat(key: String, value: Float) = this

        override fun putBoolean(key: String, value: Boolean) = this

        override fun remove(key: String) = apply { removes += key }

        override fun clear() = this

        override fun commit(): Boolean {
          removes.forEach(values::remove)
          values.putAll(puts)
          return true
        }

        override fun apply() {
          commit()
        }
      }
  }
}
