package io.github.dl4p1n.waypoint.budget

/** A card as its exports and checking's rows describe it (the PC's CardProfile). */
data class CardStatementProfile(
  val name: String,
  /** How a payment to this card starts in a checking export. */
  val paymentDescriptors: List<String>,
  /** How the card's rewards credits read in its export. Like payments, they lower the balance but aren't refunds. */
  val creditDescriptors: List<String>,
  /** How paying the card reads in its own export, besides PAYMENT, AUTOPAY and STATEMENT CREDIT. */
  val exportPaymentDescriptors: List<String>,
  /** The purchase date column's names in the card's export, besides "Transaction Date" and "Date". */
  val csvDateHeaders: List<String>,
)

/**
 * The parts of the PC's bank profiles (src/Waypoint.Core/Budget/BankProfiles.cs) a bank file is read with: the
 * checking profile's export wording, the two cards, and the brokerage's and payment app's checking wording.
 * [BUILT_IN] is the PC's own, with made-up banks, used until the PC sends its file. The two wording settings are the
 * PC's regular expressions, compiled here when first used.
 */
data class StatementProfiles(
  val checkingName: String,
  /** Column names that are all in the first line of a checking export. */
  val checkingCsvHeaders: List<String>,
  /** The wording a card purchase starts with in a checking export, as a regular expression, case ignored. */
  val purchasePrefix: String,
  /** The reference number at the end of a checking purchase, as a regular expression, case kept. */
  val referenceSuffix: String,
  /** The alert card, then the rewards card. */
  val cards: List<CardStatementProfile>,
  /** The rewards card's DEBIT or CREDIT column, which marks its exports. */
  val rewardsTypeColumn: String,
  val brokerageCheckingDescriptors: List<String>,
  val paymentAppName: String,
  val paymentAppCheckingDescriptors: List<String>,
  /** The columns of the payment app's own export, by what they hold. A file with all of them is the app's. */
  val paymentAppColumns: PaymentAppColumns = PaymentAppColumns(),
  /** What the export's status column says for money that really arrived (case ignored). Empty counts every row. */
  val paymentAppDoneStatuses: List<String> = listOf("Complete"),
) {
  val card: CardStatementProfile get() = cards[0]
  val rewardsCard: CardStatementProfile get() = cards[1]

  /** The purchase wording, or null when the PC's pattern can't be used here. Its classes, such as \s and \d, take any Unicode space or digit, as .NET's do. */
  val purchasePrefixPattern: Regex? by lazy { unicodeClasses(purchasePrefix, setOf(RegexOption.IGNORE_CASE)) }

  /** The reference number wording, or null when the PC's pattern can't be used here. */
  val referenceSuffixPattern: Regex? by lazy { unicodeClasses(referenceSuffix, emptySet()) }

  /** The card a checking row pays, from how its description starts, or null (CardPaidBy with atStart). */
  fun cardPaidBy(description: String): CardStatementProfile? =
    cards.firstOrNull { card -> card.paymentDescriptors.any { description.startsWith(it, ignoreCase = true) } }

  /** Whether a checking row is the payment app's, anywhere in its description. */
  fun paymentAppMentions(description: String): Boolean = paymentAppCheckingDescriptors.any { description.contains(it, ignoreCase = true) }

  /** Whether a checking row starts as the payment app's. */
  fun paymentAppStarts(description: String): Boolean = paymentAppCheckingDescriptors.any { description.startsWith(it, ignoreCase = true) }

  /** A payment sent through the payment app, which counts as spending (CheckingImport.IsPaymentAppPayment). */
  fun isPaymentAppPayment(description: String): Boolean = paymentAppStarts(description) && description.contains("PAYMENT", ignoreCase = true)

  /** Money that came into checking from the payment app. It's asked about, never assumed to be a repayment. */
  fun isPaymentAppMoney(description: String, cents: Long): Boolean = cents > 0 && paymentAppStarts(description)

  /** Whether a checking row is money moved to the brokerage. */
  fun isBrokerageDeposit(description: String): Boolean = brokerageCheckingDescriptors.any { description.contains(it, ignoreCase = true) }

  companion object {
    /**
     * The PC's pattern with \s and \d taking any Unicode space or digit ((?U), as on the JVM). A regex engine without
     * that flag (the iPhone's) reads it as written, which differs only for a space or digit outside ASCII.
     */
    private fun unicodeClasses(pattern: String, options: Set<RegexOption>): Regex? =
      runCatching { Regex("(?U)" + pattern, options) }.getOrNull() ?: runCatching { Regex(pattern, options) }.getOrNull()

    val BUILT_IN = StatementProfiles(
      checkingName = BankProfiles.CHECKING,
      checkingCsvHeaders = listOf("Details", "Balance"),
      purchasePrefix = """^(?:CARD )?PURCHASE(?: RETURN)?(?:\s+\d{2}/\d{2})?\s*""",
      referenceSuffix = """\s+REF\s?\d{6,}.*$""",
      cards = listOf(
        CardStatementProfile(BankProfiles.CARD, listOf("CONTOSO CARD"), listOf("REWARD CREDIT"), emptyList(), listOf("Purchase Date")),
        CardStatementProfile(BankProfiles.REWARDS_CARD, listOf("LUCERNE CARD"), emptyList(), emptyList(), emptyList()),
      ),
      rewardsTypeColumn = "Type",
      brokerageCheckingDescriptors = listOf("FABRIKAM INV"),
      paymentAppName = BankProfiles.PAYMENT_APP,
      paymentAppCheckingDescriptors = listOf("TAILSPIN PAY"),
    )
  }
}
