package io.github.dl4p1n.waypoint.budget

import kotlin.math.abs
import kotlinx.datetime.LocalDate

/**
 * Which card a card file is for, as the PC's CardFile decides it (shared/budget/import-vectors.json). A file doesn't
 * say, and the bank profile's name for files of its shape may not be what the card is called here: bank sync names a
 * card after the bank when no name fits. Filed under the wrong name, every purchase bank sync also has would count
 * twice, so what's already kept has to settle it, or the person does, on the PC.
 */
object CardFile {
  private const val SAME_DAYS = 3

  private val fileKey = Regex("""\|[0-9]{4}-[0-9]{2}-[0-9]{2}\|""")

  /** A key made from a file's fields, whichever account the purchase is filed under. An alert email's or bank sync's isn't. */
  fun isFileKey(key: String): Boolean = fileKey.containsMatchIn(key)

  /** Whether two names for one purchase share a word, such as "Target" and "TARGET #12". */
  fun sameMerchant(one: String, other: String): Boolean =
    SearchWords.mentions(other, MerchantName.clean(one)) || SearchWords.mentions(one, MerchantName.clean(other))

  /** What to say when it isn't certain which card a file is for. The phone doesn't ask, so nothing of the file is kept. */
  fun unclear(cards: List<String>): StatementProblem =
    StatementProblem("That card file could be for ${cards.joinToString(", ")} or another card. Import it on Budget on the PC, which asks which card it's for.")

  /**
   * The card, or null when it isn't certain. [profileCard] is the bank profile's card for a file of this shape, [keys]
   * the key each of the file's [purchases] has or would have, [kept] every purchase with an import key, deleted ones
   * too, and [linked] the cards among them that bank sync reads.
   */
  fun of(profileCard: String, purchases: List<ImportedTransaction>, keys: List<String>, kept: List<ExpenseRow>, linked: List<String>): String? {
    if (linked.isEmpty()) return profileCard
    val filed = kept.filter { isFileKey(it.importKey!!) && it.importKey.startsWith("$profileCard|") }
    val filedUnder = filed.map { it.account!! }.distinct()
    val known = keys.toSet()
    val sameFile = filed.filter { it.importKey in known }
    val sameFileUnder = sameFile.map { it.account!! }.distinct()

    // Imported before, so it adds nothing, and it stays where it was filed.
    if (known.isNotEmpty() && sameFile.map { it.importKey }.distinct().size == known.size) return sameFileUnder.singleOrNull() ?: profileCard

    // The card whose bank sync purchases the file shows. Another card can have one or two alike, by chance.
    val synced = kept.filter { it.account in linked && !isFileKey(it.importKey!!) && !it.canceled }.groupBy { it.amountCents }
    val shown = purchases
      .flatMap { row -> synced[row.amountCents].orEmpty().filter { same(it, row.date, row.description) }.map { it.account!! }.distinct() }
      .groupingBy { it }.eachCount()
    if (shown.isNotEmpty()) {
      val most = shown.maxBy { it.value }
      return most.key.takeIf { most.value * 2 > shown.values.sum() && (it == profileCard || it in filedUnder) }
    }

    // Part of it was filed before.
    sameFileUnder.singleOrNull()?.takeIf { it != profileCard }?.let { return it }
    if (profileCard in linked) return profileCard
    if (filedUnder.all { it == profileCard }) {
      // The profile's card has purchases of its own, and none of them are on a linked card, so it's another card.
      val own = kept.filter { it.account == profileCard && !it.canceled }
      return profileCard.takeIf { own.isNotEmpty() && own.none { row -> synced[row.amountCents].orEmpty().any { same(it, day(row), row.title) } } }
    }
    return linked.singleOrNull()?.takeIf { filedUnder.singleOrNull() == it }
  }

  private fun day(row: ExpenseRow): LocalDate = LocalDate.parse(row.dueDate!!.take(10))

  private fun same(row: ExpenseRow, date: LocalDate, title: String): Boolean =
    abs(day(row).toEpochDay() - date.toEpochDay()) <= SAME_DAYS && sameMerchant(row.title, title)
}
