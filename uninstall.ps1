# Takes out what install.ps1 put on this PC: the program files and versions, the Start Menu shortcut, and the Start
# with Windows entry. A running copy is asked to close first, the same way an update asks. Your data folder (notes,
# to-dos, budget, settings) is never touched, even when it's inside the install folder.
#
#   .\uninstall.ps1
#
# -InstallRoot uninstalls from somewhere else, for trying the uninstaller itself. It then leaves the shortcut and
# sign-in entry alone unless -StartMenuFolder or -RunKey says where to find them, and takes -DataDir, or data inside
# the install root, for that copy's data folder.

param(
    [string]$InstallRoot,
    [string]$DataDir,
    # The registry key for the sign-in entry instead of HKCU\...\CurrentVersion\Run.
    [string]$RunKey,
    # The folder the shortcut is in instead of the Start Menu's Programs.
    [string]$StartMenuFolder,
    # How long a running copy that has started closing may take to save before the uninstall gives up and leaves it be.
    [int]$CloseLimitSeconds = 120
)

$ErrorActionPreference = 'Stop'

# How a running copy is found and asked to close, and how the data folder is worked out, are install.ps1's own, so
# the two can't come to differ. Only its functions are loaded; nothing of an install runs.
$installer = Join-Path $PSScriptRoot 'install.ps1'
if (-not (Test-Path -LiteralPath $installer)) { throw "install.ps1 isn't beside this script, so nothing was changed." }
[Management.Automation.Language.Parser]::ParseFile($installer, [ref]$null, [ref]$null).
    FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] }, $false) |
    ForEach-Object { . ([scriptblock]::Create($_.Extent.Text)) }

$realInstall = -not $InstallRoot
if ($realInstall) {
    $InstallRoot = Join-Path $env:LOCALAPPDATA 'Programs\Waypoint'
    $saved = Get-SavedDataDir
    $dataFolder = Get-DataFolder $saved $InstallRoot
    $childEnvironment = @{ WAYPOINT_DATA_DIR = $saved }
    if (-not $RunKey) { $RunKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' }
    if (-not $StartMenuFolder) { $StartMenuFolder = [Environment]::GetFolderPath('Programs') }
} else {
    $InstallRoot = [IO.Path]::GetFullPath($InstallRoot)
    if (-not $DataDir) { $DataDir = Join-Path $InstallRoot 'data' }
    $DataDir = [IO.Path]::GetFullPath($DataDir)
    $dataFolder = Get-DataFolder $DataDir $InstallRoot
    $childEnvironment = @{ WAYPOINT_DATA_DIR = $DataDir }
}

$exe = Join-Path $InstallRoot 'Waypoint.exe'
$versionsDir = Join-Path $InstallRoot 'versions'
$currentFile = Join-Path $InstallRoot 'current.txt'
# There from the first thing removed to the last, so an uninstall that was stopped partway can be finished.
$startedFile = Join-Path $InstallRoot 'uninstalling.txt'
$resuming = Test-Path -LiteralPath $startedFile

# An install has a note naming one of its versions, which has a Waypoint.exe. One from before versions were kept is this
# project's own exe, which is built from a Waypoint.dll.
$current = if (Test-Path -LiteralPath $currentFile) { "$(Get-Content -LiteralPath $currentFile -TotalCount 1)".Trim() }
$looksInstalled = $resuming -or
    ($current -match '^\d{8}-\d{6}-[\w.-]+$' -and (Test-Path -LiteralPath (Join-Path (Join-Path $versionsDir $current) 'Waypoint.exe'))) -or
    ((Test-Path -LiteralPath $exe) -and (Get-Item -LiteralPath $exe).VersionInfo.OriginalFilename -eq 'Waypoint.dll')
# A refusal is written rather than thrown, so it reads as one plain line.
function Stop-Uninstall([string]$why) {
    Write-Host $why
    exit 1
}
if (-not $looksInstalled) { Stop-Uninstall "$InstallRoot doesn't look like a Waypoint install, so nothing was changed." }
try { Assert-DataApart $InstallRoot $dataFolder } catch { Stop-Uninstall "$_" }

# The installer never makes versions a link, and removing through one would remove somewhere else.
if ((Test-Path -LiteralPath $versionsDir) -and ((Get-Item -LiteralPath $versionsDir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
    Stop-Uninstall "$versionsDir is a link to another folder, which the installer doesn't make, so nothing was changed."
}

$script:closeRefused = $false
try {
    Stop-Installed
} catch {
    Stop-Uninstall "Waypoint is still running, so nothing was removed. Close it from its tray icon, then run this again. ($_)"
}

$left = New-Object System.Collections.Generic.List[string]
$realData = Get-RealPath $dataFolder
Set-Content -LiteralPath $startedFile -Value 'Waypoint is being uninstalled. Run uninstall.ps1 again to finish.' -Encoding ASCII

# Whether something is in the data folder, by its path or by where it really is.
function Test-InData([string]$path) { (Test-Within $path $dataFolder) -or (Test-Within (Get-RealPath $path) $realData) }

# The version folders the installer made: named for when they were built, with a Waypoint.exe in them unless they're
# half made or an uninstall was stopped partway. Any other folder kept in versions isn't looked at.
function Get-OwnVersions {
    if (-not (Test-Path -LiteralPath $versionsDir)) { return }
    Get-ChildItem -LiteralPath $versionsDir -Directory -Force | Where-Object {
        $_.Name -match '^\d{8}-\d{6}-' -and -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) -and
        ($resuming -or $_.Name -like '*.partial' -or (Test-Path -LiteralPath (Join-Path $_.FullName 'Waypoint.exe')))
    }
}

# Removes one file the installer put there, unless it's in the data folder. One that can't be removed, such as
# waypoint-mcp.exe while an AI app has it open, is remembered.
function Remove-OwnFile([string]$path) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf) -or (Test-InData $path)) { return }
    try { Remove-Item -LiteralPath $path -Force } catch { $left.Add($path) }
}

