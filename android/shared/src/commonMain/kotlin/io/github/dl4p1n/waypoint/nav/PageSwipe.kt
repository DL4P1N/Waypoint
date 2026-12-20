package io.github.dl4p1n.waypoint.nav

/** What to do once a swipe between the bar's pages has settled; see [PageSwipe.whenSettled]. */
enum class AfterSwipe {
  /** Nothing: the pager rests where the app already is, or a page of More's is showing. */
  Stay,

  /** The page swiped to becomes the page showing. */
  ShowSettled,

  /** A page was picked on the way, so the pager slides to it from where it settled. */
  SlideToPick,
}

/**
 * The rules for swiping between the bar's pages, the same on both phones. Pages are told apart by their place on the
 * bar, and -1 is a page that isn't on it (one of More's).
 *
 * A page picked on the bar while a swipe is under way wins over where the swipe settles. More's sheet has no say: it
 * stays open over a settling swipe, and the page under it is the one the swipe settled on.
 */
object PageSwipe {
  /**
   * Whether a finger or the fling after it still has the pager. [held] is a finger dragging the pages, [swiping]
   * a swipe that hasn't settled yet, and [moving] the pager scrolling.
   */
  fun underWay(held: Boolean, swiping: Boolean, moving: Boolean): Boolean = held || (swiping && moving)

  /**
   * Whether the pager is at rest on a page. Standing still isn't enough: for a frame between the finger lifting and
   * the fling starting nothing moves, part way between two pages ([offsetFraction] of a page off the nearest one).
   */
  fun atRest(held: Boolean, moving: Boolean, offsetFraction: Float): Boolean = !held && !moving && offsetFraction == 0f

  /** Whether the pager is exactly on [target], not just nearest to it while part way to another page. */
  fun isOn(target: Int, page: Int, offsetFraction: Float): Boolean = page == target && offsetFraction == 0f

  /**
   * What a swipe that came to rest on [settled] does, with the app on [showing]. [picked] is whether [showing] was
   * picked while the swipe was under way.
   */
  fun whenSettled(settled: Int, showing: Int, picked: Boolean): AfterSwipe =
    when {
      showing < 0 || settled == showing -> AfterSwipe.Stay
      picked -> AfterSwipe.SlideToPick
      else -> AfterSwipe.ShowSettled
    }

  /**
   * Whether the pages take a swipe. [free] is nothing (More, a sheet, the keyboard) being in the way; a swipe
   * already under way when something comes up is let finish, so it always ends on a page.
   */
  fun allowed(free: Boolean, swiping: Boolean): Boolean = free || swiping
}
