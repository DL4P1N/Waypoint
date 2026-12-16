package io.github.dl4p1n.waypoint.look

/**
 * Waypoint's look, shared by both phones: the five backgrounds of shared/look/themes.json, value for value, and the
 * accents picked beside them. Colours are 0xAARRGGBB numbers so this stays free of Compose; each app turns them into
 * its own colour type. The shared tests read themes.json and check every value here matches it, so change the two
 * together (and the PC's copy, which reads the same file).
 */
enum class Accent(
  /** The name the PC saves and shows: "gray", "blue", "amber", "teal", "mono". */
  val key: String,
) {
  Gray("gray"),
  Blue("blue"),
  Amber("amber"),
  Teal("teal"),
  Mono("mono");

  companion object {
    val Default = Gray

    /** The accent saved under [key], or gray for anything else, as the PC does. */
    fun find(key: String?): Accent = entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: Default
  }
}

/** One background: the page, its panels, its words and marks, and its own shade of every accent. */
class Background(
  /** The saved name: "black", "graphite", "midnight", "light", "sepia". */
  val name: String,
  /** The name shown in Settings, Look. */
  val label: String,
  /** A dark page, so the system bars get light icons. */
  val dark: Boolean,
  val background: Long,
  val surface: Long,
  val surfaceHover: Long,
  val rule: Long,
  val inputBorder: Long,
  val primaryText: Long,
  val secondaryText: Long,
  val quietText: Long,
  val focusOutline: Long,
  val scrollThumb: Long,
  val scrollThumbHover: Long,
  val urgent: Long,
  val soon: Long,
  val money: Long,
  val onAccent: Long,
  /** This page's shade of each accent. */
  val accents: Map<Accent, Long>,
) {
  fun accent(accent: Accent): Long = accents.getValue(accent)

  /** Behind dialogs, sheets and the open page list: black at 60% on a dark page, 40% on a light one. */
  val scrim: Long
    get() = if (dark) 0x99000000 else 0x66000000

  override fun toString() = name
}

/** A background with an accent: every colour a screen draws. */
class Look(val background: Background = Backgrounds.Default, val accent: Accent = Accent.Default) {
  val accentColor: Long get() = background.accent(accent)

  /** Mono turns the due-today mark into the words colour, as the PC's mono theme turns it white on black. */
  val urgent: Long get() = if (accent == Accent.Mono) background.primaryText else background.urgent

  val soon: Long get() = background.soon

  /** Mono greys the money mark: the PC's light grey on black, the page's detail colour on the others. */
  val money: Long
    get() = if (accent != Accent.Mono) background.money else if (background === Backgrounds.Black) 0xFFC8C8C8 else background.secondaryText
}

object Backgrounds {
  val Black =
    Background(
      name = "black", label = "Black", dark = true,
      background = 0xFF000000, surface = 0xFF121212, surfaceHover = 0xFF1E1E1E, rule = 0xFF2A2A2A,
      inputBorder = 0xFF7A7A7A, primaryText = 0xFFFFFFFF, secondaryText = 0xFFB8B8B8, quietText = 0xFF9A9A9A,
      focusOutline = 0xFFFFFFFF, scrollThumb = 0xFF484848, scrollThumbHover = 0xFF666666,
      urgent = 0xFFFF7A70, soon = 0xFFFFFFFF, money = 0xFF6FD08C, onAccent = 0xFF000000,
      accents = accents(gray = 0xFFD0D0D0, blue = 0xFF6CB2FF, amber = 0xFFFFB547, teal = 0xFF4FD1C5, mono = 0xFFFFFFFF),
    )

  val Graphite =
    Background(
      name = "graphite", label = "Graphite", dark = true,
      background = 0xFF1C1C1E, surface = 0xFF2A2A2D, surfaceHover = 0xFF353539, rule = 0xFF3A3A3E,
      inputBorder = 0xFF808086, primaryText = 0xFFF2F2F2, secondaryText = 0xFFC2C2C7, quietText = 0xFFA3A3A9,
      focusOutline = 0xFFFFFFFF, scrollThumb = 0xFF55555A, scrollThumbHover = 0xFF707076,
      urgent = 0xFFFF8A80, soon = 0xFFF2F2F2, money = 0xFF74D592, onAccent = 0xFF000000,
      accents = accents(gray = 0xFFD0D0D0, blue = 0xFF7DBBFF, amber = 0xFFFFBB55, teal = 0xFF5AD6CA, mono = 0xFFF2F2F2),
    )

  val Midnight =
    Background(
      name = "midnight", label = "Midnight", dark = true,
      background = 0xFF0B1220, surface = 0xFF152033, surfaceHover = 0xFF1D2A41, rule = 0xFF24324A,
      inputBorder = 0xFF7586A6, primaryText = 0xFFEAF0FA, secondaryText = 0xFFB4C0D4, quietText = 0xFF97A5BD,
      focusOutline = 0xFFFFFFFF, scrollThumb = 0xFF3A4A66, scrollThumbHover = 0xFF55678A,
      urgent = 0xFFFF8A80, soon = 0xFFEAF0FA, money = 0xFF74D592, onAccent = 0xFF000000,
      accents = accents(gray = 0xFFC8D0DC, blue = 0xFF7DBBFF, amber = 0xFFFFBB55, teal = 0xFF5AD6CA, mono = 0xFFEAF0FA),
    )

  val Light =
    Background(
      name = "light", label = "Light", dark = false,
      background = 0xFFFFFFFF, surface = 0xFFF2F2F2, surfaceHover = 0xFFE6E6E6, rule = 0xFFD6D6D6,
      inputBorder = 0xFF8A8A8A, primaryText = 0xFF111111, secondaryText = 0xFF4A4A4A, quietText = 0xFF5E5E5E,
      focusOutline = 0xFF000000, scrollThumb = 0xFFBDBDBD, scrollThumbHover = 0xFF9E9E9E,
      urgent = 0xFFC62828, soon = 0xFF111111, money = 0xFF1B7F3B, onAccent = 0xFFFFFFFF,
      accents = accents(gray = 0xFF555555, blue = 0xFF1F5FBF, amber = 0xFF8A5A00, teal = 0xFF00756B, mono = 0xFF111111),
    )

  val Sepia =
    Background(
      name = "sepia", label = "Sepia", dark = false,
      background = 0xFFF5EEDC, surface = 0xFFEDE3CC, surfaceHover = 0xFFE4D8BC, rule = 0xFFD8CBB0,
      inputBorder = 0xFF8C7A62, primaryText = 0xFF2B2118, secondaryText = 0xFF54453A, quietText = 0xFF5E4E3E,
      focusOutline = 0xFF2B2118, scrollThumb = 0xFFC7B794, scrollThumbHover = 0xFFA89773,
      urgent = 0xFFA8231B, soon = 0xFF2B2118, money = 0xFF2E6B35, onAccent = 0xFFFFFFFF,
      accents = accents(gray = 0xFF5A4E42, blue = 0xFF2A5A9E, amber = 0xFF7A4E00, teal = 0xFF0F6B61, mono = 0xFF2B2118),
    )

  /** In themes.json's order, which is the order Settings shows them. */
  val all: List<Background> = listOf(Black, Graphite, Midnight, Light, Sepia)

  val Default = Black

  /** The background saved under [name], or black for anything else. */
  fun find(name: String?): Background = all.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: Default

  private fun accents(gray: Long, blue: Long, amber: Long, teal: Long, mono: Long) =
    mapOf(Accent.Gray to gray, Accent.Blue to blue, Accent.Amber to amber, Accent.Teal to teal, Accent.Mono to mono)
}
