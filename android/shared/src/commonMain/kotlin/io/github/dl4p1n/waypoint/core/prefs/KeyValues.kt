package io.github.dl4p1n.waypoint.core.prefs

/**
 * Small settings kept between launches, by key: SharedPreferences on Android, NSUserDefaults on iPhone, and a plain
 * map on the JVM (tests). Each key holds one type; reading it as another gives null rather than throwing (on iPhone, though, Int, Long and Boolean are all numbers and read as one another).
 * Writes are kept at once as far as the caller can tell (Android's apply(), which saves in the background).
 */
interface KeyValues {
  fun getString(key: String): String?

  fun getInt(key: String): Int?

  fun getLong(key: String): Long?

  fun getBoolean(key: String): Boolean?

  fun putString(key: String, value: String)

  fun putInt(key: String, value: Int)

  fun putLong(key: String, value: Long)

  fun putBoolean(key: String, value: Boolean)

  fun contains(key: String): Boolean

  fun remove(key: String)
}

fun KeyValues.getString(key: String, default: String): String = getString(key) ?: default

fun KeyValues.getInt(key: String, default: Int): Int = getInt(key) ?: default

fun KeyValues.getLong(key: String, default: Long): Long = getLong(key) ?: default

fun KeyValues.getBoolean(key: String, default: Boolean): Boolean = getBoolean(key) ?: default

/** Settings held in memory only: for tests, and the JVM. */
class MemoryKeyValues : KeyValues {
  private val values = mutableMapOf<String, Any>()

  override fun getString(key: String): String? = values[key] as? String

  override fun getInt(key: String): Int? = values[key] as? Int

  override fun getLong(key: String): Long? = values[key] as? Long

  override fun getBoolean(key: String): Boolean? = values[key] as? Boolean

  override fun putString(key: String, value: String) {
    values[key] = value
  }

  override fun putInt(key: String, value: Int) {
    values[key] = value
  }

  override fun putLong(key: String, value: Long) {
    values[key] = value
  }

  override fun putBoolean(key: String, value: Boolean) {
    values[key] = value
  }

  override fun contains(key: String): Boolean = key in values

  override fun remove(key: String) {
    values.remove(key)
  }
}
