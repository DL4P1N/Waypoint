package io.github.dl4p1n.waypoint.calendar

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import io.github.dl4p1n.waypoint.core.calendar.CalendarCorrections
import io.github.dl4p1n.waypoint.core.calendar.EventGuesser
import io.github.dl4p1n.waypoint.core.calendar.EventType
import io.github.dl4p1n.waypoint.core.calendar.GuessRules
import io.github.dl4p1n.waypoint.core.calendar.SeriesRules
import io.github.dl4p1n.waypoint.core.calendar.TypeRuleScope
import io.github.dl4p1n.waypoint.data.StoredForms
import io.github.dl4p1n.waypoint.data.WaypointDatabase
import io.github.dl4p1n.waypoint.data.calendar.OccurrenceEntity
import io.github.dl4p1n.waypoint.data.calendar.TypeRuleEntity
import kotlinx.datetime.LocalDateTime

/**
 * What a correction said, with Undo, and [also] when the same change can go further ("Also for 2 like it"): Android's
 * ScheduleReply.
 */
class CorrectionReply(val text: String, val undo: (suspend () -> Unit)? = null, val also: AlsoLikeIt? = null)

/** A second action on a correction's bar, which says what it did in a reply of its own. */
class AlsoLikeIt(val label: String, val run: suspend () -> CorrectionReply)

/**
 * A calendar event's What is this? and Remind me before (docs/design/general-calendar-plan.md 2.7 and 3.4) on the shared
 * database, for a phone that uses the shared code (the iPhone so far): the Android app's ScheduleRepository.correct,
 * remindBefore and seriesRemindBefore, rule for rule. Each writes the synced calendar_type_rules row the PC and Android
 * write, so a series typed or hidden here is typed or hidden on every device, and the occurrences this phone has are
 * typed again at once, as the next read would type them.
 *
 * [clock] is the phone's local time; [afterChange] runs after each change (the phone sets its notifications again).
 */
