package io.github.dl4p1n.waypoint.core

/**
 * The kinds of item. Shopping items are the Lists page's Shopping list, never rows on To do, as on the PC. The PC
 * also has Note and Expense, which aren't part of the phone app.
 */
enum class ItemKind {
  Task,
  Deadline,
  Reminder,
  Event,
  Exam,
  Shopping;

  /** "task", as a sentence says it: "A task needs a date." */
  val word: String get() = name.lowercase()
}
