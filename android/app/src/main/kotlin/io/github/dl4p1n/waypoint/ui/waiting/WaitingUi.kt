package io.github.dl4p1n.waypoint.ui.waiting

import io.github.dl4p1n.waypoint.ui.common.AppearWith
import io.github.dl4p1n.waypoint.ui.common.dialogIn
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.common.Dialog
import io.github.dl4p1n.waypoint.waiting.Waiting
import io.github.dl4p1n.waypoint.waiting.WaitingOn
import io.github.dl4p1n.waypoint.ui.common.ButtonPair
import io.github.dl4p1n.waypoint.ui.common.ChoiceChip
import io.github.dl4p1n.waypoint.ui.common.WaypointField
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme
import java.time.LocalDate
import kotlinx.coroutines.launch
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

object WaitingTags {
  const val FORM = "waiting-form"
  const val WHO = "waiting-who"
  const val EMAIL = "waiting-email"
  const val SAVE = "waiting-save"

  fun choice(index: Int) = "waiting-choice-$index"
}

/** What the form gives back: who, when to check back, and their email if known. */
data class WaitingForm(val who: String, val followUp: LocalDate, val email: String?)

/**
 * The PC's Waiting on form for a task that's already listed: its title, then Who, Check back (the usual few days
 * first, so only Who needs typing) and their email. [save] returns what's wrong, or null once it's saved.
 */
@Composable
fun WaitingDialog(title: String, today: LocalDate, save: suspend (WaitingForm) -> String?, onDismiss: () -> Unit) {
  val colors = WaypointTheme.colors
  val scope = rememberCoroutineScope()
  val choices = remember(today) { WaitingOn.choices(today.toKotlinLocalDate()) }
  var who by remember { mutableStateOf("") }
  var email by remember { mutableStateOf("") }
  var picked by remember { mutableIntStateOf(0) }
  var problem by remember { mutableStateOf<String?>(null) }
  var saving by remember { mutableStateOf(false) }
  val go = {
    problem = WaitingOn.problem(who, email)
    if (problem == null && !saving) {
      saving = true
      scope.launch {
        val said = save(WaitingForm(who.trim(), choices[picked].second.toJavaLocalDate(), email.trim().ifEmpty { null }))
        saving = false
        if (said == null) onDismiss() else problem = said
      }
    }
  }
  Dialog(onDismissRequest = onDismiss) {
    Surface(color = colors.background, contentColor = colors.text, shape = RectangleShape, modifier = Modifier.dialogIn().border(1.dp, colors.rule).testTag(WaitingTags.FORM)) {
      Column(Modifier.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(18.dp)) {
        Text(WaitingOn.FORM_TITLE, style = MaterialTheme.typography.titleMedium)
        Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.secondaryText, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
        Label(WaitingOn.WHO)
        WaypointField(
          value = who,
          onValueChange = {
            who = it
            problem = null
          },
          placeholder = "Prof. Quill",
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Next),
          modifier = Modifier.fillMaxWidth().testTag(WaitingTags.WHO),
        )
        Label(WaitingOn.CHECK_BACK)
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          choices.forEachIndexed { index, (label, _) ->
            ChoiceChip(label, selected = index == picked, onClick = { picked = index }, modifier = Modifier.testTag(WaitingTags.choice(index)))
          }
        }
        Label(WaitingOn.EMAIL)
        WaypointField(
          value = email,
          onValueChange = {
            email = it
            problem = null
          },
          placeholder = "name@example.edu",
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
          modifier = Modifier.fillMaxWidth().testTag(WaitingTags.EMAIL),
        )
        AppearWith(problem) {
          Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText,
            modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
          )
        }
        ButtonPair(confirm = "Save", onConfirm = go, onDismiss = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = 14.dp))
      }
    }
  }
}

@Composable
private fun Label(text: String) {
  Text(text, style = MaterialTheme.typography.labelLarge, color = WaypointTheme.colors.secondaryText, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
}

/**
 * Copies the follow-up draft, and with an address known, opens a new email holding it in the user's mail app, the
 * PC's Copy follow-up draft. Nothing is ever sent from here. Returns what to say.
 */
fun copyFollowUp(context: Context, waiting: Waiting): String {
  val draft = WaitingOn.draft(waiting)
  context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(WaitingOn.subject(waiting), draft))
  waiting.email?.let { address ->
    val uri = Uri.parse("mailto:" + Uri.encode(address, "@") + "?subject=" + Uri.encode(WaitingOn.subject(waiting)) + "&body=" + Uri.encode(draft))
    try {
      context.startActivity(Intent(Intent.ACTION_SENDTO, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
      // No mail app is set up. The copy is still there to paste.
    }
  }
  return WaitingOn.copied(waiting.who)
}
