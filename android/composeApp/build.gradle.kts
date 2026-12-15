// The iPhone app's Compose Multiplatform screens. The Android app keeps its own Jetpack Compose screens for now and
// does not use this module, so these Compose libraries never reach the Android app.
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.compose.compiler)
}

// The calendar rules shared with the PC and the Android app (shared/calendar/runtime/rules.json), written into a
// small Kotlin file, so the iPhone reads the very same file without a copy to keep in step or a resource to load.
// Week needs its course code rule to tell a regular class from the same class in a calendar.
abstract class GenerateCalendarRules : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val rules: RegularFileProperty

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun write() {
    val file = outputDir.get().asFile.resolve("io/github/dl4p1n/waypoint/composeapp/week/CalendarRulesFile.kt")
    file.parentFile.mkdirs()
    val text = rules.get().asFile.readText()
    val quoted =
      "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\r", "").replace("\n", "\\n").replace("\t", "\\t") + "\""
    file.writeText(
      """
      |// Written by :composeApp:generateCalendarRules from shared/calendar/runtime/rules.json. Do not edit.
      |package io.github.dl4p1n.waypoint.composeapp.week
      |
      |internal object CalendarRulesFile {
      |  /** shared/calendar/runtime/rules.json, word for word. */
      |  const val RULES_JSON: String = $quoted
      |}
      |"""
        .trimMargin()
    )
  }
}

val generateCalendarRules =
  tasks.register<GenerateCalendarRules>("generateCalendarRules") {
    rules.set(rootDir.resolve("../shared/calendar/runtime/rules.json"))
    outputDir.set(layout.buildDirectory.dir("generated/calendarRules/kotlin"))
  }

kotlin {
  jvmToolchain(17)

  // An Android target only so the shared screens compile on Windows; nothing ships it.
  android {
    namespace = "io.github.dl4p1n.waypoint.composeapp"
    compileSdk = 36
    minSdk = 26
  }

  // The iPhone (iosArm64) and the simulator on Apple-silicon Macs. These only build on macOS.
  listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
    target.binaries.framework {
      // Swift sees this as `import ComposeApp`. Static, so Xcode links it in and nothing needs embedding.
      baseName = "ComposeApp"
      isStatic = true
    }
  }

  sourceSets {
    // Week's calendar rules, from the repo's shared file (see generateCalendarRules above).
    commonMain { kotlin.srcDir(generateCalendarRules) }
    commonMain.dependencies {
      implementation(project(":shared"))
      implementation(libs.cmp.runtime)
      implementation(libs.cmp.foundation)
      implementation(libs.cmp.ui)
      implementation(libs.cmp.resources)
    }
  }
}

compose.resources {
  // The generated Res class (Res.font.selawik_*): a fixed package, so imports don't depend on the Gradle group.
  packageOfResClass = "io.github.dl4p1n.waypoint.composeapp.resources"
  generateResClass = always
}
