# Retakes the Android screenshots in docs/images from the made-up demo data.
# Needs one emulator or phone connected (a debug build, which has the demo seeder). It installs the debug app and the
# test, runs only ScreenshotsTest with -e screenshots true, and pulls the PNGs.
# It replaces the data in the app on that device, so use an emulator.
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-android.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }

Push-Location (Join-Path $root 'android')
try {
  # Installed, not run through Gradle's connected task, which uninstalls the app (and the pictures) when it finishes.
  & .\gradlew.bat :app:installDebug :app:installDebugAndroidTest
  if ($LASTEXITCODE -ne 0) { throw 'The install failed.' }
} finally { Pop-Location }

$run = & $adb shell am instrument -w -e class io.github.dl4p1n.waypoint.screenshots.ScreenshotsTest -e screenshots true io.github.dl4p1n.waypoint.test/androidx.test.runner.AndroidJUnitRunner | Out-String
Write-Host $run
if ($run -notmatch 'OK \(1 test\)') { throw 'The screenshot test failed.' }

$remote = '/sdcard/Android/data/io.github.dl4p1n.waypoint/files/screenshots'
$dest = Join-Path $root 'docs\images'
foreach ($name in 'android-home', 'android-todo', 'android-week', 'android-budget', 'android-home-light', 'android-home-sepia', 'android-bar-mid-drag') {
  & $adb pull "$remote/$name.png" (Join-Path $dest "$name.png")
  if ($LASTEXITCODE -ne 0) { throw "Could not pull $name.png" }
}
Write-Host 'Screenshots refreshed in docs/images. Look at each one before keeping it.'
