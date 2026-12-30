package io.github.dl4p1n.waypoint.testing

import java.io.File

internal actual fun readTextFile(path: String): String? = File(path).takeIf { it.isFile }?.readText(Charsets.UTF_8)

internal actual fun readBytesFile(path: String): ByteArray? = File(path).takeIf { it.isFile }?.readBytes()

internal actual fun listFilesUnder(folder: String): List<String>? {
  val root = File(folder)
  if (!root.isDirectory) return null
  return root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.toList()
}
