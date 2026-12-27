using System.Diagnostics;
using System.IO;

namespace Waypoint.App.Tests;

/// <summary>
/// Runs install.ps1 as a trial on a temp -InstallRoot with made-up builds. Each build's Waypoint.exe is a few bytes of
/// text, so Windows refuses to start it and nothing ever opens: that is how a version that can't be started (held back
/// by antivirus, say) looks to the installer.
/// </summary>
public sealed class InstallScriptTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-install-test-{Guid.NewGuid():N}");
    private readonly string _root;

    public InstallScriptTests()
    {
        _root = Path.Combine(_folder, "root");
        Directory.CreateDirectory(_folder);
    }

    public void Dispose()
    {
        // A made-up Waypoint.exe that was started closes by itself soon, and can't be deleted before that.
        SpinWait.SpinUntil(() =>
        {
            try
            {
                Directory.Delete(_folder, recursive: true);
                return true;
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
            {
                Thread.Sleep(200);
                return false;
            }
        }, TimeSpan.FromSeconds(10));
    }

    [Fact]
    public void A_new_version_that_cant_be_started_is_taken_out_and_the_one_before_put_back()
    {
        var first = MakeBuild("one", ("extra.dll", "made-up library"));
        var second = MakeBuild("two");

        Assert.NotEqual(0, RunInstall("-PublishedFolder", first).ExitCode);
        var firstVersion = File.ReadAllText(Path.Combine(_root, "current.txt")).Trim();

        var (exitCode, output) = RunInstall("-PublishedFolder", second);

        Assert.NotEqual(0, exitCode);
        Assert.Contains("put back", output);
        Assert.Equal(firstVersion, File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.Equal("made-up build one", File.ReadAllText(Path.Combine(_root, "Waypoint.exe")));
        Assert.True(File.Exists(Path.Combine(_root, "extra.dll")));
        Assert.Equal([firstVersion], Versions());
        Assert.False(File.Exists(Path.Combine(_root, "previous.txt")));
    }

    [Theory]
    [InlineData("data")]
    [InlineData("kept\\data\\")]
    public void Switching_versions_removes_only_what_a_version_brought(string dataName)
    {
        MakeInstalled(current: "20300101-000002-b", previous: "20300101-000001-a", "20300101-000001-a");
        // A library the running version brought and the next one back doesn't have.
        foreach (var folder in new[] { _root, Path.Combine(_root, "versions", "20300101-000002-b") })
        {
            File.WriteAllText(Path.Combine(folder, "extra.dll"), "made-up library");
        }

        // The data folder inside the install folder, and a folder that was the data folder once.
        var data = Path.Combine(_root, dataName);
        var kept = new[] { Path.Combine(data, "waypoint.db"), Path.Combine(data, "backups", "copy.db"), Path.Combine(_root, "old data", "waypoint.db") };
        foreach (var file in kept)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(file)!);
            File.WriteAllText(file, "made-up data");
        }

        // The made-up build can't start, so this ends in an error, but only after the files were switched.
        var (_, output) = RunPowerShell(Script(), "-InstallRoot", _root, "-DataDir", data, "-StartCheckSeconds", "1", "-Rollback");

        Assert.Equal("20300101-000001-a", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.False(File.Exists(Path.Combine(_root, "extra.dll")), output);
        Assert.All(kept, file => Assert.True(File.Exists(file), $"{file} was removed: {output}"));
    }

    [Theory]
    [InlineData("root")]
    [InlineData("root\\")]
    [InlineData("")]
    [InlineData("root\\versions\\data")]
    public void A_data_folder_that_cant_be_told_from_the_program_is_refused(string underTheTestFolder)
    {
        MakeInstalled(current: "20300101-000002-b", previous: "20300101-000001-a", "20300101-000001-a");

        var (exitCode, output) = RunPowerShell(Script(), "-InstallRoot", _root, "-DataDir", Path.Combine(_folder, underTheTestFolder), "-StartCheckSeconds", "1", "-Rollback");

        Assert.NotEqual(0, exitCode);
        Assert.Contains("nothing was changed", output);
        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
    }

    [Fact]
    public void A_build_that_would_put_a_file_in_the_data_folder_is_refused()
    {
        MakeInstalled(current: "20300101-000002-b", previous: null);
        var build = MakeBuild("three");
        Directory.CreateDirectory(Path.Combine(build, "data"));
        File.WriteAllText(Path.Combine(build, "data", "made-up.txt"), "made-up");

        var (exitCode, output) = RunPowerShell(Script(), "-InstallRoot", _root, "-DataDir", Path.Combine(_root, "data"), "-StartCheckSeconds", "1", "-PublishedFolder", build);

        Assert.NotEqual(0, exitCode);
        Assert.Contains("would go into your data folder", output);
        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.False(File.Exists(Path.Combine(_root, "data", "made-up.txt")));
    }

    [Fact]
    public void A_real_install_keeps_its_data_folder_apart_too()
    {
        // The real install can't be run here, so its own two lines are run with made-up folders.
        var output = RunFunctions("""
            $env:LOCALAPPDATA = 'C:\made up'
            $root = 'C:\made up\Programs\Waypoint'
            Get-DataFolder $null $root
            Get-DataFolder 'data\' $root
            foreach ($data in @($null, 'C:\made up\Programs\Waypoint\data', 'C:\made up\Programs', 'c:\MADE UP\programs\waypoint\')) {
                try { Assert-DataApart $root (Get-DataFolder $data $root); 'fine' } catch { 'refused' }
            }
            """);

        Assert.Equal(
            [@"C:\made up\Waypoint", @"C:\made up\Programs\Waypoint\data", "fine", "fine", "refused", "refused"],
            output.Split('\n').Select(line => line.Trim()));
        Assert.Contains("$dataFolder = Get-DataFolder (Get-SavedDataDir) $InstallRoot", File.ReadAllText(Script()));
    }

    [Fact]
    public void Rollback_goes_to_the_version_that_ran_before_and_back_again_never_to_a_newer_build()
    {
        MakeInstalled(current: "20300101-000002-b", previous: "20300101-000001-a", "20300101-000001-a", "20300101-000003-c");

        RunInstall("-Rollback");

        Assert.Equal("20300101-000001-a", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.Equal("made-up build 20300101-000001-a", File.ReadAllText(Path.Combine(_root, "Waypoint.exe")));
        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "previous.txt")).Trim());

        RunInstall("-Rollback");

        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
    }

    [Fact]
    public void An_install_that_was_undone_leaves_rollback_where_it_was()
    {
        MakeInstalled(current: "20300101-000002-b", previous: "20300101-000001-a", "20300101-000001-a");

        var (exitCode, output) = RunInstall("-PublishedFolder", MakeBuild("three"));

        Assert.NotEqual(0, exitCode);
        Assert.Contains("put back", output);
        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.Equal("20300101-000001-a", File.ReadAllText(Path.Combine(_root, "previous.txt")).Trim());
        // The failed version is gone whole, with no half-removed folder left to be taken for a version.
        Assert.Equal(["20300101-000001-a", "20300101-000002-b"], Versions().Order());
    }

    [Fact]
    public void Another_copy_running_from_elsewhere_stops_the_install_before_anything_is_switched()
    {
        MakeInstalled(current: "20300101-000002-b", previous: "20300101-000001-a", "20300101-000001-a");

        // A copy on the same data folder but not from this install, such as one run from a build folder, holds the
        // single-instance lock, so a new version started now would close at once and look broken.
        using var elsewhere = new Mutex(true, Waypoint.Core.Mcp.McpPipe.InstanceName(Path.Combine(_folder, "data")));
        var (exitCode, output) = RunInstall("-PublishedFolder", MakeBuild("three"));

        Assert.NotEqual(0, exitCode);
        Assert.Contains("running from somewhere else", output);
        Assert.DoesNotContain("put back", output);
        Assert.Equal("20300101-000002-b", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.Equal("made-up build 20300101-000002-b", File.ReadAllText(Path.Combine(_root, "Waypoint.exe")));
        Assert.Equal(["20300101-000001-a", "20300101-000002-b"], Versions().Order());
        Assert.Empty(Directory.GetFiles(_root, "*.new"));
        elsewhere.ReleaseMutex();
    }

    [Fact]
    public void Rollback_with_nothing_noted_goes_to_the_newest_older_version()
    {
        MakeInstalled(current: "20300101-000002-b", previous: null, "20300101-000001-a", "20300101-000003-c");

        File.WriteAllText(Path.Combine(_root, "uninstalling.txt"), "made up");

        RunInstall("-Rollback");

        Assert.Equal("20300101-000001-a", File.ReadAllText(Path.Combine(_root, "current.txt")).Trim());
        Assert.False(File.Exists(Path.Combine(_root, "uninstalling.txt")), "it's installed again, so nothing is half uninstalled");
    }

    [Fact]
    public void The_usual_folder_is_only_used_when_whats_in_it_is_Waypoints()
    {
        string Check(string setUp) => RunFunctions($$"""
            $root = '{{_root}}'
            New-Item -ItemType Directory -Force $root | Out-Null
            {{setUp}}
            try { Assert-OwnFolder $root @('versions') $true 'Move it.'; 'fine' } catch { "$_" }
            """);

        Assert.Equal("fine", Check(""));
        Assert.Equal("fine", Check("New-Item -ItemType Directory (Join-Path $root versions) | Out-Null"));

        // What an uninstall that was stopped partway left.
        Assert.Equal("fine", Check("Set-Content (Join-Path $root uninstalling.txt) 'made up'; Set-Content (Join-Path $root notes.txt) 'made up'"));
        File.Delete(Path.Combine(_root, "uninstalling.txt"));
        File.Delete(Path.Combine(_root, "notes.txt"));

        // Another program's Waypoint.exe, or only its files.
        var turnedDown = Check("Set-Content (Join-Path $root Waypoint.exe) 'made-up other program'");
        Assert.Contains("isn't a Waypoint install", turnedDown);
        Assert.Contains("Move it.", turnedDown);
        Assert.Contains("isn't a Waypoint install", Check("Remove-Item (Join-Path $root Waypoint.exe); Set-Content (Join-Path $root notes.txt) 'made up'"));

        // This project's own exe, from before versions were kept, and then an install with a version noted.
        Assert.Equal("fine", Check($"Copy-Item '{Path.Combine(AppContext.BaseDirectory, "Waypoint.exe")}' $root"));
        Assert.Equal("fine", Check("Set-Content (Join-Path $root Waypoint.exe) 'x'; Set-Content (Join-Path $root current.txt) 'one'"));
    }

    [Fact]
    public void An_update_keeps_to_the_data_folder_chosen_for_the_user_and_not_one_left_in_the_session()
    {
        var output = RunFunctions("""
            $env:WAYPOINT_DATA_DIR = 'C:\left over'
            $childEnvironment = @{ WAYPOINT_DATA_DIR = (Get-SavedDataDir { param($scope) if ($scope -eq 'User') { 'C:\made up' } else { 'C:\other' } }); WAYPOINT_TRIAL = $null }
            Get-InstanceName
            Get-SavedDataDir { param($scope) if ($scope -eq 'Machine') { 'C:\other' } }
            $childEnvironment = @{ WAYPOINT_DATA_DIR = (Get-SavedDataDir { }); WAYPOINT_TRIAL = $null }
            Get-InstanceName
            """);

        Assert.Equal(
            [Waypoint.Core.Mcp.McpPipe.InstanceName(@"C:\made up"), @"C:\other", Waypoint.Core.Mcp.McpPipe.InstanceName(null)],
            output.Split('\n').Select(line => line.Trim()));
        Assert.Contains("WAYPOINT_DATA_DIR = (Get-SavedDataDir)", File.ReadAllText(Script()));
    }

    [Fact]
    public void One_data_folder_has_one_instance_name_however_its_written()
    {
        var usual = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Waypoint");
        var other = Path.Combine(_folder, "data");
        string[] paths = [usual, usual + "\\", usual.ToUpperInvariant(), usual.Replace('\\', '/') + "/", other, other + "\\", Path.Combine(other, "..", "data"), @"C:\"];

        var names = paths.Select(path => Waypoint.Core.Mcp.McpPipe.InstanceName(path)).ToArray();

        // The usual folder keeps the plain name, which is what the installed copy holds.
        Assert.All(names[..4], name => Assert.Equal(@"Local\Waypoint", name));
        Assert.All(names[5..7], name => Assert.Equal(names[4], name));
        Assert.NotEqual(@"Local\Waypoint", names[4]);
        Assert.NotEqual(@"Local\Waypoint", names[7]);

        // install.ps1 works out the same ones, and still knows the name an older version made from the path as written.
        var output = RunFunctions(string.Join("\n", paths.Select(path => $"$childEnvironment = @{{ WAYPOINT_DATA_DIR = '{path}' }}; Get-InstanceName")));
        Assert.Equal(names, output.Split('\n').Select(line => line.Trim()));
        var old = RunFunctions($"$childEnvironment = @{{ WAYPOINT_DATA_DIR = '{other}\\' }}; Get-CloseNames");
        Assert.Equal(2, old.Split('\n').Length);
    }

    [Fact]
    public void Whats_missing_of_dotnet_is_asked_for_by_name()
    {
        string Missing(string sdk, string runtime, string machine = "AMD64") => RunFunctions($"Get-DotnetProblem ${sdk} ${runtime} '{machine}'");

        Assert.Empty(Missing("true", "true"));
        // The SDK brings the runtime with it, so it's the one thing to install.
        var both = Missing("false", "false");
        Assert.Contains("Microsoft.DotNet.SDK.10", both);
        Assert.DoesNotContain("DesktopRuntime", both);
        Assert.Contains("Microsoft.DotNet.SDK.10", Missing("false", "true"));
        Assert.DoesNotContain("SDK", Missing("true", "false"));
        // Not on ARM64, where the SDK's own runtime isn't the x64 one.
        Assert.Contains("DesktopRuntime.10 --architecture x64", Missing("false", "false", "ARM64"));
    }

    [Theory]
    [InlineData("10.0.100 [C:\\made up]", "True")]
    [InlineData("8.0.100 [C:\\made up]", "False")]
    [InlineData("", "False")]
    public void Only_an_SDK_that_can_build_it_counts(string listed, string expected) =>
        Assert.Equal(expected, RunFunctions($"function dotnet {{ '{listed}' }}; Test-Sdk"));

    [Fact]
    public void The_runtime_has_to_be_the_x64_one()
    {
        // As on an ARM64 PC: its own runtime in dotnet, and the x64 one in dotnet\x64.
        var programs = Path.Combine(_folder, "programs");
        Directory.CreateDirectory(Path.Combine(programs, "dotnet", "shared", "Microsoft.WindowsDesktop.App", "10.0.1"));
        Directory.CreateDirectory(Path.Combine(programs, "dotnet", "x64", "shared", "Microsoft.WindowsDesktop.App", "9.0.1"));
        string Found(string machine) => RunFunctions($$"""
            function Get-ItemProperty { }
            $env:ProgramW6432 = '{{programs}}'; $env:DOTNET_ROOT = ''; $env:DOTNET_ROOT_X64 = ''
            Test-DesktopRuntime (Get-X64DotnetFolders '{{machine}}')
            """);

        Assert.Equal("True", Found("AMD64"));
        Assert.Equal("False", Found("ARM64"));
        Directory.CreateDirectory(Path.Combine(programs, "dotnet", "x64", "shared", "Microsoft.WindowsDesktop.App", "10.0.1"));
        Assert.Equal("True", Found("ARM64"));
    }

    [Fact]
    public void A_first_install_opens_the_window_and_an_update_doesnt()
    {
        // A made-up Waypoint.exe that notes each start beside it and closes by itself after a few seconds.
        var build = MakeBuild("started");
        RunFunctions($$"""
            Remove-Item '{{build}}\Waypoint.exe'
            Add-Type -OutputType WindowsApplication -OutputAssembly '{{build}}\Waypoint.exe' -TypeDefinition @'
            public static class MadeUp
            {
                public static void Main()
                {
                    for (var tries = 0; ; tries++)
                    {
                        try
                        {
                            System.IO.File.AppendAllText(@"{{_folder}}\starts.txt", "started " + System.Environment.GetEnvironmentVariable("WAYPOINT_TRIAL") + "\n");
                            break;
                        }
                        catch (System.IO.IOException)
                        {
                            // Another start, or the test, has the file for a moment.
                            if (tries == 100) throw;
                            System.Threading.Thread.Sleep(20);
                        }
                    }

                    System.Threading.Thread.Sleep(3000);
                }
            }
            '@
            """);
        string[] Starts()
        {
            try
            {
                return File.ReadAllLines(Path.Combine(_folder, "starts.txt"));
            }
            catch (IOException)
            {
                // Not there yet, or being written just now.
                return [];
            }
        }

        void WaitForStarts(int count) => Assert.True(SpinWait.SpinUntil(() => Starts().Length >= count, TimeSpan.FromSeconds(30)), $"{Starts().Length} starts, not {count}");

        var (exitCode, output) = RunInstall("-PublishedFolder", build);
        Assert.True(exitCode == 0, output);
        Assert.Contains("in the tray", output);
        WaitForStarts(2);
        Assert.Equal(["started 1", "started 1"], Starts());

        (exitCode, output) = RunInstall("-PublishedFolder", build);
        Assert.True(exitCode == 0, output);
        Assert.DoesNotContain("in the tray", output);
        WaitForStarts(3);
        Assert.Equal(3, Starts().Length);
    }

    /// <summary>Loads only install.ps1's functions, so nothing of an install runs, and gives back what the commands print.</summary>
    private string RunFunctions(string commands)
    {
        var file = Path.Combine(_folder, $"functions-{Guid.NewGuid():N}.ps1");
        File.WriteAllText(file, $$"""
            $ErrorActionPreference = 'Stop'
            $tree = [Management.Automation.Language.Parser]::ParseFile('{{Script()}}', [ref]$null, [ref]$null)
            $tree.FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] }, $true) | ForEach-Object { . ([scriptblock]::Create($_.Extent.Text)) }

            """ + commands, new System.Text.UTF8Encoding(encoderShouldEmitUTF8Identifier: true));
        var (exitCode, output) = RunPowerShell(file);
        Assert.True(exitCode == 0, output);
        return output.Trim();
    }

    private string MakeBuild(string text, params (string Name, string Text)[] extra)
    {
        var folder = Path.Combine(_folder, $"build-{text}");
        Directory.CreateDirectory(folder);
        File.WriteAllText(Path.Combine(folder, "Waypoint.exe"), $"made-up build {text}");
        foreach (var (name, content) in extra)
        {
            File.WriteAllText(Path.Combine(folder, name), content);
        }

        return folder;
    }

    private void MakeInstalled(string current, string? previous, params string[] others)
    {
        foreach (var version in others.Append(current))
        {
            var folder = Path.Combine(_root, "versions", version);
            Directory.CreateDirectory(folder);
            File.WriteAllText(Path.Combine(folder, "Waypoint.exe"), $"made-up build {version}");
        }

        File.WriteAllText(Path.Combine(_root, "Waypoint.exe"), $"made-up build {current}");
        File.WriteAllText(Path.Combine(_root, "current.txt"), current);
        if (previous is not null)
        {
            File.WriteAllText(Path.Combine(_root, "previous.txt"), previous);
        }
    }

    private string[] Versions() =>
        Directory.GetDirectories(Path.Combine(_root, "versions")).Select(Path.GetFileName).OfType<string>().ToArray();

    private (int ExitCode, string Output) RunInstall(params string[] arguments) =>
        RunPowerShell([Script(), "-InstallRoot", _root, "-DataDir", Path.Combine(_folder, "data"), "-StartCheckSeconds", "1", .. arguments]);

    private static (int ExitCode, string Output) RunPowerShell(params string[] fileAndArguments)
    {
        var start = new ProcessStartInfo("powershell.exe")
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var argument in new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File" }.Concat(fileAndArguments))
        {
            start.ArgumentList.Add(argument);
        }

        // CI shells set PSModulePath for PowerShell 7, which stops Windows PowerShell finding its own modules (Get-FileHash).
        start.Environment.Remove("PSModulePath");
        start.Environment.Remove("WAYPOINT_DATA_DIR");
        start.Environment.Remove("WAYPOINT_TRIAL");
        var error = new System.Text.StringBuilder();
        using var process = Process.Start(start)!;
        process.ErrorDataReceived += (_, line) => { lock (error) { error.AppendLine(line.Data); } };
        process.BeginErrorReadLine();
        var output = process.StandardOutput.ReadToEnd();
        Assert.True(process.WaitForExit(TimeSpan.FromMinutes(2)), "install.ps1 didn't finish");
        process.WaitForExit();
        lock (error)
        {
            return (process.ExitCode, output + error);
        }
    }

    private static string Script()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Waypoint.slnx")))
        {
            folder = folder.Parent;
        }

        Assert.NotNull(folder);
        return Path.Combine(folder.FullName, "install.ps1");
    }
}
