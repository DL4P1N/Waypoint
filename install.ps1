# Builds Waypoint.exe and waypoint-mcp.exe, installs them for this user, starts Waypoint, and runs it at sign-in.
# Run it again to install an update. Your data and settings aren't touched.
#
# Each build is kept whole in versions\<time>-<commit>, checked against what was built, and only then swapped in as
# the one Waypoint.exe that the Start Menu shortcut and the sign-in entry start. If the new version doesn't stay
# running, the previous one is put back by itself. The current version and the one running before it are kept.
#
#   .\install.ps1              build, install, and start
#   .\install.ps1 -RunTests    run the tests first, and change nothing if any fail
#   .\install.ps1 -Rollback    go back to the previous version
#
# -InstallRoot installs somewhere else, for trying the installer itself. It leaves the shortcut and sign-in entry
# alone and starts that copy as a trial run on its own data folder (-DataDir, or data inside the install root), so it
# never opens your real data or meets the installed copy.

param(
    [string]$InstallRoot,
    [string]$DataDir,
    [switch]$Rollback,
    # Installs this already-built folder instead of building. Used to try the installer quickly.
    [string]$PublishedFolder,
    # Runs tests\Waypoint.Core.Tests before building, for someone changing the code: GitHub runs them on every change.
    # Not with -PublishedFolder, since nothing is built.
    [switch]$RunTests,
    # What skipped the tests when they ran by default. Still taken, and changes nothing.
    [switch]$SkipTests,
    # The registry key for the sign-in entry instead of HKCU\...\CurrentVersion\Run. Given with -InstallRoot, the
    # entry is managed there too (the shortcut still isn't), so a test can use a key of its own.
    [string]$RunKey,
    # How long a new version has to stay running before it counts as started.
    [int]$StartCheckSeconds = 8,
    # How long a running copy that has started closing may take to save before the install gives up and leaves it be.
    [int]$CloseLimitSeconds = 120
)

$ErrorActionPreference = 'Stop'

# Installing removes files the version doesn't have, so a folder with other things in it is never used. $ownEntries are
# left by an install that didn't finish, so they're fine. In the usual folder another program could have the same name,
# so there a Waypoint.exe only counts when it's this one, which is built from a Waypoint.dll.
function Assert-OwnFolder([string]$root, [string[]]$ownEntries, [bool]$checkExe, [string]$advice) {
    if (-not (Test-Path -LiteralPath $root) -or (Test-Path -LiteralPath (Join-Path $root 'current.txt'))) { return }
    # An uninstall that was stopped partway leaves this, and installing again is fine.
    if (Test-Path -LiteralPath (Join-Path $root 'uninstalling.txt')) { return }
    if (-not (Get-ChildItem -LiteralPath $root -Force | Where-Object { $ownEntries -notcontains $_.Name } | Select-Object -First 1)) { return }
    $there = Join-Path $root 'Waypoint.exe'
    if ((Test-Path -LiteralPath $there) -and (-not $checkExe -or (Get-Item -LiteralPath $there).VersionInfo.OriginalFilename -eq 'Waypoint.dll')) { return }
    throw "$root already has other things in it and isn't a Waypoint install, so nothing was changed. $advice"
}

