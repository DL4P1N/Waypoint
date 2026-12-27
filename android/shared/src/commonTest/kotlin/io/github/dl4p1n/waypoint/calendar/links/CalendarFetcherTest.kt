package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.core.calendar.EventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking

/**
 * The phones read links with the PC's rules (CalendarLinkFetcher.cs): the Android app's CalendarFetcherTest, on the
 * shared reader the iPhone uses. Every link and calendar here is made up.
 */
class CalendarFetcherTest {
  private val now = Instant.parse("2026-12-09T16:00:00Z")
  private val link = "https://calendar.example.com/made-up/basic.ics"
  private val calendar = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n"

  /** A fake web: answers in order, and every request it got. */
  private class FakeHttp(vararg answers: () -> HttpAnswer) : CalendarHttp {
    val queue = ArrayDeque(answers.toList())
    val requests = mutableListOf<Pair<String, Map<String, String>>>()

    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer {
      requests += url to headers
      return queue.removeFirst()()
    }
  }

  private fun ok(body: String, headers: Map<String, String> = emptyMap()) = { HttpAnswer(200, headers, body.encodeToByteArray()) }

  private fun status(code: Int, headers: Map<String, String> = emptyMap()) = { HttpAnswer(code, headers, null) }

  private fun read(http: CalendarHttp, state: FetchState = FetchState(), at: Instant = now, link: String = this.link) = runBlocking { CalendarFetcher(http).fetch(link, state, at) }

  @Test
  fun webcal_links_become_https_and_plain_http_is_refused() {
    assertEquals("https://calendar.example.com/a.ics", CalendarLinks.clean("  webcal://calendar.example.com/a.ics "))
    assertEquals("https://calendar.example.com/a.ics", CalendarLinks.clean("WEBCALS://calendar.example.com/a.ics"))
    assertEquals("https://calendar.example.com/a.ics?key=made-up&x=1", CalendarLinks.clean("https://calendar.example.com/a.ics?key=made-up&x=1"))
    assertNull(CalendarLinks.clean("http://calendar.example.com/a.ics"))
    assertNull(CalendarLinks.clean("calendar.example.com/a.ics"))
    assertNull(CalendarLinks.clean("https:///a.ics"))
    assertNull(CalendarLinks.clean("https://calendar.example.com/a b.ics"))
    assertNull(CalendarLinks.clean("file:///made-up/a.ics"))
    assertNull(CalendarLinks.clean(""))
    assertNull(CalendarLinks.clean(null))
  }

  @Test
  fun a_link_shows_only_as_its_host() {
    assertEquals("calendar.example.com", CalendarLinks.host("https://Calendar.Example.com/made-up/basic.ics?key=secret"))
    assertEquals("calendar.example.com", CalendarLinks.host("https://name:word@calendar.example.com:8443/a.ics"))
    assertEquals("", CalendarLinks.host("not a link"))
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
    val result = read(http)

    assertEquals(FetchOutcome.Changed, result.outcome)
    assertEquals(calendar, result.body)
    assertEquals("Waypoint calendar reader", http.requests.single().second["User-Agent"])
    assertEquals("\"v1\"", result.state.etag)
    assertEquals(CalendarFetcher.sha256(calendar.encodeToByteArray()), result.state.bodyHash)
    // SHA-256 of nothing, to know the hash is the real one.
    assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", CalendarFetcher.sha256(ByteArray(0)))
    assertEquals(now + 1.hours, result.state.nextTryAt)
    assertEquals(now, result.state.changedAt)
  }

  @Test
  fun the_next_read_asks_if_changed_and_a_304_or_the_same_body_is_unchanged() {
    val first = read(FakeHttp(ok(calendar, mapOf("etag" to "\"v1\"")))).state
    val http = FakeHttp(status(304), ok(calendar))

    val notModified = read(http, first, now + 1.hours)
    assertEquals(FetchOutcome.Unchanged, notModified.outcome)
    assertEquals("\"v1\"", http.requests[0].second["If-None-Match"])

    val sameBody = read(http, notModified.state, now + 2.hours)
    assertEquals(FetchOutcome.Unchanged, sameBody.outcome)
    assertNull(sameBody.body)
    assertEquals(now, sameBody.state.changedAt)
  }

