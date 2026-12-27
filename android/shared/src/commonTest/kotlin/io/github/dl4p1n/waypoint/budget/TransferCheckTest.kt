package io.github.dl4p1n.waypoint.budget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/**
 * Ports the pure TransferCheck cases of the PC's TransferCheckTests.cs. The phone has no bank profiles, so where the
 * PC's test profile names Fabrikam, these say "brokerage".
 */
class TransferCheckTest {
  // A Friday. Looking back 35 days reaches Oct 16, so only the Nov 3 and Nov 10 dates are checked.
  private val today = LocalDate(2026, 11, 20)
  private val addedLongAgo = LocalDate(2026, 9, 1)
  private val transfer = ScheduledItem("Fabrikam transfer", -10000, listOf(3), id = 1)
  private val investing = ScheduledItem("Invest in index fund", -5000, listOf(10), id = 2)
  private val phone = ScheduledItem("Phone bill", -4500, listOf(12), id = 3)

  private fun added(day: LocalDate): Map<Long, LocalDate> = mapOf(1L to day, 2L to day, 3L to day)

  private fun checkingSighting(day: Int, cents: Long, description: String) = TransferSighting(LocalDate(2026, 11, day), cents, description, false)

  private fun check(now: LocalDate, sightings: List<TransferSighting>, through: LocalDate?, addedOn: LocalDate = addedLongAgo): List<TransferStatus> =
    TransferCheck.check(now, listOf(transfer, investing, phone), added(addedOn), sightings, through)

  @Test
  fun a_transfer_in_the_checking_export_is_confirmed_and_one_the_export_covers_without_it_is_missed() {
    val statuses = check(today, listOf(checkingSighting(4, 10000, "FABRIKAM INV TRANSFER")), LocalDate(2026, 11, 18))

    assertEquals(
      listOf(
        listOf("Fabrikam transfer", LocalDate(2026, 11, 3), TransferState.Confirmed, "Seen in the checking export Nov 4"),
        listOf("Invest in index fund", LocalDate(2026, 11, 10), TransferState.Missed, "Not in the checking export through Nov 18"),
      ),
      statuses.map { listOf(it.label, it.due, it.state, it.note) },
    )
    assertFalse(statuses[0].investing)
    assertTrue(statuses[1].investing)
  }

  @Test
  fun a_brokerage_deposit_email_confirms_a_transfer() {
    val statuses = check(today, listOf(TransferSighting(LocalDate(2026, 11, 11), 5000, "Fabrikam deposit", true)), null)

    val status = statuses.single { it.label == investing.label }
    assertEquals(TransferState.Confirmed, status.state)
    assertEquals("Seen in an older brokerage deposit email Nov 11", status.note)
  }

  @Test
  fun without_any_source_it_says_it_cant_tell_instead_of_calling_it_missed() {
    val statuses = check(today, emptyList(), null)

    assertTrue(statuses.all { it.state == TransferState.NotSeenYet })
    assertTrue(statuses.all { it.note.contains("can't tell") })

    val section = TransferCheck.section(statuses, null, false)
    assertTrue(section.rows[section.rows.size - 2].label.contains("Nothing to check these against yet"))
    assertTrue(section.rows[section.rows.size - 2].label.contains("Import a checking CSV or link checking with bank sync"))
    assertTrue(section.rows.last().label.contains("Purchases inside your brokerage aren't read"))
  }

  @Test
  fun an_export_that_stops_before_the_grace_period_ends_cant_show_a_miss() {
    val statuses = check(today, emptyList(), LocalDate(2026, 11, 12))

    val status = statuses.single { it.label == investing.label }
    assertEquals(TransferState.NotSeenYet, status.state)
    assertEquals("Checking exports only go through Nov 12, so I can't tell yet", status.note)
    assertEquals(TransferState.Missed, statuses.single { it.label == transfer.label }.state)
  }

