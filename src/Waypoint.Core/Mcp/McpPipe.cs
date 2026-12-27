using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Waypoint.Core.Mcp;

/// <summary>
/// The private line protocol between waypoint-mcp.exe and the running app. Each call is one line of JSON each way:
/// <c>{"v":1,"tool":"list_todo","args":{...},"client":"Claude Desktop"}</c>, answered with
/// <c>{"v":1,"ok":true,"text":"..."}</c>. The pipe is made so only this Windows user can open it. This file is
/// shared, as source, with waypoint-mcp.exe, so it uses nothing else from Waypoint.Core.
/// </summary>
public static class McpPipe
{
    /// <summary>
    /// True if this Windows user (their own SID) owns the app's end of the pipe, which the app sets explicitly. Used
    /// in place of PipeOptions.CurrentUserOnly on the exe's end: that compares the owner with the token's default
    /// owner, which is the Administrators group when elevated, so an elevated app's pipe (owned by the user) was
    /// refused. This is as strict: only a pipe owned by this very user is trusted.
    /// </summary>
    public static bool OwnedByThisUser(NamedPipeClientStream pipe)
    {
        if (!OperatingSystem.IsWindows())
        {
            return false;
        }

        var me = WindowsIdentity.GetCurrent().User;
        return me is not null && pipe.GetAccessControl().GetOwner(typeof(SecurityIdentifier)) is SecurityIdentifier owner && owner == me;
    }

    /// <summary>Raised when either end changes the protocol, so an old exe left running is told to restart.</summary>
    public const int Version = 1;

    /// <summary>The data folder of a copy run on its own, as the app reads it.</summary>
    public const string DataDirectoryVariable = "WAYPOINT_DATA_DIR";

    /// <summary>A request longer than this is refused, so a stray writer can't fill the app's memory.</summary>
    public const int MaxLineLength = 1_000_000;

    /// <summary>Said when the app answers with another protocol version.</summary>
    public const string UpdatedText = "Waypoint was updated. Restart your AI app to use the new version.";

    /// <summary>Said when no Waypoint is running for this data folder.</summary>
    public const string NotRunningText = "Waypoint isn't running. Open it and try again.";

    /// <summary>Said when Waypoint is open but AI apps aren't let in.</summary>
    public const string TurnedOffText = "Waypoint is open, but AI apps can't use it yet. Turn on \"Let AI apps use Waypoint\" in Waypoint's Settings, under AI.";

    public const string VersionCode = "version";

    public static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    /// <summary>
    /// The single-instance name the app holds while it runs. It goes by the data folder, however that's written, so two
    /// copies never share one: the usual folder keeps the plain name even when it's chosen by path, and a copy on a
    /// folder of its own gets a name of its own, so it runs beside the installed copy. install.ps1 works the same name out.
    /// </summary>
    public static string InstanceName(string? chosenDataDirectory)
    {
        const string Usual = @"Local\Waypoint";
        if (chosenDataDirectory is not { Length: > 0 } chosen)
        {
            return Usual;
        }

        var folder = Folder(chosen);
        return folder == Folder(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Waypoint"))
            ? Usual
            : $"{Usual}-{Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(folder)))[..16]}";

        static string Folder(string path) => Path.TrimEndingDirectorySeparator(Path.GetFullPath(path)).ToUpperInvariant();
    }

    /// <summary>The pipe's name, with the same suffix as the single-instance name, so each data folder has its own.</summary>
    public static string PipeName(string? chosenDataDirectory) => $"{InstanceName(chosenDataDirectory)[@"Local\".Length..]}-mcp";

    /// <summary>The data folder from the environment, or null for the usual one.</summary>
    public static string? ChosenDataDirectory(Func<string, string?> environment) =>
        environment(DataDirectoryVariable) is { Length: > 0 } directory ? directory : null;
}

/// <summary>One tool call sent to the app. Args are the tool's arguments as the AI app sent them.</summary>
public sealed record McpPipeRequest(int V, string Tool, JsonElement? Args = null, string? Client = null);

/// <summary>
/// The app's answer. Text is what the AI app is shown. Ok is false for a refusal or a problem, which the AI app is
/// shown as an error. Code names a problem the exe answers itself, such as a version mismatch.
/// </summary>
public sealed record McpPipeReply(int V, bool Ok, string Text, string? Code = null);
