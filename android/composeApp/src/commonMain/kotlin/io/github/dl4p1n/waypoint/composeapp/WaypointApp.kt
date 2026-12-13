package io.github.dl4p1n.waypoint.composeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeContentPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The first shared screen: the app's name and one line saying which build is running. */
@Composable
fun WaypointApp(statusLine: String) {
  Box(
    modifier = Modifier.fillMaxSize().background(Color(0xFF14181F)).safeContentPadding(),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      BasicText(
        text = "Waypoint",
        style = TextStyle(color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold),
      )
      BasicText(
        text = statusLine,
        style = TextStyle(color = Color(0xFFB8C2D1), fontSize = 18.sp),
      )
    }
  }
}
