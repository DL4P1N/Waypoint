using System;
using System.IO;
using System.Windows;
using Waypoint.Core.Mcp;
using Waypoint.Core.Remote;

namespace Waypoint.App;

/// <summary>What the AI apps part of Settings needs from the app.</summary>
/// <param name="ExePath">Where waypoint-mcp.exe is, beside Waypoint.exe.</param>
/// <param name="DataDirectory">A copy's own data folder, given to the exe too, or null for the usual one.</param>
/// <param name="Listen">Starts or stops the pipe. Null in server mode, where AI apps can't use Waypoint yet.</param>
/// <param name="ConfigPath">Finds Claude Desktop's settings file, or null when Claude Desktop isn't installed.</param>
internal sealed record AiAppsSetup(string ExePath, string? DataDirectory, Action<bool>? Listen, Func<string?> ConfigPath);

/// <summary>
/// Settings > AI's AI apps part: three switches that start off and save as soon as they're clicked, the snippet and
/// command for setting an AI app up by hand, and Add to Claude Desktop, which changes only Waypoint's own entry.
/// </summary>
public partial class SettingsView
{
    private AiAppsSetup? _aiApps;

    internal void ConnectAiApps(AiAppsSetup setup)
    {
        _aiApps = setup;
        AiAppsSnippet.Text = ClaudeDesktopConfig.Snippet(setup.ExePath, setup.DataDirectory);
        AiAppsCommand.Text = ClaudeDesktopConfig.ClaudeCodeCommand(setup.ExePath, setup.DataDirectory);
        var available = setup.Listen is not null;
        AiAppsServerNote.Visibility = available ? Visibility.Collapsed : Visibility.Visible;
        AiAppsOn.IsEnabled = available;
        LoadAiApps();
    }

    private void LoadAiApps()
    {
        if (_database is null)
        {
            return;
        }

        var preferences = new LocalToDoData(_database);
        var settings = McpSettings.Read(preferences);
        _loading = true;
        AiAppsOn.IsChecked = settings.Enabled;
        AiAppsChanges.IsChecked = settings.Changes;
        AiAppsBudget.IsChecked = settings.Budget;
        _loading = false;
        ShowAiAppsState(settings.Enabled);
        var lastUse = McpSettings.DescribeLastUse(preferences.GetPreference(McpSettings.LastUsedKey), DateTime.Now);
        AiAppsLastUsed.Text = lastUse ?? "";
        AiAppsLastUsed.Visibility = lastUse is null ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>The two switches under the first only mean something while it's on.</summary>
    private void ShowAiAppsState(bool on)
    {
        AiAppsChanges.IsEnabled = on && _aiApps?.Listen is not null;
        AiAppsBudget.IsEnabled = on && _aiApps?.Listen is not null;
    }

    private void OnAiAppsSwitched(object sender, RoutedEventArgs e)
    {
        if (_loading || _database is null)
        {
            return;
        }

        var preferences = new LocalToDoData(_database);
        McpSettings.Set(preferences, McpSettings.EnabledKey, AiAppsOn.IsChecked == true);
        McpSettings.Set(preferences, McpSettings.ChangesKey, AiAppsChanges.IsChecked == true);
        McpSettings.Set(preferences, McpSettings.BudgetKey, AiAppsBudget.IsChecked == true);
        ShowAiAppsState(AiAppsOn.IsChecked == true);
        _aiApps?.Listen?.Invoke(AiAppsOn.IsChecked == true);
    }

    private void OnAddToClaudeDesktop(object sender, RoutedEventArgs e) => ChangeClaudeDesktop(path => ClaudeDesktopConfig.Add(path, _aiApps!.ExePath, _aiApps.DataDirectory));

    private void OnRemoveFromClaudeDesktop(object sender, RoutedEventArgs e) => ChangeClaudeDesktop(ClaudeDesktopConfig.Remove);

    private void ChangeClaudeDesktop(Func<string?, ConfigChange> change)
    {
        if (_aiApps is null)
        {
            return;
        }

        string said;
        try
        {
            said = change(_aiApps.ConfigPath()).Message;
        }
        catch (Exception problem) when (problem is IOException or UnauthorizedAccessException)
        {
            said = $"Claude Desktop's settings couldn't be changed. {Waypoint.Core.PlainProblem.Report(problem)} Copy the snippet below instead.";
        }

        AiAppsNote.Text = said;
        AiAppsNote.Visibility = Visibility.Visible;
    }

    private void OnAiAppsSnippetCopied(object sender, RoutedEventArgs e) => RowMenu.Copy(AiAppsSnippet.Text);

    private void OnAiAppsCommandCopied(object sender, RoutedEventArgs e) => RowMenu.Copy(AiAppsCommand.Text);
}
