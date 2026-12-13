package io.github.dl4p1n.waypoint.data

// Room on Android needs a Context, which a host test doesn't have. jvmTest opens the same database on the JVM instead.
internal actual fun databaseTestPlace(): DatabasePlace? = null
