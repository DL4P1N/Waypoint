package io.github.dl4p1n.waypoint.backup

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** [BackupDisk] on java.io, for the shared tests on the JVM. */
class FileBackupDisk : BackupDisk {
  override fun list(folder: String): List<String> = File(folder).list()?.toList().orEmpty()

  override fun exists(path: String): Boolean = File(path).exists()

  override fun delete(path: String) {
    File(path).delete()
  }

  override fun move(from: String, to: String) {
    Files.move(File(from).toPath(), File(to).toPath(), StandardCopyOption.REPLACE_EXISTING)
  }

  override fun copy(from: String, to: String) {
    Files.copy(File(from).toPath(), File(to).toPath(), StandardCopyOption.REPLACE_EXISTING)
  }

  override fun makeFolder(path: String) {
    File(path).mkdirs()
  }
}
