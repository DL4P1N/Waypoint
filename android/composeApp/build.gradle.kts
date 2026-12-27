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
// Week needs its course code rule to tell a regular class from the same class in a calendar. Reading a calendar link
// needs the Windows time zone names beside it (windows-zones.json), written into the same file.
abstract class GenerateCalendarRules : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val rules: RegularFileProperty

  @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val zones: RegularFileProperty

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun write() {
    val file = outputDir.get().asFile.resolve("io/github/dl4p1n/waypoint/composeapp/week/CalendarRulesFile.kt")
    file.parentFile.mkdirs()
    fun quote(text: String) =
      "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\r", "").replace("\n", "\\n").replace("\t", "\\t") + "\""
    val quoted = quote(rules.get().asFile.readText())
    val quotedZones = quote(zones.get().asFile.readText())
    file.writeText(
      """
      |// Written by :composeApp:generateCalendarRules from shared/calendar/runtime/rules.json. Do not edit.
      |package io.github.dl4p1n.waypoint.composeapp.week
      |
      |internal object CalendarRulesFile {
      |  /** shared/calendar/runtime/rules.json, word for word. */
      |  const val RULES_JSON: String = $quoted
      |
      |  /** shared/calendar/runtime/windows-zones.json, word for word. */
      |  const val ZONES_JSON: String = $quotedZones
      |}
      |"""
        .trimMargin()
    )
  }
}

val generateCalendarRules =
  tasks.register<GenerateCalendarRules>("generateCalendarRules") {
    rules.set(rootDir.resolve("../shared/calendar/runtime/rules.json"))
    zones.set(rootDir.resolve("../shared/calendar/runtime/windows-zones.json"))
    outputDir.set(layout.buildDirectory.dir("generated/calendarRules/kotlin"))
  }

// The sync contract shared with the PC and the Android app (sync/schema.json at the repo root), written into a small
// Kotlin file the same way, so the iPhone's sync reads the very same file. The text is cut into pieces under the
// 64 KB a single string constant may hold on the JVM, and joined again when first read.
abstract class GenerateSyncSchema : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val schema: RegularFileProperty

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun write() {
    val file = outputDir.get().asFile.resolve("io/github/dl4p1n/waypoint/composeapp/sync/SyncSchemaFile.kt")
    file.parentFile.mkdirs()
    val text = schema.get().asFile.readText().replace("\r", "")
    val pieces = ArrayList<String>()
    var at = 0
    while (at < text.length) {
      var end = minOf(at + 8_000, text.length)
      // Never between the two halves of a surrogate pair.
      if (end < text.length && text[end - 1].isHighSurrogate()) end -= 1
      pieces += text.substring(at, end)
      at = end
    }
    fun quote(piece: String) =
      "\"" + piece.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$").replace("\n", "\\n").replace("\t", "\\t") + "\""
    file.writeText(
      "// Written by :composeApp:generateSyncSchema from sync/schema.json. Do not edit.\n" +
        "package io.github.dl4p1n.waypoint.composeapp.sync\n\n" +
        "internal object SyncSchemaFile {\n" +
        "  /** sync/schema.json, word for word. */\n" +
        "  val SCHEMA_JSON: String by lazy {\n" +
        "    listOf(\n" +
        pieces.joinToString("") { "      ${quote(it)},\n" } +
        "    ).joinToString(\"\")\n" +
        "  }\n" +
        "}\n"
    )
  }
}

val generateSyncSchema =
  tasks.register<GenerateSyncSchema>("generateSyncSchema") {
    schema.set(rootDir.resolve("../sync/schema.json"))
    outputDir.set(layout.buildDirectory.dir("generated/syncSchema/kotlin"))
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
    // The sync contract, from the repo's shared file (see generateSyncSchema above).
    commonMain { kotlin.srcDir(generateSyncSchema) }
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