# The files at the install root are the ones some version has, so anything else kept there stays.
$ours = @('Waypoint.exe', 'Waypoint.previous.exe') + @(Get-OwnVersions | Where-Object { $_.Name -notlike '*.partial' } | ForEach-Object {
    foreach ($relative in Get-RelativeFiles $_.FullName) { $relative; "$relative.new"; "$relative.old" }
})
$folders = New-Object System.Collections.Generic.HashSet[string]
foreach ($relative in $ours) {
    Remove-OwnFile (Join-Path $InstallRoot $relative)
    for ($parent = Split-Path $relative; $parent; $parent = Split-Path $parent) { [void]$folders.Add($parent) }
}

# Folders that held those files, deepest first, once they're empty.
function Remove-IfEmpty([string]$folder) {
    if (-not (Test-Path -LiteralPath $folder -PathType Container) -or (Test-InData $folder)) { return }
    if (Get-ChildItem -LiteralPath $folder -Force | Select-Object -First 1) { return }
    try { Remove-Item -LiteralPath $folder -Force } catch { $left.Add($folder) }
}
foreach ($relative in @($folders | Sort-Object Length -Descending)) { Remove-IfEmpty (Join-Path $InstallRoot $relative) }

# The version folders. The list of what to remove comes from them, so they
# and the note of the current one stay until everything else is gone, and running this again can finish the job.
if ($left.Count -eq 0 -and (Test-Path -LiteralPath $versionsDir)) {
    foreach ($version in @(Get-OwnVersions)) {
        try { Remove-Item -LiteralPath $version.FullName -Recurse -Force } catch { $left.Add($version.FullName) }
    }
    Remove-IfEmpty $versionsDir
}

if ($left.Count -eq 0) {
    foreach ($name in @('current.txt', 'current.txt.new', 'previous.txt', 'previous.txt.new')) {
        Remove-OwnFile (Join-Path $InstallRoot $name)
    }
}

# The shortcut and the sign-in entry go only when they start this copy, so one that starts another stays.
if ($StartMenuFolder) {
    $link = Join-Path $StartMenuFolder 'Waypoint.lnk'
    try {
        if ((Test-Path -LiteralPath $link) -and (New-Object -ComObject WScript.Shell).CreateShortcut($link).TargetPath -eq $exe) {
            Remove-Item -LiteralPath $link -Force
            Write-Host 'Removed the Start Menu shortcut.'
        }
    } catch {
        Write-Warning "Couldn't remove the Start Menu shortcut $link ($_)."
    }
}
if ($RunKey) {
    try {
        $entry = if (Test-Path -LiteralPath $RunKey) { [string](Get-Item -LiteralPath $RunKey).GetValue('Waypoint') }
        if ($entry -and $entry.TrimStart('"').StartsWith($exe, [StringComparison]::OrdinalIgnoreCase)) {
            Remove-ItemProperty -LiteralPath $RunKey -Name 'Waypoint'
            Write-Host 'Removed the Start with Windows entry.'
        }
    } catch {
        Write-Warning "Couldn't remove the Start with Windows entry ($_)."
    }
}

if ($left.Count -eq 0) { Remove-OwnFile $startedFile }
Remove-IfEmpty $InstallRoot

if ($left.Count -gt 0) {
    Write-Host "These couldn't be removed, most likely because something has them open:"
    $left | ForEach-Object { Write-Host "  $_" }
    Write-Host 'Close any AI app that uses Waypoint, then run this again to finish.'
} else {
    Write-Host "Waypoint was uninstalled from $InstallRoot."
    if (Test-Path -LiteralPath $InstallRoot) { Write-Host "That folder is still there, since it holds things the installer didn't put there." }
}

# The data stays, so say where it is and how to be rid of it.
$places = @($dataFolder)
if ($realInstall) { $places += Get-DataFolder $null $InstallRoot }
$kept = @($places | Select-Object -Unique | Where-Object { Test-Path -LiteralPath $_ })
if ($kept.Count -eq 0) {
    Write-Host "No data folder was found at $dataFolder."
} else {
    Write-Host "Your notes, to-dos, budget and settings weren't touched. They're still in:"
    $kept | ForEach-Object { Write-Host "  $_" }
    Write-Host 'To delete them for good, delete that folder yourself in File Explorer (paste its path into the address bar).'
    Write-Host 'Installing Waypoint again picks them up.'
}
if ($left.Count -gt 0) { exit 1 }
exit 0
