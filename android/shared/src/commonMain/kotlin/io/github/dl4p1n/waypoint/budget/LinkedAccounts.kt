package io.github.dl4p1n.waypoint.budget

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * The budget accounts the PC's bank sync counts, from the synced bank_linked_accounts preference the PC writes (its
 * LinkedAccounts): a JSON list of their names and nothing else. The phone only reads it.
 */
object LinkedAccounts {
  const val PREFERENCE_KEY = "bank_linked_accounts"

  /** The names sent, or none when the list is missing, as from a PC on an older version, or can't be read. */
  fun parse(json: String?): List<String> {
    if (json.isNullOrBlank()) return emptyList()
    val names = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonArray ?: return emptyList()
    return names.mapNotNull { name -> (name as? JsonPrimitive)?.takeIf { it.isString }?.content }
  }

  /** Why one of them can't be taken off the budget, in the PC's words (LinkedAccounts.CantRemove). */
  fun cantRemove(name: String): String =
    "$name is linked through bank sync, so the next sync would add it again. " +
      "On the PC, under Settings, Budget, Change makes that bank account count as another one, and Remove takes the bank off."
}
