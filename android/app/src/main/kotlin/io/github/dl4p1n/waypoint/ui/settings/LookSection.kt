package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.CalmChange
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.dl4p1n.waypoint.alarms.ReminderNotifier
import io.github.dl4p1n.waypoint.ui.common.LinkButton
import io.github.dl4p1n.waypoint.ui.common.TickBox
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dl4p1n.waypoint.WaypointApp
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.Note
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import androidx.compose.ui.graphics.Color
import io.github.dl4p1n.waypoint.look.Background
import io.github.dl4p1n.waypoint.look.Backgrounds
import io.github.dl4p1n.waypoint.ui.theme.AccentTheme
import io.github.dl4p1n.waypoint.widget.UpNextWidget
import kotlinx.coroutines.launch
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object LookTags {
  const val THEMES = "look-themes"
  const val BACKGROUNDS = "look-backgrounds"
  const val SOUND = "look-card-sound"
  const val CHANNEL = "look-open-channel"

  fun theme(theme: AccentTheme) = "look-theme-${theme.key}"

  fun background(background: Background) = "look-background-${background.name}"
}

/** The PC's words under Look's title. */
const val SAVED_AS_YOU_GO = "Changes here are saved as soon as you make them."

/** The PC's words for the card sound, and what the phone adds about Android's own sound settings. */
object CardSoundWords {
  const val PLAY = "Play a sound with reminder cards"
  const val ANDROID_PICKS = "Android plays the sound, and you can pick which one in Android's settings for Reminders."
  const val ANDROID_OFF = "Android has the sound for Reminders turned off, so cards stay quiet until it's turned back on there."
  const val OPEN = "Open Android's settings for Reminders"
  const val QUIET = "Cards still show, without a sound."
}

/**
 * Settings, Look: the backgrounds (Black, Graphite, Midnight, Light, Sepia), each with its page colour as the swatch,
 * then the PC's accent themes, each with its swatch in the picked background's shade, and Play a sound with reminder cards. Picking a theme
 * recolours the whole app at once, and both are saved straight away. Android fixes a notification channel's sound once
 * it's made, so the tick moves new cards between the Reminders channel and one without sound; which sound plays, and
 * whether Reminders may make one at all, is Android's own setting, which the link opens.
 */
@Composable
fun LookSection() {
  val context = LocalContext.current
  val app = WaypointApp.of(context)
  val look = app.look
  val accent by look.accent.collectAsStateWithLifecycle()
  val background by look.background.collectAsStateWithLifecycle()
  val sound by look.cardSound.collectAsStateWithLifecycle()
  var channelSound by remember { mutableStateOf(app.notifier.channelHasSound()) }
  // Coming back from Android's settings, the channel may have changed.
  LifecycleResumeEffect(Unit) {
    channelSound = app.notifier.channelHasSound()
    onPauseOrDispose {}
  }
  // The Up next widget draws in the look too, so it's redrawn after a pick.
  fun redrawWidget() {
    app.scope.launch { UpNextWidget.refresh(context) }
  }
  LookSection(
    accent,
    onPick = {
      look.setAccent(it)
      redrawWidget()
    },
    sound,
    look::setCardSound,
    channelSound,
    openChannel = { openReminderSettings(context) },
    background = background,
    onPickBackground = {
      look.setBackground(it)
      redrawWidget()
    },
  )
}

@Composable
fun LookSection(
  accent: AccentTheme,
  onPick: (AccentTheme) -> Unit,
  sound: Boolean? = null,
  onSound: (Boolean) -> Unit = {},
  channelSound: Boolean = true,
  openChannel: () -> Unit = {},
  background: Background = Backgrounds.Default,
  onPickBackground: (Background) -> Unit = {},
) {
  Column {
    SettingsSectionTitle("Look")
    Note(SAVED_AS_YOU_GO, Modifier.padding(bottom = 10.dp))
    FlowRow(
      Modifier.selectableGroup().padding(bottom = 10.dp).testTag(LookTags.BACKGROUNDS),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      for (page in Backgrounds.all) {
        ChoiceChip(
          text = page.label,
          selected = page == background,
          onClick = { onPickBackground(page) },
          modifier = Modifier.testTag(LookTags.background(page)),
          leading = { Box(Modifier.size(18.dp).background(Color(page.background)).border(1.dp, WaypointTheme.colors.inputBorder)) },
        )
      }
    }
    FlowRow(
      Modifier.selectableGroup().testTag(LookTags.THEMES),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      for (theme in AccentTheme.entries) {
        ChoiceChip(
          text = theme.key,
          selected = theme == accent,
          onClick = { onPick(theme) },
          modifier = Modifier.testTag(LookTags.theme(theme)),
          leading = { Box(Modifier.size(18.dp).background(theme.accentOn(background)).border(1.dp, WaypointTheme.colors.rule)) },
        )
      }
    }
    if (sound != null) {
      val press = remember { MutableInteractionSource() }
      val pressed by press.collectIsPressedAsState()
      Row(
        Modifier.padding(top = 12.dp)
          .heightIn(min = 48.dp)
          .toggleable(sound, press, indication = null, role = Role.Checkbox, onValueChange = onSound)
          .testTag(LookTags.SOUND),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        TickBox(sound, pressed = pressed)
        Text(CardSoundWords.PLAY, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text)
      }
      CalmChange(sound) { on ->
        Column {
          if (on) {
            Note(if (channelSound) CardSoundWords.ANDROID_PICKS else CardSoundWords.ANDROID_OFF)
            LinkButton(CardSoundWords.OPEN, openChannel, Modifier.offset(x = (-12).dp).testTag(LookTags.CHANNEL))
          } else Note(CardSoundWords.QUIET)
        }
      }
    }
  }
}

/** Android's own page for the Reminders channel, where its sound is picked or turned off. */
private fun openReminderSettings(context: Context) {
  val intent =
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
      .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
      .putExtra(Settings.EXTRA_CHANNEL_ID, ReminderNotifier.CHANNEL_REMINDERS)
  try {
    context.startActivity(intent)
  } catch (_: ActivityNotFoundException) {
    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
  }
}
