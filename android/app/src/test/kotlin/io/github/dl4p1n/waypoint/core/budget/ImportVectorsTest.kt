package io.github.dl4p1n.waypoint.core.budget

import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Runs every case in shared/budget/import-vectors.json, the cases the PC's ImportStatement runs too
 * (tests/Waypoint.Core.Tests/Budget/ImportVectorsTests.cs), so a bank file imported on either device leaves the same
 * rows with the same import keys. Each case's rows are read as the phone keeps them, its made-up files are imported
 * one after another, and the writes are applied to those rows the way BudgetRepository stores them.
 */
class ImportVectorsTest {
  private val zone = ZoneId.of("America/Denver")

  @Test
  fun every_shared_import_case_leaves_the_expected_rows() {
    val root = Json.parseToJsonElement(shared("import-vectors.json").readText(Charsets.UTF_8)).jsonObject
    val cases = root.getValue("cases").jsonArray
    assertTrue("The shared file should hold at least 6 cases, has ${cases.size}", cases.size >= 6)

    val failures = mutableListOf<String>()
    for (case in cases.map { it.jsonObject }) {
      val name = case.getValue("name").jsonPrimitive.content
      val profiles = (case["profiles"] as? JsonPrimitive)?.contentOrNull?.let { BankProfiles.parse(it) ?: error("$name: its profiles can't be read") }
        ?: BankProfiles.NONE
      val expected = case.getValue("expected").jsonObject
      val actual = BankProfiles.use(profiles) { run(case) }
      for ((key, value) in actual) if (expected[key] != value) failures += "$name.$key:\n  expected ${expected[key]}\n  actual   $value"
      val missing = expected.keys - actual.keys
      if (missing.isNotEmpty()) failures += "$name: not checked here: $missing"
    }
    if (failures.isNotEmpty()) fail("${failures.size} differences:\n" + failures.joinToString("\n"))
  }

  private fun run(case: JsonObject): JsonObject {
    val data = BudgetVectorsTest().data(case.getValue("tables").jsonObject)
    val today = LocalDate.parse(case.getValue("today").jsonPrimitive.content)
    var uids = 0
    val engine = StatementImport(data, today, today.atTime(12, 0), zone) { "new-${++uids}" }
    val results = mutableListOf<ImportResult>()
    val problems = mutableListOf<String>()
    for (file in case.getValue("files").jsonArray) {
      try {
        results += engine.importStatement(StatementText.decode(shared("import/${file.jsonPrimitive.content}").readBytes()))
      } catch (problem: StatementProblem) {
        problems += problem.message!!
      }
    }
    return describe(apply(data, engine.writes), ImportReply.describe(results, problems))
  }

  /** The rows after the writes, stored as BudgetRepository stores them. */
  private fun apply(data: BudgetData, writes: List<BudgetWrite>): BudgetData {
    val expenses = data.expenses.toMutableList()
    val matches = data.importMatches.toMutableList()
    val checking = data.checkingActivity.toMutableList()
    val payments = data.cardPayments.toMutableList()
    val deposits = data.payDeposits.toMutableList()
    val waits = data.waitList.toMutableList()
    val repayments = data.repayments.toMutableList()
    for (write in writes) {
      when (write) {
        is BudgetWrite.ImportExpense -> expenses += write.row.copy(id = (expenses.maxOfOrNull { it.id } ?: 0) + 1)
        is BudgetWrite.AddImportMatch -> if (matches.none { it.importKey == write.row.importKey }) matches += write.row
        is BudgetWrite.AddCheckingActivity -> if (checking.none { it.importKey == write.row.importKey }) checking += write.row
        is BudgetWrite.DeleteCheckingActivity -> checking.removeAll { it.importKey == write.importKey }
        is BudgetWrite.AddCardPayment -> if (payments.none { it.importKey == write.row.importKey }) payments += write.row
        is BudgetWrite.RecordDeposit -> {
          deposits.removeAll { it.label == write.row.label && it.dueOn == write.row.dueOn }
          deposits += write.row
        }
        is BudgetWrite.AddRepayment -> if (repayments.none { it.importKey == write.row.importKey }) repayments += write.row
        is BudgetWrite.SetRepaymentAlsoKey -> repayments.replaceAll { if (it.importKey == write.repaymentKey) it.copy(alsoKey = write.alsoKey) else it }
        is BudgetWrite.SetWaitDecision -> waits.replaceAll { if (it.id == write.id) it.copy(decision = write.decision) else it }
        else -> fail("An import doesn't write $write")
      }
    }
    return data.copy(expenses = expenses, importMatches = matches, checkingActivity = checking, cardPayments = payments, payDeposits = deposits, waitList = waits, repayments = repayments)
  }

  private fun describe(data: BudgetData, reply: String): JsonObject {
    val byUid = data.expenses.associateBy { it.uid }
    return JsonObject(
      mapOf(
        "reply" to JsonPrimitive(reply),
        "purchases" to rows(data.expenses.filter { it.importKey != null }.sortedBy { it.id }.map { listOf(it.dueDate, it.title, it.amountCents, it.category, it.account, it.importKey) }),
        "matches" to rows(
          data.importMatches.sortedBy { it.importKey }.map { match ->
            val item = byUid.getValue(match.itemUid)
            listOf(match.importKey, item.importKey ?: "item-${item.id}", match.typed)
          }
        ),
        "checking" to rows(data.checkingActivity.sortedBy { it.importKey }.map { listOf(it.importKey, it.postedOn, it.description, it.cents) }),
        "card_payments" to rows(data.cardPayments.sortedBy { it.importKey }.map { listOf(it.importKey, it.account, it.paidOn, it.cents) }),
        "pay_deposits" to rows(data.payDeposits.sortedWith(compareBy({ it.label }, { it.dueOn })).map { listOf(it.label, it.dueOn, it.receivedOn, it.cents, it.typedKey) }),
        "wait_list" to rows(data.waitList.sortedBy { it.id }.map { listOf(it.description, it.decision) }),
        "questions" to rows(data.repayments.sortedBy { it.importKey }.map { listOf(it.importKey, it.payer, it.cents, it.note, it.receivedOn, it.status, it.sameMoney, it.alsoKey) }),
      )
    )
  }

  private fun rows(rows: List<List<Any?>>): JsonArray = JsonArray(rows.map { row -> JsonArray(row.map(::element)) })

  private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    else -> error("Unexpected $value")
  }

  private fun shared(name: String): File {
    var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (dir != null) {
      val candidate = File(dir, "shared/budget/$name")
      if (candidate.isFile) return candidate
      dir = dir.parentFile
    }
    throw AssertionError("Couldn't find shared/budget/$name above ${System.getProperty("user.dir")}")
  }
}
