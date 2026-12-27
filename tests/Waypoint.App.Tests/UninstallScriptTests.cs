using System.Diagnostics;
using System.IO;
using Microsoft.Win32;

namespace Waypoint.App.Tests;

/// <summary>
/// Runs uninstall.ps1 on a temp -InstallRoot laid out as install.ps1 leaves one, with a shortcut folder and a registry
/// key of its own, so the real install, Start Menu and sign-in entry are never touched. Every run here gives
/// -InstallRoot.
/// </summary>
public sealed class UninstallScriptTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-uninstall-test-{Guid.NewGuid():N}");
    private readonly string _keyName = $@"Software\WaypointUninstallTest-{Guid.NewGuid():N}";
    private readonly string _root;
    private readonly string _data;
    private readonly string _startMenu;

    public UninstallScriptTests()
    {
        _root = Path.Combine(_folder, "root");
        _data = Path.Combine(_root, "data");
        _startMenu = Path.Combine(_folder, "start menu");
        Directory.CreateDirectory(_startMenu);
    }

    public void Dispose()
    {
        Registry.CurrentUser.DeleteSubKeyTree(_keyName, throwOnMissingSubKey: false);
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

    private string Exe => Path.Combine(_root, "Waypoint.exe");

    private string Link => Path.Combine(_startMenu, "Waypoint.lnk");

    [Fact]
    public void Only_what_the_installer_put_there_is_removed_and_the_data_stays()
    {
        MakeInstalled();
        var data = Write(_data, "waypoint.db");
        var backup = Write(_data, @"backups\copy.db");
        var mine = Write(_root, "my notes.txt");
        var mineDeeper = Write(_root, @"runtimes\mine.txt");
        var mineAmongVersions = Write(_root, @"versions\keep\mine.txt");
        MakeShortcut(Exe);
        SetRunEntry($"\"{Exe}\" --at-login");

        var (exitCode, output) = Uninstall();

        Assert.True(exitCode == 0, output);
        Assert.Equal(
            new[] { data, backup, mine, mineDeeper, mineAmongVersions }.Order(),
            Directory.GetFiles(_root, "*", SearchOption.AllDirectories).Order());
        Assert.False(File.Exists(Link), output);
        Assert.Null(RunEntry());
        Assert.Contains(_data, output);
        Assert.Contains("weren't touched", output);
        Assert.Contains("delete that folder yourself", output);
    }

    [Fact]
    public void An_install_with_nothing_else_in_it_goes_whole_and_data_elsewhere_stays()
    {
        MakeInstalled();
        var data = Path.Combine(_folder, "data elsewhere");
        var database = Write(data, "waypoint.db");

        var (exitCode, output) = Uninstall("-DataDir", data);

        Assert.True(exitCode == 0, output);
        Assert.False(Directory.Exists(_root), output);
        Assert.Equal("made up", File.ReadAllText(database));
        Assert.Contains(data, output);
    }

    [Theory]
    [InlineData("Waypoint.exe")]
    [InlineData("current.txt")]
    [InlineData("notes.txt")]
    public void A_folder_that_isnt_a_Waypoint_install_is_left_as_it_was(string only)
    {
        var file = Write(_root, only);
        MakeShortcut(Exe);
        SetRunEntry($"\"{Exe}\" --at-login");

        var (exitCode, output) = Uninstall();

        Assert.NotEqual(0, exitCode);
        Assert.Contains("nothing was changed", output);
        Assert.True(File.Exists(file));
        Assert.True(File.Exists(Link));
        Assert.NotNull(RunEntry());
    }

    [Theory]
    [InlineData("root")]
    [InlineData("")]
    [InlineData(@"root\versions\data")]
    public void A_data_folder_that_cant_be_told_from_the_program_changes_nothing(string underTheTestFolder)
    {
        MakeInstalled();

        var (exitCode, output) = Uninstall("-DataDir", Path.Combine(_folder, underTheTestFolder));

        Assert.NotEqual(0, exitCode);
        Assert.Contains("nothing was changed", output);
        Assert.True(File.Exists(Exe));
        Assert.True(File.Exists(Path.Combine(_root, "current.txt")));
    }

    [Fact]
    public void A_shortcut_and_sign_in_entry_that_start_another_copy_stay()
    {
        MakeInstalled();
        var other = Path.Combine(_folder, "other", "Waypoint.exe");
        MakeShortcut(other);
        SetRunEntry($"\"{other}\" --at-login");

        var (exitCode, output) = Uninstall();

        Assert.True(exitCode == 0, output);
        Assert.True(File.Exists(Link), output);
        Assert.NotNull(RunEntry());
        Assert.False(File.Exists(Exe));
    }

    [Fact]
    public void A_file_something_has_open_is_said_and_running_it_again_finishes()
    {
        MakeInstalled();
        using (File.Open(Path.Combine(_root, "waypoint-mcp.exe"), FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            var (exitCode, output) = Uninstall();

            Assert.NotEqual(0, exitCode);
            Assert.Contains("run this again", output);
            Assert.Contains("waypoint-mcp.exe", output);
        }

        var (second, rest) = Uninstall();

        Assert.True(second == 0, rest);
        Assert.False(Directory.Exists(_root), rest);
    }

    [Fact]
    public void A_running_copy_is_asked_to_close_and_saves_first()
    {
        MakeInstalled();
        Directory.CreateDirectory(_data);
        // A made-up Waypoint.exe that waits to be asked, as the app does, says it's closing, saves and goes.
        var instance = Waypoint.Core.Mcp.McpPipe.InstanceName(_data);
        var saved = Path.Combine(_data, "saved.txt");
        var ready = Path.Combine(_folder, "ready.txt");
        File.Delete(Exe);
        var made = RunPowerShell("-Command", $$"""
            Add-Type -OutputType WindowsApplication -OutputAssembly '{{Exe}}' -TypeDefinition @'
            using System.Threading;
            public static class MadeUp
            {
                public static void Main()
                {
                    var ask = new EventWaitHandle(false, EventResetMode.AutoReset, @"{{instance}}.Exit");
                    var closing = new EventWaitHandle(false, EventResetMode.ManualReset, @"{{instance}}.Closing");
                    System.IO.File.WriteAllText(@"{{ready}}", "ready");
                    if (!ask.WaitOne(60000)) return;
                    closing.Set();
                    Thread.Sleep(1500);
                    System.IO.File.WriteAllText(@"{{saved}}", "saved");
                }
            }
            '@
            """);
        Assert.True(made.ExitCode == 0, made.Output);
        using var running = Process.Start(new ProcessStartInfo(Exe) { UseShellExecute = false })!;
        try
        {
            Assert.True(SpinWait.SpinUntil(() => File.Exists(ready), TimeSpan.FromSeconds(30)));

            var (exitCode, output) = Uninstall();

            Assert.True(exitCode == 0, output);
            Assert.Contains("Waypoint closed", output);
            Assert.True(File.Exists(saved), output);
            Assert.False(File.Exists(Exe));
        }
        finally
        {
            if (!running.HasExited)
            {
                running.Kill();
                running.WaitForExit();
            }
        }
    }

    [Fact]
    public void Things_kept_beside_the_versions_dont_make_files_elsewhere_look_like_the_installers()
    {
        MakeInstalled();
        var mine = Write(_root, "notes.txt");
        var kept = Write(_root, @"versions\keep\notes.txt");
        var photos = Write(_root, @"versions\20301227-120000-personal\photo.jpg");

        var (exitCode, output) = Uninstall();

        Assert.True(exitCode == 0, output);
        Assert.Equal(new[] { mine, kept, photos }.Order(), Directory.GetFiles(_root, "*", SearchOption.AllDirectories).Order());
    }

    [Theory]
    [InlineData("")]
    [InlineData("anything")]
    [InlineData("20300101-000009-abc1234")]
    public void A_note_that_names_no_version_there_isnt_an_install(string note)
    {
        var program = Write(_root, "Waypoint.exe");
        Directory.CreateDirectory(Path.Combine(_root, "versions"));
        File.WriteAllText(Path.Combine(_root, "current.txt"), note);

        var (exitCode, output) = Uninstall();

        Assert.NotEqual(0, exitCode);
        Assert.Contains("nothing was changed", output);
        Assert.True(File.Exists(program));
        Assert.True(File.Exists(Path.Combine(_root, "current.txt")));
    }

    [Fact]
    public void A_data_folder_that_leads_into_a_version_through_a_link_changes_nothing()
    {
        MakeInstalled();
        var database = Write(_root, @"versions\20300101-000001-abc1234\data\waypoint.db");
        MakeJunction(_data, Path.GetDirectoryName(database)!);

        var (exitCode, output) = Uninstall();

        Assert.NotEqual(0, exitCode);
        Assert.Contains("nothing was changed", output);
        Assert.True(File.Exists(database));
        Assert.True(File.Exists(Exe));
    }

    [Fact]
    public void A_data_folder_that_is_a_link_to_somewhere_else_stays_with_everything_in_it()
    {
        MakeInstalled();
        var database = Write(Path.Combine(_folder, "elsewhere"), "waypoint.db");
        MakeJunction(_data, Path.GetDirectoryName(database)!);

        var (exitCode, output) = Uninstall();

        Assert.True(exitCode == 0, output);
        Assert.False(File.Exists(Exe));
        Assert.True(File.Exists(Path.Combine(_data, "waypoint.db")));
        Assert.True(File.Exists(database));
    }

    [Fact]
    public void One_stopped_at_the_very_end_can_still_be_finished()
    {
        MakeInstalled();
        using (File.Open(Path.Combine(_root, "current.txt"), FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            Assert.NotEqual(0, Uninstall().ExitCode);
            Assert.False(Directory.Exists(Path.Combine(_root, "versions")));
        }

        var (second, rest) = Uninstall();

        Assert.True(second == 0, rest);
        Assert.False(Directory.Exists(_root), rest);
    }

    private static void MakeJunction(string link, string target)
    {
        var (exitCode, output) = RunPowerShell("-Command", $"New-Item -ItemType Junction -Path '{link}' -Target '{target}' | Out-Null");
        Assert.True(exitCode == 0, output);
    }

    /// <summary>An install as install.ps1 leaves one after two updates, with a library in a folder of its own.</summary>
    private void MakeInstalled()
    {
        string[] files = ["Waypoint.exe", "waypoint-mcp.exe", @"runtimes\win-x64\made-up.dll"];
        foreach (var file in files)
        {
            Write(_root, file);
            Write(_root, Path.Combine("versions", "20300101-000001-abc1234", file));
            Write(_root, Path.Combine("versions", "20300101-000002-def5678-dirty", file));
        }

        Write(_root, @"versions\20300101-000003-fff.partial\Waypoint.exe");
        Write(_root, "Waypoint.previous.exe");
        File.WriteAllText(Path.Combine(_root, "current.txt"), "20300101-000002-def5678-dirty");
        File.WriteAllText(Path.Combine(_root, "previous.txt"), "20300101-000001-abc1234");
    }

    private static string Write(string folder, string name)
    {
        var file = Path.Combine(folder, name);
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        File.WriteAllText(file, "made up");
        return file;
    }

    private void MakeShortcut(string target)
    {
        var (exitCode, output) = RunPowerShell("-Command", $"$s = (New-Object -ComObject WScript.Shell).CreateShortcut('{Link}'); $s.TargetPath = '{target}'; $s.Save()");
        Assert.True(exitCode == 0, output);
    }

    private void SetRunEntry(string value)
    {
        using var key = Registry.CurrentUser.CreateSubKey(_keyName);
        key.SetValue("Waypoint", value);
    }

    private object? RunEntry()
    {
        using var key = Registry.CurrentUser.OpenSubKey(_keyName);
        return key?.GetValue("Waypoint");
    }

    private (int ExitCode, string Output) Uninstall(params string[] more) =>
        RunPowerShell(["-File", Script(), "-InstallRoot", _root, "-RunKey", $@"HKCU:\{_keyName}", "-StartMenuFolder", _startMenu, .. more]);

    private static (int ExitCode, string Output) RunPowerShell(params string[] arguments)
    {
        var start = new ProcessStartInfo("powershell.exe")
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var argument in new[] { "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass" }.Concat(arguments))
        {
            start.ArgumentList.Add(argument);
        }

        // As in InstallScriptTests: nothing from this session says where modules or data are.
        start.Environment.Remove("PSModulePath");
        start.Environment.Remove("WAYPOINT_DATA_DIR");
        start.Environment.Remove("WAYPOINT_TRIAL");
        var error = new System.Text.StringBuilder();
        using var process = Process.Start(start)!;
        process.ErrorDataReceived += (_, line) => { lock (error) { error.AppendLine(line.Data); } };
        process.BeginErrorReadLine();
        var output = process.StandardOutput.ReadToEnd();
        Assert.True(process.WaitForExit(TimeSpan.FromMinutes(2)), "uninstall.ps1 didn't finish");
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
        return Path.Combine(folder.FullName, "uninstall.ps1");
    }
}
