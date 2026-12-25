package io.github.dl4p1n.waypoint.ui.settings

import io.github.dl4p1n.waypoint.ui.common.dialogIn
import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.dl4p1n.waypoint.ui.common.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dl4p1n.waypoint.ui.common.PrimaryButton
import io.github.dl4p1n.waypoint.ui.common.SettingsSectionTitle
import io.github.dl4p1n.waypoint.ui.theme.WaypointTheme

object AboutTags {
  const val VERSION = "about-version"
  const val FONT_LICENSE = "about-font-license"
  const val LICENSE_TEXT = "about-license-text"
}

/** Where the font's license is kept in the app, so it ships with every copy. */
const val FONT_LICENSE_ASSET = "licenses/Selawik-OFL.txt"

/** Settings, About: the version, and the font's license, which the license asks to ship with the font. */
@Composable
fun AboutSection() {
  val context = LocalContext.current
  val version = remember { versionName(context) }
  var showLicense by rememberSaveable { mutableStateOf(false) }

  Column {
    SettingsSectionTitle("About")
    AboutRow("Version", version, Modifier.testTag(AboutTags.VERSION))
    AboutRow(
      "Font",
      "Selawik, under the SIL Open Font License 1.1",
      Modifier.clickable(onClickLabel = "Show the license") { showLicense = true }.testTag(AboutTags.FONT_LICENSE),
    )
  }

  if (showLicense) {
    val text = remember { context.assets.open(FONT_LICENSE_ASSET).bufferedReader().use { it.readText() } }
    AlertDialog(
      onDismissRequest = { showLicense = false },
      shape = RectangleShape,
      containerColor = WaypointTheme.colors.surface,
      tonalElevation = 0.dp,
      modifier = Modifier.dialogIn().border(1.dp, WaypointTheme.colors.rule),
      title = { Text("Selawik font license", style = MaterialTheme.typography.titleMedium) },
      text = {
        Text(
          text,
          style = MaterialTheme.typography.bodySmall,
          color = WaypointTheme.colors.secondaryText,
          modifier = Modifier.verticalScroll(rememberScrollState()).testTag(AboutTags.LICENSE_TEXT),
        )
      },
      confirmButton = { PrimaryButton("Close", onClick = { showLicense = false }) },
    )
  }
}

@Composable
private fun AboutRow(label: String, value: String, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp)) {
    Text(label, style = MaterialTheme.typography.bodyLarge, color = WaypointTheme.colors.text)
    Text(value, style = MaterialTheme.typography.bodyMedium, color = WaypointTheme.colors.secondaryText)
  }
}

private fun versionName(context: Context): String =
  context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