  @Test
  fun failures_wait_longer_each_time_and_keep_the_last_good_read() {
    var state = FetchState(bodyHash = "abc", checkedAt = now)
    val waits = mutableListOf<Long>()
    repeat(6) {
      state = read(FakeHttp(status(500)), state).state
      waits += (state.nextTryAt!! - now).inWholeHours
    }
    assertEquals(listOf(1L, 2L, 4L, 8L, 24L, 24L), waits)
    assertEquals("abc", state.bodyHash)
    assertEquals("the calendar's server had a problem (500)", state.lastError)
  }

  @Test
  fun retry_after_is_honored_on_429_and_capped_at_a_week() {
    val asked = read(FakeHttp(status(429, mapOf("retry-after" to "10800"))))
    assertEquals(now + 3.hours, asked.state.nextTryAt)
    assertEquals("the calendar asked Waypoint to wait (429)", asked.state.lastError)

    val dated = read(FakeHttp(status(503, mapOf("retry-after" to "Wed, 09 Dec 2026 21:00:00 GMT"))))
    assertEquals(now + 5.hours, dated.state.nextTryAt)

    val tooLong = read(FakeHttp(status(503, mapOf("retry-after" to "${30L * 24 * 3600}"))))
    assertEquals(now + 7.days, tooLong.state.nextTryAt)

    // A 404 ignores Retry-After.
    val missing = read(FakeHttp(status(404, mapOf("retry-after" to "99999"))))
    assertEquals(now + 1.hours, missing.state.nextTryAt)
    assertEquals("the link was not found (404)", missing.state.lastError)
  }

  @Test
  fun redirects_are_followed_only_to_https_and_at_most_five_times() {
    val moved = FakeHttp(status(301, mapOf("location" to "/made-up/moved.ics")), ok(calendar))
    assertEquals(FetchOutcome.Changed, read(moved).outcome)
    assertEquals("https://calendar.example.com/made-up/moved.ics", moved.requests[1].first)

    val elsewhere = FakeHttp(status(302, mapOf("location" to "https://files.example.org/x/y.ics?t=1")), status(307, mapOf("location" to "../z.ics")), ok(calendar))
    assertEquals(FetchOutcome.Changed, read(elsewhere).outcome)
    assertEquals(listOf(link, "https://files.example.org/x/y.ics?t=1", "https://files.example.org/z.ics"), elsewhere.requests.map { it.first })

    for (plain in listOf("http://calendar.example.com/plain.ics", "//calendar.example.com:80 /x", "ftp://calendar.example.com/a.ics")) {
      val down = FakeHttp(status(302, mapOf("location" to plain)))
      assertEquals("it sent Waypoint on to an address that isn't a secure web link", read(down).state.lastError, plain)
      assertEquals(1, down.requests.size, "Nothing is asked of $plain")
    }

    val loop = FakeHttp(*Array(6) { status(307, mapOf("location" to "/again.ics")) })
    assertEquals("it sent Waypoint on to too many other addresses", read(loop).state.lastError)
  }

  @Test
  fun a_redirect_is_worked_out_from_where_it_came() {
    val base = "https://calendar.example.com/a/b/c.ics?key=1"
    assertEquals("https://calendar.example.com/a/b/d.ics", CalendarLinks.resolve(base, "d.ics"))
    assertEquals("https://calendar.example.com/a/d.ics?x=2", CalendarLinks.resolve(base, "../d.ics?x=2"))
    assertEquals("https://calendar.example.com/d.ics", CalendarLinks.resolve(base, "../../../d.ics"))
    assertEquals("https://calendar.example.com/a/b/c.ics?other=2", CalendarLinks.resolve(base, "?other=2"))
    assertEquals("https://files.example.org/d.ics", CalendarLinks.resolve(base, "//files.example.org/d.ics"))
    assertEquals("http://calendar.example.com/d.ics", CalendarLinks.resolve(base, "http://calendar.example.com/d.ics"))
    assertEquals("https://calendar.example.com/d.ics", CalendarLinks.resolve("https://calendar.example.com", "d.ics"))
    assertNull(CalendarLinks.resolve(base, "a b"))
  }

