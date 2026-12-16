# The live sync interop test: the PC's real sync listener (tests/SyncInteropHost, over a temp database of made-up rows)
# against the phone's real sync engine (android/shared LiveInteropTest, on the JVM with the bundled SQLite and
# Android's TlsConnector), over real TLS on 127.0.0.1. It pairs by QR and by typed code, syncs both ways, and checks
# the never_keys stay put. Never touches the real database or the installed app.
#
# Needs the .NET 10 SDK and a JDK 17+, and android/local.properties (or ANDROID_HOME) for Gradle.
# Runs one heavy build at a time, and stops the Gradle daemon afterwards.
# Not 'Stop': Windows PowerShell 5.1 would treat Gradle's warnings on stderr as errors. Exit codes are checked instead.
$root = Split-Path -Parent $PSScriptRoot

dotnet build (Join-Path $root 'tests/SyncInteropHost/SyncInteropHost.csproj') -c Debug -nologo -v q
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
$hostDll = Join-Path $root 'tests/SyncInteropHost/bin/Debug/net10.0/SyncInteropHost.dll'

Push-Location (Join-Path $root 'android')
try {
    $gradlew = if ($IsLinux -or $IsMacOS) { './gradlew' } else { '.\gradlew.bat' }
    & $gradlew :shared:jvmTest --tests '*LiveInteropTest*' "-PsyncInteropHost=$hostDll"
    $result = $LASTEXITCODE
    & $gradlew --stop | Out-Null
}
finally {
    Pop-Location
}
exit $result
