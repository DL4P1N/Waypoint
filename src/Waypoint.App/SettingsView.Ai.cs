using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using Waypoint.Core.Ai;

namespace Waypoint.App;

/// <summary>
/// Settings, AI: off by default. The switch and the ticks save as they're clicked. The provider, its key and its
/// models save with Save, and Test it tries what's on the page before it's saved. A key goes from the box straight
/// into <see cref="AiSetup"/>, which keeps it encrypted, and the page only ever says whether one is saved.
/// </summary>
public partial class SettingsView
{
    /// <summary>Said under the switch when this PC isn't where AI is set up.</summary>
    public const string AiNeedsSetup = "AI can't be set up from here right now.";

    private AiSetup? _ai;
    private bool _aiOnServer;
    private bool _aiLoading;
    private Unsaved? _aiEdits;
    private CancellationTokenSource? _aiTesting;

    /// <summary>Starts a terminal with claude in it, for its sign-in. Tests replace it, so nothing starts.</summary>
    internal Action StartClaudeSignIn { get; set; } = () =>
        System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("cmd.exe")
        {
            UseShellExecute = true,
            ArgumentList = { "/k", Waypoint.Core.Platform.ClaudeCliPath.Find() },
        });

    /// <param name="setup">This PC's AI setup, or null in server mode, where AI is set up on the server.</param>
    /// <param name="onServer">Whether the page is the server's, so it says AI is set up there.</param>
    public void ConnectAi(AiSetup? setup, bool onServer)
    {
        _ai = setup;
        _aiOnServer = onServer;
        _aiEdits ??= new(AiNote, () => Unsaved.Join(ProviderPicked()?.ToString() ?? "", AiPresets.SelectedIndex.ToString(System.Globalization.CultureInfo.InvariantCulture), AiBaseUrl.Text, AiQuickModel.Text, AiWritingModel.Text, AiKey.Password));
        AiIntro.Text = AiChoices.Intro;
        AiUseClaude.Content = AiChoices.ClaudePlanName;
        AiUseAnthropic.Content = AiChoices.AnthropicName;
        AiUseOther.Content = AiChoices.OtherName;
        AiClaudeSteps.ItemsSource = AiChoices.ClaudePlanSteps;
        AiClaudeTerms.Text = $"{AiChoices.ClaudePlanTerms} {AiChoices.ClaudePlanPersonal}";
        AiAnthropicSteps.ItemsSource = AiChoices.AnthropicSteps;
        AiAnthropicTerms.Text = $"{AiChoices.AnthropicTerms} {AnthropicApiRunner.BetterWriting} for writing: {AiChoices.AnthropicBetterWriting}";
        AiPresets.ItemsSource = AiChoices.Presets.Select(preset => preset.Name).ToList();
        LoadAi();
    }

    /// <summary>Fills the section from what's saved, unless something typed there isn't saved yet.</summary>
    private void LoadAi()
    {
        if (_ai is not { } setup)
        {
            AiOn.Visibility = Visibility.Collapsed;
            AiParts.Visibility = Visibility.Collapsed;
            AiFeatureList.Visibility = Visibility.Collapsed;
            AiUsagePart.Visibility = Visibility.Collapsed;
            AiOnServer.Visibility = _aiOnServer ? Visibility.Visible : Visibility.Collapsed;
            AiIntro.Text = _aiOnServer ? AiChoices.Intro : $"{AiChoices.Intro} {AiNeedsSetup}";
            return;
        }

        var settings = setup.Load();
        _aiLoading = true;
        AiOn.IsChecked = settings.Enabled;
        ShowFeatures(settings);
        if (_aiEdits?.Edited != true)
        {
            AiUseClaude.IsChecked = settings.Provider == AiProviderKind.ClaudeCli;
            AiUseAnthropic.IsChecked = settings.Provider == AiProviderKind.Anthropic;
            AiUseOther.IsChecked = settings.Provider == AiProviderKind.OpenAiCompatible;
            var preset = AiChoices.Preset(settings.Preset) ?? AiChoices.PresetFor(settings.BaseUrl);
            AiPresets.SelectedIndex = settings.Provider == AiProviderKind.OpenAiCompatible ? IndexOf(preset) : -1;
            AiBaseUrl.Text = settings.BaseUrl ?? "";
            AiQuickModel.Text = settings.QuickModel ?? "";
            AiWritingModel.Text = settings.WritingModel ?? "";
            AiKey.Clear();
            _aiEdits?.Filled();
        }

        _aiLoading = false;
        ShowAiPanes();
        ShowAiStatus();
    }

    /// <summary>The key line and this month's tokens, without touching anything being typed.</summary>
    private void ShowAiStatus()
    {
        if (_ai is not { } setup)
        {
            return;
        }

        var provider = ProviderPicked();
        AiKeySaved.Visibility = provider is { } picked && setup.HasKey(picked, AiBaseUrl.Text) ? Visibility.Visible : Visibility.Collapsed;
        var saved = setup.Load().Provider;
        AiUsage.Text = saved is { } kind ? setup.UsageLine(kind) ?? "Nothing sent yet this month." : "Nothing sent yet this month.";
    }

    /// <summary>One tick per feature, each with what it sends, then budget sharing, which starts unticked.</summary>
    private void ShowFeatures(AiSettings settings)
    {
        AiFeatureList.Children.Clear();
        foreach (var choice in AiChoices.Features)
        {
            AiFeatureList.Children.Add(Tick(choice.Name, choice.Sends, settings.Features.Contains(choice.Feature), on => _ai?.SetFeature(choice.Feature, on)));
        }

        AiFeatureList.Children.Add(Tick(AiChoices.ShareBudgetName, AiChoices.ShareBudgetSends, settings.ShareBudgetNumbers, on => _ai?.SetShareBudget(on)));
    }

    private CheckBox Tick(string name, string sends, bool on, Action<bool> changed)
    {
        var words = new StackPanel { Margin = new Thickness(10, 0, 0, 0) };
        var title = new TextBlock { FontSize = 13, TextWrapping = TextWrapping.Wrap, Text = name };
        title.SetResourceReference(TextBlock.ForegroundProperty, "PrimaryText");
        var detail = new TextBlock { FontSize = 13, TextWrapping = TextWrapping.Wrap, Text = sends, Margin = new Thickness(0, 2, 0, 0) };
        detail.SetResourceReference(TextBlock.ForegroundProperty, "SecondaryText");
        words.Children.Add(title);
        words.Children.Add(detail);
        var box = new CheckBox { Margin = new Thickness(0, 8, 0, 0), IsChecked = on, Content = words };
        System.Windows.Automation.AutomationProperties.SetName(box, name);
        box.Click += (_, _) =>
        {
            changed(box.IsChecked == true);
            _changed();
        };
        return box;
    }

    private void OnAiSwitched(object sender, RoutedEventArgs e)
    {
        if (_ai is not { } setup)
        {
            return;
        }

        ShowAi(setup.SetEnabled(AiOn.IsChecked == true));
        _changed();
    }

    private void OnAiProviderPicked(object sender, RoutedEventArgs e)
    {
        if (_aiLoading)
        {
            return;
        }

        if (ProviderPicked() == AiProviderKind.OpenAiCompatible && AiPresets.SelectedIndex < 0)
        {
            AiPresets.SelectedIndex = 0;
        }

        ShowAiPanes();
        ShowAiStatus();
    }

    private void OnAiPresetPicked(object sender, SelectionChangedEventArgs e)
    {
        if (_aiLoading || PresetPicked() is not { } preset)
        {
            ShowAiPanes();
            return;
        }

        // A preset fills in its address. Custom leaves what's typed for the person to change.
        if (preset.BaseUrl.Length > 0)
        {
            AiBaseUrl.Text = preset.BaseUrl;
        }

        ShowAiPanes();
        ShowAiStatus();
    }

    /// <summary>Only the picked provider's steps and fields show, with the right words for its key and models.</summary>
    private void ShowAiPanes()
    {
        var provider = ProviderPicked();
        AiClaudePane.Visibility = provider == AiProviderKind.ClaudeCli ? Visibility.Visible : Visibility.Collapsed;
        AiAnthropicPane.Visibility = provider == AiProviderKind.Anthropic ? Visibility.Visible : Visibility.Collapsed;
        AiOtherPane.Visibility = provider == AiProviderKind.OpenAiCompatible ? Visibility.Visible : Visibility.Collapsed;

        var preset = PresetPicked();
        AiPresetSteps.ItemsSource = preset?.Steps;
        AiOtherTerms.Text = preset is null ? "" : preset.OnThisPc ? AiChoices.LocalTerms : AiChoices.CloudTerms;
        var needsKey = provider == AiProviderKind.Anthropic || (provider == AiProviderKind.OpenAiCompatible && preset is not { OnThisPc: true });
        AiKeyPart.Visibility = needsKey ? Visibility.Visible : Visibility.Collapsed;
        AiKeyLabel.Text = provider == AiProviderKind.OpenAiCompatible && preset is { NeedsKey: false } ? "API key, if it needs one" : "API key";

        var quickDefault = provider switch
        {
            AiProviderKind.ClaudeCli => ClaudeCliRunner.Model,
            AiProviderKind.Anthropic => AnthropicApiRunner.QuickDefault,
            _ => "The model's name, as the provider lists it",
        };
        AiQuickModel.Tag = quickDefault;
        AiModelsNote.Text = provider switch
        {
            AiProviderKind.ClaudeCli or AiProviderKind.Anthropic =>
                $"Leave these blank for {AnthropicApiRunner.QuickDefault}. {AnthropicApiRunner.BetterWriting} for writing gives better notes, and costs more.",
            AiProviderKind.OpenAiCompatible => "Test it lists the models the provider has, when it can.",
            _ => "Pick a provider above.",
        };
    }

    private async void OnAiSaved(object sender, RoutedEventArgs e)
    {
        if (_ai is not { } setup)
        {
            ShowAi(AiNeedsSetup);
            return;
        }

        if (Form() is not { } form)
        {
            ShowAi("Pick a provider first.");
            return;
        }

        var key = AiKey.Password;
        AiKey.Clear();
        var reply = await Work.Run(() => setup.Save(form, key));
        ShowAi(reply);
        if (reply.StartsWith("Saved", StringComparison.Ordinal))
        {
            _aiEdits?.Filled();
        }

        ShowAiStatus();
        _changed();
    }

    private async void OnAiTested(object sender, RoutedEventArgs e)
    {
        if (_ai is not { } setup)
        {
            ShowAi(AiNeedsSetup);
            return;
        }

        if (Form() is not { } form)
        {
            ShowAi("Pick a provider first.");
            return;
        }

        var typed = AiKey.Password is { Length: > 0 } password ? password : null;
        _aiTesting?.Cancel();
        using var testing = new CancellationTokenSource();
        _aiTesting = testing;
        AiTest.IsEnabled = false;
        AiModelsFound.Visibility = Visibility.Collapsed;
        ShowAi("Testing...");
        try
        {
            var result = await System.Threading.Tasks.Task.Run(() => setup.TestAsync(form, typed, testing.Token));
            ShowAi(result.Line);
            if (result.Models.Count > 0)
            {
                var shown = result.Models.Take(12).ToList();
                AiModelsFound.Text = $"Models it can use: {string.Join(", ", shown)}{(result.Models.Count > shown.Count ? ", and more." : ".")}";
                AiModelsFound.Visibility = Visibility.Visible;
            }
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            if (ReferenceEquals(_aiTesting, testing))
            {
                _aiTesting = null;
            }

            AiTest.IsEnabled = true;
        }
    }

    private void OnAiKeyRemoved(object sender, RoutedEventArgs e)
    {
        if (_ai is not { } setup || ProviderPicked() is not { } provider)
        {
            return;
        }

        ShowAi(setup.RemoveKey(provider));
        ShowAiStatus();
        _changed();
    }

    private void OnClaudeInstallOpened(object sender, RoutedEventArgs e) => OpenForAi(new Uri(AiChoices.ClaudeInstallPage));

    private void OnAnthropicConsoleOpened(object sender, RoutedEventArgs e) => OpenForAi(new Uri(AiChoices.AnthropicKeysPage));

    private void OnClaudeSignInOpened(object sender, RoutedEventArgs e)
    {
        try
        {
            StartClaudeSignIn();
            ShowAi("A terminal opened with Claude Code. Follow its sign-in there, then press Test it.");
        }
        catch (Exception exception) when (exception is System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            ShowAi($"The terminal didn't open. {Waypoint.Core.PlainProblem.Report(exception)}");
        }
    }

    private void OpenForAi(Uri address)
    {
        try
        {
            OpenInBrowser(address);
        }
        catch (Exception exception) when (exception is System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            ShowAi($"The browser didn't open. {Waypoint.Core.PlainProblem.Report(exception)} Open {address.GetLeftPart(UriPartial.Authority)} yourself.");
        }
    }

    private void ShowAi(string text) => ShowNote(AiNote, text);

    private AiProviderForm? Form() => ProviderPicked() is { } provider
        ? new AiProviderForm(provider, PresetPicked()?.Key, AiBaseUrl.Text, AiQuickModel.Text, AiWritingModel.Text)
        : null;

    private AiProviderKind? ProviderPicked() =>
        AiUseClaude.IsChecked == true ? AiProviderKind.ClaudeCli
        : AiUseAnthropic.IsChecked == true ? AiProviderKind.Anthropic
        : AiUseOther.IsChecked == true ? AiProviderKind.OpenAiCompatible
        : null;

    private AiPreset? PresetPicked() =>
        AiPresets.SelectedIndex is var index && index >= 0 && index < AiChoices.Presets.Count ? AiChoices.Presets[index] : null;

    private static int IndexOf(AiPreset preset)
    {
        for (var i = 0; i < AiChoices.Presets.Count; i++)
        {
            if (ReferenceEquals(AiChoices.Presets[i], preset))
            {
                return i;
            }
        }

        return -1;
    }
}
