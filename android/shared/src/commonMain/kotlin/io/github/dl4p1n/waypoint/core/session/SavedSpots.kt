package io.github.dl4p1n.waypoint.core.session

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** A saved stopping point, so stopping is a pause and not losing the thread. The PC calls it a handoff. */
data class SavedSpot(
  val id: Long,
  val project: String,
  val stopped: String?,
  val next: String?,
  val links: List<String>,
  val thoughts: List<String>,
  val createdAt: LocalDateTime,
)

/** What the Save my spot form hands over, before it's cleaned up. */
data class SpotForm(val project: String, val stopped: String, val next: String, val links: String, val thoughts: String)

/** A spot ready to store, or the line saying what's missing. */
sealed interface SpotCheck {
  data class Ready(val project: String, val stopped: String?, val next: String?, val links: List<String>, val thoughts: List<String>) : SpotCheck

  data class Problem(val text: String) : SpotCheck
}

/** Save my spot, for both phones, ported from the PC's SaveSpotWindow, SaveSpotByHand, SaveHandoff and TransitionAssist.SpotFor. */
object SavedSpots {
  const val TITLE = "Save my spot"
  const val PROJECT = "Project"
  const val PROJECT_HINT = "Such as Paper #2"
  const val STOPPED = "Stopped at"
  const val STOPPED_HINT = "Where you are right now"
  const val NEXT = "Next step"
  const val NEXT_HINT = "The first thing to do when you come back"
  const val LINKS = "Links, one per line, optional"
  const val THOUGHTS = "Loose thoughts, one per line, optional"
  const val CANCEL = "Cancel"
  const val SAVE = "Save"
  const val NOT_NOW = "Not now"
  const val EMPTY = "Write where you stopped or what's next, then save."
  const val UNNAMED_PROJECT = "My work"
  const val NOT_WAITING = "That spot isn't waiting for a next step anymore."

  /** How long a spot saved with no next step waits for the answer to "What's the next thing to do?", as on the PC. */
  val QUESTION_WINDOW: Duration = 1.hours

  /** A spot older than this is from another time, so starting again doesn't open on it. */
  val SPOT_LIFETIME: Duration = 30.days

  private val linkLike = Regex("""^(https?://|[A-Za-z]:[\\/])""")

  /**
   * Checks the form. Links and thoughts are one per line. Anything that looks like a link is kept as a link, and the
   * rest as thoughts, as on the PC. [activeTask] names the project when the form leaves it empty.
   */
  fun check(form: SpotForm, activeTask: String?): SpotCheck {
    fun clean(text: String) = text.trim().ifEmpty { null }
    fun lines(text: String) = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    val entries = lines(form.links) + lines(form.thoughts)
    val project = clean(form.project)
    val stopped = clean(form.stopped)
    val next = clean(form.next)
    if (project == null && stopped == null && next == null && entries.isEmpty()) return SpotCheck.Problem(EMPTY)

    val links = entries.filter { linkLike.containsMatchIn(it) }
    return SpotCheck.Ready(project ?: activeTask ?: UNNAMED_PROJECT, stopped, next, links, (entries - links.toSet()).distinct())
  }

  /** What it says once saved. */
  fun savedReply(project: String, next: String?): String =
    if (next.isNullOrBlank()) "Saved your spot on $project. What's the next thing to do when you come back?"
    else "Saved your spot on $project. Next time: ${next.trim()}"

  /** Whether saving asked for the next step, so the answer field should show. */
  fun asksForNext(next: String?): Boolean = next.isNullOrBlank()

  /** What it says once the next step is added to the spot that asked for it. */
  fun nextSavedReply(project: String, next: String): String = "Saved. Next time on $project: ${next.trim()}"

  /**
   * The latest saved spot for a task from the last month, or null. It matches when every word of one name is a whole
   * word of the other, ignoring case and punctuation, so "Art" can't match "Start".
   */
  fun spotFor(title: String, newestFirst: List<SavedSpot>, now: LocalDateTime): SavedSpot? {
    val titleWords = words(title)
    return newestFirst.firstOrNull { spot ->
      if (now.toInstant(TimeZone.UTC) - spot.createdAt.toInstant(TimeZone.UTC) > SPOT_LIFETIME || words(spot.project).joinToString("").length < 3 || titleWords.isEmpty()) {
        return@firstOrNull false
      }
      val project = words(spot.project)
      titleWords.containsAll(project) || project.containsAll(titleWords)
    }
  }

  /** One line on where things were left, to show when starting again. */
  fun describe(spot: SavedSpot?): String? = spot?.stopped?.takeIf { it.isNotEmpty() }?.let { "Last time you stopped at: $it." }

  private fun words(text: String): Set<String> =
    text.map { if (it.isLetterOrDigit()) it.lowercaseChar() else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.toSet()
}

/** A list of strings written as a JSON array, the way the PC stores a session's queue and a spot's links. */
object JsonStrings {
  fun write(values: List<String>): String =
    values.joinToString(",", "[", "]") { value ->
      buildString {
        append('"')
        for (c in value) {
          when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
          }
        }
        append('"')
      }
    }

  fun read(text: String?): List<String> {
    if (text.isNullOrBlank()) return emptyList()
    val values = mutableListOf<String>()
    var i = text.indexOf('[') + 1
    while (i < text.length) {
      val c = text[i]
      if (c == '"') {
        val value = StringBuilder()
        i++
        while (i < text.length && text[i] != '"') {
          if (text[i] == '\\' && i + 1 < text.length) {
            i++
            when (val e = text[i]) {
              'n' -> value.append('\n')
              'r' -> value.append('\r')
              't' -> value.append('\t')
              'b' -> value.append('\b')
              'f' -> value.append('\u000C')
              'u' -> {
                value.append(text.substring(i + 1, i + 5).toInt(16).toChar())
                i += 4
              }
              else -> value.append(e)
            }
          } else {
            value.append(text[i])
          }
          i++
        }
        values += value.toString()
      } else if (c == ']') {
        break
      }
      i++
    }
    return values
  }
}
