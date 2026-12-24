package io.github.dl4p1n.waypoint.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.dl4p1n.waypoint.MainActivity
import io.github.dl4p1n.waypoint.core.CaptureDraft
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The way into To do's capture box from outside the app. It shows nothing: it hands the text over and brings Waypoint
 * forward on To do, with the box ready to type in. Shared text comes in as ACTION_SEND; the Quick Settings tile sends
 * [ACTION_CAPTURE], which opens the box empty. Save my spot and the session card are closed over To do on the way; what
 * was typed in Save my spot is there again the next time it's opened (WaypointApp.spotDraft).
 */
class CaptureActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState == null) {
      read(intent)?.let { pending.value = it }
      startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }
    finish()
  }

  companion object {
    const val ACTION_CAPTURE = "io.github.dl4p1n.waypoint.action.CAPTURE"

    /**
     * A draft waiting for To do's capture box, or null when none is. "" opens the box empty. The box takes it and
     * puts null back.
     */
    val pending = MutableStateFlow<String?>(null)

    fun intent(context: Context): Intent = Intent(context, CaptureActivity::class.java).setAction(ACTION_CAPTURE)

    /** The draft an intent carries: shared text, "" for the tile, or null for anything else. */
    fun read(intent: Intent?): String? =
      when (intent?.action) {
        Intent.ACTION_SEND ->
          if (intent.type?.startsWith("text/") == true) {
            CaptureDraft.fromShare(intent.getCharSequenceExtra(Intent.EXTRA_TEXT), intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)) ?: ""
          } else {
            null
          }
        ACTION_CAPTURE -> ""
        else -> null
      }
  }
}
