package io.github.dl4p1n.waypoint.budget

import kotlin.concurrent.Volatile
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The parts of the PC's bank profiles (src/Waypoint.Core/Budget/BankProfiles.cs) that the Budget page reads: the short
 * name a purchase's account is shown by, the checking wording that moves money to savings or the brokerage, the
 * brokerage's name, and readable merchant names. The PC sends its bank-profiles.json text through sync, and [parse]
 * reads it as the PC does, built-in values and all. Until a phone has been sent one, it uses [NONE]: no wording ties
 * checking rows to savings or the brokerage, which it calls "brokerage", and accounts show their own names, except
 * the built-in checking account, which reads "Checking" as it does on a PC with no profile file.
 *
 * [current] is the one in use, as the PC's BankProfiles.Current is. Nothing here is ever logged.
 */
class BankProfiles(
  /** The checking account's name, or null when there's no profile for it. */
  val checkingName: String?,
  val checkingShortName: String?,
  /** How a transfer between checking and savings reads in a checking export, ignoring case. */
  val savingsDescriptors: List<String>,
  /** The cards by account name, alert card first, each with the short name its purchases show, or null for the name. */
  val cards: List<Pair<String, String?>>,
  val brokerageName: String,
  /** How money moved to the brokerage appears in a checking export. Case matters, as the PC's SQL instr() has it. */
  val brokerageCheckingDescriptors: List<String>,
  /** Statement text (case ignored) to the name to show, tried before the built-in ones, in order. */
  val merchantNames: List<Pair<String, String>>,
  /**
   * What a bank file is read with on the phone (CsvImport and CheckingImport on the PC). Unlike the rest, a phone the
   * PC hasn't sent profiles to uses the PC's built-in ones here, as a PC with no profile file does.
   */
  val statements: StatementProfiles = StatementProfiles.BUILT_IN,
) {
  /** The short name a purchase's source is shown by, from the account it was imported to (ShortNameOf). */
  fun shortNameOf(account: String): String {
    if (checkingName != null && account.equals(checkingName, ignoreCase = true)) return checkingShortName ?: account
    return cards.firstOrNull { account.equals(it.first, ignoreCase = true) }?.second ?: account
  }

  /** Wording in a checking row that says money moved to savings or investing (TransferWording). */
  val transferWording: Regex by lazy {
    Regex((listOf("TRANSFER", "SAVINGS", "INVEST", "BROKERAGE", brokerageName) + brokerageCheckingDescriptors).joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
  }

  /** Words that make a scheduled bill a savings transfer or investing purchase (SavingWords). */
  val savingWords: Regex by lazy {
    Regex("\\b(sav(e|es|ing|ings)|transfer\\w*|invest\\w*|${Regex.escape(brokerageName)}|cushion|brokerage|roth|ira|etf|index fund)\\b", RegexOption.IGNORE_CASE)
  }

  companion object {
    const val FILE_NAME = "bank-profiles.json"

    /** The PC's built-in profiles, which a profile file's left-out values keep. Made-up banks. */
    internal const val CHECKING = "Northwind Bank checking"

    /**
     * A phone the PC hasn't sent its bank profiles to. A PC with no profile file sends none, and keeps a checking
     * export under its built-in checking name and shows it as "Checking", so the phone shows the same.
     */
    val NONE = BankProfiles(CHECKING, "Checking", emptyList(), emptyList(), "brokerage", emptyList(), emptyList())
    internal const val CARD = "Contoso Card"
    internal const val REWARDS_CARD = "Lucerne Card"
    private const val BROKERAGE = "Fabrikam"
    internal const val PAYMENT_APP = "Tailspin Pay"

    @Volatile private var loaded: BankProfiles = NONE

    // Common Kotlin has no ThreadLocal, so unlike the Android app's, profiles given to [use] are seen by every thread
    // while its block runs. Only tests and an import use it, and an import uses the profiles already adopted.
    @Volatile private var scoped: BankProfiles? = null

    /** The profiles in use: those the PC sent, or [NONE]. */
    val current: BankProfiles get() = scoped ?: loaded

    /** Uses these profiles from now on. */
    fun adopt(profiles: BankProfiles) {
      loaded = profiles
    }

    /** Uses [profiles] while [block] runs. For tests, and a bank file read with the profiles of that moment. */
    fun <T> use(profiles: BankProfiles, block: () -> T): T {
      val before = scoped
      scoped = profiles
      try {
        return block()
      } finally {
        scoped = before
      }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val lenient = Json {
      allowComments = true
      allowTrailingComma = true
    }

    /**
     * A bank-profiles.json text as the PC reads it: property names in any case, comments and trailing commas allowed,
     * and anything left out keeps its built-in value. Null when it can't be read, or the PC wouldn't take it.
     */
    fun parse(text: String): BankProfiles? = runCatching { from(lenient.parseToJsonElement(text) as? JsonObject ?: return null) }.getOrNull()

    private fun from(root: JsonObject): BankProfiles? {
      val checking = root.section("checking")
      val card = root.section("card")
      val rewards = root.section("rewardsCard")
      val brokerage = root.section("brokerage")
      val paymentApp = root.section("paymentApp")

      val checkingName = checking.text("name", CHECKING)
      val cardName = card.text("name", CARD)
      val rewardsName = rewards.text("name", REWARDS_CARD)
      val brokerageName = brokerage.text("name", BROKERAGE)
      val names = listOf(checkingName, cardName, rewardsName, brokerageName, paymentApp.text("name", PAYMENT_APP))
      if (names.any { it.isNullOrBlank() }) return null
      val accounts = listOf(checkingName!!, cardName!!, rewardsName!!)
      if (accounts.map { it.lowercase() }.distinct().size != accounts.size) return null

      val merchants = root.field("merchantNames")
      val merchantNames = when (merchants) {
        null -> emptyList()
        is JsonArray -> merchants.map { pair ->
          val parts = (pair as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
          if (parts == null || parts.size != 2 || parts.any { it.isNullOrBlank() }) return null
          parts[0]!! to parts[1]!!
        }
        else -> return null
      }

      val typeColumn = rewards.text("typeColumn", "Type")
      if (typeColumn.isNullOrBlank()) return null
      val builtIn = StatementProfiles.BUILT_IN
      val statements = StatementProfiles(
        checkingName = checkingName,
        checkingCsvHeaders = checking.list("csvHeaders", builtIn.checkingCsvHeaders),
        purchasePrefix = checking.text("purchasePrefix", builtIn.purchasePrefix) ?: return null,
        referenceSuffix = checking.text("referenceSuffix", builtIn.referenceSuffix) ?: return null,
        cards = listOf(
          CardStatementProfile(
            cardName,
            card.list("paymentDescriptors", builtIn.card.paymentDescriptors),
            card.list("creditDescriptors", builtIn.card.creditDescriptors),
            card.list("exportPaymentDescriptors", builtIn.card.exportPaymentDescriptors),
            card.list("csvDateHeaders", builtIn.card.csvDateHeaders),
          ),
          CardStatementProfile(
            rewardsName,
            rewards.list("paymentDescriptors", builtIn.rewardsCard.paymentDescriptors),
            rewards.list("creditDescriptors", builtIn.rewardsCard.creditDescriptors),
            rewards.list("exportPaymentDescriptors", builtIn.rewardsCard.exportPaymentDescriptors),
            rewards.list("csvDateHeaders", builtIn.rewardsCard.csvDateHeaders),
          ),
        ),
        rewardsTypeColumn = typeColumn,
        brokerageCheckingDescriptors = brokerage.list("checkingDescriptors", builtIn.brokerageCheckingDescriptors),
        paymentAppName = paymentApp.text("name", PAYMENT_APP)!!,
        paymentAppCheckingDescriptors = paymentApp.list("checkingDescriptors", builtIn.paymentAppCheckingDescriptors),
        paymentAppColumns = paymentAppColumns(paymentApp) ?: return null,
        paymentAppDoneStatuses = paymentApp.listOrNull("csvDoneStatuses", builtIn.paymentAppDoneStatuses) ?: return null,
      )

      return BankProfiles(
        checkingName = checkingName,
        checkingShortName = checking.text("shortName", "Checking"),
        savingsDescriptors = checking.list("savingsDescriptors", listOf("NORTHWIND SAVINGS")),
        cards = listOf(cardName to card.text("shortName", null), rewardsName to rewards.text("shortName", REWARDS_CARD)),
        brokerageName = brokerageName!!,
        brokerageCheckingDescriptors = brokerage.list("checkingDescriptors", listOf("FABRIKAM INV")),
        merchantNames = merchantNames,
        statements = statements,
      )
    }

    /**
     * The payment app's export columns, each left out keeping its built-in name. The PC won't take a file without
     * id, date, from and amount ("The payment app's csvColumns in bank-profiles.json need id, date, from and amount."),
     * so neither does this: null.
     */
    private fun paymentAppColumns(paymentApp: JsonObject?): PaymentAppColumns? {
      val builtIn = PaymentAppColumns()
      val section = paymentApp?.field("csvColumns")
      if (section is JsonNull) return null
      val columns = section as? JsonObject
      if (section != null && columns == null) return null
      val read = PaymentAppColumns(
        id = columns.text("id", builtIn.id) ?: "",
        date = columns.text("date", builtIn.date) ?: "",
        from = columns.text("from", builtIn.from) ?: "",
        note = columns.text("note", builtIn.note) ?: "",
        amount = columns.text("amount", builtIn.amount) ?: "",
        status = columns.text("status", builtIn.status) ?: "",
      )
      return read.takeIf { listOf(it.id, it.date, it.from, it.amount).none(String::isBlank) }
    }

    /** A list setting, or null when it's set to null, which the PC won't take. */
    private fun JsonObject?.listOrNull(name: String, builtIn: List<String>): List<String>? =
      if (this?.field(name) is JsonNull) null else list(name, builtIn)

    /** A property by name, case ignored. The last one wins, as System.Text.Json reads it. */
    private fun JsonObject.field(name: String): JsonElement? = entries.lastOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun JsonObject.section(name: String): JsonObject? = field(name) as? JsonObject

    /** A text setting: its built-in value when left out, null when it's null. */
    private fun JsonObject?.text(name: String, builtIn: String?): String? =
      when (val value = this?.field(name)) {
        null -> builtIn
        is JsonNull -> null
        is JsonPrimitive -> if (value.isString) value.content else throw IllegalArgumentException("$name isn't text")
        else -> throw IllegalArgumentException("$name isn't text")
      }

    private fun JsonObject?.list(name: String, builtIn: List<String>): List<String> =
      when (val value = this?.field(name)) {
        null -> builtIn
        is JsonNull -> emptyList()
        is JsonArray -> value.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw IllegalArgumentException("$name holds something that isn't text") }
        else -> throw IllegalArgumentException("$name isn't a list")
      }
  }
}
