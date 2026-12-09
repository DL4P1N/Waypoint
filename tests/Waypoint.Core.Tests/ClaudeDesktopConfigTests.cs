using System.Text;
using System.Text.Json;
using Waypoint.Core.Mcp;

namespace Waypoint.Core.Tests;

/// <summary>
/// Add to Claude Desktop changes only Waypoint's own entry. Every file here is made up in a temp folder: the real
/// Claude Desktop settings are never read or written.
/// </summary>
public sealed class ClaudeDesktopConfigTests : IDisposable
{
    private const string Exe = @"C:\Users\Sam\AppData\Local\Programs\Waypoint\waypoint-mcp.exe";
    private readonly string _folder = Directory.CreateTempSubdirectory("waypoint-claude-config-").FullName;

    private string ConfigPath => Path.Combine(_folder, ClaudeDesktopConfig.FileName);

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    private static string Text(byte[] bytes) => Encoding.UTF8.GetString(bytes);

    private static JsonElement Waypoint(byte[] bytes) =>
        JsonDocument.Parse(bytes).RootElement.GetProperty("mcpServers").GetProperty("waypoint");

    [Fact]
    public void Adding_keeps_every_other_key_byte_for_byte()
    {
        var before = """
            {
                "mcpServers": {
                    "notes": { "command": "npx", "args": ["-y", "@example/notes-server"], "env": { "TOKEN_FILE": "C:\\keys\\t.txt" } }
                },
                "globalShortcut": "Ctrl+Space",
                "theme"  :   "dark",
                "unicode": "caf\u00e9 \u2603"
            }
            """.ReplaceLineEndings("\r\n");
        File.WriteAllText(ConfigPath, before, new UTF8Encoding(false));

        var change = ClaudeDesktopConfig.Add(ConfigPath, Exe);

        Assert.True(change.Changed);
        Assert.Equal("Added. Restart Claude Desktop to use it.", change.Message);
        var after = File.ReadAllText(ConfigPath);
        Assert.Equal(Exe, Waypoint(File.ReadAllBytes(ConfigPath)).GetProperty("command").GetString());

        // Taking Waypoint's entry back out gives exactly the file there was.
        Assert.Equal(before, Text(ClaudeDesktopConfig.Without(File.ReadAllBytes(ConfigPath))!));
        foreach (var kept in new[]
        {
            "\"notes\": { \"command\": \"npx\", \"args\": [\"-y\", \"@example/notes-server\"], \"env\": { \"TOKEN_FILE\": \"C:\\\\keys\\\\t.txt\" } }",
            "\"globalShortcut\": \"Ctrl+Space\"",
            "\"theme\"  :   \"dark\"",
            "\"unicode\": \"caf\\u00e9 \\u2603\"",
        })
        {
            Assert.Contains(kept, after);
        }

        Assert.Equal(before, File.ReadAllText(ConfigPath + ".bak"));
    }

    [Fact]
    public void A_file_with_no_servers_gets_the_key_added_at_the_end()
    {
        var before = "{\n  \"theme\": \"dark\"\n}\n";
        File.WriteAllText(ConfigPath, before);

        ClaudeDesktopConfig.Add(ConfigPath, Exe);

        var after = File.ReadAllBytes(ConfigPath);
        Assert.StartsWith("{\n  \"theme\": \"dark\",\n  \"mcpServers\": {\n    \"waypoint\": {\n      \"command\": ", Text(after));
        Assert.Equal(0, Waypoint(after).GetProperty("args").GetArrayLength());
        Assert.Equal(before, Text(ClaudeDesktopConfig.Without(after)!).Replace(",\n  \"mcpServers\": {}", ""));
    }

    [Fact]
    public void An_empty_object_and_a_one_line_file_both_work()
    {
        Assert.Equal(Exe, Waypoint(ClaudeDesktopConfig.Merge("{}"u8.ToArray(), Exe)!).GetProperty("command").GetString());

        var oneLine = """{"mcpServers":{"other":{"command":"x"}},"theme":"dark"}"""u8.ToArray();
        var merged = ClaudeDesktopConfig.Merge(oneLine, Exe)!;
        Assert.DoesNotContain("\n", Text(merged));
        Assert.Contains("\"other\":{\"command\":\"x\"}", Text(merged));
        Assert.Equal(Exe, Waypoint(merged).GetProperty("command").GetString());
    }

    [Fact]
    public void A_waypoint_entry_already_there_is_replaced_in_place()
    {
        var before = "{\n  \"mcpServers\": {\n    \"waypoint\": { \"command\": \"C:\\\\old\\\\waypoint-mcp.exe\" },\n    \"other\": { \"command\": \"x\" }\n  }\n}";
        File.WriteAllText(ConfigPath, before);

        ClaudeDesktopConfig.Add(ConfigPath, Exe);

        var after = File.ReadAllBytes(ConfigPath);
        Assert.Equal(Exe, Waypoint(after).GetProperty("command").GetString());
        Assert.Contains("\"other\": { \"command\": \"x\" }", Text(after));
        Assert.Equal("Waypoint is already added to Claude Desktop.", ClaudeDesktopConfig.Add(ConfigPath, Exe).Message);
    }

