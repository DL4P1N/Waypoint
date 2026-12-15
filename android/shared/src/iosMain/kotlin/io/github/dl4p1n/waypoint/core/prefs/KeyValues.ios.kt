package io.github.dl4p1n.waypoint.core.prefs

import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults

/**
 * [KeyValues] in NSUserDefaults. Ints, Longs and Booleans are all NSNumbers there, so any number reads back as any
 * of the three; a string never reads as a number, or a number as a string.
 */
class UserDefaultsKeyValues(private val defaults: NSUserDefaults) : KeyValues {
  private fun number(key: String): NSNumber? = defaults.objectForKey(key) as? NSNumber

  override fun getString(key: String): String? = defaults.objectForKey(key) as? String

  override fun getInt(key: String): Int? = number(key)?.intValue

  override fun getLong(key: String): Long? = number(key)?.longLongValue

  override fun getBoolean(key: String): Boolean? = number(key)?.boolValue

  override fun putString(key: String, value: String) = defaults.setObject(value, key)

  override fun putInt(key: String, value: Int) = defaults.setObject(NSNumber(int = value), key)

  override fun putLong(key: String, value: Long) = defaults.setObject(NSNumber(longLong = value), key)

  override fun putBoolean(key: String, value: Boolean) = defaults.setBool(value, key)

  override fun contains(key: String): Boolean = defaults.objectForKey(key) != null

  override fun remove(key: String) = defaults.removeObjectForKey(key)
}

/** The standard user defaults, or the suite [suiteName] (an app group shared with a widget, say). */
fun KeyValues(suiteName: String? = null): KeyValues =
  UserDefaultsKeyValues(if (suiteName == null) NSUserDefaults.standardUserDefaults else NSUserDefaults(suiteName = suiteName))
