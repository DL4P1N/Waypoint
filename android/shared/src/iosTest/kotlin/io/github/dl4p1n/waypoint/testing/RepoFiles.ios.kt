package io.github.dl4p1n.waypoint.testing

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.stringWithContentsOfFile
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class)
internal actual fun readTextFile(path: String): String? {
  if (!NSFileManager.defaultManager.fileExistsAtPath(path) || isFolder(path)) return null
  return NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun readBytesFile(path: String): ByteArray? {
  if (!NSFileManager.defaultManager.fileExistsAtPath(path) || isFolder(path)) return null
  val data = NSData.dataWithContentsOfFile(path) ?: return null
  val out = ByteArray(data.length.toInt())
  if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
  return out
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun listFilesUnder(folder: String): List<String>? {
  if (!isFolder(folder)) return null
  val paths = NSFileManager.defaultManager.subpathsOfDirectoryAtPath(folder, null) ?: return null
  return paths.map { it as String }.filter { !isFolder("$folder/$it") }
}

/** A folder is anything whose contents can be listed. */
@OptIn(ExperimentalForeignApi::class)
private fun isFolder(path: String): Boolean = NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null) != null
