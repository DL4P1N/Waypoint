package io.github.dl4p1n.waypoint.composeapp

import io.github.dl4p1n.waypoint.calendar.links.CalendarFetcher
import io.github.dl4p1n.waypoint.calendar.links.CalendarHttp
import io.github.dl4p1n.waypoint.calendar.links.CalendarTimeout
import io.github.dl4p1n.waypoint.calendar.links.HttpAnswer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLErrorTimedOut
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskDelegateProtocol
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject
import platform.posix.memcpy

/**
 * One GET with NSURLSession, for calendar links (the shared CalendarLinkReader), as the Android app's UrlConnectionHttp:
 * no redirects followed (CalendarFetcher follows them itself, https only), no cookies, nothing kept on disk, and a 30
 * second wait. It only ever opens the address it's given, which is one the user pasted or one that address sent
 * Waypoint on to, and never logs it: a failure says only that it failed. App Transport Security refuses anything that
 * isn't https as well, since Info.plist asks for no exception.
 *
 * NSURLSession hands the body over whole, so one over [CalendarFetcher.MOST_BYTES] is dropped once it's here rather
 * than cut off as it arrives; an answer that says up front it's bigger is dropped too.
 */
@OptIn(ExperimentalForeignApi::class)
internal class UrlSessionHttp : CalendarHttp {
  // The session keeps its delegate until it's invalidated, and this one lasts as long as the app.
  private val session: NSURLSession by lazy {
    val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration
    configuration.HTTPCookieStorage = null
    configuration.HTTPShouldSetCookies = false
    configuration.URLCache = null
    configuration.requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
    configuration.timeoutIntervalForRequest = CalendarFetcher.TIMEOUT.inWholeSeconds.toDouble()
    configuration.timeoutIntervalForResource = CalendarFetcher.TIMEOUT.inWholeSeconds.toDouble()
    NSURLSession.sessionWithConfiguration(configuration, delegate = NoRedirects(), delegateQueue = null)
  }

  override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpAnswer = suspendCancellableCoroutine { waiting ->
    val address = NSURL.URLWithString(url)
    if (address == null) {
      waiting.resumeWithException(IllegalArgumentException("not an address"))
      return@suspendCancellableCoroutine
    }
    val request = NSMutableURLRequest.requestWithURL(address)
    request.setHTTPMethod("GET")
    for ((name, value) in headers) request.setValue(value, forHTTPHeaderField = name)
    val task =
      session.dataTaskWithRequest(request) { data, response, error ->
        // Called on the session's own queue. Nothing here may throw: it would end the app.
        val answer = response as? NSHTTPURLResponse
        when {
          error != null -> waiting.resumeWithException(if (error.code == NSURLErrorTimedOut) CalendarTimeout() else IllegalStateException("no answer (${error.code})"))
          answer == null -> waiting.resumeWithException(IllegalStateException("no answer"))
          else -> {
            val status = answer.statusCode.toInt()
            val answerHeaders = HashMap<String, String>()
            for ((name, value) in answer.allHeaderFields) answerHeaders[name.toString().lowercase()] = value.toString()
            val tooBig = answer.expectedContentLength > maxBytes || (data != null && data.length.toLong() > maxBytes)
            val body = if (status !in 200..299 || tooBig) null else data?.asBytes() ?: ByteArray(0)
            waiting.resume(HttpAnswer(status, answerHeaders, body))
          }
        }
      }
    waiting.invokeOnCancellation { task.cancel() }
    task.resume()
  }

  private fun NSData.asBytes(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
  }
}

/** Refuses every redirect, so the 3xx answer itself comes back and CalendarFetcher decides where to go. */
private class NoRedirects : NSObject(), NSURLSessionTaskDelegateProtocol {
  override fun URLSession(
    session: NSURLSession,
    task: NSURLSessionTask,
    willPerformHTTPRedirection: NSHTTPURLResponse,
    newRequest: NSURLRequest,
    completionHandler: (NSURLRequest?) -> Unit,
  ) {
    completionHandler(null)
  }
}
