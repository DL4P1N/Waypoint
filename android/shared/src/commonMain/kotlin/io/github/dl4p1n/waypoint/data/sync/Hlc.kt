package io.github.dl4p1n.waypoint.data.sync

/**
 * One stamp of the hybrid logical clock (docs/design/sync-design.md 2.8): `<13-digit ms>-<4 hex counter>-<8 hex device>`.
 * The fixed widths make plain string order the clock's order, so stamps are kept and compared as text.
 */
data class Stamp(val wall: Long, val counter: Int, val device: String) {
  val text: String get() = format(wall, counter, device)

  override fun toString() = text

  companion object {
    private val PATTERN = Regex("""^(\d{13})-([0-9a-f]{4})-([0-9a-f]{8})$""")

    /** The stamp in [text], or null when it isn't one, to the letter (lower case hex, fixed widths, nothing more). */
    fun parse(text: String?): Stamp? {
      val match = PATTERN.matchEntire(text ?: return null) ?: return null
      val (wall, counter, device) = match.destructured
      return Stamp(wall.toLong(), counter.toInt(16), device)
    }

    /** As "%013d-%04x-%s" writes it: the wall zero-padded to 13 (sign included), the counter in hex to 4. */
    fun format(wall: Long, counter: Int, device: String): String {
      val digits = wall.toString().removePrefix("-")
      val wallText = if (wall < 0) "-" + digits.padStart(12, '0') else digits.padStart(13, '0')
      return wallText + "-" + counter.toUInt().toString(16).padStart(4, '0') + "-" + device
    }

    /** The wall part of a stamp, without checking the rest. */
    fun wallOf(text: String): Long = text.substring(0, 13).toLong()

    /** -1, 0 or 1: plain string order, which is the clock's order. */
    fun order(a: String, b: String): Int = a.compareTo(b).coerceIn(-1, 1)

    /** The device part, 8 hex characters, that a change the merge makes by itself is stamped with. */
    const val MERGE_DEVICE = "00000000"
  }
}

/** The clock's state: the highest wall time seen, in ms since 1970 UTC, and the counter within it. */
data class HlcClock(val wall: Long, val counter: Int) {
  /** A local change at [now]: the next clock and the stamp it gives the change. */
  fun tick(now: Long, device: String): Pair<HlcClock, String> {
    val next = if (now > wall) HlcClock(now, 0) else bump(wall, counter + 1)
    return next to Stamp.format(next.wall, next.counter, device)
  }

  /** Another device's stamp seen at [now]. No stamp is made. */
  fun receive(stamp: String, now: Long): HlcClock {
    val incoming = Stamp.parse(stamp) ?: return this
    val top = maxOf(wall, incoming.wall, now)
    val counter =
      when {
        top == wall && top == incoming.wall -> maxOf(counter, incoming.counter) + 1
        top == wall -> counter + 1
        top == incoming.wall -> incoming.counter + 1
        else -> 0
      }
    return bump(top, counter)
  }

  /**
   * A merge receives once, the highest of every stamp it took in, so the result doesn't depend on the order the
   * records came in.
   */
  fun mergeReceive(stamps: Collection<String>, now: Long): HlcClock {
    val highest = stamps.maxOrNull() ?: return receiveNow(now)
    return receive(highest, now)
  }

  private fun receiveNow(now: Long): HlcClock = if (now > wall) HlcClock(now, 0) else this

  companion object {
    /** A counter past ffff moves the wall on 1 ms and goes back to 0. */
    fun bump(wall: Long, counter: Int): HlcClock = if (counter > 0xffff) HlcClock(wall + 1, 0) else HlcClock(wall, counter)
  }
}

/** The clock rules that aren't a step of the clock itself (docs/design/sync-design.md 2.8). */
object Hlc {
  const val NOTE_MS = 2 * 60 * 1000L
  const val REFUSE_MS = 24 * 60 * 60 * 1000L

  /**
   * The stamp for a change the merge makes by itself: one tick past the newest stamp it reads or writes, with the
   * device 00000000, so every device that makes the same decision makes it with the same stamp.
   */
  fun derived(read: Collection<String>): String {
    val newest = Stamp.parse(read.max()) ?: error("Not a stamp: ${read.max()}")
    val next = HlcClock.bump(newest.wall, newest.counter + 1)
    return Stamp.format(next.wall, next.counter, Stamp.MERGE_DEVICE)
  }

  /** How two devices' clocks in hello and welcome agree: "fine", "note" (show the clock note) or "refused". */
  fun agreement(ours: Long, theirs: Long): String {
    val apart = kotlin.math.abs(ours - theirs)
    return when {
      apart > REFUSE_MS -> "refused"
      apart > NOTE_MS -> "note"
      else -> "fine"
    }
  }

  /** A record stamped more than 24 hours past now stops the merge. */
  fun ahead(stamp: String, now: Long): Boolean = Stamp.wallOf(stamp) - now > REFUSE_MS

  /** This device's clock row more than a day past now: its unsent changes are stamped again, once. */
  fun ownClockAhead(clock: HlcClock, now: Long): Boolean = clock.wall - now > REFUSE_MS
}
