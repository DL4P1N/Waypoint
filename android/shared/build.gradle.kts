import java.time.Duration

// Waypoint's pure-Kotlin logic, shared by the Android app and the iPhone app (through :composeApp).
// No Compose and no Android classes in commonMain: only the Kotlin standard library, kotlinx-serialization,
// kotlinx-datetime and Room (the database, whose builder is the one platform-specific piece, in androidMain and iosMain).
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
}

// The shared tests read the files the PC tests read (sync/, shared/calendar, shared/budget, shared/evening,
// shared/notes, shared/suggest, tests/vectors) straight from the repo, on the JVM and on the iPhone simulator alike, so this writes
// the repo's folder into a small Kotlin file. -PsyncVectors=all (or a list such as hlc,wire,merge) also runs the
// pending sync vectors, as in the app.
abstract class GenerateTestSettings : DefaultTask() {
  @get:Input abstract val repoRoot: Property<String>

  @get:Input abstract val syncVectors: Property<String>

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun write() {
    val file = outputDir.get().asFile.resolve("io/github/dl4p1n/waypoint/testing/TestSettings.kt")
    file.parentFile.mkdirs()
    fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
    file.writeText(
      """
      |// Written by :shared:generateTestSettings. Do not edit.
      |package io.github.dl4p1n.waypoint.testing
      |
      |object TestSettings {
      |  /** The repo's root folder, with forward slashes. */
      |  const val REPO_ROOT: String = ${quote(repoRoot.get())}
      |
      |  /** The -PsyncVectors value: empty, "all", or a list such as "hlc,wire,merge". */
      |  const val SYNC_VECTORS: String = ${quote(syncVectors.get())}
      |}
      |"""
        .trimMargin()
    )
  }
}

val generateTestSettings =
  tasks.register<GenerateTestSettings>("generateTestSettings") {
    repoRoot.set(rootDir.parentFile.invariantSeparatorsPath)
    syncVectors.set(providers.gradleProperty("syncVectors").orElse(""))
    outputDir.set(layout.buildDirectory.dir("generated/testSettings/kotlin"))
  }

// The live interop test (LiveInteropTest, run by scripts/sync-interop.ps1) connects the way Android does: the app's own
// TlsConnector, copied here so the JVM test compiles it as it is, not a stand-in.
val androidTlsForTests =
  tasks.register<Sync>("androidTlsForTests") {
    from(rootDir.resolve("app/src/main/kotlin")) { include("io/github/dl4p1n/waypoint/sync/PinnedTls.kt") }
    into(layout.buildDirectory.dir("generated/androidTls/kotlin"))
  }

kotlin {
  jvmToolchain(17)

  android {
    namespace = "io.github.dl4p1n.waypoint.shared"
    compileSdk = 36
    minSdk = 26
    // The tests run on the JVM too (testAndroidHostTest), as part of the app's usual testDebugUnitTest.
    withHostTest {}
  }

  iosArm64()
  iosSimulatorArm64()
  // A plain JVM, only so the database tests in commonTest run on the JVM too (jvmTest), through SQLite's bundled
  // driver. The Android host tests can't open Room: on Android it needs a Context.
  jvm()

  sourceSets {
    commonMain.dependencies {
      api(libs.kotlinx.serialization.json)
      api(libs.kotlinx.datetime)
      // The database (WaypointDatabase), shared by both phones.
      api(libs.androidx.room.runtime)
    }
    // The iPhone and the JVM tests open the database through SQLite built into the app. Android keeps its own SQLite.
    iosMain.dependencies { implementation(libs.androidx.sqlite.bundled) }
    jvmMain.dependencies { implementation(libs.androidx.sqlite.bundled) }
    commonTest {
      // The repo's root folder and the -PsyncVectors choice, for tests that read the shared vectors (see below).
      kotlin.srcDir(generateTestSettings)
      dependencies { implementation(libs.kotlin.test) }
    }
    jvmTest { kotlin.srcDir(androidTlsForTests) }
  }
}

// Room's code for each platform. The schema of each version is written to schemas/, where the Android app's
// migration tests read it.
dependencies {
  for (target in listOf("kspAndroid", "kspJvm", "kspIosArm64", "kspIosSimulatorArm64")) add(target, libs.androidx.room.compiler)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// The app's usual `testDebugUnitTest` also runs these tests on the JVM, so one command still checks everything.
tasks.register("testDebugUnitTest") {
  group = "verification"
  description = "Runs the shared tests on the JVM (testAndroidHostTest, and jvmTest for the database)."
  dependsOn("testAndroidHostTest", "jvmTest")
}

// The iPhone simulator's tests name each test in the log as it finishes, so CI shows what really ran.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
  testLogging { events("passed", "skipped", "failed") }
}

// CI picks an iPhone simulator that its Xcode has and passes it as -PiosSimulator=<id or name>.
providers.gradleProperty("iosSimulator").orNull?.let { simulator ->
  tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach { device.set(simulator) }
}

// The vector files live at the repo root, outside android/, so a change to them reruns the tests.
tasks.withType<Test>().configureEach {
  // A test that waits forever fails its own task, by name and with the reports so far, not the whole CI job.
  timeout.set(Duration.ofMinutes(10))
  for (folder in listOf("sync", "shared/calendar", "shared/budget", "shared/evening", "shared/look", "shared/notes", "shared/suggest", "tests/vectors")) {
    inputs.dir(rootDir.resolve("../$folder").normalize()).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("repo-$folder")
  }
  // KeyboardWayTest reads the iPhone screens' own code, which has no tests of its own.
  inputs.dir(rootDir.resolve("composeApp/src/commonMain")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iphone-screens")
}

// -PsyncInteropHost=<path to SyncInteropHost.dll> runs LiveInteropTest against the PC's real listener in that host
// (scripts/sync-interop.ps1 builds it). Without it the test does nothing, so the usual runs are unchanged.
providers.gradleProperty("syncInteropHost").orNull?.let { host ->
  tasks.named<Test>("jvmTest") {
    systemProperty("waypoint.syncInteropHost", host)
    timeout.set(Duration.ofHours(2))
    // A live run checks the PC as it is now, so it never counts as up to date.
    outputs.upToDateWhen { false }
  }
}
