package io.github.dl4p1n.waypoint.sync.engine

import kotlinx.datetime.LocalTime

/** Every line the phone's Sync screens say, from docs/design/sync-design.md 6.4. Plain and kind, no em dashes. */
object SyncWords {
  const val SECTION = "Sync with your PC"
  const val OFF = "Sync is off. Everything stays on this phone."
  const val PAIR = "Pair with your PC"
  const val BEFORE_SCAN = "On your PC, open Waypoint, go to Settings, then Sync, and choose Pair a phone. Then scan the code it shows."
  const val SCAN = "Scan the code"
  const val TYPE_INSTEAD = "Type the code instead"
  const val TYPE_NOTE = "On your PC, under the code, choose Show the code as text. Then type it here."
  const val CODE_LABEL = "Code from your PC"
  const val CODE_HINT = "XXXX-XXXX-XXXX-XXXX"
  const val CODE_MALFORMED = "That code isn't quite right. It's 16 letters and numbers, as your PC shows it."
  const val NO_SCANNER = "This phone can't scan codes. Type the code instead."
  const val LOOKING = "Looking for your PC..."
  const val CANCEL = "Cancel"
  const val PAIR_BUTTON = "Pair"
  const val NEXT = "Next"
  const val CLOSE = "Close"
  const val TRY_AGAIN = "Try again"
  const val YOUR_PC = "your PC"

  fun confirm(pc: String) =
    "Pair with $pc? Your phone and this PC will keep the same To do list, reminders and History. They talk only to each other, over your Wi-Fi, encrypted. Nothing goes to an account or anyone else's server."

  fun pairing(pc: String) = "Pairing with $pc..."

  fun paired(pc: String) = "Paired with $pc. Your lists are being put together. The first time can take a minute."

  /**
   * Asked once after pairing, when a setting is set differently on this phone and on the PC
   * (docs/design/sync-design.md 2.3). The same words on Android and the iPhone.
   */
  fun settingsQuestion(pc: String) =
    "Which settings do you want to keep? Some are different on this phone and on $pc. Everything else, such as your To do list, notes and lists, is kept from both."

  const val KEEP_PC_SETTINGS = "Your PC's settings"
  const val KEEP_PHONE_SETTINGS = "This phone's settings"

  const val UNREACHABLE = "Couldn't reach your PC. Make sure Waypoint is open on it and both are on the same Wi-Fi, then try again."
  const val EXPIRED = "That code has run out. Show a new one on your PC and scan it again."
  const val USED = "That code was already used. Show a new one on your PC."
  const val WRONG_PC = "This isn't the PC that made the code, so nothing was sent."
  const val REMOVED = "This phone was removed on your PC. Pair it again to sync."
  const val UPDATE_PC = "Update Waypoint on your PC so they can sync again."
  const val UPDATE_PHONE = "Update Waypoint on this phone so they can sync again."
  const val NOT_A_CODE = "That isn't a Waypoint pairing code. On your PC, choose Pair a phone and scan the code it shows."
  const val RESTORED = "This phone was restored from a backup, so pair it with your PC again."
  const val LOCAL_NETWORK_OFF = "Waypoint can't reach your PC. Turn on Local Network for Waypoint in iPhone Settings, then try again."
  const val NOT_NEAR = "Not near your PC. Changes wait here and sync when you're back on its Wi-Fi."

  fun synced(pc: String, at: LocalTime) = "Synced with $pc at ${time(at)}."

  fun clocksApart(pc: String, minutes: Long) =
    "This phone's clock and $pc's are $minutes ${if (minutes == 1L) "minute" else "minutes"} apart. Sync still works, but which change is newest may come out wrong until they agree. Turn on Set time automatically on both."

  fun clocksRefused(pc: String) = "This phone's clock and $pc's are more than a day apart, so they won't sync until the clocks are right."

  /** After a clock that was more than a day ahead was put right (docs/design/sync-design.md 2.8). */
  const val CLOCK_FIXED = "This phone's clock was more than a day ahead. Changes made while it was wrong now count as made just now, so your PC takes them."

  fun stop(pc: String) = "Stop syncing with $pc"

  const val STOP_TITLE = "Stop syncing?"
  const val STOP_QUESTION = "Stop syncing? Everything stays on this phone and on your PC. They just stop sharing changes. You can pair again any time."
  const val STOP_CONFIRM = "Stop syncing"

  /** 3:15 PM, as the PC writes times. */
  fun time(at: LocalTime): String {
    val hour = (at.hour % 12).let { if (it == 0) 12 else it }
    return "$hour:${at.minute.toString().padStart(2, '0')} ${if (at.hour < 12) "AM" else "PM"}"
  }
}

/** What went wrong, as the words to show. */
object SyncProblems {
  /** A removed phone forgets its key, so it can't keep trying (docs/design/sync-design.md 2.3). */
  fun forgetsKey(reason: String): Boolean = reason == "removed"

  /** Not a refusal: the phone's clock had been ahead, and its changes were stamped again (docs/design/sync-design.md 2.8). */
  const val CLOCK_FIXED = "clock_fixed"

  /** The words for a listener's refusal, or for why pairing stopped. [theirProtocol] is the listener's, for update. */
  fun words(reason: String, pc: String, theirProtocol: Int? = null): String =
    when (reason) {
      "expired" -> SyncWords.EXPIRED
      "used" -> SyncWords.USED
      "proof", "wrong_pc" -> SyncWords.WRONG_PC
      "removed", "unknown" -> SyncWords.REMOVED
      "clocks" -> SyncWords.clocksRefused(pc)
      "update" -> if (theirProtocol != null && theirProtocol > SyncMessages.PROTOCOL) SyncWords.UPDATE_PHONE else SyncWords.UPDATE_PC
      "update_phone" -> SyncWords.UPDATE_PHONE
      "malformed" -> SyncWords.NOT_A_CODE
      "restored" -> SyncWords.RESTORED
      "not_near" -> SyncWords.NOT_NEAR
      // Only the iPhone says this (Local Network permission); Android never finds itself refused that way.
      "local_network" -> SyncWords.LOCAL_NETWORK_OFF
      CLOCK_FIXED -> SyncWords.CLOCK_FIXED
      else -> SyncWords.UNREACHABLE
    }
}
