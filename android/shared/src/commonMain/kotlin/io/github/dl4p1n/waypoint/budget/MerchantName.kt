package io.github.dl4p1n.waypoint.budget

/**
 * Turns a card statement's merchant text into a readable name, so one store groups as one. Ported from the PC's
 * MerchantName: the bank profiles' merchant names come first (once the PC has sent them), then the built-in chains,
 * then the clean-up rules.
 */
object MerchantName {
  /** Big national chains whose statement text varies by store. */
  private val known = listOf(
    "DOMINO'S" to "Domino's", "DOMINOS" to "Domino's", "TACO BELL" to "Taco Bell", "BURGER KING" to "Burger King",
    "POPEYES" to "Popeyes", "FIVE GUYS" to "Five Guys", "SHAKE SHACK" to "Shake Shack", "DUNKIN" to "Dunkin'",
    "JIMMY JOHN" to "Jimmy John's", "JERSEY MIKE" to "Jersey Mike's", "ARBY'S" to "Arby's", "POSTMATES" to "Postmates",
    "INSTACART" to "Instacart", "KROGER" to "Kroger", "SAFEWAY" to "Safeway", "PUBLIX" to "Publix",
    "WHOLEFDS" to "Whole Foods", "WHOLE FOODS" to "Whole Foods", "H-E-B" to "H-E-B", "MEIJER" to "Meijer", "WEGMANS" to "Wegmans",
  )

  private val columnGap = Regex("\\s{2,}")
  private val tail = Regex("\\s*(?:#\\s?\\d.*|\\d{3}-\\d{3}-\\d{4}.*|\\s\\d{5,}.*|\\s[A-Z][A-Za-z]+\\s[A-Z]{2}$|\\s[A-Z]{2}$)")
  private val prefix = Regex("^(?:TST\\*|SQ\\s?\\*|PRC\\*|PAYPAL\\s?\\*|PP\\*|SP\\s)\\s*")

  fun clean(raw: String): String {
    for ((match, name) in BankProfiles.current.merchantNames) if (raw.contains(match, ignoreCase = true)) return name
    for ((match, name) in known) if (raw.contains(match, ignoreCase = true)) return name

    val text = prefix.replace(tail.replace(columnGap.split(raw.trim())[0], ""), "").trim()
    if (text.isEmpty()) return raw.trim()
    return if (text.any { it.category == CharCategory.LOWERCASE_LETTER }) text else BudgetText.titleCase(BudgetText.fold(text))
  }

  /**
   * Whether a merchant rule covers a purchase's name, both in lower case ([BudgetText.fold]): the name holds the
   * rule's text where a word starts. So "art" covers "art supply co" and "arts and crafts" but not "walmart" or
   * "instacart", which only happen to have those letters inside them, and "trader joe" still covers "trader joes". An
   * empty rule covers nothing. The PC's MerchantName.RuleCovers is the same.
   */
  fun ruleCovers(lowerTitle: String, rule: String): Boolean {
    if (rule.isEmpty()) return false
    var at = lowerTitle.indexOf(rule)
    while (at >= 0) {
      if (at == 0 || !lowerTitle[at - 1].isLetter() || !rule[0].isLetter()) return true
      at = lowerTitle.indexOf(rule, at + 1)
    }
    return false
  }
}

/** The PC's SearchIndex.Words and Mentions: plain local word matching. */
object SearchWords {
  private const val MIN_WORD_LENGTH = 3
  private val ignored = setOf(
    "the", "and", "for", "that", "this", "with", "was", "are", "did", "what", "when", "where", "which", "who", "how",
    "about", "from", "have", "had", "has", "need", "needed", "write", "wrote", "find", "show", "look", "undo",
    "again", "back", "reopen", "not", "you", "your", "his", "her", "their", "can", "could", "should", "would", "want", "all",
  )
  private val trimmed = charArrayOf('.', ',', '!', '?', ':', ';', '"', '\'', '(', ')')

  /** The words worth matching on. A plural matches its singular, since matching is by substring. */
  fun words(text: String?): List<String> = BudgetText.distinctIgnoringCase(
    (text ?: "").split(Regex("\\s+")).filter { it.isNotEmpty() }
      .map { it.trim(*trimmed) }
      .filter { word -> word.length >= MIN_WORD_LENGTH && ignored.none { it.equals(word, ignoreCase = true) } }
      .map { if (it.length > MIN_WORD_LENGTH && it.endsWith('s')) it.dropLast(1) else it },
  )

  /** Whether any word of [note] appears in [text]. */
  fun mentions(text: String, note: String): Boolean = words(note).any { text.contains(it, ignoreCase = true) }
}