  @Test
  fun a_recent_transfer_gets_a_few_days_before_it_can_be_missed() {
    val statuses = check(LocalDate(2026, 11, 13), emptyList(), LocalDate(2026, 11, 13))

    val status = statuses.last { it.label == investing.label }
    assertEquals(LocalDate(2026, 11, 10), status.due)
    assertEquals(TransferState.NotSeenYet, status.state)
    assertEquals("Transfers can take a few business days", status.note)
  }

  @Test
  fun a_bill_of_the_same_amount_isnt_taken_for_a_transfer() {
    val statuses = check(today, listOf(checkingSighting(3, 10000, "RENT PAYMENT ACME APTS")), LocalDate(2026, 11, 18))

    assertEquals(TransferState.Missed, statuses.single { it.label == transfer.label }.state)
    assertTrue(statuses.none { it.label == phone.label })
  }

  @Test
  fun a_word_from_the_transfers_name_or_a_close_amount_still_matches_and_each_row_counts_once() {
    val twice = ScheduledItem("Cushion top up", -2000, listOf(3, 4), id = 4)

    val statuses = TransferCheck.check(today, listOf(twice), emptyMap(), listOf(checkingSighting(4, 2050, "ONLINE CUSHION TOP UP")), LocalDate(2026, 11, 18))

    assertEquals(listOf(TransferState.Confirmed, TransferState.Missed), statuses.map { it.state })
  }

  @Test
  fun dates_before_a_transfer_was_added_arent_checked() {
    val statuses = check(today, emptyList(), LocalDate(2026, 11, 18), addedOn = LocalDate(2026, 11, 5))

    assertEquals(listOf(investing.label), statuses.map { it.label })
  }

  @Test
  fun a_bill_added_today_starts_from_today() {
    val statuses = TransferCheck.check(today, listOf(ScheduledItem("Savings transfer", -2500, listOf(3), id = 5)), mapOf(5L to today), emptyList(), null)

    assertTrue(statuses.isEmpty())
    assertTrue(TransferCheck.section(statuses, null, false).rows.isEmpty())
  }

  @Test
  fun a_bill_on_a_card_is_not_a_transfer() {
    val onCard = ScheduledItem("Savings transfer", -2500, listOf(3), id = 6, account = "Contoso Card")

    assertTrue(TransferCheck.check(today, listOf(onCard), emptyMap(), emptyList(), null).isEmpty())
  }

  @Test
  fun the_section_says_what_it_was_checked_against() {
    val statuses = check(today, listOf(checkingSighting(4, 10000, "FABRIKAM INV TRANSFER")), LocalDate(2026, 11, 17))

    // Newest first, so the Nov 10 investing purchase leads and the Nov 3 transfer follows.
    val rows = TransferCheck.section(statuses, LocalDate(2026, 11, 17), false).rows
    assertEquals("Fabrikam transfer, Nov 3: Confirmed. Seen in the checking export Nov 4." to "$100.00", rows[1].label to rows[1].value)
    assertEquals("Checked against checking exports through Nov 17.", rows[rows.size - 2].label)

    assertEquals("Checked against older brokerage deposit emails.", TransferCheck.section(statuses, null, true).rows[statuses.size].label)
    assertEquals(
      "Checked against checking exports through Nov 17 and older brokerage deposit emails.",
      TransferCheck.section(statuses, LocalDate(2026, 11, 17), true).rows[statuses.size].label,
    )
  }

  private fun synced(day: Int, cents: Long, description: String, id: String = "txn_t1") =
    TransferSighting(LocalDate(2026, 11, day), cents, description, false, id)

  @Test
  fun a_transfer_bank_sync_saw_leave_checking_is_confirmed_by_the_same_rules_as_an_export() {
    val statuses = check(today, listOf(synced(4, 10000, "ONLINE TRANSFER TO FABRIKAM"), synced(11, 5000, "RENT PAYMENT ACME APTS", "txn_t2")), null)

    val status = statuses.single { it.label == transfer.label }
    assertEquals(TransferState.Confirmed to "Seen in bank sync Nov 4", status.state to status.note)
    assertEquals("txn_t1", status.seen?.bankSyncId)
    assertEquals(TransferState.NotSeenYet, statuses.single { it.label == investing.label }.state)
  }

