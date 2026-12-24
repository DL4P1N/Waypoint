package io.github.dl4p1n.waypoint.nav

/** The key at the bottom right of the keyboard, as a box asks for it. */
enum class ActionKey {
  Done,
  Search,
  Go,
  Send,

  /** Moves on to the next box. */
  Next,

  /** A box of several lines, where the key starts a new line. */
  NewLine,
}

/**
 * The ways out of the keyboard on the iPhone, which has no back gesture to put it away and hides the bottom bar while
 * it's up. Every box has three: the keyboard's own key where it has one that ends the typing, a tap beside the box,
 * and Done on the strip over the keyboard, which is the only key a number pad gets.
 */
object KeyboardWay {
  /** The strip's button. */
  const val DONE = "Done"

  /** What VoiceOver says for it. */
  const val DONE_DESCRIPTION = "Put the keyboard away"

  /** The strip with [DONE] shows for as long as the keyboard is up, over whatever page, form or sheet has it. */
  fun stripShown(keyboardUp: Boolean): Boolean = keyboardUp

  /**
   * Whether the keyboard goes away once its action [key] has done its work. [several] is a box that takes one line
   * after another (To do's capture, a list's Add, a step): there it stays up while lines are being added, and a
   * press with nothing [typed] is how it's put away.
   */
  fun closesAfter(key: ActionKey, several: Boolean = false, typed: String = ""): Boolean =
    when (key) {
      ActionKey.Next, ActionKey.NewLine -> false
      ActionKey.Done, ActionKey.Search, ActionKey.Go, ActionKey.Send -> !several || typed.isBlank()
    }

  /**
   * Whether the keyboard goes away as a button beside the boxes is pressed. Save, or another button that keeps what
   * the boxes hold (Add shift), ends the typing the way the keyboard's own Done does, and what it says back is under
   * it, where the keyboard would cover it. A button beside a box that takes one line after another ([several]: a
   * list's Add) leaves the keyboard up for the next line.
   */
  fun closesOnButton(several: Boolean = false): Boolean = !several
}
