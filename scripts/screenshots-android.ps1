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

# A phone that has only just started can put "System UI isn't responding" over every picture, so let it settle first
# and keep such messages off while the pictures are taken.
& $adb shell am wait-for-broadcast-idle | Out-Null
Start-Sleep -Seconds 20
& $adb shell settings put global hide_error_dialogs 1
# With the device's animations off, the app shows its reduced motion look: labels that stay and a line that doesn't glide.
$motion = "$(& $adb shell settings get global animator_duration_scale)".Trim()
& $adb shell settings put global animator_duration_scale 1
& $adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS | Out-Null
$run = & $adb shell am instrument -w -e class io.github.dl4p1n.waypoint.screenshots.ScreenshotsTest -e screenshots true io.github.dl4p1n.waypoint.test/androidx.test.runner.AndroidJUnitRunner | Out-String
& $adb shell settings delete global hide_error_dialogs | Out-Null
if ($motion -and $motion -ne 'null') { & $adb shell settings put global animator_duration_scale $motion } else { & $adb shell settings delete global animator_duration_scale | Out-Null }
Write-Host "The device's animation setting was: $motion"
Write-Host $run
if ($run -notmatch 'OK \(1 test\)') { throw 'The screenshot test failed.' }

$remote = '/sdcard/Android/data/io.github.dl4p1n.waypoint/files/screenshots'
$dest = Join-Path $root 'docs\images'
foreach ($name in 'android-home', 'android-todo', 'android-week', 'android-budget', 'android-home-light', 'android-home-sepia', 'android-bar-mid-drag') {
  & $adb pull "$remote/$name.png" (Join-Path $dest "$name.png")
  if ($LASTEXITCODE -ne 0) { throw "Could not pull $name.png" }
}
Write-Host 'Screenshots refreshed in docs/images. Look at each one before keeping it.'
