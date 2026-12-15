package io.github.dl4p1n.waypoint.core.prefs

/** Settings in memory: the JVM target only runs tests, so nothing is kept between runs. */
fun KeyValues(): KeyValues = MemoryKeyValues()
