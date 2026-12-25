package io.github.dl4p1n.waypoint.sync.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Which pairing a scan or a tapped link may start (docs/design/sync-design.md 2.3). Every code is made up. */
class PairFlowTest {
  private val asked = ArrayList<String>()
  private val answer = CompletableDeferred<PairOutcome>()
  private val flow =
    PairFlow(
      pair = {
        asked += it.name
        answer.await()
      },
      pairTyped = { PairOutcome.Problem(SyncWords.UNREACHABLE) },
      scope = CoroutineScope(Dispatchers.Unconfined),
      nowSeconds = { 1796745900 },
    )

  @Test
  fun a_link_starts_a_pairing_only_when_none_is_on_screen() {
    flow.linked(DESK)
    val confirm = assertIs<PairStep.Confirm>(flow.step.value)
    assertEquals("Desk PC", confirm.pcName)

    // Another app's link, a bad one and one that has run out leave the question as it was.
    for (link in listOf(OTHER, "waypoint://pair?made-up", OTHER.replace("e=1796746500", "e=1796745900"))) {
      flow.linked(link)
      assertSame<Any>(confirm, flow.step.value)
    }

    flow.confirm()
    flow.linked(OTHER)
    assertEquals<PairStep>(PairStep.Working("Desk PC"), flow.step.value)
    answer.complete(PairOutcome.Paired("Desk PC"))
    assertEquals<PairStep>(PairStep.Done("Desk PC"), flow.step.value)
    assertEquals(listOf("Desk PC"), asked)

    // With that one over, a link is taken again.
    flow.linked(OTHER)
    assertEquals("Other PC", assertIs<PairStep.Confirm>(flow.step.value).pcName)
  }

  @Test
  fun a_link_doesnt_replace_a_typed_codes_question() {
    flow.typeInstead()
    flow.edit("1wf2 tf2b b9mq h1wp")
    flow.submitTyped()
    flow.linked(OTHER)
    assertEquals(SyncWords.YOUR_PC, assertIs<PairStep.Confirm>(flow.step.value).pcName)
  }

  @Test
  fun the_apps_own_scanner_still_shows_what_it_read() {
    flow.scanned(DESK)
    flow.scanned(OTHER)
    assertEquals("Other PC", assertIs<PairStep.Confirm>(flow.step.value).pcName)
    flow.scanned("https://example.invalid/not-a-code")
    assertEquals<PairStep>(PairStep.Problem(SyncWords.NOT_A_CODE), flow.step.value)
  }

  @Test
  fun a_scanner_that_keeps_looking_hears_why_a_code_wont_do() {
    val start = flow.step.value
    assertEquals(SyncWords.NOT_A_CODE, flow.offered("https://example.invalid/not-a-code"))
    assertEquals(SyncWords.EXPIRED, flow.offered(DESK.replace("e=1796746500", "e=1796745900")))
    assertEquals(SyncWords.UPDATE_PHONE, flow.offered(DESK.replace("v=1", "v=2")))
    assertSame(start, flow.step.value)

    assertEquals(null, flow.offered(DESK))
    assertEquals("Desk PC", assertIs<PairStep.Confirm>(flow.step.value).pcName)
  }

  private companion object {
    const val DESK =
      "waypoint://pair?v=1&g=EBESExQVFhcYGRobHB0eHw&d=3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b&n=Desk%20PC&f=UALqpJyj85wEmMy_64WYVvPlRF2Kr1Mdvc0E4ShfCqM&k=oKGio6SlpqeoqaqrrK2ur7CxsrO0tba3uLm6u7y9vr8&i=AQIDBAUGBwg&a=192.168.1.20,100.101.102.103&p=5281&e=1796746500"
    val OTHER = DESK.replace("Desk%20PC", "Other%20PC").replace("192.168.1.20", "192.168.1.66")
  }
}
