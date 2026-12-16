package io.github.dl4p1n.waypoint.evening

/** Where the evening's notifications go on a phone that wakes up to check (the Android app's EveningNotifier); tests keep a list. */
interface EveningNotices {
  /** A bedtime stage. [quiet] when the paired PC is in use and shows its own, so the phone doesn't buzz too. */
  fun stage(stage: EveningNotice.Stage, quiet: Boolean)

  fun summary(summary: EveningNotice.Summary)

  companion object {
    /**
     * Posts what's due. Before each bedtime stage, [pcShowsStages] asks whether the paired PC is in use, the hand-off's
     * way: the PC shows its own stages from the same synced settings, so then the phone's goes quietly. A failed ask
     * counts as no, so the stage is never lost. Summaries are always posted as usual.
     */
    suspend fun post(due: List<EveningNotice>, notices: EveningNotices, pcShowsStages: suspend () -> Boolean) {
      for (notice in due) {
        when (notice) {
          is EveningNotice.Stage -> notices.stage(notice, quiet = runCatching { pcShowsStages() }.getOrDefault(false))
          is EveningNotice.Summary -> notices.summary(notice)
        }
      }
    }
  }
}
