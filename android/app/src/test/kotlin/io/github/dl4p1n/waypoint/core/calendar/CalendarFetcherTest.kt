package io.github.dl4p1n.waypoint.core.calendar

import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone reads links with the PC's rules (CalendarLinkFetcher.cs). Every link and calendar here is made up. */
class CalendarFetcherTest {
  private val now = Instant.parse("2026-12-09T16:00:00Z")
  private val link = "https://calendar.example.com/made-up/basic.ics"
  private val calendar = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n"

  /** A fake web: answers in order, and every request it got. */
  private class FakeHttp(vararg answers: () -> HttpAnswer) : CalendarHttp {
    val queue = ArrayDeque(answers.toList())
    val requests = mutableListOf<Pair<String, Map<String, String>>>()

    override fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer {
      requests += url to headers
      return queue.removeFirst()()
    }
  }

  private fun ok(body: String, headers: Map<String, String> = emptyMap()) = { HttpAnswer(200, headers, body.toByteArray()) }

  private fun status(code: Int, headers: Map<String, String> = emptyMap()) = { HttpAnswer(code, headers, null) }

  @Test
  fun webcal_links_become_https_and_plain_http_is_refused() {
    assertEquals("https://calendar.example.com/a.ics", CalendarLinks.clean("  webcal://calendar.example.com/a.ics "))
    assertEquals("https://calendar.example.com/a.ics", CalendarLinks.clean("WEBCALS://calendar.example.com/a.ics"))
    assertNull(CalendarLinks.clean("http://calendar.example.com/a.ics"))
    assertNull(CalendarLinks.clean("calendar.example.com/a.ics"))
    assertNull(CalendarLinks.clean(""))
  }

  @Test
  fun a_new_calendar_is_named_from_itself_then_its_host() {
    assertEquals("Book club", CalendarLinks.defaultName(" Book club ", "calendar.google.com"))
    assertEquals("Canvas", CalendarLinks.defaultName(null, "school.instructure.com"))
    assertEquals("Google Calendar", CalendarLinks.defaultName("", "calendar.google.com"))
    assertEquals("Calendar", CalendarLinks.defaultName(null, "calendar.example.com"))
    assertEquals(EventType.Deadline, CalendarLinks.usuallyFor("school.instructure.com"))
    assertNull(CalendarLinks.usuallyFor("calendar.google.com"))
  }

  @Test
  fun a_good_read_sends_the_user_agent_and_keeps_etag_and_hash() {
    val http = FakeHttp(ok(calendar, mapOf("etag" to "\"v1\"", "last-modified" to "Tue, 08 Dec 2026 10:00:00 GMT")))
    val result = CalendarFetcher(http) { now }.fetch(link, FetchState(), now)

    assertEquals(FetchOutcome.Changed, result.outcome)
    assertEquals(calendar, result.body)
    assertEquals("Waypoint calendar reader", http.requests.single().second["User-Agent"])
    assertEquals("\"v1\"", result.state.etag)
    assertEquals(CalendarFetcher.sha256(calendar.toByteArray()), result.state.bodyHash)
    assertEquals(now.plus(Duration.ofHours(1)), result.state.nextTryAt)
    assertEquals(now, result.state.changedAt)
  }

  @Test
  fun the_next_read_asks_if_changed_and_a_304_or_the_same_body_is_unchanged() {
    val first = CalendarFetcher(FakeHttp(ok(calendar, mapOf("etag" to "\"v1\"")))) { now }.fetch(link, FetchState(), now).state
    val http = FakeHttp(status(304), ok(calendar))
    val fetcher = CalendarFetcher(http) { now }

    val notModified = fetcher.fetch(link, first, now.plusSeconds(3600))
    assertEquals(FetchOutcome.Unchanged, notModified.outcome)
    assertEquals("\"v1\"", http.requests[0].second["If-None-Match"])

    val sameBody = fetcher.fetch(link, notModified.state, now.plusSeconds(7200))
    assertEquals(FetchOutcome.Unchanged, sameBody.outcome)
    assertNull(sameBody.body)
    assertEquals(now, sameBody.state.changedAt)
  }

  @Test
  fun failures_wait_longer_each_time_and_keep_the_last_good_read() {
    var state = FetchState(bodyHash = "abc", checkedAt = now)
    val waits = mutableListOf<Long>()
    repeat(6) {
      state = CalendarFetcher(FakeHttp(status(500))) { now }.fetch(link, state, now).state
      waits += Duration.between(now, state.nextTryAt).toHours()
    }
    assertEquals(listOf(1L, 2L, 4L, 8L, 24L, 24L), waits)
    assertEquals("abc", state.bodyHash)
    assertEquals("the calendar's server had a problem (500)", state.lastError)
  }

