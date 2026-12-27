package io.github.dl4p1n.waypoint.core.capture

import io.github.dl4p1n.waypoint.core.ItemKind
import kotlinx.datetime.LocalDateTime

/**
 * Whether a typed line asks for one thing and nothing else, and where a line that holds several can be cut. A port of
 * the PC's OneRequest.cs, with the same patterns, so both tell the same lines apart. The shared cases in
 * tests/vectors/quick-capture-several.json hold both to that. Only a line that surely is several is cut: "remind me to
 * buy milk and eggs at 6pm" is one, and "dentist friday 3pm and gym saturday at 9am" is two.
 */
internal object OneRequest {
  /** Stands in the line where the plain reading took words out, such as "remind me to" and "at 5pm". */
  private const val TAKEN = '\u0001'

  private enum class Said {
    /** A time with no day, so it's the next time that comes round. */
    Time,
    Day,
    Due,
  }

  private data class Part(val text: String, val said: Said, val timed: Boolean)

  private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

  private const val ABBREVIATIONS = "dr|mr|mrs|ms|prof|st|ave|ch|pg|pp|no|vs|etc|jr|sr|apt|dept|[a-z]"

  /** "Dr." and "ch." end nothing. */
  private val endsInAbbreviation = rx("""\b(?:$ABBREVIATIONS)$""")

  /** "Hey, can you", "also" and "thanks", which ask for nothing themselves. */
  private val politeness =
    rx("""^(?:(?:hey|hi|ok|okay|please|pls|also|and|oh|(?:can|could|would|will)\s+you|waypoint)[\s,.!]+)+|[\s,.!]+(?:please|pls|thanks|thank\s+you|thx|ok|okay)[\s.!?]*$""")

  /** A day or time said before the request itself: "tomorrow at 5pm, remind me to". */
  private val opening = Regex("""^[\s,.:!$TAKEN-]+""")

  /** The words around "remind me", which say nothing of when. */
  private val asking = rx("""^\W*(?:please|remind|me|reminder|to|about|that)\W*$""")
  private val saysWhenTwice = Regex("""$TAKEN[\s\S]*\w[\s\S]*$TAKEN""")
  private val dayOfAnother = rx("""$TAKEN[\s\S]*\b(?:for|before|after|about|until|till|since)\s+(?:[^\s$TAKEN]+\s+){1,5}$TAKEN""")
  private val endsWithTime = rx("""(?:\bat\s+\d{1,2}(?::\d{2})?|\d:\d{2}|\d\s*[ap]\.?\s?m|\bnoon|\bmidnight)\W*$""")
  private val whose = Regex("""\b\w+'s\b""")

  /** A sentence that ends with more after it. */
  private val sentenceStop = Regex("""[.!?]+\s+\S""")

  /** Words that start another thing. */
  private val otherStops = rx("""[!?;]\s*\S|\s[-\u2013\u2014]+\s|\u2014|\bnote\s*:|\b(?:but|also|remind|reminder)\b""")

  /** More said after the day or time, unless it's plainly still about the same thing: "at 5pm about the form". */
  private val afterTaken =
    rx("""$TAKEN\W*(?!\W|(?:about|with|for|from|before|after|if|when|while|because|until|till|in|into|onto|at|on|of|off|by|during|to|using|through|unless|via|near|room|(?:morning|afternoon|evening|night)$|so\s+(?:i|we|that))\b)\S""")

  /** "My daily pill": the word taken out was part of the thing's name. */
  private val endsInOwner = rx("""\b(?:my|the|a|an|our|his|her|their|your)\s$""")

  /** A command run on from the words before it with nothing between: "start dinner delete the dentist reminder". */
  private val strayCommand = rx("""(?:add|delete|cancel|remove|buy|undo|reschedule|spent|paid)\b""")
  private val endsInWord = Regex("""\w\s$""")
  private val leadsToCommand = rx("""\b(?:to|go|and|or|not|then|the|a|an|my|our|your|please|help)\s$""")
  private val joins = rx("""\s*(?:[,&+/]|\b(?:and|then|plus)\b)\s*""")

  /** Where one thing may end and the next begin. "But" isn't one, since what follows it changes what came before. */
  private val cuts = rx("""(?:[.!]+\s+|\s*[,;]\s*|\s*\n\s*)(?:(?:and|also|then|plus)\s+)*|\s+(?:and|also|plus)\s+(?:(?:also|then)\s+)*""")
  /** As [cuts], with "but", for [firstOfSeveral], which only picks what to keep and cuts nothing up. */
  private val looseCuts = rx("""(?:[.!]+\s+|\s*[,;]\s*|\s*\n\s*)(?:(?:and|also|then|plus|but)\s+)*|\s+(?:and|also|plus|but)\s+(?:(?:also|then)\s+)*""")
  private val remindMeTo = rx("""^remind\s+me\s+to\b""")

