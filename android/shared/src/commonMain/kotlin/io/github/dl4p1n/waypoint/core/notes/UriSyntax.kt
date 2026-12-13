package io.github.dl4p1n.waypoint.core.notes

/**
 * Reads a URI the way java.net.URI's parser does (RFC 2396 with Java's own allowances), in plain Kotlin so the
 * iPhone gets the same answers. It only says whether the text parses and, if it's absolute, its scheme; the notes use
 * that to decide which links are safe and when a typed address already has a scheme. UriSyntaxTest on the JVM checks
 * it against java.net.URI itself.
 */
internal object UriSyntax {
  /** The scheme, as written, of a URI that parses and is absolute; null when it doesn't parse or has no scheme. */
  fun absoluteScheme(text: String): String? =
    when (val parsed = parse(text)) {
      null -> null
      else -> parsed.ifEmpty { null }
    }

  /** True when java.net.URI would accept the text. */
  fun parses(text: String): Boolean = parse(text) != null

  // Character classes, as java.net.URI names them.
  private const val ALPHA = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
  private const val DIGIT = "0123456789"
  private const val ALPHANUM = ALPHA + DIGIT
  private const val MARK = "-_.!~*'()"
  private const val UNRESERVED = ALPHANUM + MARK
  private const val RESERVED = ";/?:@&=+$,[]"
  private const val URIC = RESERVED + UNRESERVED
  private const val PCHAR = "$UNRESERVED:@&=+$,"
  private const val PATH = "$PCHAR;/"
  private const val REG_NAME = "$UNRESERVED$,;:@&=+"
  private const val USERINFO = "$UNRESERVED;:&=+$,"
  private const val SERVER = "$USERINFO$ALPHANUM-.:@[]"
  private const val SCHEME = "$ALPHANUM+-."

  /** The scheme ("" for a relative URI), or null when the text doesn't parse. */
  private fun parse(text: String): String? {
    val n = text.length
    val colon = scanTo(text, 0, n, "/?#", ':')
    var p = 0
    var scheme = ""
    if (colon >= 0 && colon < n && text[colon] == ':') {
      if (colon == 0) return null
      if (text[0] !in ALPHA) return null
      for (i in 1 until colon) if (text[i] !in SCHEME) return null
      scheme = text.substring(0, colon)
      p = colon + 1
      if (p < n && text[p] == '/') {
        p = hierarchical(text, p, n) ?: return null
      } else {
        val q = scanTo(text, p, n, "#", null)
        if (q == p) return null
        if (!allEscaped(text, p, q, URIC)) return null
        p = q
      }
    } else {
      p = hierarchical(text, 0, n) ?: return null
    }
    if (p < n && text[p] == '#') {
      if (!allEscaped(text, p + 1, n, URIC)) return null
      p = n
    }
    return if (p == n) scheme else null
  }

  /** The hierarchical part from [start]: [//authority][path][?query]. Gives where it ends, or null. */
  private fun hierarchical(text: String, start: Int, n: Int): Int? {
    var p = start
    if (text.startsWith("//", p)) {
      p += 2
      val q = scanTo(text, p, n, "/?#", null)
      if (q > p) {
        if (!authority(text, p, q)) return null
      } else if (q >= n) {
        return null
      }
      p = q
    }
    val pathEnd = scanTo(text, p, n, "?#", null)
    if (!allEscaped(text, p, pathEnd, PATH)) return null
    p = pathEnd
    if (p < n && text[p] == '?') {
      val q = scanTo(text, p + 1, n, "#", null)
      if (!allEscaped(text, p + 1, q, URIC)) return null
      p = q
    }
    return p
  }

  /** An authority parses as a registry name, or as user@host:port when it has characters only a server allows. */
  private fun authority(text: String, start: Int, end: Int): Boolean {
    if (allEscaped(text, start, end, REG_NAME)) return true
    // Java lets a bare % through here, for an IPv6 address's zone ("[fe80::1%en0]").
    return allEscaped(text, start, end, "$SERVER%") && server(text.substring(start, end))
  }

  /** user@host:port, where only an IPv6 host in brackets needs this (everything else is a registry name). */
  private fun server(authority: String): Boolean {
    val at = authority.lastIndexOf('@')
    val hostPort = if (at >= 0) authority.substring(at + 1) else authority
    if (at >= 0 && !allEscaped(authority, 0, at, USERINFO)) return false
    if (!hostPort.startsWith("[")) return false
    val close = hostPort.indexOf(']')
    if (close < 0) return false
    if (!ipv6(hostPort.substring(1, close))) return false
    val rest = hostPort.substring(close + 1)
    return rest.isEmpty() || rest[0] == ':' && rest.drop(1).all { it in DIGIT }
  }

  /** An IPv6 address as java.net.URI accepts one: up to eight hex groups, one "::", and an IPv4 tail. */
  private fun ipv6(reference: String): Boolean {
    val zone = reference.indexOf('%')
    if (zone >= 0 && !reference.substring(zone + 1).let { it.isNotEmpty() && it.all { c -> c in "${ALPHANUM}_." } }) return false
    val address = if (zone >= 0) reference.substring(0, zone) else reference
    if (address.isEmpty()) return false
    val doubleColons = Regex("::").findAll(address).count()
    if (doubleColons > 1) return false
    val parts = address.split(':')
    var groups = 0
    for ((i, part) in parts.withIndex()) {
      when {
        part.isEmpty() -> {
          val edge = i == 0 || i == parts.lastIndex
          if (edge && doubleColons == 0) return false
        }
        i == parts.lastIndex && part.contains('.') -> {
          if (!ipv4(part)) return false
          groups += 2
        }
        part.length <= 4 && part.all { it in DIGIT || it in "abcdefABCDEF" } -> groups++
        else -> return false
      }
    }
    return if (doubleColons == 1) groups < 8 else groups == 8
  }

  private fun ipv4(address: String): Boolean {
    val parts = address.split('.')
    return parts.size == 4 && parts.all { it.isNotEmpty() && it.length <= 3 && it.all { c -> c in DIGIT } && it.toInt() <= 255 }
  }

  /**
   * True when every character from [start] to [end] is in [allowed], a %XX escape, or (as Java allows) a character
   * above U+0080 that's neither a space nor a control character.
   */
  private fun allEscaped(text: String, start: Int, end: Int, allowed: String): Boolean {
    var i = start
    while (i < end) {
      val c = text[i]
      when {
        c != '\u0000' && c.code < 128 && c in allowed -> i++
        c == '%' && i + 2 < end && isHex(text[i + 1]) && isHex(text[i + 2]) -> i += 3
        c.code > 128 && !isSpaceChar(c) && !c.isISOControl() -> i++
        else -> return false
      }
    }
    return true
  }

  private fun isHex(c: Char) = c in DIGIT || c in "abcdefABCDEF"

  /** Character.isSpaceChar: the Unicode space, line and paragraph separators. */
  private fun isSpaceChar(c: Char) =
    c.category == CharCategory.SPACE_SEPARATOR || c.category == CharCategory.LINE_SEPARATOR || c.category == CharCategory.PARAGRAPH_SEPARATOR

  /** The first index from [start] holding [stop], unless one of [before] comes first; -1 then, or [end] if neither. */
  private fun scanTo(text: String, start: Int, end: Int, before: String, stop: Char?): Int {
    for (i in start until end) {
      val c = text[i]
      if (stop != null && c == stop) return i
      if (c in before) return if (stop == null) i else -1
    }
    return if (stop == null) end else -1
  }
}