  @Test
  fun the_same_transfer_in_a_checking_export_and_bank_sync_counts_once() {
    val twice = ScheduledItem("Cushion top up", -2000, listOf(3, 4), id = 4)

    val statuses = TransferCheck.check(
      today, listOf(twice), emptyMap(),
      listOf(checkingSighting(4, 2000, "ONLINE CUSHION TOP UP"), synced(5, 2000, "ONLINE CUSHION TOP UP")),
      LocalDate(2026, 11, 18),
    )

    assertEquals(listOf(TransferState.Confirmed, TransferState.Missed), statuses.map { it.state })
    assertEquals("Seen in the checking export Nov 4", statuses[0].note)
  }

  @Test
  fun bank_sync_and_an_export_join_only_for_the_same_cents_a_couple_of_days_apart_each_row_once() {
    val joined = TransferCheck.join(listOf(
      checkingSighting(4, 2000, "ONLINE CUSHION TOP UP"),
      synced(6, 2000, "ONLINE CUSHION TOP UP", "txn_a"),
      synced(6, 2000, "ONLINE CUSHION TOP UP", "txn_b"),
      synced(4, 2001, "ONLINE CUSHION TOP UP", "txn_c"),
      synced(12, 2000, "ONLINE CUSHION TOP UP", "txn_d"),
      TransferSighting(LocalDate(2026, 11, 5), 2000, "Fabrikam deposit", true),
    ))

    assertEquals(listOf(null, "txn_b", "txn_c", "txn_d", null), joined.map { it.bankSyncId })
  }

  @Test
  fun the_section_names_bank_sync_as_a_source() {
    val statuses = check(today, emptyList(), null)

    assertEquals("Checked against bank sync through Nov 20.", TransferCheck.section(statuses, null, false, today).rows[statuses.size].label)
    assertEquals(
      "Checked against checking exports through Nov 18, bank sync through Nov 20 and older brokerage deposit emails.",
      TransferCheck.section(statuses, LocalDate(2026, 11, 18), true, today).rows[statuses.size].label,
    )
  }

  @Test
  fun the_pcs_bank_sync_rows_are_read_from_their_synced_preference() {
    val json = """{"through":"2026-11-20","rows":[{"id":"txn_t1","on":"2026-11-18","cents":10000,"description":"ONLINE TRANSFER TO FABRIKAM","told":true},{"id":"","on":"2026-11-18","cents":1}]}"""

    val kept = BankTransfers.parse(json)

    assertEquals(LocalDate(2026, 11, 20), kept.through)
    assertEquals(listOf(TransferSighting(LocalDate(2026, 11, 18), 10000, "ONLINE TRANSFER TO FABRIKAM", false, "txn_t1")), kept.sightings)
    assertEquals(BankTransfers.NONE, BankTransfers.parse("not json"))
    assertEquals(BankTransfers.NONE, BankTransfers.parse(null))
  }

  private fun toCushion(day: Int, cents: Long, id: String) = TransferSighting(LocalDate(2026, 11, day), cents, "FABRIKAM INV TRANSFER", false, id)

  private fun email(day: Int, cents: Long) = TransferSighting(LocalDate(2026, 11, day), cents, "Fabrikam deposit", true)

  @Test
  fun money_bank_sync_saw_go_to_the_cushion_counts_after_the_balance_day_like_an_export_row() {
    val after = LocalDate(2026, 11, 4)

    assertEquals(12000L, TransferCheck.cushionMoved(after, listOf(toCushion(5, 12000, "txn_a"))))
    assertEquals(12000L, TransferCheck.cushionMoved(after, listOf(checkingSighting(5, 12000, "FABRIKAM INV TRANSFER"))))
    assertEquals(0L, TransferCheck.cushionMoved(after, listOf(toCushion(4, 12000, "txn_a"))))
    assertEquals(24000L, TransferCheck.cushionMoved(after, listOf(toCushion(5, 12000, "txn_a"), toCushion(12, 12000, "txn_b"))))
  }

