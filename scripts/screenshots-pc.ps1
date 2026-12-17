# Retakes the PC screenshots in docs/images (pc-home, pc-todo, pc-week, pc-budget, pc-home-light, pc-home-sepia).
# Draws the main window off screen at 800x600 from made-up data in a fresh temp database, so it never touches your
# real Waypoint data or opens the running app. Runs only ScreenshotTests (one dotnet test at a time), writes the PNGs
# to a temp folder, then copies them into docs/images. Fails if any file is missing. Look at each one before keeping it.
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-pc.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$names = 'pc-home', 'pc-todo', 'pc-week', 'pc-budget', 'pc-home-light', 'pc-home-sepia'
$temp = Join-Path ([IO.Path]::GetTempPath()) "waypoint-screenshots-$([guid]::NewGuid())"
New-Item -ItemType Directory -Path $temp | Out-Null
try {
  $env:WAYPOINT_SCREENSHOTS = $temp
  & dotnet test (Join-Path $root 'tests\Waypoint.App.Tests') --filter ScreenshotTests
  if ($LASTEXITCODE -ne 0) { throw 'The screenshot test failed.' }
  $dest = Join-Path $root 'docs\images'
  foreach ($name in $names) {
    $file = Join-Path $temp "$name.png"
    if (-not (Test-Path $file) -or (Get-Item $file).Length -eq 0) { throw "The test did not make $name.png." }
  }
  foreach ($name in $names) { Copy-Item (Join-Path $temp "$name.png") (Join-Path $dest "$name.png") -Force }
} finally {
  Remove-Item Env:WAYPOINT_SCREENSHOTS -ErrorAction SilentlyContinue
  Remove-Item $temp -Recurse -Force -ErrorAction SilentlyContinue
}
Write-Host 'Screenshots refreshed in docs/images. Look at each one before keeping it.'