class SeriesCorrections(
  private val db: WaypointDatabase,
  rules: GuessRules,
  private val clock: () -> LocalDateTime,
  private val afterChange: suspend () -> Unit = {},
) {
  private val userRules = rules.userRules
  private val guesser = EventGuesser(rules)

  private fun stem(title: String) = guesser.titleStem(title)

  private fun moment(): String = StoredForms.storeMoment(clock())!!

  /** What is this?: every occurrence of [occurrenceId]'s series is [type] from now on, or hidden when [type] is null. */
  suspend fun correct(occurrenceId: Long, type: EventType?): CorrectionReply? {
    val o = db.calendars().occurrence(occurrenceId) ?: return null
    val calendarId = o.calendarId
    val before = db.calendars().occurrencesOf(calendarId)
    val undoRule = saveRule(calendarId, TypeRuleScope.Series, o.eventUid, type, o.title)
    applyNow(calendarId)
    afterChange()
    val text = if (type == null) CalendarCorrections.hid(o.title) else CalendarCorrections.typed(o.title, type)
    val undo: suspend () -> Unit = {
      undoRule()
      restore(before)
      afterChange()
    }
    val like = CalendarCorrections.likeIt(before.map { it.toTyping() }, o.eventUid, ::stem, SeriesRules.ruled(db.typeRules().liveFor(calendarId).mapNotNull { it.toRule() }))
    val also = if (like > 0) AlsoLikeIt(CalendarCorrections.alsoFor(like)) { alsoLikeIt(calendarId, stem(o.title), o.title, type, like) } else null
    return CorrectionReply(text, undo, also)
  }

  /** Also for N like it: a title rule, so every series with the same title stem is [type] too, or hidden. */
  private suspend fun alsoLikeIt(calendarId: Long, stem: String, title: String, type: EventType?, count: Int): CorrectionReply {
    val before = db.calendars().occurrencesOf(calendarId)
    val undoRule = saveRule(calendarId, TypeRuleScope.Title, stem, type, title)
    applyNow(calendarId)
    afterChange()
    val text = if (type == null) CalendarCorrections.moreHid(count) else CalendarCorrections.moreTyped(count, type)
    return CorrectionReply(text, undo = {
      undoRule()
      restore(before)
      afterChange()
    })
  }

  /** The series' own Remind me before, for the menu's No reminder. Null when it has none. */
  suspend fun seriesRemindBefore(occurrenceId: Long): Int? {
    val o = db.calendars().occurrence(occurrenceId) ?: return null
    return ruleInUse(o.calendarId, o.eventUid)?.remindBefore
  }

  private suspend fun liveRule(calendarId: Long, eventUid: String): TypeRuleEntity? =
    db.typeRules().find(calendarId, TypeRuleEntity.SERIES, eventUid)?.takeIf { it.live }

  /** The series rule that counts for an event with this UID: its own, else the one of the series it was split from ([SeriesRules]). */
  private suspend fun ruleInUse(calendarId: Long, eventUid: String): TypeRuleEntity? =
    liveRule(calendarId, eventUid) ?: SeriesRules.baseOf(eventUid)?.let { liveRule(calendarId, it) }

  /**
   * Remind me before for every occurrence of [occurrenceId]'s series: [minutes] before (or the evening before with
   * [CalendarCorrections.EVENING_BEFORE]), or no reminder with null. The series rule keeps its type and hidden, and the
   * first one of a part split off a series starts from that one's. A rule left with nothing to do goes, unless it keeps
   * the rule of the series it was split from away. Undo puts the rule back as it was.
   */
  suspend fun remindBefore(occurrenceId: Long, minutes: Int?): CorrectionReply? {
    val o = db.calendars().occurrence(occurrenceId) ?: return null
    val dao = db.typeRules()
    val previous = dao.find(o.calendarId, TypeRuleEntity.SERIES, o.eventUid)
    val inUse = ruleInUse(o.calendarId, o.eventUid)
    val undo: suspend () -> Unit
    if (previous == null) {
      if (minutes == null && inUse?.remindBefore == null) return CorrectionReply(CalendarCorrections.notReminding(o.title))
      val id =
        dao.insert(
          TypeRuleEntity(
            calendarId = o.calendarId, scope = TypeRuleEntity.SERIES, key = o.eventUid, type = inUse?.type, hidden = inUse?.hidden == true,
            remindBefore = minutes, title = o.title, createdAt = moment(),
          )
        )
      undo = { dao.find(id)?.let { dao.update(it.copy(removedAt = moment(), changedAt = "")) } }
    } else {
      val type = inUse?.type
      val hidden = inUse?.hidden == true
      val idle = minutes == null && type == null && !hidden && !splitFromRuled(o.calendarId, o.eventUid)
      dao.update(
        previous.copy(
          type = type,
          hidden = hidden,
          remindBefore = minutes,
          title = previous.title ?: o.title,
          removedAt = if (idle) (previous.removedAt ?: moment()) else null,
          changedAt = "",
        )
      )
      undo = { dao.find(previous.id)?.let { now -> dao.update(previous.copy(uid = now.uid, changedAt = "")) } }
    }
    afterChange()
    val text = if (minutes == null) CalendarCorrections.notReminding(o.title) else CalendarCorrections.reminding(o.title, minutes)
    return CorrectionReply(text, undo = {
      undo()
      afterChange()
    })
  }

  /**
   * Saves a rule for [type], or one that hides when [type] is null, and gives what puts the rule back as it was. A rule
   * that's there already is changed, so two devices' corrections of one series stay one rule. The first one of a part split
   * off a series starts from that one's.
   */
  private suspend fun saveRule(calendarId: Long, scope: TypeRuleScope, key: String, type: EventType?, title: String): suspend () -> Unit {
    val dao = db.typeRules()
    val name = TypeRuleEntity.scopeOf(scope)
    val previous = dao.find(calendarId, name, key)
    val inUse = if (scope == TypeRuleScope.Series) ruleInUse(calendarId, key) else previous?.takeIf { it.live }
    if (previous == null) {
      val id =
        dao.insert(
          TypeRuleEntity(
            calendarId = calendarId, scope = name, key = key, type = type?.name ?: inUse?.type, hidden = type == null, remindBefore = inUse?.remindBefore,
            title = title, createdAt = moment(),
          )
        )
      return { dao.find(id)?.let { dao.update(it.copy(removedAt = moment(), changedAt = "")) } }
    }
    dao.update(
      previous.copy(
        type = type?.name ?: inUse?.type,
        hidden = type == null,
        remindBefore = inUse?.remindBefore,
        title = title,
        removedAt = null,
        changedAt = "",
      )
    )
    return { dao.find(previous.id)?.let { now -> dao.update(previous.copy(uid = now.uid, changedAt = "")) } }
  }

  /** True for a part split off a series that has a rule: with no rule of its own, it would go by that one. */
  private suspend fun splitFromRuled(calendarId: Long, eventUid: String): Boolean = SeriesRules.baseOf(eventUid)?.let { liveRule(calendarId, it) } != null

  /**
   * Show again: [rule] doesn't hide any more. One left with nothing to do goes, except on a part split off a series that
   * has a rule, which would hide it again.
   */
  suspend fun show(rule: TypeRuleEntity) {
    val split = rule.scope == TypeRuleEntity.SERIES && splitFromRuled(rule.calendarId, rule.key)
    val idle = rule.type == null && rule.remindBefore == null && !split
    db.typeRules().update(rule.copy(hidden = false, removedAt = if (idle) moment() else rule.removedAt, changedAt = ""))
    applyNow(rule.calendarId)
  }

  /**
   * What the user said about a series goes to its new id too, when a calendar gave it one ([renamed], old to new) and
   * that has no rule. The rule itself moves, so a calendar that gives new ids every time doesn't collect them, unless
   * other events still go by it, such as ones from before the window: then it's copied. A series that came back as many
   * separate events keeps its rule to itself. As the PC's MoveRulesToNewIds.
   */
  suspend fun moveRules(calendarId: Long, renamed: List<Pair<String, String>>) {
    val dao = db.typeRules()
    var moved = false
    for ((old, new) in renamed.groupBy { it.first }.values.mapNotNull { it.singleOrNull() }) {
      val rule = ruleInUse(calendarId, old) ?: continue
      if (dao.find(calendarId, TypeRuleEntity.SERIES, new) != null || ruleInUse(calendarId, new) != null) continue
      val stillUsed = db.calendars().occurrencesOf(calendarId).map { it.eventUid }.distinct().any { it == rule.key || (SeriesRules.baseOf(it) == rule.key && liveRule(calendarId, it) == null) }
      if (stillUsed) dao.insert(rule.copy(id = 0, key = new, uid = "", changedAt = "")) else dao.update(rule.copy(key = new, changedAt = ""))
      moved = true
    }
    if (moved) applyNow(calendarId)
  }

  /** Puts rows back as they were typed in [rows], for Undo. */
  private suspend fun restore(rows: List<OccurrenceEntity>) {
    val now = db.calendars().occurrencesOf(rows.firstOrNull()?.calendarId ?: return).associateBy { it.id }
    val back = rows.mapNotNull { old -> now[old.id]?.let { current -> current.withTyping(old.toTyping()).takeIf { it != current } } }
    if (back.isNotEmpty()) db.calendars().updateOccurrences(back)
  }

  /** Applies a calendar's live rules to the occurrences it has, straight away, as the next read would. */
  suspend fun applyNow(calendarId: Long) {
    db.useWriterConnection {
      it.immediateTransaction {
        val rows = db.calendars().occurrencesOf(calendarId)
        val changed = rows.zip(typed(calendarId, rows)).mapNotNull { (row, typed) -> typed.takeIf { it != row } }
        if (changed.isNotEmpty()) db.calendars().updateOccurrences(changed)
      }
    }
  }

  /** [rows], of one calendar, typed by its live rules. */
  internal suspend fun typed(calendarId: Long, rows: List<OccurrenceEntity>): List<OccurrenceEntity> {
    val live = db.typeRules().liveFor(calendarId).mapNotNull { it.toRule() }
    return rows.zip(CalendarCorrections.apply(rows.map { it.toTyping() }, live, ::stem, userRules)) { row, typing -> row.withTyping(typing) }
  }
}
