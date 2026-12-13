package io.github.dl4p1n.waypoint.testing

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.darwin.ObjCBoolVar

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun readTextFile(path: String): String? {
  if (isFolder(path) != false) return null
  return NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun listFilesUnder(folder: String): List<String>? {
  if (isFolder(folder) != true) return null
  val paths = NSFileManager.defaultManager.subpathsOfDirectoryAtPath(folder, null) ?: return null
  return paths.map { it as String }.filter { isFolder("$folder/$it") == false }
}

/** True for a folder, false for a file, null when nothing is there. */
@OptIn(ExperimentalForeignApi::class)
private fun isFolder(path: String): Boolean? = memScoped {
  val folder = alloc<ObjCBoolVar>()
  if (!NSFileManager.defaultManager.fileExistsAtPath(path, folder.ptr)) null else folder.value
}