  /** A part that is a time with am or pm and nothing else: "8pm", "at 8:30 pm". */
  private val onlyTime = rx("""^(?:at\s+)?(\d{1,2}(?::\d{2})?\s*[ap]\.?m\.?|noon|midnight)$""")

  /** A time and then more, which may be the day: "8pm tomorrow", "at midnight on friday". */
  private val timeThenDay = rx("""^(?:at\s+)?(\d{1,2}(?::\d{2})?\s*[ap]\.?m\.?|noon|midnight)\s+(\S.*)$""")
  /** A part that starts with a time, before any thing is named. */
  private val timeFirst = rx("""^(?:at\s+)?(?:\d{1,2}(?::\d{2})?\s*[ap]\.?m\b|noon\b|midnight\b)""")
  private val timeSaid = rx("""\b(?:\d{1,2}(?::\d{2})?\s*[ap]\.?m\b\.?|noon\b|midnight\b)""")

  /** A time that has gone by whenever in a day it's read: midnight, however it's written. */
  private val atMidnight = rx("""\bmidnight\b|\b12(?::0[01])?\s*a\.?m\b\.?|\b0?0:0[01]\b""")

  /** "No wait, saturday" takes back something said before it. */
  private val takenBack = rx("""\b(?:actually|instead|wait|sorry|nope|no|never\s*mind|scratch|not|cancel)\b|n['\u2019]t\b""")

  /** Words for something named in another part of the message. */
  private val refers = rx("""\b(?:it|its|that|them|those|these|her|him|he|she|they|then|there)\b""")

  /** The marks a word ends with, which may end a sentence. */
  private val trailing = Regex("""[,.;:!?]*$""")
  private val halfOfDay = rx("""[ap]\.\s?m\.$""")

  /** What a thing is for, about or in, which isn't part of its name. */
  private val tail = rx("""\s+(?:about|with|for|from|at|on|in|to|of|before|after)\b.*$""")

  /** Words that tell of something rather than name it: "rent is due", "I spent $12". */
  private val statement =
    rx("""\b(?:is|are|was|were|am|i|we|he|she|they|it|\w+'(?:s\s+(?:due|at|on|in|not|been)|ve|re|ll|d|m)|due|needs?|has|have|had|will|should|must|can|can't|don't|didn't|spent|paid|got|went|said|came|left|lost|broke|ran|moved)\b|\$""")

  /** What Waypoint is told to do, even alone. */
  private val command = rx("""^(?:add|cancel|delete|remove|undo|stop|skip|move|reschedule|rename|clear|note|log|mark|put|buy)\b""")
  private val listVerb =
    rx("""^(?:buy|get|grab|pick|bring|pack|order|return|take|call|text|email|e-mail|message|meet|ask|invite|feed|turn|hand|drop|finish|submit|send|print|read|review|study|clean|wash|pay|water|check|do|write)\b""")
  private val determiner = rx("""^(?:the|my|a|an|some|our|his|her|their|your|this|that|these|those|both|more|\d+|(?:dr|mr|mrs|ms|prof)\.?)\s""")

  /** How something to do begins. A few are things too ("water", "drink"), and those stay as one. */
  private val verb =
    rx("""^(?:answer|apply|ask|bake|be|begin|book|bring|brush|build|call|change|charge|check|clean|close|collect|come|confirm|cook|copy|cut|deposit|do|download|draft|drink|drive|drop|dry|eat|edit|email|e-mail|empty|exercise|fax|feed|fetch|figure|file|fill|find|finish|fix|fold|follow|get|give|go|grab|hand|hang|help|install|iron|join|keep|leave|let|listen|load|lock|look|mail|make|meet|message|mop|mow|open|order|organi[sz]e|pack|pay|phone|pick|plan|play|plug|post|practice|prep|prepare|print|read|refill|register|renew|reply|request|research|reserve|return|review|ride|run|save|scan|schedule|see|sell|send|set|shave|ship|shop|show|shower|shut|sign|sort|start|study|submit|sweep|switch|take|talk|tell|text|throw|tidy|transfer|try|turn|unload|unplug|update|upload|use|vacuum|visit|wait|wake|walk|wash|watch|water|wear|wipe|work|wrap|write)\b""")
  private val whiteSpace = Regex("""\s+""")