  @Test
  fun a_web_page_too_big_a_file_or_no_answer_fail_without_the_link() {
    val page = read(FakeHttp(ok("<html>Sign in</html>")))
    assertEquals("what it sent isn't a calendar. The link may be for a web page rather than the calendar itself", page.state.lastError)

    val big = read(FakeHttp({ HttpAnswer(200, emptyMap(), null) }))
    assertEquals("it's bigger than 10 MB", big.state.lastError)

    val slow = read(FakeHttp({ throw CalendarTimeout() }))
    assertEquals("it took longer than 30 seconds to answer", slow.state.lastError)

    val away = read(FakeHttp({ throw IllegalStateException("made-up failure for $link") }))
    assertEquals("Waypoint couldn't reach it", away.state.lastError)

    for (result in listOf(page, big, slow, away)) assertFalse(result.state.lastError!!.contains("example.com"))
  }

  @Test
  fun a_bad_link_is_never_fetched() {
    val http = FakeHttp()
    val result = read(http, link = "http://calendar.example.com/a.ics")
    assertEquals("the link isn't an https link", result.state.lastError)
    assertTrue(http.requests.isEmpty())
  }

  @Test
  fun bodies_are_read_by_bom_then_charset_then_utf8() {
    val text = "BEGIN:VCALENDAR\nSUMMARY:Café\nEND:VCALENDAR"
    val latin1 = ByteArray(text.length) { text[it].code.toByte() }
    assertEquals(text, CalendarFetcher.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.encodeToByteArray(), null))
    assertEquals(text, CalendarFetcher.decode(latin1, "text/calendar; charset=ISO-8859-1"))
    assertEquals(text, CalendarFetcher.decode(latin1, "text/calendar; charset=\"windows-1252\""))
    assertEquals(text, CalendarFetcher.decode(text.encodeToByteArray(), "text/calendar"))
    val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.flatMap { listOf(it.code.toByte(), (it.code shr 8).toByte()) }.toByteArray()
    assertEquals(text, CalendarFetcher.decode(utf16, null))
    // One this code doesn't know goes to the platform, and is UTF-8 when that doesn't know it either.
    assertEquals("asked", CalendarFetcher.decode(latin1, "text/calendar; charset=made-up") { name, _ -> "asked".takeIf { name == "made-up" } })
    assertEquals(text, CalendarFetcher.decode(text.encodeToByteArray(), "text/calendar; charset=made-up"))
  }

  @Test
  fun a_link_is_due_an_hour_after_a_good_read_with_five_minutes_slack() {
    val state = FetchState().succeeded(now, true, null, null, "abc")
    assertFalse(state.isDue(now + 30.minutes))
    assertTrue(state.isDue(now + 55.minutes))
    assertTrue(FetchState().isDue(now))
  }

  @Test
  fun a_calendar_cut_off_partway_is_a_failed_read_and_keeps_what_the_last_one_left() {
    val good = read(FakeHttp(ok(calendar, mapOf("etag" to "v1")))).state
    val bodies =
      listOf(
        "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nSUMMARY:Made-up pla",
        // The words inside an event's text aren't the end, and a second calendar has to end too.
        "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDESCRIPTION:Not END:VCALENDAR yet\r\n",
        calendar + "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n",
      )
    for (body in bodies) {
      val read = read(FakeHttp(ok(body, mapOf("etag" to "v2"))), good)
      assertEquals(FetchOutcome.Failed, read.outcome, body)
      assertEquals("only part of the calendar came through", read.state.lastError)
      assertEquals(good.bodyHash to "v1", read.state.bodyHash to read.state.etag)
    }
    for (whole in listOf(calendar.trim(), calendar.lowercase(), calendar + calendar, "\uFEFF" + calendar)) {
      assertEquals(FetchOutcome.Changed, read(FakeHttp(ok(whole))).outcome, whole)
    }
  }
}
