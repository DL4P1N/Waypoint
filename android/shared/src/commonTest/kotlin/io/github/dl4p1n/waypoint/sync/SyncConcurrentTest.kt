package io.github.dl4p1n.waypoint.sync

import io.github.dl4p1n.waypoint.data.sync.SyncGroup
import io.github.dl4p1n.waypoint.data.sync.SyncMerger
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/** When two values of a group count as made at once (docs/design/sync-design.md 2.7), as the PC's SyncConcurrentTests. Stamps are made up. */
class SyncConcurrentTest {
  private val pcFirst = "1796742000000-0000-3f2a9c1b"
  private val pcSecond = "1796745900000-0000-3f2a9c1b"
  private val otherPhone = "1796746200000-0000-9b41c7e3"
  private val thisPhone = "1796746100000-0000-77d0e1aa"

  private fun group(stamp: String, seen: String? = null) = SyncGroup(stamp, seen, JsonObject(emptyMap()))

  @Test
  fun an_edit_over_a_later_version_by_the_same_device_saw_the_earlier_one() {
    // This device still has the PC's first version. The edit that comes in was made over the PC's second.
    assertFalse(SyncMerger.concurrent(group(pcFirst), group(otherPhone, pcSecond)))
    assertFalse(SyncMerger.concurrent(group(otherPhone, pcSecond), group(pcFirst)))
  }

  @Test
  fun an_edit_over_an_earlier_version_did_not_see_the_later_one() {
    // The other phone's edit was made over the PC's first version, and this device has the PC's second.
    assertTrue(SyncMerger.concurrent(group(pcSecond), group(otherPhone, pcFirst)))
  }

  @Test
  fun an_edit_over_another_devices_version_says_nothing_about_this_one() {
    assertTrue(SyncMerger.concurrent(group(thisPhone, pcFirst), group(otherPhone, pcSecond)))
  }

  @Test
  fun the_merges_own_stamps_name_no_device() {
    assertTrue(SyncMerger.concurrent(group("1796742000000-0001-00000000"), group(otherPhone, "1796745900000-0001-00000000")))
  }
}