  /** Just after one midnight, and just before the next: a time alone has gone by then, and a day hasn't moved. */
  private val early = LocalDateTime(2026, 1, 5, 0, 1, 0)
  private val late = LocalDateTime(2026, 1, 5, 23, 59, 0)
  private val morning = LocalDateTime(2026, 1, 5, 9, 0, 0)

  /**
   * Whether [typed] asks for one thing. [title] is what the plain reading left of it as the title: the words it hasn't
   * are the day, the time and "remind me".
   */
  fun isOne(typed: String, title: String): Boolean {
    val said = politeness.replace(typed.replace('\u2019', '\''), "")
    val name = politeness.replace(title.replace('\u2019', '\''), "")
    // "Remind me in 20 minutes" has nothing in it but when, so all of it is the title.
    if (bare(said) == bare(name)) return true

    // The plain reading takes one day and one time, so one that's still in the title belongs to something else.
    // "Today's reading" only says which reading.
    val left = (QuickCapture.parse(whose.replace(name, "its"), morning) as? CaptureResult.Added)?.capture ?: return false
    if (left.date != null || left.time != null || left.recurrence != null || left.repeatMinutes != null) return false

    var line = withoutTaken(said, name) ?: return false

    // "Remind me at 6 to buy eggs the essay is due friday": the first day or time said isn't the one it's due.
    if (saysWhenTwice.containsMatchIn(line) && statement.containsMatchIn(line)) return false

    // "Study at 7pm for the exam on friday": the day may be the exam's. With the day first, a time at the end is the item's.
    if (dayOfAnother.containsMatchIn(line) && !endsWithTime.containsMatchIn(said)) return false

    line = opening.replace(line, "").trimEnd(' ', ',', '.', '!', '?', TAKEN)
    if (stops(line) || saysMoreAfterTaken(line) || hasStrayCommand(line)) return false

    val parts = joins.split(line)
    val isList = listVerb.containsMatchIn(parts[0])
    return parts.drop(1).all { isMoreOfTheSame(it, isList) }
  }

  /**
   * The separate things in a message, when each is surely one and says for itself when it is: "take out the trash at
   * 7pm, and the essay is due friday". Null when it can't be told where one ends or which day belongs to what, as in
   * "dentist friday at 3 and gym at 5".
   */
  fun apart(typed: String): List<String>? {
    if (takenBack.containsMatchIn(typed)) return null

    // Every place the message could be cut, as where the part before ends and the next one starts.
    val places = mutableListOf(0 to 0)
    places += cutsIn(typed)
    places += typed.length to typed.length
    if (places.size < 3 || places.size > 12) return null

    // "Remind me to call mom at 5pm and to pay rent on the 1st": the second "to" is still what to be reminded of.
    val reminds = remindMeTo.containsMatchIn(politeness.replace(typed, ""))
    val parts = mutableListOf<Part>()

    // Where the thing now being said at several times began.
    var chain = 0
    var from = 0
    while (from < places.size - 1) {
      val piece = typed.substring(places[from].second, places[from + 1].first).trim()

      // "Meds at 8am and 8pm": a time and nothing else is the thing before it once more, at that time.
      val again = if (parts.isEmpty()) null else onlyTime.find(piece)?.let { atTime(parts.last().text, it.groupValues[1]) }?.let { text -> stands(text)?.let { Part(text, it.first, it.second) } }
      if (again != null) {
        parts += again
        from++
        continue
      }

      // "Stretch at noon and midnight tomorrow": the day after the last time is for every time of that thing.
      val dated = if (parts.isEmpty()) null else timeThenDay.find(piece)?.let { onDay(parts, chain, it.groupValues[1], it.groupValues[2]) }
      if (dated != null) {
        while (parts.size > chain) parts.removeAt(parts.size - 1)
        parts += dated
        from++
        continue
      }

      // "Stretch at 10am and 3pm on weekdays": a time with no thing of its own goes on with the one before it, so
      // when that can't be worked out it's never a thing by itself.
      if (parts.isNotEmpty() && timeFirst.containsMatchIn(piece)) return null

      // The shortest that stands on its own, so "call mom and dad at 5pm" isn't cut in the middle.
      var to = from + 1
      var found: Part? = null
      while (to < places.size && found == null) {
        var text = typed.substring(places[from].second, places[to].first).trim()
        if (reminds && parts.isNotEmpty() && text.startsWith("to ", ignoreCase = true)) text = "remind me $text"
        found = stands(text)?.let { Part(text, it.first, it.second) }
        to++
      }
      val part = found ?: return null

      // "Call mom at 5 and dad at 6" goes on with the calling, though "dad at 6" could stand.
      val plain = politeness.replace(part.text, "")
      if (parts.isNotEmpty() &&
        (refers.containsMatchIn(plain) ||
          (listVerb.containsMatchIn(remindMeTo.replace(politeness.replace(parts.last().text, ""), "").trimStart()) &&
            !verb.containsMatchIn(plain) &&
            !command.containsMatchIn(plain) &&
            !statement.containsMatchIn(plain) &&
            !plain.startsWith("remind", ignoreCase = true)))
      ) {
        return null
      }

      chain = parts.size
      parts += part
      from = to - 1
    }
    if (parts.size < 2) return null

    // A day said once may be for the times beside it too, unless it's only the day something is due, or every time
    // comes before it and what has the day is something else to do, with no time: "call mom at 5pm and pay rent on the 1st".
    val lastTime = parts.indexOfLast { it.said == Said.Time }
    val firstDay = parts.indexOfFirst { it.said == Said.Day }
    val mixed = lastTime >= 0 && firstDay >= 0
    return if (mixed && (lastTime > firstDay || parts.any { it.said == Said.Day && (it.timed || !startsItsOwn(it.text)) })) null else parts.map { it.text }
  }

