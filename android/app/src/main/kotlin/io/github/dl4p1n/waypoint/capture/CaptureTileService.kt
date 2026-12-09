package io.github.dl4p1n.waypoint.capture

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.dl4p1n.waypoint.core.CaptureDraft

/**
 * The Quick Settings tile, the phone's version of the PC's capture hotkey: a tap opens To do's capture box, ready to
 * type in. On a locked phone it asks to unlock first, since the box shows the user's list.
 */
class CaptureTileService : TileService() {
  override fun onStartListening() {
    super.onStartListening()
    qsTile?.apply {
      label = CaptureDraft.LABEL
      state = Tile.STATE_INACTIVE
      updateTile()
    }
  }

  override fun onClick() {
    super.onClick()
    if (isLocked) unlockAndRun(::open) else open()
  }

  @SuppressLint("StartActivityAndCollapseDeprecated")
  private fun open() {
    val intent = CaptureActivity.intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    } else {
      @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
  }
}