  @Test
  fun the_same_money_in_an_export_and_bank_sync_moves_the_cushion_once_by_the_two_day_rule() {
    val after = LocalDate(2026, 11, 4)

    assertEquals(12000L, TransferCheck.cushionMoved(after, listOf(checkingSighting(5, 12000, "FABRIKAM INV TRANSFER"), toCushion(7, 12000, "txn_a"))))
    assertEquals(24000L, TransferCheck.cushionMoved(after, listOf(checkingSighting(5, 12000, "FABRIKAM INV TRANSFER"), toCushion(8, 12000, "txn_a"))))
    assertEquals(24001L, TransferCheck.cushionMoved(after, listOf(checkingSighting(5, 12000, "FABRIKAM INV TRANSFER"), toCushion(5, 12001, "txn_a"))))
  }

  @Test
  fun a_deposit_email_already_in_the_cushion_stands_in_for_one_row_from_either_source() {
    val after = LocalDate(2026, 11, 4)

    assertEquals(0L, TransferCheck.cushionMoved(after, listOf(toCushion(5, 12000, "txn_a"), email(8, 12000))))
    assertEquals(0L, TransferCheck.cushionMoved(after, listOf(checkingSighting(5, 12000, "FABRIKAM INV TRANSFER"), toCushion(6, 12000, "txn_a"), email(8, 12000))))
    assertEquals(12000L, TransferCheck.cushionMoved(after, listOf(toCushion(5, 12000, "txn_a"), toCushion(6, 12000, "txn_b"), email(8, 12000))))
    assertEquals(12000L, TransferCheck.cushionMoved(after, listOf(toCushion(5, 12000, "txn_a"), email(10, 12000))))
  }

  private fun toSavings(day: Int, cents: Long, id: String) = TransferSighting(LocalDate(2026, 11, day), cents, "ONLINE TRANSFER TO NORTHWIND SAVINGS", false, id)

  @Test
  fun money_moved_to_savings_counts_after_the_balance_day_and_the_same_money_in_an_export_and_bank_sync_once() {
    val after = LocalDate(2026, 11, 4)

    assertEquals(20000L, TransferCheck.savingsMoved(after, listOf(toSavings(5, 20000, "txn_a"))))
    assertEquals(15000L, TransferCheck.savingsMoved(after, listOf(toSavings(5, 20000, "txn_a"), toSavings(6, -5000, "txn_b"))))
    assertEquals(0L, TransferCheck.savingsMoved(after, listOf(toSavings(4, 20000, "txn_a"))))
    assertEquals(20000L, TransferCheck.savingsMoved(after, listOf(checkingSighting(5, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), toSavings(7, 20000, "txn_a"))))
    assertEquals(40000L, TransferCheck.savingsMoved(after, listOf(checkingSighting(5, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), toSavings(8, 20000, "txn_a"))))
    assertEquals(-5000L, TransferCheck.savingsMoved(after, listOf(checkingSighting(6, -5000, "ONLINE TRANSFER FROM NORTHWIND SAVINGS"), toSavings(6, -5000, "txn_b"))))

    // An export row on the balance day is already in the balance, and so is the bank sync row it stands for.
    assertEquals(0L, TransferCheck.savingsMoved(after, listOf(checkingSighting(4, 20000, "ONLINE TRANSFER TO NORTHWIND SAVINGS"), toSavings(5, 20000, "txn_a"))))
  }

