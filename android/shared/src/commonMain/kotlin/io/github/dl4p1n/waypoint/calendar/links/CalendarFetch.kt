package io.github.dl4p1n.waypoint.calendar.links

import io.github.dl4p1n.waypoint.core.crypto.Sha256
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.format.DateTimeComponents

/**
 * What the phone remembers about reading one calendar link between reads, as the PC's CalendarFetchState. [lastError]
 * is why the last try failed, in plain words that never include the link.
 */
data class FetchState(
  val etag: String? = null,
  val lastModified: String? = null,
  val bodyHash: String? = null,
  val checkedAt: Instant? = null,
  val changedAt: Instant? = null,
  val lastError: String? = null,
  val failures: Int = 0,
  val nextTryAt: Instant? = null,
) {
  /** True when the link should be read now. One never read, or with no time set, is always due. */
  fun isDue(now: Instant): Boolean = nextTryAt == null || now >= nextTryAt - SLACK

  fun succeeded(now: Instant, changed: Boolean, etag: String?, lastModified: String?, bodyHash: String?) =
    copy(
      etag = etag,
      lastModified = lastModified,
      bodyHash = bodyHash,
      checkedAt = now,
      changedAt = if (changed) now else changedAt,
      lastError = null,
      failures = 0,
      nextTryAt = now + READ_EVERY,
    )

  /** A failed read keeps everything from the last good one. The wait grows, and is never shorter than Retry-After. */
  fun failed(now: Instant, error: String, retryAfter: Duration? = null): FetchState {
    val failures = failures + 1
    var wait = retryAfterFailures(failures)
    if (retryAfter != null && retryAfter > wait) wait = if (retryAfter < LONGEST_WAIT) retryAfter else LONGEST_WAIT
    return copy(lastError = error, failures = failures, nextTryAt = now + wait)
  }

  companion object {
    /** A link is read an hour after its last good read. */
    val READ_EVERY: Duration = 1.hours

    /** A read due within this much is done now rather than an hour later. */
    val SLACK: Duration = 5.minutes

    /** The longest a Retry-After can hold reading off, so a mistaken one can't stop a calendar for good. */
    val LONGEST_WAIT: Duration = 7.days

    /** 1, 2, 4 and 8 hours, then a day each time. */
    fun retryAfterFailures(failures: Int): Duration =
      when {
        failures <= 1 -> 1.hours
        failures == 2 -> 2.hours
        failures == 3 -> 4.hours
        failures == 4 -> 8.hours
        else -> 24.hours
      }
  }
}

enum class FetchOutcome {
  /** The calendar sent something new, in [FetchResult.body]. */
  Changed,

  /** A 304, or the same body as last time. Nothing needs storing beyond the new state. */
  Unchanged,

  /** The read didn't work. The last good events stay, and the state says when to try again. */
  Failed,
}

class FetchResult(val outcome: FetchOutcome, val body: String?, val state: FetchState)

/** One answer to a GET, with no redirect followed. Header names are lowercase. [body] is null when it was too big. */
class HttpAnswer(val status: Int, val headers: Map<String, String>, val body: ByteArray?)

/** The address took too long to answer. */
class CalendarTimeout : Exception("the calendar took too long")

/**
 * One GET with no redirects followed, no cookies and nothing kept. It throws [CalendarTimeout] when the address takes
 * too long, and any other exception when it can't be reached.
 */
fun interface CalendarHttp {
  suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer
}

/**
 * Reads a calendar link politely, with the PC's rules (Waypoint.Core/Calendar/CalendarLinkFetcher.cs) and the Android
 * app's CalendarFetcher, in shared code for the iPhone: https only, at most 5 redirects and never down to http, a 30
 * second wait, 10 MB at most, the last ETag and Last-Modified sent back, and a SHA-256 of the body so an unchanged
 * calendar costs nothing. Failures wait 1, 2, 4, 8, then 24 hours, longer when a 429 or 503 says Retry-After. The link
 * never goes into an error. [charsets] reads a body in a character set this code doesn't know (the platform's own).
 */
class CalendarFetcher(private val http: CalendarHttp, private val charsets: (name: String, bytes: ByteArray) -> String? = { _, _ -> null }) {
  suspend fun fetch(link: String, state: FetchState, now: Instant): FetchResult {
    val clean = CalendarLinks.clean(link) ?: return fail(state, now, "the link isn't an https link")
    return try {
      withTimeoutOrNull(TIMEOUT) { follow(clean, state, now) } ?: fail(state, now, TOOK_TOO_LONG)
    } catch (e: CancellationException) {
      throw e
    } catch (_: CalendarTimeout) {
      fail(state, now, TOOK_TOO_LONG)
    } catch (_: Exception) {
      fail(state, now, "Waypoint couldn't reach it")
    }
  }