  @Test
  fun retry_after_is_honored_on_429_and_capped_at_a_week() {
    val asked = CalendarFetcher(FakeHttp(status(429, mapOf("retry-after" to "10800")))) { now }.fetch(link, FetchState(), now)
    assertEquals(now.plus(Duration.ofHours(3)), asked.state.nextTryAt)
    assertEquals("the calendar asked Waypoint to wait (429)", asked.state.lastError)

    val tooLong = CalendarFetcher(FakeHttp(status(503, mapOf("retry-after" to "${30L * 24 * 3600}")))) { now }.fetch(link, FetchState(), now)
    assertEquals(now.plus(Duration.ofDays(7)), tooLong.state.nextTryAt)

    // A 404 ignores Retry-After.
    val missing = CalendarFetcher(FakeHttp(status(404, mapOf("retry-after" to "99999")))) { now }.fetch(link, FetchState(), now)
    assertEquals(now.plus(Duration.ofHours(1)), missing.state.nextTryAt)
    assertEquals("the link was not found (404)", missing.state.lastError)
  }

  @Test
  fun redirects_are_followed_only_to_https_and_at_most_five_times() {
    val moved = FakeHttp(status(301, mapOf("location" to "/made-up/moved.ics")), ok(calendar))
    assertEquals(FetchOutcome.Changed, CalendarFetcher(moved) { now }.fetch(link, FetchState(), now).outcome)
    assertEquals("https://calendar.example.com/made-up/moved.ics", moved.requests[1].first)

    val down = FakeHttp(status(302, mapOf("location" to "http://calendar.example.com/plain.ics")))
    assertEquals("it sent Waypoint on to an address that isn't a secure web link", CalendarFetcher(down) { now }.fetch(link, FetchState(), now).state.lastError)

    val loop = FakeHttp(*Array(6) { status(307, mapOf("location" to "/again.ics")) })
    assertEquals("it sent Waypoint on to too many other addresses", CalendarFetcher(loop) { now }.fetch(link, FetchState(), now).state.lastError)
  }

  @Test
  fun a_web_page_too_big_a_file_or_no_answer_fail_without_the_link() {
    val page = CalendarFetcher(FakeHttp(ok("<html>Sign in</html>"))) { now }.fetch(link, FetchState(), now)
    assertEquals("what it sent isn't a calendar. The link may be for a web page rather than the calendar itself", page.state.lastError)

    val big = CalendarFetcher(FakeHttp({ HttpAnswer(200, emptyMap(), null) })) { now }.fetch(link, FetchState(), now)
    assertEquals("it's bigger than 10 MB", big.state.lastError)

    val slow = CalendarFetcher(FakeHttp({ throw SocketTimeoutException() })) { now }.fetch(link, FetchState(), now)
    assertEquals("it took longer than 30 seconds to answer", slow.state.lastError)

    val away = CalendarFetcher(FakeHttp({ throw IOException("made-up failure for $link") })) { now }.fetch(link, FetchState(), now)
    assertEquals("Waypoint couldn't reach it", away.state.lastError)

    for (result in listOf(page, big, slow, away)) assertFalse(result.state.lastError!!.contains("example.com"))
  }

  @Test
  fun a_bad_link_is_never_fetched() {
    val http = FakeHttp()
    val result = CalendarFetcher(http) { now }.fetch("http://calendar.example.com/a.ics", FetchState(), now)
    assertEquals("the link isn't an https link", result.state.lastError)
    assertTrue(http.requests.isEmpty())
  }

  @Test
  fun bodies_are_read_by_bom_then_charset_then_utf8() {
    val text = "BEGIN:VCALENDAR\nSUMMARY:Café\nEND:VCALENDAR"
    assertEquals(text, CalendarFetcher.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(), null))
    assertEquals(text, CalendarFetcher.decode(text.toByteArray(Charsets.ISO_8859_1), "text/calendar; charset=ISO-8859-1"))
    assertEquals(text, CalendarFetcher.decode(text.toByteArray(), "text/calendar"))
  }

  @Test
  fun a_link_is_due_an_hour_after_a_good_read_with_five_minutes_slack() {
    val state = FetchState().succeeded(now, true, null, null, "abc")
    assertFalse(state.isDue(now.plus(Duration.ofMinutes(30))))
    assertTrue(state.isDue(now.plus(Duration.ofMinutes(55))))
    assertTrue(FetchState().isDue(now))
  }

  @Test
  fun a_calendar_cut_off_partway_is_a_failed_read_and_keeps_what_the_last_one_left() {
    val good = CalendarFetcher(FakeHttp(ok(calendar, mapOf("etag" to "v1")))) { now }.fetch(link, FetchState(), now).state
    val bodies =
      listOf(
        "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:Made-up pla",
        // The words inside an event's text aren't the end, and a second calendar has to end too.
        "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDESCRIPTION:Not END:VCALENDAR yet\r\n",
        calendar + "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n",
      )
    for (body in bodies) {
      val read = CalendarFetcher(FakeHttp(ok(body, mapOf("etag" to "v2")))) { now }.fetch(link, good, now)
      assertEquals(body, FetchOutcome.Failed, read.outcome)
      assertEquals("only part of the calendar came through", read.state.lastError)
      assertEquals(good.bodyHash to "v1", read.state.bodyHash to read.state.etag)
    }
    for (whole in listOf(calendar.trim(), calendar.lowercase(), calendar + calendar, "\uFEFF" + calendar)) {
      assertEquals(whole, FetchOutcome.Changed, CalendarFetcher(FakeHttp(ok(whole))) { now }.fetch(link, FetchState(), now).outcome)
    }
  }
}
