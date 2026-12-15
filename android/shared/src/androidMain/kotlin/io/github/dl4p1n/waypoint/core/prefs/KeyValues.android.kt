package io.github.dl4p1n.waypoint.core.prefs

import android.content.Context
import android.content.SharedPreferences

/** [KeyValues] in SharedPreferences. */
class SharedPreferencesKeyValues(private val prefs: SharedPreferences) : KeyValues {
  override fun getString(key: String): String? = prefs.all[key] as? String

  override fun getInt(key: String): Int? = prefs.all[key] as? Int

  override fun getLong(key: String): Long? = prefs.all[key] as? Long

  override fun getBoolean(key: String): Boolean? = prefs.all[key] as? Boolean

  override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()

  override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()

  override fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()

  override fun putBoolean(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()

  override fun contains(key: String): Boolean = prefs.contains(key)

  override fun remove(key: String) = prefs.edit().remove(key).apply()
}

/** The app's settings file [name] (private to the app). */
fun KeyValues(context: Context, name: String): KeyValues =
  SharedPreferencesKeyValues(context.getSharedPreferences(name, Context.MODE_PRIVATE))