  private suspend fun follow(clean: String, state: FetchState, now: Instant): FetchResult {
    var url = clean
    var hops = 0
    while (true) {
      val headers = linkedMapOf("User-Agent" to USER_AGENT, "Accept" to "text/calendar, */*;q=0.5")
      state.etag?.takeIf { it.isNotEmpty() }?.let { headers["If-None-Match"] = it }
      state.lastModified?.takeIf { it.isNotEmpty() }?.let { headers["If-Modified-Since"] = it }
      val answer = http.get(url, headers, MOST_BYTES)
      val status = answer.status
      val location = answer.headers["location"]
      if (status in REDIRECTS && location != null) {
        if (hops >= MOST_REDIRECTS) return fail(state, now, "it sent Waypoint on to too many other addresses")
        val next = CalendarLinks.resolve(url, location)
        if (next == null || CalendarLinks.clean(next) == null || !next.startsWith("https://", ignoreCase = true)) {
          return fail(state, now, "it sent Waypoint on to an address that isn't a secure web link")
        }
        url = next
        hops++
        continue
      }
      val etag = answer.headers["etag"] ?: state.etag
      val lastModified = answer.headers["last-modified"] ?: state.lastModified
      if (status == 304) return FetchResult(FetchOutcome.Unchanged, null, state.succeeded(now, false, etag, lastModified, state.bodyHash))
      if (status !in 200..299) return fail(state, now, reason(status), retryAfter(answer, now))
      val bytes = answer.body ?: return fail(state, now, TOO_BIG)
      if (bytes.size > MOST_BYTES) return fail(state, now, TOO_BIG)
      val hash = sha256(bytes)
      val body = decode(bytes, answer.headers["content-type"], charsets)
      if (!body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
        return fail(state, now, "what it sent isn't a calendar. The link may be for a web page rather than the calendar itself")
      }
      // Taking part of a calendar as all of it would delete the events it's missing, with their done marks.
      if (!isWhole(body)) return fail(state, now, "only part of the calendar came through")
      return if (hash == state.bodyHash) FetchResult(FetchOutcome.Unchanged, null, state.succeeded(now, false, etag, lastModified, hash))
      else FetchResult(FetchOutcome.Changed, body, state.succeeded(now, true, etag, lastModified, hash))
    }
  }

  private fun fail(state: FetchState, now: Instant, reason: String, retryAfter: Duration? = null) = FetchResult(FetchOutcome.Failed, null, state.failed(now, reason, retryAfter))

  companion object {
    const val USER_AGENT = "Waypoint calendar reader"
    const val MOST_REDIRECTS = 5
    const val MOST_BYTES = 10 * 1024 * 1024
    val TIMEOUT: Duration = 30.seconds
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)
    private const val TOO_BIG = "it's bigger than 10 MB"
    private val TOOK_TOO_LONG = "it took longer than ${TIMEOUT.inWholeSeconds} seconds to answer"

    /** Why a status failed, in words that fit after "Couldn't read it at 10:42 AM:". */
    fun reason(status: Int): String =
      when {
        status == 404 || status == 410 -> "the link was not found ($status)"
        status == 401 || status == 403 -> "the calendar turned Waypoint away ($status)"
        status == 429 -> "the calendar asked Waypoint to wait ($status)"
        status >= 500 -> "the calendar's server had a problem ($status)"
        else -> "the calendar answered with an error ($status)"
      }

    /** Retry-After, as seconds or a date, on a 429 or 503. */
    fun retryAfter(answer: HttpAnswer, now: Instant): Duration? {
      if (answer.status != 429 && answer.status != 503) return null
      val value = answer.headers["retry-after"]?.trim() ?: return null
      value.toLongOrNull()?.let { return it.seconds }
      return runCatching { DateTimeComponents.Formats.RFC_1123.parse(value).toInstantUsingOffset() - now }.getOrNull()
    }

    /** True when the last calendar in the text has its END:VCALENDAR line. A download cut off partway has none. */
    fun isWhole(text: String): Boolean = lastLine(text, "END:VCALENDAR") > lastLine(text, "BEGIN:VCALENDAR")

    /** Where the last line starting with these words begins, or -1. The same words inside a line don't count. */
    private fun lastLine(text: String, words: String): Int {
      var at = text.length
      while (at > 0) {
        at = text.lastIndexOf(words, at - 1, ignoreCase = true)
        if (at == 0 || (at > 0 && text[at - 1] in "\r\n\uFEFF")) return at
      }
      return -1
    }

    fun sha256(bytes: ByteArray): String = Sha256.digest(bytes).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    /**
     * By byte order mark, then the Content-Type's charset, then UTF-8. UTF-8, UTF-16, Latin-1 and Windows-1252 are
     * read here; any other name goes to [charsets], and is read as UTF-8 when that doesn't know it either.
     */
    fun decode(bytes: ByteArray, contentType: String?, charsets: (name: String, bytes: ByteArray) -> String? = { _, _ -> null }): String {
      fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
      return when {
        starts(0xEF, 0xBB, 0xBF) -> bytes.decodeToString(3, bytes.size)
        starts(0xFE, 0xFF) -> utf16(bytes, 2, bigEndian = true)
        starts(0xFF, 0xFE) -> utf16(bytes, 2, bigEndian = false)
        else -> {
          val name = contentType?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }?.substringAfter('=')?.trim('"', ' ')
          when (name?.lowercase()) {
            null, "", "utf-8", "utf8" -> bytes.decodeToString()
            "iso-8859-1", "iso8859-1", "latin1", "us-ascii", "ascii" -> CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()
            "windows-1252", "cp1252" -> CharArray(bytes.size) { at -> (bytes[at].toInt() and 0xFF).let { if (it in 0x80..0x9F) WINDOWS_1252[it - 0x80] else it.toChar() } }.concatToString()
            "utf-16", "utf-16be" -> utf16(bytes, 0, bigEndian = true)
            "utf-16le" -> utf16(bytes, 0, bigEndian = false)
            else -> charsets(name, bytes) ?: bytes.decodeToString()
          }
        }
      }
    }

    private fun utf16(bytes: ByteArray, from: Int, bigEndian: Boolean): String =
      CharArray((bytes.size - from) / 2) { at ->
        val a = bytes[from + at * 2].toInt() and 0xFF
        val b = bytes[from + at * 2 + 1].toInt() and 0xFF
        (if (bigEndian) (a shl 8) or b else (b shl 8) or a).toChar()
      }.concatToString()

    /** Windows-1252's 0x80 to 0x9F, where it differs from Latin-1. */
    private const val WINDOWS_1252 = "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"
  }
}
