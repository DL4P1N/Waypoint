package io.github.dl4p1n.waypoint.core.notes

/**
 * What one line of the formatted note editor is, as on the PC (MarkdownLines.cs). Code and raw blocks can cover
 * several lines of Markdown.
 */
enum class LineKind {
  Text,
  Heading,
  Item,

  /** A line inside a list item that isn't its first, written indented under it. */
  More,
  Quote,
  Code,

  /** Markdown the editor can't show as formatting, such as a table or HTML. Kept exactly as it was. */
  Raw,
  Rule;

  val isTextLike: Boolean
    get() = this == Text || this == Heading || this == Item || this == More || this == Quote

  val isAtomic: Boolean
    get() = this == Raw || this == Rule
}

enum class ItemType {
  Bullet,
  Number,
  Task,
}

/** How a run of text is formatted. A link has its address, and a title when the Markdown gave one. */
data class InlineStyle(
  val bold: Boolean = false,
  val italic: Boolean = false,
  val underline: Boolean = false,
  val strike: Boolean = false,
  val code: Boolean = false,
  val link: String? = null,
  val title: String? = null,
) {
  val hasEmphasis: Boolean
    get() = bold || italic || underline || strike

  companion object {
    val Plain = InlineStyle()
  }
}

data class Segment(val text: String, val style: InlineStyle = InlineStyle.Plain)

/**
 * The editor's record of a line: what kind it is, and the Markdown it was loaded from. A line that still writes the
 * same as when it was loaded writes its original Markdown, so opening and saving a note never changes it.
 *
 * Only [indent] and [indentLevel] change in place: they remember the spaces before an item's marker once worked out.
 * A line that has to move under its item ([MarkdownLines.keepNested]) gets a new record.
 */
data class LineInfo(
  val kind: LineKind = LineKind.Text,
  val level: Int = 0,
  val type: ItemType = ItemType.Bullet,
  val checked: Boolean = false,
  val bullet: String = "-",
  val delimiter: Char = '.',
  val number: Int = 1,
  /** The line holds Markdown the editor can't format, so its text is written back as it is, without escaping. */
  val verbatim: Boolean = false,
  /**
   * The line was loaded right under a table or HTML, with no blank line between, and Markdown read them apart. It's
   * the line's shape at that time: once the line is a different kind, Markdown may not read them apart.
   */
  val joinsRaw: String? = null,
  /** A table or HTML loaded right under a line with no blank line between: that line's shape at that time. */
  val rawUnder: String? = null,
  val fence: String? = null,
  val closeFence: String? = null,
  /** The Markdown this came from, exactly. */
  val source: String? = null,
  /** What this would have been written as when it was loaded. While it still writes that, [source] is used. */
  val fresh: String? = null,
  /** The loaded prefix (indent, marker, quote mark), kept while the line's shape is the same. */
  val prefix: String? = null,
  val loadedShape: String? = null,
  /** The line ending that followed this line in the note as loaded: "\n", "\r\n", or "" at the very end. */
  val ending: String? = null,
  /** A blank line Markdown needs right after this one, hidden in the editor: its line ending as loaded. */
  val hiddenBlank: String? = null,
  /** The spaces before an item's marker, or before a line inside an item, valid while [indentLevel] is its level. */
  var indent: String? = null,
  var indentLevel: Int = -1,
  /** The spaces a line of a list was loaded with, gone back to when they fit the item above again. */
  val loadedIndent: String? = null,
  /**
   * Loaded with other spaces than the item it's in asks for, as Markdown lets a line right under an item's text have
   * fewer. It was read as part of the list like that, so it's left like that.
   */
  val loose: Boolean = false,
  /** It's [loose] because it was right under text, so it has to move if it no longer is. */
  val looseUnderText: Boolean = false,
  /** How far Markdown kept inside a list item, such as code, was loaded past where the item's text starts. */
  val inset: Int = 0,
) {
  val shape: String
    get() = "$kind|$level|$type|$checked|$number|$bullet|$delimiter"

  /** Still the kind of line it was loaded as, so it's written with the prefix it was loaded with. */
  val keepsPrefix: Boolean
    get() = prefix != null && loadedShape == shape

  /** A new line of the same kind, as Enter makes: an unchecked item at the same level, with no Markdown yet. */
  fun next(): LineInfo =
    LineInfo(
      kind = kind,
      level = level,
      type = type,
      bullet = bullet,
      delimiter = delimiter,
      number = number + 1,
      indent = indent,
      indentLevel = indentLevel,
    )

  /**
   * A new line put right above this one: an unchecked item taking its place in a numbered list, a normal line above a
   * heading, and otherwise one of the same kind.
   */
  fun before(): LineInfo =
    when (kind) {
      LineKind.Item -> next().copy(number = number)
      LineKind.Heading -> of(LineKind.Text)
      else -> of(kind, level)
    }

  companion object {
    fun of(kind: LineKind, level: Int = 0) = LineInfo(kind = kind, level = level)
  }
}

/** A line or block as parsed: its record, its formatted text, and for code and raw blocks their plain text. */
data class ParsedBlock(val info: LineInfo, val segments: List<Segment>, val text: String = "")
