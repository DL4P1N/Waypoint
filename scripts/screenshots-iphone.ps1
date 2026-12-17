# Copies the iPhone screenshots in docs/images from the newest successful iOS workflow run on main.
# The simulator run in .github/workflows/ios.yml takes them with made-up data; this picks the README ones and
# scales them to 400 px wide. Needs the GitHub CLI (gh), signed in.
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/screenshots-iphone.ps1 [-RunId 123]
param([string]$RunId)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $RunId) {
  $RunId = gh run list --workflow ios.yml --branch main --status success --limit 1 --json databaseId --jq '.[0].databaseId'
  if (-not $RunId) { throw 'No successful iOS run found on main.' }
}
$tmp = Join-Path ([IO.Path]::GetTempPath()) "waypoint-iphone-shots-$RunId"
if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
gh run download $RunId -n iphone-screenshots -D $tmp
if ($LASTEXITCODE -ne 0) { throw "Could not download the screenshots from run $RunId." }

# README name = the CI file it comes from.
$pick = [ordered]@{
  'iphone-home'       = 'home-2-with-lists-and-notes.png'
  'iphone-todo'       = '1b-todo.png'
  'iphone-week'       = 'week-1-this-week.png'
  'iphone-budget'     = 'budget-1-overview.png'
  'iphone-home-light' = 'home-light.png'
  'iphone-home-sepia' = 'home-sepia.png'
}
Add-Type -AssemblyName System.Drawing
foreach ($name in $pick.Keys) {
  $from = Join-Path $tmp $pick[$name]
  if (-not (Test-Path $from)) { throw "Run $RunId has no $($pick[$name])." }
  $src = [System.Drawing.Image]::FromFile($from)
  try {
    $w = 400; $h = [int][math]::Round($src.Height * $w / $src.Width)
    $bmp = New-Object System.Drawing.Bitmap $w, $h
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = 'HighQualityBicubic'
    $g.DrawImage($src, 0, 0, $w, $h)
    $g.Dispose()
    $bmp.Save((Join-Path $root "docs\images\$name.png"), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
  } finally { $src.Dispose() }
}
Remove-Item -Recurse -Force $tmp
Write-Host "iPhone screenshots from run $RunId copied to docs/images. Look at each one before keeping it."
