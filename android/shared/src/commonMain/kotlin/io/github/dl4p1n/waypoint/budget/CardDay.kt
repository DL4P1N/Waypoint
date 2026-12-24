package io.github.dl4p1n.waypoint.budget

/**
 * A card's closing or autopay day as Set a card limit takes it (the PC's CardDay): a day of the month, cleared
 * ([day] null), or [KEEP] for a field left empty.
 */
class CardDay private constructor(val day: Int?) {
  companion object {
    /** A field left empty: the card keeps the day it has. */
    val KEEP = CardDay(null)

    /** Said under the form's day fields. */
    const val FORM_NOTE = "Autopay is the day the card's balance comes out of checking. An empty field stays as it is, and 0 clears a day."

    private val number = Regex("^(\\d{1,2})(?:st|nd|rd|th)?$")

    /**
     * Reads a field. Empty is [KEEP]. "0", "none", "off" and "no" clear the day, and 1 to 31 set it, with or without
     * an ending such as 21st. Anything else isn't a day, and null is returned.
     */
    fun read(text: String?): CardDay? {
      val typed = text?.trim()?.lowercase() ?: ""
      if (typed.isEmpty()) return KEEP
      if (typed == "0" || typed == "none" || typed == "off" || typed == "no") return CardDay(null)
      val day = number.find(typed)?.groupValues?.get(1)?.toIntOrNull() ?: return null
      return if (day in 1..31) CardDay(day) else null
    }

    /** What Set a card limit says it changed: the limit, the closing day, and autopay, each only when given. */
    fun describe(card: String, limitCents: Long?, close: CardDay, autopay: CardDay): String {
      val said = mutableListOf<String>()
      if (limitCents != null) said += "$card limit is now ${BudgetText.money(limitCents)}"
      if (close !== KEEP) {
        val who = if (said.isEmpty()) card else "It"
        said += close.day?.let { "$who closes on the ${BudgetText.ordinal(it)}" } ?: "$who has no closing day now"
      }
      if (autopay !== KEEP) {
        val who = if (said.isEmpty()) "$card autopay" else "Autopay"
        said += autopay.day?.let { "$who is on the ${BudgetText.ordinal(it)}" } ?: "$who is off"
      }
      return said.joinToString(". ")
    }
  }
}
