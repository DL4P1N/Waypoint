using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Mcp;

/// <summary>What Add to Claude Desktop or Remove did, in a line the page can show.</summary>
public sealed record ConfigChange(bool Changed, string Message, bool ShowSnippet = false);

/// <summary>
/// Adds Waypoint to Claude Desktop's settings file, or takes it out, and the snippet and command for doing it by
/// hand. Only mcpServers.waypoint is ever touched: the rest of the file is kept byte for byte, by splicing the text
/// rather than writing the whole file out again. A file that doesn't read as JSON is left alone, and a copy of the
/// file as it was goes beside it as .bak before any change.
/// </summary>
public static class ClaudeDesktopConfig
{
    public const string ServerName = "waypoint";
    public const string FileName = "claude_desktop_config.json";
    private const string ServersKey = "mcpServers";

    private static readonly JsonWriterOptions Relaxed = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping, Indented = true };

    /// <summary>The snippet to paste into an AI app's MCP settings, with the real path filled in.</summary>
    public static string Snippet(string exePath, string? dataDirectory = null)
    {
        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream, Relaxed))
        {
            writer.WriteStartObject();
            writer.WriteStartObject(ServersKey);
            writer.WritePropertyName(ServerName);
            WriteServer(writer, exePath, dataDirectory);
            writer.WriteEndObject();
            writer.WriteEndObject();
        }

        return Encoding.UTF8.GetString(stream.ToArray()).ReplaceLineEndings(Environment.NewLine);
    }

    /// <summary>The command that adds Waypoint to Claude Code for every project.</summary>
    public static string ClaudeCodeCommand(string exePath, string? dataDirectory = null) =>
        $"claude mcp add --scope user {ServerName}{(dataDirectory is null ? "" : $" -e \"{McpPipe.DataDirectoryVariable}={dataDirectory}\"")} -- \"{exePath}\"";

    /// <summary>
    /// Where Claude Desktop keeps its settings: the Microsoft Store copy's own folder when that's how it's installed,
    /// otherwise %APPDATA%\Claude. A file that's there wins over a folder with none yet. Null when neither folder is
    /// there, so Claude Desktop isn't installed.
    /// </summary>
    public static string? FindConfig(string appData, string localAppData)
    {
        var folders = new List<string>();
        var packages = Path.Combine(localAppData, "Packages");
        if (Directory.Exists(packages))
        {
            folders.AddRange(Directory.EnumerateDirectories(packages, "Claude_*")
                .Order(StringComparer.OrdinalIgnoreCase)
                .Select(package => Path.Combine(package, "LocalCache", "Roaming", "Claude")));
        }

        folders.Add(Path.Combine(appData, "Claude"));
        return folders.Select(folder => Path.Combine(folder, FileName)).FirstOrDefault(File.Exists)
            ?? folders.Where(Directory.Exists).Select(folder => Path.Combine(folder, FileName)).FirstOrDefault();
    }

    /// <summary>Sets mcpServers.waypoint in the file at <paramref name="path"/>, making the file if it isn't there yet.</summary>
    public static ConfigChange Add(string? path, string exePath, string? dataDirectory = null)
    {
        if (path is null)
        {
            return new ConfigChange(false, "Claude Desktop wasn't found on this PC. Copy the snippet into your AI app's settings instead.", ShowSnippet: true);
        }

        if (!File.Exists(path))
        {
            DurableFile.WriteAllText(path, Snippet(exePath, dataDirectory) + Environment.NewLine);
            return new ConfigChange(true, "Added. Restart Claude Desktop to use it.");
        }

        var bytes = File.ReadAllBytes(path);
        if (Merge(bytes, exePath, dataDirectory) is not { } merged)
        {
            return new ConfigChange(false, "Claude Desktop's settings file couldn't be read, so it was left as it is. Copy the snippet into it by hand instead.", ShowSnippet: true);
        }

        if (merged.AsSpan().SequenceEqual(bytes))
        {
            return new ConfigChange(false, "Waypoint is already added to Claude Desktop.");
        }

        Save(path, bytes, merged);
        return new ConfigChange(true, "Added. Restart Claude Desktop to use it.");
    }

    /// <summary>Takes out mcpServers.waypoint only, leaving everything else in the file as it was.</summary>
    public static ConfigChange Remove(string? path)
    {
        if (path is null || !File.Exists(path))
        {
            return new ConfigChange(false, "Waypoint isn't in Claude Desktop's settings.");
        }

        var bytes = File.ReadAllBytes(path);
        if (Without(bytes) is not { } removed)
        {
            return new ConfigChange(false, "Claude Desktop's settings file couldn't be read, so it was left as it is.");
        }

        if (removed.AsSpan().SequenceEqual(bytes))
        {
            return new ConfigChange(false, "Waypoint isn't in Claude Desktop's settings.");
        }

        Save(path, bytes, removed);
        return new ConfigChange(true, "Removed. Restart Claude Desktop for it to stop using Waypoint.");
    }

    /// <summary>The file with mcpServers.waypoint set to <paramref name="exePath"/>, or null when it can't be read or changed safely.</summary>
    public static byte[]? Merge(byte[] file, string exePath, string? dataDirectory = null)
    {
        var (bom, json) = SplitBom(file);
        if (!IsObject(json) || ReadObject(json, Root(json)) is not { } root)
        {
            return null;
        }

        var newline = Newline(json);
        var unit = MemberIndent(json, root) is { Length: > 0 } rootIndent ? rootIndent : "  ";
        if (root.Find(ServersKey) is not { } servers)
        {
            var inner = unit + unit;
            var block = newline is null
                ? $"{{\"{ServerName}\": {ServerText(exePath, dataDirectory, "", null)}}}"
                : $"{{{newline}{inner}\"{ServerName}\": {ServerText(exePath, dataDirectory, inner, newline)}{newline}{unit}}}";
            return Join(bom, Insert(json, root, $"\"{ServersKey}\": {block}", unit, "", newline));
        }

        if (json[servers.ValueStart] != (byte)'{' || ReadObject(json, servers.ValueStart) is not { } list)
        {
            return null;
        }

        var indent = MemberIndent(json, list) ?? unit + unit;
        var server = ServerText(exePath, dataDirectory, indent, newline);
        return list.Find(ServerName) is { } existing
            ? Join(bom, Splice(json, existing.ValueStart, existing.ValueEnd, server))
            : Join(bom, Insert(json, list, $"\"{ServerName}\": {server}", indent, unit, newline));
    }

    /// <summary>The file without mcpServers.waypoint, the same file when it isn't there, or null when it can't be read.</summary>
    public static byte[]? Without(byte[] file)
    {
        var (bom, json) = SplitBom(file);
        if (!IsObject(json) || ReadObject(json, Root(json)) is not { } root)
        {
            return null;
        }

        if (root.Find(ServersKey) is not { } servers || json[servers.ValueStart] != (byte)'{' || ReadObject(json, servers.ValueStart) is not { } inner
            || inner.Find(ServerName) is not { } existing)
        {
            return file;
        }

        var index = inner.Members.IndexOf(existing);
        var (from, to) = index > 0 ? (inner.Members[index - 1].ValueEnd, existing.ValueEnd)
            : index + 1 < inner.Members.Count ? (existing.NameStart, inner.Members[index + 1].NameStart)
            : (inner.Open + 1, inner.Close);
        return Join(bom, Splice(json, from, to, ""));
    }

    private static void Save(string path, byte[] before, byte[] after)
    {
        File.WriteAllBytes(path + ".bak", before);
        DurableFile.WriteAllBytes(path, after);
    }

    /// <summary>The command and no arguments, and for a copy on its own data folder, that folder, so the exe finds that copy.</summary>
    private static void WriteServer(Utf8JsonWriter writer, string exePath, string? dataDirectory)
    {
        writer.WriteStartObject();
        writer.WriteString("command", exePath);
        writer.WriteStartArray("args");
        writer.WriteEndArray();
        if (dataDirectory is not null)
        {
            writer.WriteStartObject("env");
            writer.WriteString(McpPipe.DataDirectoryVariable, dataDirectory);
            writer.WriteEndObject();
        }

        writer.WriteEndObject();
    }

    /// <summary>The server's settings, laid out to sit at <paramref name="indent"/>, or on one line in a file that's on one line.</summary>
    private static string ServerText(string exePath, string? dataDirectory, string indent, string? newline)
    {
        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream, new JsonWriterOptions { Encoder = Relaxed.Encoder, Indented = newline is not null }))
        {
            WriteServer(writer, exePath, dataDirectory);
        }

        var text = Encoding.UTF8.GetString(stream.ToArray());
        return newline is null
            ? text
            : string.Join(newline, text.ReplaceLineEndings("\n").Split('\n').Select((line, i) => i == 0 ? line : indent + line));
    }

    /// <summary>
    /// A new member after the object's last one, or as its only one, laid out like the members around it:
    /// <paramref name="indent"/> before it and <paramref name="closingIndent"/> before the object's closing brace.
    /// </summary>
    private static byte[] Insert(byte[] json, JsonObjectSpan target, string member, string indent, string closingIndent, string? newline)
    {
        if (target.Members.Count > 0)
        {
            var last = target.Members[^1];
            return Splice(json, last.ValueEnd, last.ValueEnd, $",{(newline is null ? " " : newline + indent)}{member}");
        }

        return Splice(json, target.Open + 1, target.Close, newline is null ? member : $"{newline}{indent}{member}{newline}{closingIndent}");
    }

    /// <summary>The whitespace in front of the object's first member when it starts its own line, or null.</summary>
    private static string? MemberIndent(byte[] json, JsonObjectSpan target)
    {
        if (target.Members.Count == 0)
        {
            return null;
        }

        var start = target.Members[0].NameStart;
        var lineStart = start;
        while (lineStart > 0 && json[lineStart - 1] is (byte)' ' or (byte)'\t')
        {
            lineStart--;
        }

        return lineStart > 0 && json[lineStart - 1] == (byte)'\n' ? Encoding.UTF8.GetString(json, lineStart, start - lineStart) : null;
    }

    /// <summary>The file's line ending, or null for a file all on one line, which is kept on one line.</summary>
    private static string? Newline(byte[] json) =>
        json.AsSpan().IndexOf((byte)'\n') < 0 ? null : json.AsSpan().IndexOf("\r\n"u8) >= 0 ? "\r\n" : "\n";

    private static byte[] Splice(byte[] json, int from, int to, string text)
    {
        var insert = Encoding.UTF8.GetBytes(text);
        var result = new byte[json.Length - (to - from) + insert.Length];
        json.AsSpan(0, from).CopyTo(result);
        insert.CopyTo(result.AsSpan(from));
        json.AsSpan(to).CopyTo(result.AsSpan(from + insert.Length));
        return result;
    }

    private static byte[]? Join(byte[] bom, byte[] json)
    {
        // Checked before it's written, so a slip here can never leave a file Claude Desktop can't read.
        if (!IsObject(json))
        {
            return null;
        }

        return [.. bom, .. json];
    }

    private static (byte[] Bom, byte[] Json) SplitBom(byte[] file) =>
        file.AsSpan().StartsWith((ReadOnlySpan<byte>)[0xEF, 0xBB, 0xBF]) ? (file[..3], file[3..]) : ([], file);

    private static bool IsObject(byte[] json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            return document.RootElement.ValueKind == JsonValueKind.Object;
        }
        catch (JsonException)
        {
            return false;
        }
    }

    private static int Root(byte[] json)
    {
        var reader = new Utf8JsonReader(json);
        reader.Read();
        return (int)reader.TokenStartIndex;
    }

    /// <summary>The members of the object that starts at <paramref name="open"/>, with where each one's name and value are.</summary>
    private static JsonObjectSpan? ReadObject(byte[] json, int open)
    {
        var reader = new Utf8JsonReader(json.AsSpan(open));
        if (!reader.Read() || reader.TokenType != JsonTokenType.StartObject)
        {
            return null;
        }

        var members = new List<JsonMember>();
        while (reader.Read())
        {
            if (reader.TokenType == JsonTokenType.EndObject)
            {
                return new JsonObjectSpan(open, open + (int)reader.TokenStartIndex, members);
            }

            var nameStart = open + (int)reader.TokenStartIndex;
            var name = reader.GetString()!;
            reader.Read();
            var valueStart = open + (int)reader.TokenStartIndex;
            reader.Skip();
            members.Add(new JsonMember(name, nameStart, valueStart, open + (int)reader.BytesConsumed));
        }

        return null;
    }

    private sealed record JsonMember(string Name, int NameStart, int ValueStart, int ValueEnd);

    private sealed record JsonObjectSpan(int Open, int Close, List<JsonMember> Members)
    {
        /// <summary>The member with that exact name. JSON names are case-sensitive, as Claude Desktop reads them.</summary>
        public JsonMember? Find(string name) => Members.LastOrDefault(member => member.Name == name);
    }
}
