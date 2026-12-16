package io.github.dl4p1n.waypoint.composeapp

import platform.Foundation.NSLog

/**
 * Writes [text] to the app's log. Kotlin strings must never be passed to NSLog as format arguments: Kotlin/Native
 * hands them over as C strings, so a "%@" reads the text's bytes as an object pointer and the app crashes
 * (EXC_BAD_ACCESS in objc_opt_respondsToSelector). The text is the format itself, with any % doubled.
 */
internal fun appLog(text: String) {
  NSLog(text.replace("%", "%%"))
}
