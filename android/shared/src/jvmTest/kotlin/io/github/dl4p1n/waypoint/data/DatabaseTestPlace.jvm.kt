package io.github.dl4p1n.waypoint.data

import java.nio.file.Files

internal actual fun databaseTestPlace(): DatabasePlace? =
  DatabasePlace(Files.createTempDirectory("waypoint-db").toFile().apply { deleteOnExit() }.path)