  /**
   * The first thing of a line that holds several which each say when, though it can't be cut up: "dentist friday at 3"
   * of "dentist friday at 3 and gym at 5". Null when there's no such place to cut, as in "rock and roll concert
   * saturday at 8pm", where only the whole of it says when.
   */
  fun firstOfSeveral(typed: String): String? {
    for ((end, start) in cutsIn(typed, looseCuts)) {
      val first = typed.substring(0, end).trim()
      val rest = typed.substring(start).trim()
      if (first.isNotEmpty() && rest.isNotEmpty() && saysWhen(first)) return first.takeIf { saysWhen(rest) }
    }
    return null
  }

  private fun saysWhen(text: String): Boolean {
    val read = (QuickCapture.parse(text, early) as? CaptureResult.Added)?.capture ?: return false
    return read.date != null || read.time != null || read.recurrence != null || read.repeatMinutes != null
  }

  /** The text with the one time said in it changed to [time], or null when it says none or several. */
  private fun atTime(text: String, time: String): String? {
    val said = timeSaid.findAll(text).toList()
    return if (said.size == 1) text.replaceRange(said[0].range, time) else null
  }

  /**
   * The parts from [chain] on, which are one thing at several times, and that thing once more at [time], all on [day].
   * Null unless each of them had a time and no day, and the words are a day and nothing else.
   */
  private fun onDay(parts: List<Part>, chain: Int, time: String, day: String): List<Part>? {
    val last = atTime(parts.last().text, time) ?: return null
    val texts = parts.drop(chain).map { it.text } + last
    return texts.mapIndexed { index, old ->
      val text = "$old $day"
      val said = stands(text)
      if ((index < texts.size - 1 && parts[chain + index].said != Said.Time) || said != (Said.Day to true) || titleOf(text) != titleOf(old)) return null
      Part(text, Said.Day, true)
    }
  }

  private fun titleOf(text: String): String = (QuickCapture.parse(text, early) as? CaptureResult.Added)?.capture?.title ?: ""

  /** Whether a part begins something of its own to do, as "pay rent" and "remind me to" do and "dinner" doesn't. */
  private fun startsItsOwn(part: String): Boolean {
    val plain = politeness.replace(part, "")
    return plain.startsWith("remind", ignoreCase = true) || verb.containsMatchIn(plain) || command.containsMatchIn(plain)
  }

  /** When a part of a message is and whether it says a time, or null if it isn't surely one thing with its own day or time. */
  private fun stands(text: String): Pair<Said, Boolean>? {
    val first = (QuickCapture.parse(text, early) as? CaptureResult.Added)?.capture ?: return null
    if ((first.date == null && first.recurrence == null) || bare(text) == bare(first.title) || !isOne(text, first.title)) return null
    if (QuickCapture.parse(text, late) !is CaptureResult.Added) return null
    val said =
      when {
        first.kind == ItemKind.Deadline -> Said.Due
        first.recurrence == null && isTimeAlone(text) -> Said.Time
        else -> Said.Day
      }
    return said to (first.time != null)
  }

