package io.github.dl4p1n.waypoint.core.calendar

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.Charset
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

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
  fun isDue(now: Instant): Boolean = nextTryAt == null || !now.isBefore(nextTryAt.minus(SLACK))

  fun succeeded(now: Instant, changed: Boolean, etag: String?, lastModified: String?, bodyHash: String?) =
    copy(
      etag = etag,
      lastModified = lastModified,
      bodyHash = bodyHash,
      checkedAt = now,
      changedAt = if (changed) now else changedAt,
      lastError = null,
      failures = 0,
      nextTryAt = now.plus(READ_EVERY),
    )

  /** A failed read keeps everything from the last good one. The wait grows, and is never shorter than Retry-After. */
  fun failed(now: Instant, error: String, retryAfter: Duration? = null): FetchState {
    val failures = failures + 1
    var wait = retryAfterFailures(failures)
    if (retryAfter != null && retryAfter > wait) wait = if (retryAfter < LONGEST_WAIT) retryAfter else LONGEST_WAIT
    return copy(lastError = error, failures = failures, nextTryAt = now.plus(wait))
  }

  companion object {
    /** A link is read an hour after its last good read. */
    val READ_EVERY: Duration = Duration.ofHours(1)

    /** A read due within this much is done now rather than an hour later. */
    val SLACK: Duration = Duration.ofMinutes(5)

    /** The longest a Retry-After can hold reading off, so a mistaken one can't stop a calendar for good. */
    val LONGEST_WAIT: Duration = Duration.ofDays(7)

    /** 1, 2, 4 and 8 hours, then a day each time. */
    fun retryAfterFailures(failures: Int): Duration =
      when {
        failures <= 1 -> Duration.ofHours(1)
        failures == 2 -> Duration.ofHours(2)
        failures == 3 -> Duration.ofHours(4)
        failures == 4 -> Duration.ofHours(8)
        else -> Duration.ofHours(24)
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

/** One GET with no redirects followed and no cookies. It throws IOException when it can't reach the address. */
fun interface CalendarHttp {
  fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer
}

/**
 * Reads a calendar link politely, with the PC's rules (Waypoint.Core/Calendar/CalendarLinkFetcher.cs): https only, at
 * most 5 redirects and never down to http, a 30 second wait, 10 MB at most, the last ETag and Last-Modified sent back,
 * and a SHA-256 of the body so an unchanged calendar costs nothing. Failures wait 1, 2, 4, 8, then 24 hours, longer
 * when a 429 or 503 says Retry-After. The link never goes into an error.
 */
class CalendarFetcher(private val http: CalendarHttp, private val clock: () -> Instant = Instant::now) {
  fun fetch(link: String, state: FetchState, now: Instant): FetchResult {
    val clean = CalendarLinks.clean(link) ?: return fail(state, now, "the link isn't an https link")
    val deadline = clock().plus(TIMEOUT)
    var url = clean
    try {
      var hops = 0
      while (true) {
        if (clock().isAfter(deadline)) throw SocketTimeoutException()
        val headers = linkedMapOf("User-Agent" to USER_AGENT, "Accept" to "text/calendar, */*;q=0.5")
        state.etag?.takeIf { it.isNotEmpty() }?.let { headers["If-None-Match"] = it }
        state.lastModified?.takeIf { it.isNotEmpty() }?.let { headers["If-Modified-Since"] = it }
        val answer = http.get(url, headers, MOST_BYTES)
        val status = answer.status
        val location = answer.headers["location"]
        if (status in REDIRECTS && location != null) {
          if (hops >= MOST_REDIRECTS) return fail(state, now, "it sent Waypoint on to too many other addresses")
          val next = runCatching { URI(url).resolve(location.trim()) }.getOrNull()
          if (next == null || !next.scheme.equals("https", ignoreCase = true)) return fail(state, now, "it sent Waypoint on to an address that isn't a secure web link")
          url = next.toASCIIString()
          hops++
          continue
        }
        val etag = answer.headers["etag"] ?: state.etag
        val lastModified = answer.headers["last-modified"] ?: state.lastModified
        if (status == 304) return FetchResult(FetchOutcome.Unchanged, null, state.succeeded(now, false, etag, lastModified, state.bodyHash))
        if (status !in 200..299) return fail(state, now, reason(status), retryAfter(answer, now))
        val bytes = answer.body ?: return fail(state, now, "it's bigger than 10 MB")
        if (bytes.size > MOST_BYTES) return fail(state, now, "it's bigger than 10 MB")
        val hash = sha256(bytes)
        val body = decode(bytes, answer.headers["content-type"])
        if (!body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
          return fail(state, now, "what it sent isn't a calendar. The link may be for a web page rather than the calendar itself")
        }
        // Taking part of a calendar as all of it would delete the events it's missing, with their done marks.
        if (!isWhole(body)) return fail(state, now, "only part of the calendar came through")
        return if (hash == state.bodyHash) FetchResult(FetchOutcome.Unchanged, null, state.succeeded(now, false, etag, lastModified, hash))
        else FetchResult(FetchOutcome.Changed, body, state.succeeded(now, true, etag, lastModified, hash))
      }
    } catch (_: SocketTimeoutException) {
      return fail(state, now, "it took longer than ${TIMEOUT.seconds} seconds to answer")
    } catch (_: IOException) {
      return fail(state, now, "Waypoint couldn't reach it")
    } catch (_: IllegalArgumentException) {
      return fail(state, now, "Waypoint couldn't reach it")
    }
  }

  private fun fail(state: FetchState, now: Instant, reason: String, retryAfter: Duration? = null) = FetchResult(FetchOutcome.Failed, null, state.failed(now, reason, retryAfter))

  companion object {
    const val USER_AGENT = "Waypoint calendar reader"
    const val MOST_REDIRECTS = 5
    const val MOST_BYTES = 10 * 1024 * 1024
    val TIMEOUT: Duration = Duration.ofSeconds(30)
    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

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
      value.toLongOrNull()?.let { return Duration.ofSeconds(it) }
      return runCatching { Duration.between(now, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()) }.getOrNull()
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

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** By byte order mark, then the Content-Type's charset, then UTF-8. */
    fun decode(bytes: ByteArray, contentType: String?): String {
      fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
      return when {
        starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        else -> {
          val name = contentType?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }?.substringAfter('=')?.trim('"', ' ')
          val charset = name?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
          String(bytes, charset)
        }
      }
    }
  }
}
