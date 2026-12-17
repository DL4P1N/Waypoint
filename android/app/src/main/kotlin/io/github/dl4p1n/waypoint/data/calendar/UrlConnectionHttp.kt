package io.github.dl4p1n.waypoint.data.calendar

import io.github.dl4p1n.waypoint.core.calendar.CalendarFetcher
import io.github.dl4p1n.waypoint.core.calendar.CalendarHttp
import io.github.dl4p1n.waypoint.core.calendar.HttpAnswer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * One GET over HttpURLConnection, which needs no new library (docs/design/general-calendar-plan.md 2.8): no redirects
 * followed (CalendarFetcher follows them itself, https only), no cookies, no caches, and at most [maxBytes] read.
 * It only ever opens the address it's given, which is one the user pasted, and never logs it.
 */
class UrlConnectionHttp : CalendarHttp {
  override fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer {
    val connection = URL(url).openConnection() as? HttpsURLConnection ?: throw IOException("not https")
    try {
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.connectTimeout = CalendarFetcher.TIMEOUT.toMillis().toInt()
      connection.readTimeout = CalendarFetcher.TIMEOUT.toMillis().toInt()
      connection.requestMethod = "GET"
      headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
      val status = connection.responseCode
      val answerHeaders = connection.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.lastOrNull().orEmpty() }
      if (status !in 200..299) return HttpAnswer(status, answerHeaders, null)
      if (connection.contentLengthLong > maxBytes) return HttpAnswer(status, answerHeaders, null)
      val out = ByteArrayOutputStream()
      connection.inputStream.use { input ->
        val chunk = ByteArray(64 * 1024)
        while (true) {
          val read = input.read(chunk)
          if (read < 0) break
          if (out.size() + read > maxBytes) return HttpAnswer(status, answerHeaders, null)
          out.write(chunk, 0, read)
        }
      }
      return HttpAnswer(status, answerHeaders, out.toByteArray())
    } finally {
      connection.disconnect()
    }
  }
}
