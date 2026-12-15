// The iPhone app's Compose Multiplatform screens. The Android app keeps its own Jetpack Compose screens for now and
// does not use this module, so these Compose libraries never reach the Android app.
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.compose.compiler)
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
