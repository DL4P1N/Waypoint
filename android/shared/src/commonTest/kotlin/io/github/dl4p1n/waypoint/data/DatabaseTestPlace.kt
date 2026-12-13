package io.github.dl4p1n.waypoint.data

/**
 * A fresh, empty folder for a test database, or null where Room can't open one in a plain unit test: the Android host
 * tests, since Room on Android needs a Context. The Android app's instrumented tests open the database there.
 */
internal expect fun databaseTestPlace(): DatabasePlace?