  /**
   * Whether a part's day is only the next time its time comes round. Midnight has gone by at both readings, so it would
   * look like a day of its own: noon is read in its place.
   */
  private fun isTimeAlone(text: String): Boolean {
    val probe = atMidnight.replace(text, "noon")
    val first = (QuickCapture.parse(probe, early) as? CaptureResult.Added)?.capture?.date
    val second = (QuickCapture.parse(probe, late) as? CaptureResult.Added)?.capture?.date
    return first == early.date && second != null && second > early.date
  }

  /** Every place a message could be cut, in order. A stop after "Dr." isn't one. */
  private fun cutsIn(typed: String, cuts: Regex = this.cuts): List<Pair<Int, Int>> {
    val found = mutableListOf<Pair<Int, Int>>()
    var at = 0
    while (at <= typed.length) {
      val match = cuts.find(typed, at) ?: break
      val start = match.range.first
      if (typed[start] in ".!" && endsInAbbreviation.containsMatchIn(typed.substring(0, start))) {
        at = start + 1
        continue
      }
      found += start to match.range.last + 1
      at = maxOf(match.range.last + 1, start + 1)
    }
    return found
  }

  /** Whether a sentence ends with more after it, or words start another thing. */
  private fun stops(line: String): Boolean {
    if (otherStops.containsMatchIn(line)) return true
    var at = 0
    while (at <= line.length) {
      val match = sentenceStop.find(line, at) ?: return false
      if (!endsInAbbreviation.containsMatchIn(line.substring(0, match.range.first))) return true
      at = match.range.first + 1
    }
    return false
  }

  private fun saysMoreAfterTaken(line: String): Boolean =
    afterTaken.findAll(line).any { !endsInOwner.containsMatchIn(line.substring(0, it.range.first)) }

  private fun hasStrayCommand(line: String): Boolean =
    strayCommand.findAll(line).any {
      val before = line.substring(0, it.range.first)
      endsInWord.containsMatchIn(before) && !leadsToCommand.containsMatchIn(before)
    }

  /** The line with [TAKEN] for each run of words the title hasn't, or null when the two can't be matched up. */
  private fun withoutTaken(typed: String, title: String): String? {
    val left = ArrayDeque(bare(title))
    val line = StringBuilder()
    val run = mutableListOf<String>()

    fun endRun(isLast: Boolean): Boolean {
      // "Gym at 5 remind me friday to bring shoes": what comes before and after a "remind me" are two things.
      if (run.isNotEmpty() && line.isNotEmpty() && !isLast && run.any { it.startsWith("remind", ignoreCase = true) }) return false
      if (run.isNotEmpty()) {
        // The stop of "p.m." ends no sentence, though the word after it is still looked at.
        val end = if (halfOfDay.containsMatchIn(run.last())) "" else trailing.find(run.last())?.value ?: ""
        if (!run.all { asking.containsMatchIn(it) }) line.append(TAKEN)
        line.append(end).append(' ')
        run.clear()
      }
      return true
    }

    for (word in words(typed)) {
      val plain = bare(word)
      if (plain.isNotEmpty() && left.isNotEmpty() && left.first() == plain[0]) {
        left.removeFirst()
        if (!endRun(isLast = false)) return null
        line.append(word).append(' ')
      } else {
        run += word
      }
    }
    return if (left.isEmpty() && endRun(isLast = true)) line.toString() else null
  }

  private fun words(text: String): List<String> = text.split(whiteSpace).filter { it.isNotEmpty() }

  /** The words of a text in lower case, each without the marks around it. */
  private fun bare(text: String): List<String> =
    words(text).map { it.trim(',', '.', '!', '?', ':', ';', '"', '\'', '(', ')').lowercase() }.filter { it.isNotEmpty() }

  /**
   * Whether what follows "and" or a comma only goes on with the thing before it, as "eggs" and "my sister" do, and
   * isn't something else to do or to know. [isList] is whether the request is one that's often of several things.
   */
  private fun isMoreOfTheSame(part: String, isList: Boolean): Boolean {
    val text = part.replace(TAKEN, ' ').trim(' ', ',', '.', '!', '?')
    if (text.isEmpty()) return true
    val thing = tail.replace(text, "").trim()
    val count = thing.split(' ').count { it.isNotEmpty() }
    if (count == 0 || count > 3 || statement.containsMatchIn(text) || command.containsMatchIn(text)) return false
    return count == 1 || (!verb.containsMatchIn(thing) && (isList || determiner.containsMatchIn(thing)))
  }
}
