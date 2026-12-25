import java.time.Duration

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "io.github.dl4p1n.waypoint"
  compileSdk = 36
  defaultConfig {
    applicationId = "io.github.dl4p1n.waypoint"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Release signing, from four Gradle properties kept outside the repo (docs/development.md, "A signed release build").
  // Without all four, the release build is unsigned and the debug build is as always.
  val signing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword").map { providers.gradleProperty("waypoint.release.$it").orNull?.takeIf(String::isNotBlank) }
  if (signing.all { it != null }) {
    signingConfigs {
      create("release") {
        storeFile = file(signing[0]!!)
        storePassword = signing[1]
        keyAlias = signing[2]
        keyPassword = signing[3]
      }
    }
  } else if (signing.any { it != null }) {
    logger.warn("Only some of the waypoint.release properties are set, so the release build won't be signed.")
  }

  buildTypes {
    release {
      signingConfig = signingConfigs.findByName("release")
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }

  // The exported schemas, so migration tests can build each old version of the database. The database is shared
  // code now, so its schemas are the shared module's.
  sourceSets {
    getByName("androidTest") {
      assets.directories.add(rootDir.resolve("shared/schemas").canonicalPath)
      // The fake PC listener and its made-up certificates, shared with the JVM tests.
      kotlin.directories.add("$projectDir/src/testShared/kotlin")
      assets.directories.add("$projectDir/src/testShared/resources")
      // The shared sync vectors, so the merge cases also run on Room on the device.
      assets.directories.add(rootDir.resolve("../sync/vectors").canonicalPath)
    }
    // The calendar rules shared with the PC app, packed as assets: rules.json and windows-zones.json.
    getByName("main") { assets.directories.add(rootDir.resolve("../shared/calendar/runtime").canonicalPath) }
    // JVM tests read the very same shared files the PC tests read, from the repo, not a copy.
    getByName("test") {
      resources.directories.add(rootDir.resolve("../shared/calendar").canonicalPath)
      // The sync contract shared with the PC (schema.json and vectors/), and Room's exported schemas for SyncSchemaTest.
      resources.directories.add(rootDir.resolve("../sync").canonicalPath)
      resources.directories.add(rootDir.resolve("shared/schemas").canonicalPath)
      kotlin.directories.add("$projectDir/src/testShared/kotlin")
      resources.directories.add("$projectDir/src/testShared/resources")
    }
  }

  testOptions {
    // The logic tests run on the JVM and never touch Android classes, so a stray call fails loudly.
    unitTests.isReturnDefaultValues = false
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  // Waypoint's pure-Kotlin logic, shared with the iPhone app.
  implementation(project(":shared"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Local database. The database itself is in :shared; Room's code for it is made there.
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.rules)
  androidTestImplementation(libs.androidx.test.espresso.core)
  androidTestImplementation(libs.kotlinx.coroutines.test)
  androidTestImplementation(libs.androidx.room.testing)

  // Navigation
  implementation(libs.kotlinx.serialization.core)
  // Reads the shared calendar rules (approved in docs/design/general-calendar-plan.md, decision 1)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // PC sync: syncs every 15 minutes and when the network comes back, while paired.
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.glance.appwidget)
  // Reads the PC's pairing QR on the phone (approved in docs/design/sync-design.md, Decisions 1): CameraX for the camera,
  // ZXing for the code. Neither sends anything, and nothing here needs Google Play services.
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.compose)
  implementation(libs.zxing.core)
}

// The sync contract shared with the PC (sync/schema.json at the repo root), packed as the asset sync/schema.json, so
// the phone reads the very file the PC does. Only the schema goes in, not the test vectors beside it.
abstract class CopySyncSchema : DefaultTask() {
  @get:InputFile abstract val schema: RegularFileProperty

  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun copy() {
    val folder = outputDir.get().asFile.resolve("sync")
    folder.mkdirs()
    schema.get().asFile.copyTo(folder.resolve("schema.json"), overwrite = true)
  }
}

val copySyncSchema =
  tasks.register<CopySyncSchema>("copySyncSchema") {
    schema.set(rootDir.resolve("../sync/schema.json"))
    outputDir.set(layout.buildDirectory.dir("generated/syncSchema"))
  }

androidComponents { onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(copySyncSchema, CopySyncSchema::outputDir) } }

// The quick-capture and budget cases are shared with the PC at the repo root, outside android/. The JVM tests read
// them there, so a change to them reruns the tests.
tasks.withType<Test>().configureEach {
  // A test that waits forever fails its own task, by name and with the reports so far, not the whole CI job.
  timeout.set(Duration.ofMinutes(10))
  inputs.dir(rootDir.resolve("../tests/vectors").normalize()).withPathSensitivity(PathSensitivity.RELATIVE)
  inputs.dir(rootDir.resolve("../shared/budget").normalize()).withPathSensitivity(PathSensitivity.RELATIVE)
}
