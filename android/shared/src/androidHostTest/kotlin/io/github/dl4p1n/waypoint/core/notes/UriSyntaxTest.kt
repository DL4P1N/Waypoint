package io.github.dl4p1n.waypoint.core.notes

import java.net.URI
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** UriSyntax reads addresses exactly as java.net.URI does, which the notes used before they moved to shared code. */
class UriSyntaxTest {
  private fun java(text: String): Pair<Boolean, String?> {
    val uri = runCatching { URI(text) }.getOrNull() ?: return false to null
    return true to (if (uri.isAbsolute) uri.scheme else null)
  }

  private fun ours(text: String): Pair<Boolean, String?> = UriSyntax.parses(text) to UriSyntax.absoluteScheme(text)

  private val written =
    listOf(
      "", "https://example.com", "http://example.com/a b", "https://exa mple.com", "mailto:sam@example.com", "mailto:",
      "javascript:alert(1)", "JavaScript:alert(1)", "file:///C:/x", "ftp://x", "example.com", "www.example.com/path?q=1#top",
      "https://", "https:///path", "https://user@host:8080/p?q#f", "https://[::1]:8080/", "https://[fe80::1%25en0]/",
      "https://[1:2:3:4:5:6:7:8]/", "https://[1::2::3]/", "https://[::ffff:192.168.0.1]/", "https://[nothex]/",
      "a:b", "1a:b", ":x", "a b:c", "https://ex%41mple.com/%7e", "https://example.com/%zz", "https://example.com/%4",
      "https://例子.测试/路径", "https://example.com/\u00a0", "https://example.com/\u0080", "https://example.com/\u0081",
      "https://example.com/{x}", "https://example.com/a|b", "https://example.com/a^b", "https://example.com/\"x\"",
      "https://example.com/a\\b", "https://example.com/<x>", "https://example.com/#a#b", "https://example.com/?a?b",
      "#frag", "?query", "//host", "//host/path", "///", "/", "a/b:c", "a:/b", "news:comp.lang.java", "urn:isbn:123",
      "https://example.com:port/", "https://-bad-.example.com/", "https://a_b.example.com/", "x:#", "x:a#b#c",
      "tel:+1-555-0100", "sms:+15550100?body=hi", "https://example.com/\u2028", "https://example.com/\u3000",
    )

  @Test
  fun writtenAddressesAgreeWithJava() {
    val wrong = written.filter { java(it) != ours(it) }.map { "$it: java ${java(it)}, ours ${ours(it)}" }
    assertEquals(emptyList(), wrong)
  }

  @Test
  fun randomAddressesAgreeWithJava() {
    val pieces =
      listOf("http", "https", "mailto", "x", ":", "/", "//", "?", "#", "@", "%", "%41", "%g1", "[", "]", "::1", "a", "Z", "9",
        "-", ".", "_", "~", " ", "\t", "é", "\u00a0", "\u0080", "€", "{", "}", "|", "\\", "^", "`", "\"", "<", ">", "'", "(", ")",
        "*", "!", "$", "&", "+", ",", ";", "=", "example.com", "user:pw", ":8080", "\u0000", "\u2028")
    val random = Random(20261213)
    val wrong =
      List(200_000) { buildString { repeat(random.nextInt(0, 9)) { append(pieces[random.nextInt(pieces.size)]) } } }
        .filter { java(it) != ours(it) }
        .distinct()
        .map { "$it: java ${java(it)}, ours ${ours(it)}" }
    assertEquals(emptyList(), wrong.take(20))
  }
}