# Whether $path is $folder or is inside it.
function Test-Within([string]$path, [string]$folder) {
    ($path.TrimEnd('\') + '\').StartsWith($folder.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)
}

# The data folder the installed copy will use: the chosen one, or the usual one. A relative one counts from the install
# folder, which is where the Start Menu starts Waypoint.
function Get-DataFolder([string]$chosen, [string]$root) {
    if (-not $chosen) { $chosen = Join-Path $env:LOCALAPPDATA 'Waypoint' }
    [IO.Path]::GetFullPath([IO.Path]::Combine($root, $chosen)).TrimEnd('\')
}

# Where a path really is, with any junction or link along it followed, so a data folder reached through one is compared
# by where its files are. A folder that only looks like a link, such as one OneDrive keeps, has no target and stays.
function Get-RealPath([string]$path, [int]$depth = 0) {
    $full = [IO.Path]::GetFullPath($path)
    if ($depth -gt 20) { return $full }
    $real = [IO.Path]::GetPathRoot($full)
    $parts = @($full.Substring($real.Length).Split('\') | Where-Object { $_ })
    for ($i = 0; $i -lt $parts.Count; $i++) {
        $next = Join-Path $real $parts[$i]
        $item = Get-Item -LiteralPath $next -Force -ErrorAction SilentlyContinue
        $target = if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { @($item.Target)[0] }
        if ($target) {
            $rest = @($parts | Select-Object -Skip ($i + 1)) -join '\'
            return Get-RealPath ([IO.Path]::Combine($real, $target, $rest)) ($depth + 1)
        }
        $real = $next
    }
    $real
}

# Installing replaces and removes files in the install folder, and old versions in versions\ are deleted whole, so the
# data folder can't be either of those, or hold the install folder.
function Assert-DataApart([string]$root, [string]$data) {
    $versions = Join-Path $root 'versions'
    $realData = Get-RealPath $data
    if (-not (Test-Within $root $data) -and -not (Test-Within $data $versions) -and
        -not (Test-Within (Get-RealPath $root) $realData) -and -not (Test-Within $realData (Get-RealPath $versions))) { return }
    throw "Your data folder, $data, can't be told apart from the program's files in $root, so nothing was changed. Move your data to a folder of its own, set WAYPOINT_DATA_DIR to it, and run this again."
}

# The data folder this user has chosen for good. What only this session says doesn't count, since it may be left from
# trying a copy out, and the copy the Start Menu opens never sees it.
function Get-SavedDataDir([scriptblock]$read = { param($scope) [Environment]::GetEnvironmentVariable('WAYPOINT_DATA_DIR', $scope) }) {
    foreach ($scope in @('User', 'Machine')) {
        $folder = & $read $scope
        if ($folder) { return $folder }
    }
}

$realInstall = -not $InstallRoot
if ($realInstall) {
    $InstallRoot = Join-Path $env:LOCALAPPDATA 'Programs\Waypoint'
    $dataFolder = Get-DataFolder (Get-SavedDataDir) $InstallRoot
    Assert-DataApart $InstallRoot $dataFolder
    Assert-OwnFolder $InstallRoot @('versions') $true 'Move what is in it somewhere else, or uninstall the program it belongs to, then run this again.'
} else {
    $InstallRoot = [IO.Path]::GetFullPath($InstallRoot)
    if (-not $DataDir) { $DataDir = Join-Path $InstallRoot 'data' }
    $DataDir = [IO.Path]::GetFullPath($DataDir)
    $dataFolder = Get-DataFolder $DataDir $InstallRoot
    Assert-DataApart $InstallRoot $dataFolder
    $ownEntries = @('versions')
    if ($DataDir -eq (Join-Path $InstallRoot 'data')) { $ownEntries += 'data' }
    Assert-OwnFolder $InstallRoot $ownEntries $false 'Give -InstallRoot an empty or new folder.'
    New-Item -ItemType Directory -Force $DataDir | Out-Null
}
# Given only to the copy this starts (see Test-Start), never left in this session: a trial gets its own data folder,
# its own single-instance name, and no alerts or sending. A real install gets the user's own data folder if they've
# chosen one, as it does from the Start Menu, and nothing from a trial before it.
$childEnvironment = if ($realInstall) { @{ WAYPOINT_DATA_DIR = (Get-SavedDataDir); WAYPOINT_TRIAL = $null } } else { @{ WAYPOINT_DATA_DIR = $DataDir; WAYPOINT_TRIAL = '1' } }

$exe = Join-Path $InstallRoot 'Waypoint.exe'
# Nothing installed here yet, so the sign-in entry is added rather than only kept up to date.
$firstInstall = -not (Test-Path -LiteralPath $exe)
$previousExe = Join-Path $InstallRoot 'Waypoint.previous.exe'
$versionsDir = Join-Path $InstallRoot 'versions'
$currentFile = Join-Path $InstallRoot 'current.txt'
# The version that was running before the current one, written each time one is switched in, so -Rollback goes back
# to a version that really ran rather than to whatever is newest in versions\.
$previousFile = Join-Path $InstallRoot 'previous.txt'

function Get-RelativeFiles([string]$folder) {
    $full = (Resolve-Path -LiteralPath $folder).ProviderPath.TrimEnd('\') + '\'
    Get-ChildItem -LiteralPath $folder -Recurse -File | ForEach-Object { $_.FullName.Substring($full.Length) }
}

function Get-Hash([string]$path) { (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash }

# Checks every file in $from has the same bytes in $to.
function Assert-SameFiles([string]$from, [string]$to) {
    foreach ($relative in Get-RelativeFiles $from) {
        $copy = Join-Path $to $relative
        if (-not (Test-Path -LiteralPath $copy) -or (Get-Hash (Join-Path $from $relative)) -ne (Get-Hash $copy)) {
            throw "The copy of $relative in $to doesn't match what was built. Nothing was switched."
        }
    }
}

# A folder's path written one way: full, upper case, and without a \ at the end unless it's a whole drive.
function Get-FolderKey([string]$path) {
    $full = [IO.Path]::GetFullPath($path)
    if ($full -ne [IO.Path]::GetPathRoot($full)) { $full = $full.TrimEnd('\') }
    $full.ToUpperInvariant()
}

function Get-HashedName([string]$key) {
    $hash = [Security.Cryptography.SHA256]::Create().ComputeHash([Text.Encoding]::UTF8.GetBytes($key))
    'Local\Waypoint-' + ([BitConverter]::ToString($hash) -replace '-', '').Substring(0, 16)
}

# The name the app's single-instance lock uses, so a running copy can be asked to close the usual way. It goes by the
# data folder, however that's written, the same as the app works it out.
function Get-InstanceName {
    $chosen = $childEnvironment.WAYPOINT_DATA_DIR
    if (-not $chosen) { return 'Local\Waypoint' }
    $key = Get-FolderKey $chosen
    if ($key -eq (Get-FolderKey (Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'Waypoint'))) { return 'Local\Waypoint' }
    Get-HashedName $key
}

# Every name a running copy may hold: this version's, and the one older versions made from the path as it was written.
function Get-CloseNames {
    Get-InstanceName
    $chosen = $childEnvironment.WAYPOINT_DATA_DIR
    if ($chosen) {
        $asWritten = Get-HashedName ([IO.Path]::GetFullPath($chosen).ToUpperInvariant())
        if ($asWritten -ne (Get-InstanceName)) { $asWritten }
    }
}

function Get-InstalledProcesses {
    $prefix = $InstallRoot.TrimEnd('\') + '\'
    @(Get-CimInstance Win32_Process -Filter "Name = 'Waypoint.exe'" |
        Where-Object { $_.ExecutablePath -and $_.ExecutablePath.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) })
}

# Asks a running copy from this install to close, so it saves drafts, finishes a recording, and syncs notes a last
# time. A copy that says it has started closing is given up to -CloseLimitSeconds, and if it's still closing then,
# the install stops with nothing switched and leaves it to finish, so nothing it's saving is lost. Only a copy that
# never answers is stopped: one with no closing signal after 20 seconds, and one from before the close request at once.
function Stop-Installed {
    if (@(Get-InstalledProcesses).Count -eq 0) { return }
    $request = $null
    foreach ($instance in @(Get-CloseNames)) {
        if ([Threading.EventWaitHandle]::TryOpenExisting($instance + '.Exit', [ref]$request)) { break }
    }
    if ($request) {
        # Opened before asking, so the signal is still there to see even if the copy has gone by the time it's checked.
        $closing = $null
        $answers = [Threading.EventWaitHandle]::TryOpenExisting($instance + '.Closing', [ref]$closing)
        Write-Host 'Asking Waypoint to close...'
        [void]$request.Set()
        $request.Dispose()
        try {
            $deadline = (Get-Date).AddSeconds(20)
            $answered = $false
            while (@(Get-InstalledProcesses).Count -gt 0 -and (Get-Date) -lt $deadline) {
                if ($answers -and $closing.WaitOne(250)) { $answered = $true; break }
                if (-not $answers) { Start-Sleep -Milliseconds 250 }
            }
            if ($answered) {
                Write-Host 'Waypoint is closing. Waiting while it saves...'
                $deadline = (Get-Date).AddSeconds($CloseLimitSeconds)
                while (@(Get-InstalledProcesses).Count -gt 0 -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 250 }
                if (@(Get-InstalledProcesses).Count -gt 0) {
                    $script:closeRefused = $true
                    throw "Waypoint is still closing after $CloseLimitSeconds seconds, so nothing was switched and it was left to finish saving. Run this again once it has closed."
                }
            }
        } finally {
            if ($closing) { $closing.Dispose() }
        }
        if (@(Get-InstalledProcesses).Count -eq 0) { Write-Host 'Waypoint closed.' }
    }
    for ($attempt = 1; @(Get-InstalledProcesses).Count -gt 0 -and $attempt -le 20; $attempt++) {
        if ($attempt -eq 1) { Write-Host 'Stopping Waypoint...' }
        Get-InstalledProcesses | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        Start-Sleep -Milliseconds 500
    }
    if (@(Get-InstalledProcesses).Count -gt 0) {
        $script:closeRefused = $true
        throw "Waypoint is still running from $InstallRoot and couldn't be stopped. Nothing was switched."
    }
}

# With this install's copy closed, its single-instance lock is still held only by a copy running from somewhere else,
# such as one started from a build folder on the same data folder. A version started now would see that copy, hand
# over to it and close at once, which would look like a broken build, so nothing is switched until it's closed.
# A copy that has only just closed is given a few seconds to let go of it.
function Assert-NoOtherCopy {
    $deadline = (Get-Date).AddSeconds(5)
    while ($true) {
        $other = $null
        if (-not [Threading.Mutex]::TryOpenExisting((Get-InstanceName), [ref]$other)) { return }
        $other.Dispose()
        if ((Get-Date) -ge $deadline) { break }
        Start-Sleep -Milliseconds 250
    }
    $script:closeRefused = $true
    throw "Waypoint is running from somewhere else, not from $InstallRoot, on the same data folder. Close that copy (from its tray icon), then run this again. Nothing was switched."
}

function Get-Current {
    if (Test-Path -LiteralPath $currentFile) { (Get-Content -LiteralPath $currentFile -Raw).Trim() } else { $null }
}

function Set-TextFile([string]$path, [string]$text) {
    $temporary = "$path.new"
    [IO.File]::WriteAllText($temporary, $text)
    Move-Item -LiteralPath $temporary -Destination $path -Force
}

function Set-Current([string]$name) {
    Set-TextFile $currentFile $name
    # Installed again, so there's no half-done uninstall to finish any more.
    Remove-Item -LiteralPath (Join-Path $InstallRoot 'uninstalling.txt') -Force -ErrorAction SilentlyContinue
}

# Version folders, newest first. A half-made one (still .partial) isn't a version.
function Get-Versions {
    if (-not (Test-Path -LiteralPath $versionsDir)) { return @() }
    @(Get-ChildItem -LiteralPath $versionsDir -Directory | Where-Object { $_.Name -notlike '*.partial' } |
        Sort-Object Name -Descending | ForEach-Object { $_.Name })
}

# What -Rollback goes back to: the version that was running before the current one. Without that written down, the
# newest version older than the current one, never a newer one, which may be a build that was never switched in.
function Get-RollbackTarget {
    $current = Get-Current
    $versions = @(Get-Versions)
    if (Test-Path -LiteralPath $previousFile) {
        $recorded = ([string](Get-Content -LiteralPath $previousFile -Raw)).Trim()
        if ($recorded -and $recorded -ne $current -and $versions -contains $recorded) { return $recorded }
    }
    $versions | Where-Object { $_ -ne $current -and (-not $current -or [string]::CompareOrdinal($_, $current) -lt 0) } |
        Select-Object -First 1
}

# Every file a version in versions\ has, and what a switch that was cut off may have left of one. Only these are ever
# removed from the install root, so anything else kept there is left alone.
function Get-VersionFiles {
    foreach ($version in Get-Versions) {
        foreach ($relative in Get-RelativeFiles (Join-Path $versionsDir $version)) { $relative; "$relative.new"; "$relative.old" }
    }
}

# Makes the files at the install root the given version's. Each file is copied beside its old one as .new and checked
# first, then switched in by rename, with the old Waypoint.exe kept as Waypoint.previous.exe. Files an earlier version
# brought that this one doesn't have are removed afterwards. Nothing in the data folder is moved or removed. -restartAfterUndo $false leaves starting anything to the caller when it fails.
function Switch-To([string]$name, [bool]$restartAfterUndo = $true) {
    $source = Join-Path $versionsDir $name
    $files = @(Get-RelativeFiles $source)
    foreach ($relative in $files) {
        if (Test-Within (Join-Path $InstallRoot $relative) $dataFolder) {
            throw "Version $name has a file, $relative, that would go into your data folder, $dataFolder, so nothing was switched. Move your data to a folder of its own, set WAYPOINT_DATA_DIR to it, and run this again."
        }
    }
    foreach ($relative in $files) {
        $target = Join-Path $InstallRoot $relative
        New-Item -ItemType Directory -Force (Split-Path $target) | Out-Null
        Copy-Item -LiteralPath (Join-Path $source $relative) -Destination "$target.new" -Force
        if ((Get-Hash (Join-Path $source $relative)) -ne (Get-Hash "$target.new")) {
            throw "The copy of $relative doesn't match version $name. Nothing was switched."
        }
    }

    try {
        Stop-Installed
        Assert-NoOtherCopy
    } catch {
        # Nothing was switched, so the copies made beside the running files go and it's left as it was.
        foreach ($relative in $files) { Remove-Item -LiteralPath ((Join-Path $InstallRoot $relative) + '.new') -Force -ErrorAction SilentlyContinue }
        throw
    }

    # From here Waypoint is closed, so every old file is moved aside as .old rather than replaced or removed. If any
    # step fails, those moves are undone, current.txt goes back, and the version that was running is started again.
    $oldCurrent = Get-Current
    $movedAside = New-Object System.Collections.Generic.List[string]
    $added = New-Object System.Collections.Generic.List[string]
    $rootLength = $InstallRoot.TrimEnd('\').Length + 1
    try {
        foreach ($relative in $files) {
            $target = Join-Path $InstallRoot $relative
            if (Test-Path -LiteralPath $target) {
                Move-Item -LiteralPath $target -Destination "$target.old" -Force
                $movedAside.Add($relative)
            } else {
                $added.Add($relative)
            }
            Move-Item -LiteralPath "$target.new" -Destination $target
        }

        $keep = @($files) + @('Waypoint.previous.exe', 'current.txt', 'previous.txt') + @($movedAside | ForEach-Object { "$_.old" })
        $brought = [Collections.Generic.HashSet[string]]::new([string[]]@(Get-VersionFiles), [StringComparer]::OrdinalIgnoreCase)
        $stray = @(Get-ChildItem -LiteralPath $InstallRoot -Recurse -File |
            Where-Object { -not (Test-Within $_.FullName $versionsDir) -and -not (Test-Within $_.FullName $dataFolder) } |
            Where-Object { $brought.Contains($_.FullName.Substring($rootLength)) -and $keep -notcontains $_.FullName.Substring($rootLength) } |
            ForEach-Object { $_.FullName.Substring($rootLength) })
        foreach ($relative in $stray) {
            $target = Join-Path $InstallRoot $relative
            Move-Item -LiteralPath $target -Destination "$target.old" -Force
            $movedAside.Add($relative)
        }
        Set-Current $name
    } catch {
        $failure = $_
        $script:switchUndone = $true
        Write-Host "Switching to version $name failed partway: $failure"
        Write-Host $(if ($oldCurrent) { 'Putting back the files that were there...' } else { 'Removing the files it copied...' })
        foreach ($relative in $added) { Remove-Item -LiteralPath (Join-Path $InstallRoot $relative) -Force -ErrorAction SilentlyContinue }
        foreach ($relative in $movedAside) {
            $target = Join-Path $InstallRoot $relative
            if (Test-Path -LiteralPath "$target.old") {
                if (Test-Path -LiteralPath $target) { Move-Item -LiteralPath $target -Destination "$target.new" -Force -ErrorAction SilentlyContinue }
                Move-Item -LiteralPath "$target.old" -Destination $target -Force -ErrorAction SilentlyContinue
            }
        }
        foreach ($relative in $files) { Remove-Item -LiteralPath ((Join-Path $InstallRoot $relative) + '.new') -Force -ErrorAction SilentlyContinue }
        # Even if current.txt can't be written back, the restart below still has to happen.
        try {
            if ($oldCurrent) { Set-Current $oldCurrent } else { Remove-Item -LiteralPath $currentFile -Force -ErrorAction SilentlyContinue }
        } catch {
            Write-Warning "Couldn't write current.txt back to $oldCurrent ($_), so it was left as it was."
        }
        Remove-Item -LiteralPath "$currentFile.new" -Force -ErrorAction SilentlyContinue
        if (-not $oldCurrent) {
            throw "Version $name couldn't be installed ($failure). Nothing was installed here before, so the files it copied were removed. Run this again once that's fixed."
        }
        if (-not $restartAfterUndo) {
            throw "Version $name couldn't be switched in ($failure), so the files of version $oldCurrent were put back."
        }
        if ((Test-Path -LiteralPath $exe) -and (Test-Start)) {
            throw "Version $name couldn't be switched in ($failure), so the files that were there were put back and Waypoint was started again. Nothing was changed."
        }
        throw "Version $name couldn't be switched in ($failure), and the files that were there were put back, but Waypoint didn't start again. Run -Rollback, or start Waypoint.exe in $InstallRoot."
    }

    # Switched, so the version that was running is what -Rollback goes back to. Only a note, so not writing it is
    # reported rather than undoing the switch.
    try {
        if ($oldCurrent) { Set-TextFile $previousFile $oldCurrent } else { Remove-Item -LiteralPath $previousFile -Force -ErrorAction SilentlyContinue }
    } catch {
        Write-Warning "Couldn't note $oldCurrent as the version to go back to ($_)."
    }

    # The old Waypoint.exe stays as Waypoint.previous.exe, and the rest of the old files go.
    foreach ($relative in $movedAside) {
        $old = (Join-Path $InstallRoot $relative) + '.old'
        if ($relative -eq 'Waypoint.exe') {
            Move-Item -LiteralPath $old -Destination $previousExe -Force -ErrorAction SilentlyContinue
        } else {
            Remove-Item -LiteralPath $old -Force -ErrorAction SilentlyContinue
            if ($files -notcontains $relative) { Write-Host "Removed $relative, which version $name doesn't have" }
        }
    }
}

function Start-Copy([string]$path) {
    # Start-Process passes this session's environment on, so it's set for the moment of starting and then put back.
    $saved = @{}
    foreach ($variable in $childEnvironment.Keys) {
        $saved[$variable] = [Environment]::GetEnvironmentVariable($variable, 'Process')
        [Environment]::SetEnvironmentVariable($variable, $childEnvironment[$variable], 'Process')
    }
    try {
        Start-Process -FilePath $path -WorkingDirectory (Split-Path $path) -PassThru
    } finally {
        foreach ($variable in $saved.Keys) { [Environment]::SetEnvironmentVariable($variable, $saved[$variable], 'Process') }
    }
}

# Starts Waypoint.exe, or another copy given, and checks it's still running after a while. One that can't be started
# at all, such as a file held back by antivirus, counts as not staying running, so the version before it goes back.
function Test-Start([string]$path = $exe) {
    try {
        $process = Start-Copy $path
        Start-Sleep -Seconds $StartCheckSeconds
        $process.Refresh()
        return -not $process.HasExited
    } catch {
        Write-Warning "Couldn't start ${path}: $_"
        return $false
    }
}

# Renamed to .partial first, so a folder that's only partly removed is never taken for a version to go back to. One
# that can't be renamed, because a file in it is in use, throws and is left whole.
function Remove-Version([string]$version) {
    $folder = Join-Path $versionsDir $version
    if (-not (Test-Path -LiteralPath $folder)) { return }
    $doomed = "$version.removing-$([Guid]::NewGuid().ToString('N').Substring(0, 8)).partial"
    Rename-Item -LiteralPath $folder -NewName $doomed
    # Whatever is left of it is swept with the other half-made folders after the next install.
    Remove-Item -LiteralPath (Join-Path $versionsDir $doomed) -Recurse -Force -ErrorAction SilentlyContinue
}

# Keeps the current version and the one that was running just before it, which is what -Rollback goes back to, even
# when a newer one was gone back from.
# Runs once the new version is in and running, so a folder that can't be removed is only reported.
function Remove-OldVersions([string]$runningBefore) {
    $current = Get-Current
    foreach ($old in @(Get-Versions | Where-Object { $_ -ne $current -and $_ -ne $runningBefore })) {
        try {
            Remove-Version $old
            Write-Host "Removed old version $old"
        } catch {
            Write-Warning "Couldn't remove old version $old ($_). It's left in $versionsDir."
        }
    }
    # Half-made copies left by an install that was stopped partway.
    Get-ChildItem -LiteralPath $versionsDir -Directory -Filter '*.partial' -ErrorAction SilentlyContinue | ForEach-Object {
        Remove-Item -LiteralPath $_.FullName -Recurse -Force -ErrorAction SilentlyContinue
    }
}

function Set-Launchers {
    if (-not $realInstall -and -not $RunKey) {
        Write-Host 'Left the Start Menu shortcut and sign-in entry alone, since this install has its own -InstallRoot.'
        return
    }
    # Waypoint is closed by now, so a problem here is only reported and it's still started.
    try {
        if ($realInstall) {
            $shell = New-Object -ComObject WScript.Shell
            $shortcut = $shell.CreateShortcut((Join-Path ([Environment]::GetFolderPath('Programs')) 'Waypoint.lnk'))
            $shortcut.TargetPath = $exe
            $shortcut.WorkingDirectory = $InstallRoot
            $shortcut.Save()
        }

        # Added on a first install, and afterwards only kept up to date, so turning "Start with Windows" off in
        # Settings (which removes it) lasts through updates. Written the way Settings writes it.
        $key = if ($RunKey) { $RunKey } else { 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' }
        $exists = (Test-Path -LiteralPath $key) -and $null -ne (Get-Item -LiteralPath $key).GetValue('Waypoint')
        if ($firstInstall -or $exists) {
            if (-not (Test-Path -LiteralPath $key)) { New-Item -Path $key -Force | Out-Null }
            Set-ItemProperty -LiteralPath $key -Name 'Waypoint' -Value "`"$exe`" --at-login"
        } else {
            Write-Host 'Left Waypoint out of starting with Windows, since that was turned off.'
        }
    } catch {
        Write-Warning "Couldn't set the Start Menu shortcut or sign-in entry: $_"
    }
}

# A Waypoint.exe installed before versions were kept becomes a version itself, so it can be gone back to.
function Save-UnversionedInstall {
    if ((Get-Current) -or -not (Test-Path -LiteralPath $exe)) { return }
    $name = (Get-Item -LiteralPath $exe).LastWriteTimeUtc.ToString('yyyyMMdd-HHmmss') + '-before'
    $partial = Join-Path $versionsDir "$name.partial"
    Remove-Item -LiteralPath $partial -Recurse -Force -ErrorAction SilentlyContinue
    New-Item -ItemType Directory -Force $partial | Out-Null
    Get-ChildItem -LiteralPath $InstallRoot -File |
        Where-Object { $_.Name -ne 'Waypoint.previous.exe' -and $_.Name -ne 'previous.txt' -and $_.Name -notlike '*.new' } |
        ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $partial }
    Assert-SameFiles $partial $InstallRoot
    Rename-Item -LiteralPath $partial -NewName $name
    Set-Current $name
    Write-Host "Kept the Waypoint.exe already installed as version $name"
}

if ($Rollback) {
    $current = Get-Current
    $previous = Get-RollbackTarget
    if (-not $previous) { throw "There's no previous version in $versionsDir to go back to. Nothing was changed." }
    Switch-To $previous
    Set-Launchers
    if (Test-Start) {
        Write-Host "Went back from version $current to $previous, and it's running."
        exit 0
    }
    throw "Went back from version $current to $previous, but it didn't stay running. Run -Rollback again to return to $current."
}

# Whether there's a .NET SDK here that can build Waypoint.
function Test-Sdk {
    # Anything dotnet writes to stderr, or dotnet not being found at all, would stop the script under 'Stop' in
    # Windows PowerShell 5.1, so it's run with errors only counted as a missing SDK.
    $ErrorActionPreference = 'Continue'
    $listed = try { & dotnet --list-sdks 2>$null } catch { }
    [bool]($listed | Where-Object { $_ -match '^(\d+)\.' -and [int]$Matches[1] -ge 10 })
}

# Windows' own kind of processor, whatever this PowerShell runs as.
function Get-Machine { [Environment]::GetEnvironmentVariable('PROCESSOR_ARCHITECTURE', 'Machine') }

# Where Waypoint.exe looks for .NET. It's built for x64, so on an ARM64 PC that's not where the dotnet command is.
function Get-X64DotnetFolders([string]$machine = (Get-Machine)) {
    $env:DOTNET_ROOT_X64
    if ($machine -ne 'ARM64') { $env:DOTNET_ROOT }
    $registered = Get-ItemProperty -LiteralPath 'HKLM:\SOFTWARE\WOW6432Node\dotnet\Setup\InstalledVersions\x64' -ErrorAction SilentlyContinue
    if ($registered) { $registered.InstallLocation }
    $programs = if ($env:ProgramW6432) { $env:ProgramW6432 } else { $env:ProgramFiles }
    Join-Path $programs $(if ($machine -eq 'ARM64') { 'dotnet\x64' } else { 'dotnet' })
}

function Test-DesktopRuntime([string[]]$folders) {
    foreach ($folder in $folders | Where-Object { $_ }) {
        $runtimes = Join-Path $folder 'shared\Microsoft.WindowsDesktop.App'
        if (Get-ChildItem -Path $runtimes -Directory -Filter '10.*' -ErrorAction SilentlyContinue | Select-Object -First 1) { return $true }
    }
    $false
}

# What to install before this can go on, or nothing when it's all here.
function Get-DotnetProblem([bool]$hasSdk, [bool]$hasRuntime, [string]$machine) {
    $sdk = @'
The .NET 10 SDK isn't installed, and Waypoint is built with it. Nothing was changed.
Install the .NET 10 SDK from https://dotnet.microsoft.com/download/dotnet/10.0
(or run: winget install Microsoft.DotNet.SDK.10), then run this again.
'@
    $runtime = @'
The .NET 10 Desktop Runtime for x64 isn't installed, and Waypoint needs it to run. Nothing was changed.
Install ".NET Desktop Runtime 10" for x64 from https://dotnet.microsoft.com/download/dotnet/10.0
(or run: winget install Microsoft.DotNet.DesktopRuntime.10 --architecture x64), then run this again.
'@
    # The SDK brings the runtime for its own kind of processor, so only an ARM64 PC needs both.
    if (-not $hasSdk -and -not $hasRuntime -and $machine -eq 'ARM64') { return "$sdk`n$runtime" }
    if (-not $hasSdk) { return $sdk }
    if (-not $hasRuntime) { return $runtime }
}

# The Install profile builds one small exe that uses the installed .NET 10 Desktop runtime. Checked before anything is
# built or stopped, so something missing never leaves Waypoint stopped.
$dotnetProblem = Get-DotnetProblem ([bool]$PublishedFolder -or (Test-Sdk)) (-not $realInstall -or (Test-DesktopRuntime (Get-X64DotnetFolders))) (Get-Machine)
if ($dotnetProblem) { throw $dotnetProblem }

# Build into a staging folder first, so the running app is only stopped for the moment it takes to switch.
$staging = $PublishedFolder
$ownStaging = -not $staging
if ($ownStaging) {
    if ($RunTests) {
        Write-Host 'Running the tests first. This can take a while (half an hour on a busy PC) and shows little until each set is done.'
        foreach ($project in @('tests\Waypoint.Core.Tests')) {
            Write-Host "Running $project... (started $((Get-Date).ToString('HH:mm')))"
            # A test stuck for 10 minutes fails the run rather than leaving the install waiting forever. What it finds
            # goes in the temp folder, so nothing new appears in the repo.
            dotnet test (Join-Path $PSScriptRoot $project) --nologo --verbosity quiet --blame-hang-timeout 10m `
                --results-directory (Join-Path ([IO.Path]::GetTempPath()) 'waypoint-install-test-results')
            if ($LASTEXITCODE -ne 0) { throw "$project failed. Nothing was changed. Fix it, or run without -RunTests to install anyway." }
        }
    }
    $staging = Join-Path ([IO.Path]::GetTempPath()) "waypoint-publish-$([Guid]::NewGuid().ToString('N'))"
    dotnet publish (Join-Path $PSScriptRoot 'src\Waypoint.App') `
        -p:PublishProfile=Install `
        --configuration Release `
        --output $staging `
        --nologo --verbosity quiet
    if ($LASTEXITCODE -ne 0) { throw 'Publish failed. Nothing was changed.' }
    # waypoint-mcp.exe goes beside Waypoint.exe, so AI apps find it at the same path after every update. An AI app
    # may still be running the old one while it's switched: Windows lets a running exe be renamed, so that's fine.
    dotnet publish (Join-Path $PSScriptRoot 'src\Waypoint.Mcp') `
        -p:PublishProfile=Install `
        --configuration Release `
        --output $staging `
        --nologo --verbosity quiet
    if ($LASTEXITCODE -ne 0) { throw 'Publishing waypoint-mcp.exe failed. Nothing was changed.' }
    if (-not (Test-Path -LiteralPath (Join-Path $staging 'waypoint-mcp.exe'))) {
        throw "The build has no waypoint-mcp.exe in $staging. Nothing was changed."
    }
}
$built = Join-Path $staging 'Waypoint.exe'
if (-not (Test-Path -LiteralPath $built) -or (Get-Item -LiteralPath $built).Length -eq 0) {
    throw "The build has no Waypoint.exe in $staging. Nothing was changed."
}

# The new version goes in a folder of its own, named for when it was built and from which commit, and is checked
# against the build before anything else happens.
$name = (Get-Date).ToUniversalTime().ToString('yyyyMMdd-HHmmss')
try {
    $commit = & git -C $PSScriptRoot rev-parse --short HEAD 2>$null
    if ($LASTEXITCODE -eq 0 -and $commit) {
        $name += "-$commit"
        # Built from changes that aren't committed yet, so the commit alone doesn't say what's in it.
        $changes = & git -C $PSScriptRoot status --porcelain 2>$null
        if ($LASTEXITCODE -eq 0 -and $changes) { $name += '-dirty' }
    }
} catch {
    # Without git the time alone names it.
}
New-Item -ItemType Directory -Force $versionsDir | Out-Null
Save-UnversionedInstall
# Two installs in the same second don't share a folder.
$baseName = $name
for ($n = 2; Test-Path -LiteralPath (Join-Path $versionsDir $name); $n++) { $name = "$baseName-$n" }
$partial = Join-Path $versionsDir "$name.partial"
Remove-Item -LiteralPath $partial -Recurse -Force -ErrorAction SilentlyContinue
try {
    New-Item -ItemType Directory -Force $partial | Out-Null
    Copy-Item -Path (Join-Path $staging '*') -Destination $partial -Recurse -Force
    Assert-SameFiles $staging $partial
    Rename-Item -LiteralPath $partial -NewName $name
} catch {
    Remove-Item -LiteralPath $partial -Recurse -Force -ErrorAction SilentlyContinue
    throw
}
if ($ownStaging) {
    try { Remove-Item -Recurse -Force $staging } catch { Write-Warning "Couldn't remove the build folder $staging ($_)." }
}

$previous = Get-Current
# What -Rollback went back to before this install, put back if this install is undone.
$previousNoted = if (Test-Path -LiteralPath $previousFile) { ([string](Get-Content -LiteralPath $previousFile -Raw)).Trim() } else { $null }
$script:closeRefused = $false
$script:switchUndone = $false
try {
    Switch-To $name
} catch {
    # Whatever stopped it, a version that isn't the one in use goes, so -Rollback never moves forward to a build that
    # was never switched in.
    $installedNow = try { Get-Current } catch { $name }
    if ($installedNow -ne $name) {
        try { Remove-Version $name } catch { Write-Warning "Couldn't remove the folder of version $name ($_)." }
    }
    throw
}
Set-Launchers

if (Test-Start) {
    Remove-OldVersions $previous
    Write-Host "Installed and started version $name from $exe"
    if ($firstInstall) {
        # Waypoint starts with no window. Starting it again asks the running copy to open its own.
        try { [void](Start-Copy $exe) } catch { Write-Warning "Couldn't open the window: $_" }
        Write-Host "Waypoint stays in the tray, by the clock, when its window is closed. Open it from there or from the Start Menu."
    }
    exit 0
}

# It didn't stay running, so the version before it goes back and the one that failed is removed.
Stop-Installed
if (-not $previous) {
    throw "Version $name didn't stay running after $StartCheckSeconds seconds, and there's no earlier version to go back to. Look in errors.log in the data folder."
}
Write-Host "Version $name didn't stay running after $StartCheckSeconds seconds. Going back to version $previous..."
try {
    Switch-To $previous $false
} catch {
    # The files at the install root are still the version that failed, so the one that was running before is started
    # from its own version folder instead, to keep Waypoint open until this is sorted out.
    $switchBackFailure = $_
    $previousCopy = Join-Path (Join-Path $versionsDir $previous) 'Waypoint.exe'
    if ((Test-Path -LiteralPath $previousCopy) -and (Test-Start $previousCopy)) {
        throw "Version $name didn't stay running, and going back to version $previous failed ($switchBackFailure), so $name is still the one installed. Version $previous was started from its folder in $versionsDir for now. Run -Rollback to go back to it properly."
    }
    throw "Version $name didn't stay running, and going back to version $previous failed ($switchBackFailure), so $name is still the one installed and Waypoint isn't running. Run -Rollback to go back to $previous."
}
# Waypoint.previous.exe and previous.txt now name the version that failed, and nothing should go back to it, so
# previous.txt goes back to what it said before this install. Not being able to do any of this doesn't stop the
# version that was put back from being started.
Remove-Item -LiteralPath $previousExe -Force -ErrorAction SilentlyContinue
try {
    if ($previousNoted) { Set-TextFile $previousFile $previousNoted } else { Remove-Item -LiteralPath $previousFile -Force -ErrorAction SilentlyContinue }
} catch {
    Remove-Item -LiteralPath $previousFile -Force -ErrorAction SilentlyContinue
}
try {
    Remove-Version $name
} catch {
    Write-Warning "Couldn't remove the folder of version $name ($_). -Rollback won't go to it, since it's newer than $previous."
}
if (Test-Start) {
    throw "Version $name didn't stay running, so it was removed and version $previous was put back. It's running."
}
throw "Version $name didn't stay running, so it was removed and version $previous was put back, but that didn't stay running either."
