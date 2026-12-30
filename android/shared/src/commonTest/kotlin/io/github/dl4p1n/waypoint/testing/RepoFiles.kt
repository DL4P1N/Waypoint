package io.github.dl4p1n.waypoint.testing

/** Reads a file as UTF-8 text, or gives null when it isn't there. */
internal expect fun readTextFile(path: String): String?

/** Reads a file's bytes as they are, or gives null when it isn't there. */
internal expect fun readBytesFile(path: String): ByteArray?

/** Every file under a folder, as paths relative to it with forward slashes, or null when the folder isn't there. */
internal expect fun listFilesUnder(folder: String): List<String>?

/**
 * Files in the repo, read straight from it rather than from a copy: sync/, shared/calendar, shared/budget and
 * tests/vectors are the very files the PC tests read. Works on the JVM and on the iPhone simulator, which can read
 * the Mac's own folders.
 */
object RepoFiles {
  fun path(relative: String): String = TestSettings.REPO_ROOT + "/" + relative

  fun text(relative: String): String = readTextFile(path(relative)) ?: error("$relative isn't in the repo at ${TestSettings.REPO_ROOT}")

  fun textOrNull(relative: String): String? = readTextFile(path(relative))

  /** A file's bytes, for one that isn't UTF-8 text. */
  fun bytes(relative: String): ByteArray = readBytesFile(path(relative)) ?: error("$relative isn't in the repo at ${TestSettings.REPO_ROOT}")

  /** Every file under a folder of the repo, relative to the repo, in a fixed order. */
  fun list(folder: String): List<String> =
    (listFilesUnder(path(folder)) ?: error("$folder isn't in the repo at ${TestSettings.REPO_ROOT}")).map { "$folder/$it" }.sorted()
}
