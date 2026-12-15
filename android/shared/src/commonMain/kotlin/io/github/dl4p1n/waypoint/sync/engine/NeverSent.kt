package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Preferences that stay on the device they're made on, sync/schema.json's never_keys: bank sync's setup (teller_setup),
 * a pay proposal waiting for a yes, and the PC's mark of the bank file it copied. The phone's preferences table only
 * ever holds the synced keys, so none of these should be there; this is the guard behind that, so even one that got in
 * is never sent, and one a peer sent by mistake is never taken in. EngineSyncVectorTest checks this list against the
 * schema file.
 */
object NeverSent {
  val PREFERENCE_KEYS: Set<String> = setOf("teller_setup", "pay_proposal", "bank_profiles_copied")

  /** Whether the record [table]/[uid] must stay where it is. A preference's uid is pref:<key>. */
  fun holdsBack(table: String, uid: String): Boolean = table == "preferences" && uid.removePrefix("pref:") in PREFERENCE_KEYS

  /** never_keys of each table in a sync/schema.json, for checking [PREFERENCE_KEYS] against it. */
  fun inSchema(schema: JsonObject): Map<String, Set<String>> =
    (schema["tables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { t ->
      val name = (t["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
      val keys = (t["never_keys"] as? JsonObject)?.keys ?: return@mapNotNull null
      name to keys
    }.toMap()
}
