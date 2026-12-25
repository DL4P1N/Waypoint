using System.Diagnostics;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Platform;

/// <summary>What starts Claude Code: the program, and any arguments that go before Waypoint's own.</summary>
public sealed record ClaudeCommand(string FileName, IReadOnlyList<string> Arguments)
{
    /// <summary>A start for this command, with its own arguments already in, for the caller to add to.</summary>
    public ProcessStartInfo StartInfo()
    {
        var startInfo = new ProcessStartInfo(FileName);
        foreach (var argument in Arguments)
        {
            startInfo.ArgumentList.Add(argument);
        }

        return startInfo;
    }
}

/// <summary>
/// Finds the Claude Code CLI. On Windows it's looked for on PATH the way a terminal would, as claude.exe or as the
/// claude.cmd that an npm install puts there. A Linux service often starts with a short PATH that leaves out where the
/// installer puts it, so the usual places are checked too. WAYPOINT_CLAUDE_PATH names it outright on any system.
/// </summary>
public static partial class ClaudeCliPath
{
    public const string Variable = "WAYPOINT_CLAUDE_PATH";
    private const string Name = "claude";

    /// <summary>A Windows program can only be started straight away as one of these. claude.cmd needs more, see <see cref="Command()"/>.</summary>
    private static readonly string[] WindowsExtensions = [".exe", ".cmd", ".bat"];

    public static string Find() => Find(Environment.GetEnvironmentVariable, OperatingSystem.IsWindows(), File.Exists);

    /// <summary>Kept apart from the real environment so tests can check each case.</summary>
    public static string Find(Func<string, string?> variable, bool isWindows, Func<string, bool> exists)
    {
        if (variable(Variable) is { Length: > 0 } chosen)
        {
            return chosen;
        }

        if (isWindows)
        {
            // Each folder on PATH in turn, and in each one claude.exe before claude.cmd, as a terminal finds it. Without
            // a match it stays "claude", which fails to start and is said as not installed.
            var onPath = OnWindowsPath(Name, WindowsExtensions, variable, exists);
            var local = variable("USERPROFILE") is { Length: > 0 } profile ? Path.Combine(profile, ".local", "bin", "claude.exe") : null;
            return onPath ?? (local is not null && exists(local) ? local : Name);
        }

        var folders = (variable("PATH") ?? "").Split(':', StringSplitOptions.RemoveEmptyEntries).ToList();
        if (variable("HOME") is { Length: > 0 } home)
        {
            folders.Add(Path.Combine(home, ".local", "bin"));
            folders.Add(Path.Combine(home, ".claude", "local"));
            folders.Add(Path.Combine(home, ".npm-global", "bin"));
        }

        folders.Add("/usr/local/bin");
        folders.Add("/usr/bin");

        return folders.Select(folder => Path.Combine(folder, Name)).FirstOrDefault(exists) ?? Name;
    }

    /// <summary>What starts Claude Code on this PC.</summary>
    public static ClaudeCommand Command() => Command(Find(), Environment.GetEnvironmentVariable, File.Exists, ReadShim);

    /// <summary>
    /// What starts <paramref name="program"/>. npm's claude.cmd is a batch file, and a batch file reads its arguments
    /// through cmd.exe, which can't carry the long, quoted and many-line ones Waypoint passes. So the script the file
    /// runs is found in it and started with node instead, the same way the file would start it. A batch file that
    /// can't be read that way is started as it is.
    /// </summary>
    public static ClaudeCommand Command(string program, Func<string, string?> variable, Func<string, bool> exists, Func<string, string?> read)
    {
        var extension = Path.GetExtension(program);
        if (!extension.Equals(".cmd", StringComparison.OrdinalIgnoreCase) && !extension.Equals(".bat", StringComparison.OrdinalIgnoreCase))
        {
            return new ClaudeCommand(program, []);
        }

        var folder = Path.GetDirectoryName(program) ?? "";
        // The file also names a node.exe beside it, which is what runs the script, not the script itself.
        var relative = read(program) is { } shim
            ? ShimTarget().Matches(shim).Select(match => match.Groups["target"].Value)
                .FirstOrDefault(found => !Path.GetFileName(found).Equals("node.exe", StringComparison.OrdinalIgnoreCase))
            : null;
        if (relative is null)
        {
            return new ClaudeCommand(program, []);
        }

        var target = Path.GetFullPath(Path.Combine(folder, relative));
        if (!exists(target))
        {
            return new ClaudeCommand(program, []);
        }

        if (Path.GetExtension(target).Equals(".exe", StringComparison.OrdinalIgnoreCase))
        {
            return new ClaudeCommand(target, []);
        }

        // node.exe beside the file first, as the file itself looks there before PATH.
        var beside = Path.Combine(folder, "node.exe");
        var node = exists(beside) ? beside : OnWindowsPath("node", [".exe"], variable, exists) ?? "node";
        return new ClaudeCommand(node, [target]);
    }

    private static string? OnWindowsPath(string name, IReadOnlyList<string> extensions, Func<string, string?> variable, Func<string, bool> exists)
    {
        foreach (var entry in (variable("PATH") ?? "").Split(';', StringSplitOptions.RemoveEmptyEntries))
        {
            var folder = entry.Trim().Trim('"');
            if (folder.Length == 0)
            {
                continue;
            }

            foreach (var extension in extensions)
            {
                var candidate = Path.Combine(folder, name + extension);
                if (exists(candidate))
                {
                    return candidate;
                }
            }
        }

        return null;
    }

    /// <summary>The text of a batch file small enough to be npm's, or null.</summary>
    private static string? ReadShim(string path)
    {
        try
        {
            return new FileInfo(path).Length < 64 * 1024 ? File.ReadAllText(path) : null;
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    /// <summary>The script or program npm's batch file runs, given beside the file as "%dp0%\..." or "%~dp0\...".</summary>
    [GeneratedRegex(@"""%~?dp0%?\\(?<target>[^""%]+?\.(?:js|mjs|cjs|exe))""", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ShimTarget();
}
