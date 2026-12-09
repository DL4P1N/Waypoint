package io.github.dl4p1n.waypoint.core.evening

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class RoutineStep(val label: String, val done: Boolean)

/** Tonight's checklist, shown only during the wind-down. */
data class BedtimeStatus(val plan: BedtimePlan, val steps: List<RoutineStep>)

/** A reply to show on To do's bar. [isAnswer] is set when nothing changed. */
data class EveningReply(val text: String, val isAnswer: Boolean = false)

/**
 * The per-night checklist and the words of each stage, as the PC's BedtimeRoutine. A step only counts when the user
 * says so, so a notification going out never marks anything, least of all a wind-down step. Nothing here gives advice
 * about the steps, since those are the user's own settings.
 */
object BedtimeRoutine {
  const val TEETH = "Brush teeth"
  const val SAVE_PROJECT = "Save project"
  const val NOTHING_TONIGHT = "There's no early morning coming up, so nothing's planned for tonight."
  const val SKIPPED = "No more bedtime reminders tonight."

  private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

  /** The two named wind-down steps, in the order they come due, each only while its reminder is on. */
  fun windDownSteps(settings: BedtimeSettings): List<String> =
    listOfNotNull(
      if (settings.eveningStepMinutes != null) settings.eveningStepLabel() else null,
      if (settings.windDownStepMinutes != null) settings.windDownStepLabel() else null,
    )

  fun steps(settings: BedtimeSettings): List<String> = windDownSteps(settings) + listOf(TEETH, SAVE_PROJECT) + settings.routineSteps.orEmpty()

  /**
   * The checklist during the wind-down, or null the rest of the time. [marked] is what's checked off for the night's
   * morning. A spot saved since the wind-down started counts as saving the project.
   */
  fun status(schedule: BedtimeSchedule, now: LocalDateTime, marked: Set<String>, lastSpotSaved: LocalDateTime?): BedtimeStatus? {
    val windDown = schedule.windDown(now) ?: return null
    val saved = lastSpotSaved != null && !lastSpotSaved.isBefore(windDown.start)
    val steps = steps(schedule.settings).map { RoutineStep(it, it in marked || (it == SAVE_PROJECT && saved)) }
    return BedtimeStatus(windDown.plan, steps)
  }

  /** "Bed by 11:15 PM for work". */
  fun label(plan: BedtimePlan): String = "Bed by ${clock.format(plan.bedtime)} for ${plan.commitment}"

  /** The PC's step name match: the exact step, else teeth or the project by their words, else the first that contains it. */
  fun match(steps: List<String>, text: String?): String? {
    if (text.isNullOrBlank()) return null
    val t = text.trim()
    val known =
      when {
        text.contains("teeth", ignoreCase = true) -> TEETH
        text.contains("project", ignoreCase = true) || text.contains("spot", ignoreCase = true) -> SAVE_PROJECT
        else -> null
      }
    return steps.firstOrNull { it.equals(t, ignoreCase = true) }
      ?: steps.firstOrNull { it == known }
      ?: steps.firstOrNull { it.contains(t, ignoreCase = true) || text.contains(it, ignoreCase = true) }
  }

  /** What Mark says after a step is checked or unchecked, with what's left tonight. */
  fun marked(step: String, done: Boolean, left: List<String>): EveningReply {
    val said = if (done) "Checked off ${step.lowercase()}." else "Unchecked ${step.lowercase()}."
    return EveningReply(if (left.isNotEmpty()) "$said Left tonight: ${left.joinToString(", ") { it.lowercase() }}." else said)
  }

  fun whichOne(steps: List<String>): EveningReply = EveningReply("Which one? Tonight's list is ${steps.joinToString(", ").lowercase()}.", true)

  fun snoozed(minutes: Int): EveningReply = EveningReply("Bedtime reminder back in $minutes minutes.")

  /** Settings' line about tonight, as the PC's DescribeTonight. */
  fun describeTonight(plan: BedtimePlan, status: BedtimeStatus?): String {
    if (!plan.isSchoolNight) return NOTHING_TONIGHT
    val bed = "Bed by ${clock.format(plan.bedtime)} for ${plan.commitment}."
    if (status == null) return bed
    val left = status.steps.filter { !it.done }.map { it.label.lowercase() }
    return "$bed ${if (left.isNotEmpty()) "Left tonight: ${left.joinToString(", ")}." else "Everything's checked off."}"
  }

  /**
   * Whether a stage can stay quiet. Once the spot is saved tonight, the save-your-spot stage has nothing left to ask,
   * so it's skipped. A missed wind-down step riding along still goes out.
   */
  fun skips(reminder: BedtimeReminder, spotSaved: Boolean): Boolean =
    spotSaved && reminder.task == BedtimeTask.SaveSpot && reminder.also.isNullOrEmpty()

  /** The stages that ask for a spot get a Save my spot button, until one is saved tonight. */
  fun offersSaveSpot(reminder: BedtimeReminder, spotSaved: Boolean): Boolean =
    !spotSaved && (reminder.task == BedtimeTask.SaveSpot || reminder.task == BedtimeTask.WrapUp)

  /** The name of the wind-down step a stage reminds about, or null for any other stage. */
  fun stepName(task: BedtimeTask, settings: BedtimeSettings): String? =
    when (task) {
      BedtimeTask.EveningStep -> settings.eveningStepLabel()
      BedtimeTask.WindDownStep -> settings.windDownStepLabel()
      else -> null
    }

  /**
   * What to send for a stage: its headline and text, the PC's words. It names the task in progress ([working]) to
   * help with the switch, and stops asking for a spot once one is saved tonight.
   */
  fun describe(reminder: BedtimeReminder, spotSaved: Boolean = false, working: String? = null, settings: BedtimeSettings = BedtimeSettings()): Pair<String, String> {
    val on = if (working.isNullOrBlank()) "" else " on ${working.trim()}"
    val bed = "Bed by ${clock.format(reminder.plan.bedtime)} for ${reminder.plan.commitment}."
    val also =
      reminder.also?.takeIf { it.isNotEmpty() }?.let { missed -> "\nAlso: ${missed.mapNotNull { stepName(it, settings)?.lowercase() }.joinToString(", ")}" } ?: ""
    return when (reminder.task) {
      BedtimeTask.HeadsUp -> "Choose one last thing to finish" to bed + also
      BedtimeTask.SaveSpot -> if (spotSaved) "Your spot is saved" to bed + also else "Let's write down where you stopped" to "Use Save my spot to write where you are$on and what's next.\n$bed$also"
      BedtimeTask.Routine -> "Time to start winding down" to bed + also
      BedtimeTask.EveningStep, BedtimeTask.WindDownStep -> "Time for ${stepName(reminder.task, settings)?.lowercase()}" to bed + also
      BedtimeTask.WrapUp -> if (spotSaved) "Last call before bed" to "Your spot is saved, so you can stop here. $bed$also" else "Save your stopping point?" to "Last call before bed. $bed$also"
      else -> "Bedtime" to "Time to head to bed for ${reminder.plan.commitment}. Snooze if you need a little longer.$also"
    }
  }
}