  @Test
  fun the_cushion_rows_counted_are_the_ones_cushion_moved_adds() {
    val after = LocalDate(2026, 11, 4)

    val counted = TransferCheck.cushionCounted(after, listOf(toCushion(5, 12000, "txn_a"), toCushion(6, 12000, "txn_b"), email(8, 12000)))

    assertEquals(listOf("txn_b"), counted.map { it.bankSyncId })
  }

  @Test
  fun a_transfer_the_export_doesnt_show_reads_as_not_seen_yet_rather_than_missed() {
    assertEquals("Not seen yet", TransferCheck.stateText(TransferState.Missed))
    assertEquals("Not seen yet", TransferCheck.stateText(TransferState.NotSeenYet))
    assertEquals("Confirmed", TransferCheck.stateText(TransferState.Confirmed))
  }

  // ---- Seen early: the forecast, as the PC's TransferCheckTests ----

  private val zone = TimeZone.of("America/Denver")

  private fun forecast(data: BudgetData, day: LocalDate): List<CashFlow> =
    BudgetMath.flows(day, 45, BudgetBook(data, zone, null).forecastSchedule(day), emptyList(), emptyList())

  private fun toSavingsRow(day: LocalDate, id: Long = 1) = CheckingActivityRow("northwind|$day|$id", day.toString(), "TRANSFER TO NORTHWIND SAVINGS", -10000, id)

  @Test
  fun a_transfer_seen_leaving_early_is_out_of_the_forecast_once() {
    // $100.00 to savings on the 3rd. Jan 3 is a Sunday, so it was sent on Dec 31, and the checking export shows it.
    val schedule = listOf(ScheduleRow(1, "Savings transfer", -10000, "3", addedOn = "2026-09-01"))
    val day = LocalDate(2026, 12, 31)
    val third = LocalDate(2027, 1, 3)

    // Not seen, it's still expected.
    assertTrue(forecast(BudgetData(schedule = schedule), day).any { it.date == third && it.cents == -10000L })

    val seen = BudgetData(schedule = schedule, checkingActivity = listOf(toSavingsRow(day)))
    val flows = forecast(seen, day)
    assertFalse(flows.any { it.date == third })
    assertEquals(1, flows.count { it.label == "Savings transfer" && it.date == LocalDate(2027, 2, 3) })

    // Once the 3rd has passed the same row confirms it, and February's is still expected once.
    val after = LocalDate(2027, 1, 4)
    assertEquals(listOf(LocalDate(2027, 2, 3)), forecast(seen, after).filter { it.label == "Savings transfer" }.map { it.date })
  }

  @Test
  fun one_early_transfer_takes_only_one_date_out_of_the_forecast() {
    // Weekly on Mondays: the one row seen on Saturday Jan 2 stands for Monday Jan 4, and Jan 11 is still expected.
    val data = BudgetData(
      schedule = listOf(ScheduleRow(1, "Savings transfer", -10000, "", pattern = "Weekly", anchor = "2026-12-28", addedOn = "2026-12-29")),
      checkingActivity = listOf(toSavingsRow(LocalDate(2027, 1, 2))),
    )

    val dates = forecast(data, LocalDate(2027, 1, 2)).map { it.date }.filter { it <= LocalDate(2027, 1, 18) }

    assertEquals(listOf(LocalDate(2027, 1, 11), LocalDate(2027, 1, 18)), dates)
  }

  @Test
  fun a_row_that_confirmed_a_past_transfer_doesnt_stand_for_the_next_one_too() {
    // Twice a month, on the 28th and the 31st: the row on Dec 29 is the 28th's, so the 31st is still expected.
    val data = BudgetData(
      schedule = listOf(ScheduleRow(1, "Savings transfer", -10000, "28,31", addedOn = "2026-09-01")),
      checkingActivity = listOf(toSavingsRow(LocalDate(2026, 12, 29))),
    )

    assertTrue(forecast(data, LocalDate(2026, 12, 30)).any { it.date == LocalDate(2026, 12, 31) && it.cents == -10000L })
  }
}
