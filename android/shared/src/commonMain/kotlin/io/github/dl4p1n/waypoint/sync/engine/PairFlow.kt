package io.github.dl4p1n.waypoint.sync.engine

import io.github.dl4p1n.waypoint.sync.PairCode
import io.github.dl4p1n.waypoint.sync.PairInvite
import io.github.dl4p1n.waypoint.sync.PairRead
import io.github.dl4p1n.waypoint.sync.TypedCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where pairing is, step by step (docs/design/sync-design.md 6.4). */
sealed interface PairStep {
  /** Before scanning: what to do on the PC, Scan the code, and Type the code instead. [note] says why scanning didn't work. */
  data class Start(val note: String? = null) : PairStep

  /** Typing the code the PC shows as text. [note] says why, when scanning isn't there. */
  data class Typing(val text: String = "", val error: String? = null, val note: String? = null) : PairStep

  /** "Pair with Desk PC?" with Cancel and Pair. Exactly one of [invite] and [typed] is set. */
  class Confirm(val pcName: String, val invite: PairInvite?, val typed: ByteArray?) : PairStep

  data class Working(val pcName: String) : PairStep

  data class Done(val pcName: String) : PairStep

  data class Problem(val words: String) : PairStep
}

/**
 * The pairing screens' steps. The pairing itself runs in [scope], which outlives the screen, so it always finishes and
 * says how it went, even if the screen is left meanwhile.
 */
class PairFlow(private val pair: suspend (PairInvite) -> PairOutcome, private val pairTyped: suspend (ByteArray) -> PairOutcome, private val scope: CoroutineScope, private val nowSeconds: () -> Long) {
  private val _step = MutableStateFlow<PairStep>(PairStep.Start())
  val step: StateFlow<PairStep> = _step

  /** Opening the screen again after it finished starts over. Pairing that's under way carries on. */
  fun open() {
    if (_step.value is PairStep.Done || _step.value is PairStep.Problem) _step.value = PairStep.Start()
  }

  /** What the app's own scanner read. */
  fun scanned(text: String) {
    _step.value = read(text)
  }

  /**
   * What a scanner that keeps looking read. A code to pair with is asked about, and this is null; for any other, the
   * steps stay as they are and this is the line that says why.
   */
  fun offered(text: String): String? {
    val next = read(text)
    if (next is PairStep.Problem) return next.words
    _step.value = next
    return null
  }

  /**
   * A waypoint://pair link another app opened (docs/design/sync-design.md 2.3). One that comes while a pairing is being asked
   * about or is under way is ignored, so it can't change which PC the Pair button on screen is for.
   */
  fun linked(text: String) {
    val next = read(text)
    _step.update { now -> if (now is PairStep.Confirm || now is PairStep.Working) now else next }
  }

  private fun read(text: String): PairStep =
    when (val read = PairCode.parse(text.trim(), nowSeconds())) {
      is PairRead.Ok -> PairStep.Confirm(read.invite.name, read.invite, null)
      is PairRead.Problem ->
        PairStep.Problem(
          when (read.reason) {
            "expired" -> SyncWords.EXPIRED
            "update" -> SyncWords.UPDATE_PHONE
            else -> SyncWords.NOT_A_CODE
          }
        )
    }

  /** This phone has no camera to scan with, so the code is typed. */
  fun noScanner() {
    _step.value = PairStep.Typing(note = SyncWords.NO_SCANNER)
  }

  fun typeInstead() {
    _step.value = PairStep.Typing()
  }

  fun edit(text: String) {
    val now = _step.value as? PairStep.Typing ?: PairStep.Typing()
    _step.value = now.copy(text = text, error = null)
  }

  fun submitTyped() {
    val now = _step.value as? PairStep.Typing ?: return
    val code = TypedCode.parse(now.text)
    _step.value = if (code == null) now.copy(error = SyncWords.CODE_MALFORMED) else PairStep.Confirm(SyncWords.YOUR_PC, null, code)
  }

  fun cancel() {
    if (_step.value !is PairStep.Working) _step.value = PairStep.Start()
  }

  fun confirm() {
    val confirm = _step.value as? PairStep.Confirm ?: return
    _step.value = PairStep.Working(confirm.pcName)
    scope.launch {
      val outcome =
        runCatching { if (confirm.invite != null) pair(confirm.invite) else pairTyped(confirm.typed!!) }.getOrElse { PairOutcome.Problem(SyncWords.UNREACHABLE) }
      _step.value =
        when (outcome) {
          is PairOutcome.Paired -> PairStep.Done(outcome.pcName)
          is PairOutcome.Problem -> PairStep.Problem(outcome.words)
        }
    }
  }
}