    [Fact]
    public void A_broken_file_is_left_alone_with_no_backup()
    {
        var broken = "{ \"mcpServers\": { \"notes\": { \"command\": \"npx\", } ";
        File.WriteAllText(ConfigPath, broken);

        var change = ClaudeDesktopConfig.Add(ConfigPath, Exe);

        Assert.False(change.Changed);
        Assert.True(change.ShowSnippet);
        Assert.Equal(broken, File.ReadAllText(ConfigPath));
        Assert.False(File.Exists(ConfigPath + ".bak"));
    }

    [Fact]
    public void Servers_that_arent_an_object_are_left_alone()
    {
        Assert.Null(ClaudeDesktopConfig.Merge("""{"mcpServers": []}"""u8.ToArray(), Exe));
        Assert.Null(ClaudeDesktopConfig.Merge("[1, 2]"u8.ToArray(), Exe));
    }

    [Fact]
    public void A_byte_order_mark_is_kept()
    {
        File.WriteAllText(ConfigPath, "{\"theme\": \"dark\"}", new UTF8Encoding(true));

        ClaudeDesktopConfig.Add(ConfigPath, Exe);

        var after = File.ReadAllBytes(ConfigPath);
        Assert.Equal([0xEF, 0xBB, 0xBF], after[..3]);
        Assert.Equal(Exe, Waypoint(after[3..]).GetProperty("command").GetString());
    }

    [Fact]
    public void Remove_takes_out_only_waypoint_wherever_it_sits()
    {
        var first = "{\"mcpServers\": {\"waypoint\": {\"command\": \"w\"}, \"b\": {\"command\": \"b\"}}}";
        var middle = "{\"mcpServers\": {\"a\": {\"command\": \"a\"}, \"waypoint\": {\"command\": \"w\"}, \"b\": {\"command\": \"b\"}}}";
        var only = "{\"mcpServers\": {\"waypoint\": {\"command\": \"w\"}}, \"theme\": \"dark\"}";

        Assert.Equal("{\"mcpServers\": {\"b\": {\"command\": \"b\"}}}", Text(ClaudeDesktopConfig.Without(Encoding.UTF8.GetBytes(first))!));
        Assert.Equal("{\"mcpServers\": {\"a\": {\"command\": \"a\"}, \"b\": {\"command\": \"b\"}}}", Text(ClaudeDesktopConfig.Without(Encoding.UTF8.GetBytes(middle))!));
        Assert.Equal("{\"mcpServers\": {}, \"theme\": \"dark\"}", Text(ClaudeDesktopConfig.Without(Encoding.UTF8.GetBytes(only))!));
    }

    [Fact]
    public void Remove_backs_up_first_and_says_when_theres_nothing_to_remove()
    {
        var before = "{\"mcpServers\": {\"waypoint\": {\"command\": \"w\"}}}";
        File.WriteAllText(ConfigPath, before);

        Assert.True(ClaudeDesktopConfig.Remove(ConfigPath).Changed);
        Assert.Equal(before, File.ReadAllText(ConfigPath + ".bak"));
        Assert.False(ClaudeDesktopConfig.Remove(ConfigPath).Changed);
    }

    [Fact]
    public void No_file_yet_makes_one_with_just_waypoint()
    {
        var change = ClaudeDesktopConfig.Add(ConfigPath, Exe);

        Assert.True(change.Changed);
        Assert.Equal(Exe, Waypoint(File.ReadAllBytes(ConfigPath)).GetProperty("command").GetString());
    }

    [Fact]
    public void Without_Claude_Desktop_it_shows_the_snippet_instead()
    {
        var change = ClaudeDesktopConfig.Add(null, Exe);

        Assert.False(change.Changed);
        Assert.True(change.ShowSnippet);
    }

    [Fact]
    public void The_Store_copys_settings_are_found_before_the_usual_place()
    {
        var appData = Directory.CreateDirectory(Path.Combine(_folder, "Roaming")).FullName;
        var local = Directory.CreateDirectory(Path.Combine(_folder, "Local")).FullName;
        Assert.Null(ClaudeDesktopConfig.FindConfig(appData, local));

        var usual = Directory.CreateDirectory(Path.Combine(appData, "Claude")).FullName;
        Assert.Equal(Path.Combine(usual, ClaudeDesktopConfig.FileName), ClaudeDesktopConfig.FindConfig(appData, local));

        var store = Directory.CreateDirectory(Path.Combine(local, "Packages", "Claude_abc123", "LocalCache", "Roaming", "Claude")).FullName;
        File.WriteAllText(Path.Combine(store, ClaudeDesktopConfig.FileName), "{}");
        Assert.Equal(Path.Combine(store, ClaudeDesktopConfig.FileName), ClaudeDesktopConfig.FindConfig(appData, local));
    }

    [Fact]
    public void The_snippet_and_command_name_a_copys_own_data_folder()
    {
        var snippet = JsonDocument.Parse(ClaudeDesktopConfig.Snippet(Exe, @"D:\Trial")).RootElement.GetProperty("mcpServers").GetProperty("waypoint");

        Assert.Equal(Exe, snippet.GetProperty("command").GetString());
        Assert.Equal(@"D:\Trial", snippet.GetProperty("env").GetProperty("WAYPOINT_DATA_DIR").GetString());
        Assert.False(JsonDocument.Parse(ClaudeDesktopConfig.Snippet(Exe)).RootElement.GetProperty("mcpServers").GetProperty("waypoint").TryGetProperty("env", out _));
        Assert.Equal($"claude mcp add --scope user waypoint -- \"{Exe}\"", ClaudeDesktopConfig.ClaudeCodeCommand(Exe));
    }
}
