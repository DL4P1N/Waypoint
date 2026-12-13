package io.github.dl4p1n.waypoint.testing

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shared tests can reach the repo's own vector files on every platform they run on. */
class RepoFilesTest {
  @Test
  fun readsAFileFromTheRepo() {
    assertTrue(RepoFiles.text("sync/schema.json").trimStart().startsWith("{"))
  }

  @Test
  fun listsAFolderOfTheRepo() {
    val files = RepoFiles.list("sync/vectors")
    assertTrue(files.isNotEmpty())
    assertTrue(files.all { it.startsWith("sync/vectors/") }, files.toString())
    assertTrue("sync/vectors/qr.json" in files, files.toString())
  }

  @Test
  fun aMissingFileIsNull() {
    assertNull(RepoFiles.textOrNull("sync/no-such-file.json"))
  }
}
