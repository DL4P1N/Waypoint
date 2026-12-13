// Kotlin Multiplatform code shared by the iPhone app and, later, the Android app.
// For now it only holds the first iPhone screen; the Android app does not use it yet.
plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.android.kotlin.multiplatform.library)
  alias(libs.plugins.compose.multiplatform)
  alias(libs.plugins.compose.compiler)
}

kotlin {
  jvmToolchain(17)

  // An Android target, so the shared code is ready for the Android app and compiles on Windows.
  android {
    namespace = "io.github.dl4p1n.waypoint.shared"
    compileSdk = 36
    minSdk = 26
  }

  // The iPhone (iosArm64) and the simulator on Apple-silicon Macs. These only build on macOS.
  listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
    target.binaries.framework {
      // Swift sees this as `import Shared`. Static, so Xcode links it in and nothing needs embedding.
      baseName = "Shared"
      isStatic = true
    }
  }

  sourceSets {
    commonMain.dependencies {
      implementation(libs.cmp.runtime)
      implementation(libs.cmp.foundation)
      implementation(libs.cmp.ui)
    }
  }
}
