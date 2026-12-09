using System.IO;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Mcp;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

/// <summary>Settings > AI's AI apps part, and History's AI apps view. The Claude Desktop file here is a made-up one in a temp folder.</summary>
public sealed class AiAppsViewTests
{
    private const string Exe = @"C:\Users\Sam\AppData\Local\Programs\Waypoint\waypoint-mcp.exe";

    private static SettingsView OpenSettings(UiTest ui, AiAppsSetup setup)
    {
        var view = new SettingsView();
        var client = new ServerClient(new System.Net.Http.HttpClient(new AwayServer()) { BaseAddress = new Uri("http://server/") }, "token");
        view.Connect(new ServerSettingsData(client), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        view.ConnectAiApps(setup);
        ui.Host(view);
        view.Load();
        ui.Pump();
        return view;
    }

    /// <summary>A server that's away, so the page's other sections have nothing to read and only this PC's switches change.</summary>
    private sealed class AwayServer : System.Net.Http.HttpMessageHandler
    {
        protected override Task<System.Net.Http.HttpResponseMessage> SendAsync(System.Net.Http.HttpRequestMessage request, CancellationToken cancellationToken) =>
            throw new System.Net.Http.HttpRequestException("No route to host");
    }

    [Fact]
    public void Searching_for_mcp_or_claude_desktop_finds_the_AI_section()
    {
        Assert.Equal("ai", SettingsView.Find("mcp")!.Key);
        Assert.Equal("ai", SettingsView.Find("claude desktop")!.Key);
    }

    [Fact]
    public void Every_switch_starts_off_and_turning_one_on_starts_listening() => Ui.Run(ui =>
    {
        var listening = new List<bool>();
        var view = OpenSettings(ui, new AiAppsSetup(Exe, null, listening.Add, () => null));
        view.ShowSection("ai");

        var on = UiTest.Named<CheckBox>(view, "AiAppsOn");
        var changes = UiTest.Named<CheckBox>(view, "AiAppsChanges");
        Assert.False(on.IsChecked);
        Assert.False(changes.IsChecked);
        Assert.False(UiTest.Named<CheckBox>(view, "AiAppsBudget").IsChecked);
        Assert.False(changes.IsEnabled);

        on.IsChecked = true;

        Assert.Equal([true], listening);
        Assert.True(McpSettings.Read(new LocalToDoData(ui.Database)).Enabled);
        Assert.False(McpSettings.Read(new LocalToDoData(ui.Database)).Changes);
        Assert.True(changes.IsEnabled);
        Assert.Contains(Exe.Replace("\\", "\\\\"), UiTest.Named<TextBox>(view, "AiAppsSnippet").Text);
        Assert.Equal($"claude mcp add --scope user waypoint -- \"{Exe}\"", UiTest.Named<TextBox>(view, "AiAppsCommand").Text);
    });

    [Fact]
    public void In_server_mode_the_switch_cant_be_turned_on_and_says_why() => Ui.Run(ui =>
    {
        var view = OpenSettings(ui, new AiAppsSetup(Exe, null, null, () => null));

        Assert.False(UiTest.Named<CheckBox>(view, "AiAppsOn").IsEnabled);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "AiAppsServerNote").Visibility);
    });

    [Fact]
    public void Add_to_Claude_Desktop_changes_only_Waypoints_entry_and_says_to_restart() => Ui.Run(ui =>
    {
        var folder = Directory.CreateTempSubdirectory("waypoint-claude-desktop-").FullName;
        try
        {
            var config = Path.Combine(folder, ClaudeDesktopConfig.FileName);
            File.WriteAllText(config, "{\n  \"theme\": \"dark\"\n}\n");
            var view = OpenSettings(ui, new AiAppsSetup(Exe, null, _ => { }, () => config));

            UiTest.Named<Button>(view, "AiAppsAdd").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));

            Assert.Equal("Added. Restart Claude Desktop to use it.", UiTest.Named<TextBlock>(view, "AiAppsNote").Text);
            var saved = JsonDocument.Parse(File.ReadAllText(config)).RootElement;
            Assert.Equal("dark", saved.GetProperty("theme").GetString());
            Assert.Equal(Exe, saved.GetProperty("mcpServers").GetProperty("waypoint").GetProperty("command").GetString());
            Assert.True(File.Exists(config + ".bak"));
        }
        finally
        {
            Directory.Delete(folder, recursive: true);
        }
    });

    [Fact]
    public void History_lists_what_AI_apps_changed_and_unchecking_a_row_undoes_it() => Ui.Run(ui =>
    {
        McpSettings.Set(new LocalToDoData(ui.Database), McpSettings.EnabledKey, true);
        McpSettings.Set(new LocalToDoData(ui.Database), McpSettings.ChangesKey, true);
        var request = new McpPipeRequest(McpPipe.Version, WaypointTools.AddItem, JsonSerializer.SerializeToElement(new { text = "return books" }), "claude-ai");
        Assert.True(ui.Database.InOneWrite(write => new WaypointTools(
            new LocalToDoData(write), new LocalListsData(write), new LocalNotesData(write), new LocalBudgetData(write), new LocalAppChanges(write))
            .Call(request, DateTime.Now)).Ok);

        var view = new HistoryView();
        view.Connect(ui.Database, () => { });
        view.ConnectAppChanges(new LocalAppChanges(ui.Database));
        ui.Host(view);
        var column = UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(view, "Column"), "Entries");
        column.SelectedItem = column.Items.Cast<ColumnEntry>().Single(entry => entry.Key == "AiApps");
        ui.Pump();

        Assert.Equal("AI apps", UiTest.Named<TextBlock>(view, "PageTitle").Text);
        var entries = UiTest.Named<ItemsControl>(view, "Entries");
        entries.UpdateLayout();
        var box = UiTest.Descendants<CheckBox>(entries).Single();
        Assert.Equal("Uncheck to undo this", box.ToolTip);
        Assert.Contains(UiTest.Descendants<TextBlock>(entries), text => text.Text == "Added Return books");
        Assert.Contains(UiTest.Descendants<TextBlock>(entries), text => text.Text.StartsWith("From Claude Desktop", StringComparison.Ordinal));

        box.IsChecked = false;
        ui.Pump();

        Assert.DoesNotContain(ui.Database.GetOpenItems(), item => item.Title == "Return books");
        Assert.False(ui.Database.GetAppChanges(1).Single().CanUndo);
    });
}
