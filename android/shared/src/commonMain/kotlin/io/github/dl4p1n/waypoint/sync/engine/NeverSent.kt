package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Preferences that stay on the device they're made on, sync/schema.json's never_keys: bank sync's setup (teller_setup),
 * a pay proposal waiting for a yes, and the PC's mark of the bank file it copied. The phone's preferences table only
 * ever holds the synced keys, so none of these should be there; this keeps them out of a backup file even so. Sync
 * itself goes by the keys that do sync (SyncSchema.syncs). EngineSyncVectorTest checks this list against the schema file.
 */
object NeverSent {
  val PREFERENCE_KEYS: Set<String> = setOf("teller_setup", "pay_proposal", "bank_profiles_copied")

  /** never_keys of each table in a sync/schema.json, for checking [PREFERENCE_KEYS] against it. */
  fun inSchema(schema: JsonObject): Map<String, Set<String>> =
    (schema["tables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { t ->
      val name = (t["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
      val keys = (t["never_keys"] as? JsonObject)?.keys ?: return@mapNotNull null
      name to keys
    }.toMap()
}
