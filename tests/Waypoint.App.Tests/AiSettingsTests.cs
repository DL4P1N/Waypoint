using System.IO;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using Waypoint.App;
using Waypoint.Core;
using Waypoint.Core.Ai;
using Waypoint.Core.Calendar;
using Waypoint.Core.Email;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

/// <summary>Settings, AI: the switch, the providers, keys, ticks and Test it. Every key here is made up.</summary>
public sealed class AiSettingsTests
{
    private const string MadeUpKey = "sk-madeup-3333-not-a-real-key";

    private sealed class AwayServer : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            throw new HttpRequestException("No route to host");
    }

    /// <summary>A made-up provider that answers every call with the same status and body.</summary>
    /// <param name="sorted">The answer to Test it's made-up message, when it isn't the same as the rest.</param>
    private sealed class FakeProvider(HttpStatusCode status, string body, string? sorted = null) : HttpMessageHandler
    {
        public int Calls;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Interlocked.Increment(ref Calls);
            var sent = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            var text = request.Method == HttpMethod.Get && status == HttpStatusCode.OK ? """{"data":[{"id":"claude-haiku-5-5"},{"id":"claude-sonnet-5-5"}]}""" : sent.Contains("oat milk", StringComparison.Ordinal) ? sorted ?? body : body;
            return new HttpResponseMessage(status) { Content = new StringContent(text, Encoding.UTF8, "application/json") };
        }
    }

    /// <summary>A made-up provider that only answers, with nothing, once it's let.</summary>
    private sealed class SlowProvider(Task answers) : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            await answers;
            return new HttpResponseMessage(HttpStatusCode.Unauthorized) { Content = new StringContent("{}", Encoding.UTF8, "application/json") };
        }
    }

    /// <summary>Plain files in a test folder, standing in for the encrypted store, so Remove deletes them as it would.</summary>
    private sealed class PlainTokens(string path) : ITokenStore
    {
        public string? Load() => File.Exists(path) ? File.ReadAllText(path) : null;

        public void Save(string token)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            File.WriteAllText(path, token);
        }
    }

    private sealed class Parts(UiTest ui, HttpMessageHandler? provider = null)
    {
        public string Folder { get; } = Path.Combine(Path.GetTempPath(), $"waypoint-ai-ui-{Guid.NewGuid():N}");

        public AiKeys Keys => new(path => new PlainTokens(path), Folder);

        public AiSetup Setup()
        {
            var keys = Keys;
            var client = new HttpClient(provider ?? new AwayServer());
            return new AiSetup(ui.Database, keys, new AiRunners(Folder, keys, () => client, ui.Database));
        }
    }

    private static SettingsView Open(UiTest ui, AiSetup? setup)
    {
        var view = new SettingsView { OpenInBrowser = _ => { }, StartClaudeSignIn = () => { } };
        view.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        view.ConnectAi(setup);
        ui.Host(view);
        view.Load();
        view.ShowSection("ai");
        ui.Pump();
        return view;
    }

    private static void Click(ButtonBase button) => button.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent, button));

    private static void Tick(CheckBox box, bool on)
    {
        box.IsChecked = on;
        Click(box);
    }

    private static Button ButtonNamed(SettingsView view, string automationName) =>
        UiTest.Descendants<Button>(view).Single(button => System.Windows.Automation.AutomationProperties.GetName(button) == automationName);

    /// <summary>Pumps the window's thread until it's true. The limit is only so a hung test fails rather than hangs.</summary>
    private static void Until(UiTest ui, Func<bool> done)
    {
        var waited = System.Diagnostics.Stopwatch.StartNew();
        while (!done() && waited.Elapsed < TimeSpan.FromMinutes(2))
        {
            ui.Pump();
            Thread.Sleep(10);
        }

        Assert.True(done());
    }

    private static IEnumerable<string> PreferenceValues(UiTest ui) =>
        typeof(AiSettingsStore).GetFields().Where(field => field.IsLiteral).Select(field => (string)field.GetValue(null)!)
            .Concat(Enum.GetValues<AiFeature>().Select(AiSettingsStore.FeatureKey))
            .Select(key => ui.Database.GetPreference(key) ?? "");

    [Theory]
    [InlineData("ollama")]
    [InlineData("api key")]
    [InlineData("claude")]
    [InlineData("gemini")]
    public void AI_is_a_settings_section_found_by_its_words(string search) =>
        Assert.Equal("ai", SettingsView.Find(search)?.Key);

    [Fact]
    public void Searching_ollama_opens_the_ai_section() => Ui.Run(ui =>
    {
        var view = Open(ui, new Parts(ui).Setup());
        view.ShowSection("look");
        var column = UiTest.Named<NestedColumn>(view, "Column");

        UiTest.Named<TextBox>(column, "SearchBox").Text = "ollama";

        Assert.Equal("ai", view.SectionShown);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "AiSection").Visibility);
    });

    [Fact]
    public void AI_starts_off_with_click_features_ticked_and_background_ones_and_budget_numbers_not() => Ui.Run(ui =>
    {
        var view = Open(ui, new Parts(ui).Setup());

        Assert.False(UiTest.Named<CheckBox>(view, "AiOn").IsChecked);
        Assert.Equal(AiChoices.Intro, UiTest.Named<TextBlock>(view, "AiIntro").Text);
        var ticks = UiTest.Named<StackPanel>(view, "AiFeatureList").Children.OfType<CheckBox>()
            .ToDictionary(box => System.Windows.Automation.AutomationProperties.GetName(box), box => box.IsChecked == true);
        Assert.True(ticks["Ask and Discord: sorting, changes and answers"]);
        Assert.True(ticks["Practice questions"]);
        Assert.False(ticks["Assignment nudges"]);
        Assert.DoesNotContain("Morning plan", ticks.Keys);
        Assert.DoesNotContain("Weekly review", ticks.Keys);
        Assert.False(ticks[AiChoices.ShareBudgetName]);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "AiClaudePane").Visibility);
        Assert.Equal("Nothing sent yet this month.", UiTest.Named<TextBlock>(view, "AiUsage").Text);
    });

    [Fact]
    public void The_switch_and_the_ticks_save_as_theyre_clicked() => Ui.Run(ui =>
    {
        var parts = new Parts(ui);
        var view = Open(ui, parts.Setup());

        Tick(UiTest.Named<CheckBox>(view, "AiOn"), true);
        var nudges = UiTest.Named<StackPanel>(view, "AiFeatureList").Children.OfType<CheckBox>()
            .Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Assignment nudges");
        Tick(nudges, true);

        var settings = AiSettingsStore.Load(ui.Database);
        Assert.True(settings.Enabled);
        Assert.Contains(AiFeature.Nudges, settings.Features);
        Assert.Equal("Pick a provider below and press Save. AI stays off until one is saved.", UiTest.Named<TextBlock>(view, "AiNote").Text);
    });

    [Fact]
    public void A_pasted_key_is_saved_apart_never_in_preferences_and_a_blank_one_keeps_it() => Ui.Run(ui =>
    {
        var parts = new Parts(ui);
        var view = Open(ui, parts.Setup());
        Tick(UiTest.Named<CheckBox>(view, "AiOn"), true);

        UiTest.Named<RadioButton>(view, "AiUseAnthropic").IsChecked = true;
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "AiAnthropicPane").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "AiKeyPart").Visibility);
        UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;
        Click(ButtonNamed(view, "Save AI provider"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.StartsWith("Saved", StringComparison.Ordinal));

        Assert.Equal(MadeUpKey, parts.Keys.AnthropicKey());
        Assert.Equal("", UiTest.Named<PasswordBox>(view, "AiKey").Password);
        Assert.Equal(Visibility.Visible, UiTest.Named<DockPanel>(view, "AiKeySaved").Visibility);
        Assert.DoesNotContain(PreferenceValues(ui), value => value.Contains(MadeUpKey, StringComparison.Ordinal));
        Assert.True(AiSettingsStore.Load(ui.Database).Allows(AiFeature.Ask));

        // Saving again with the box blank keeps the key.
        UiTest.Named<TextBox>(view, "AiWritingModel").Text = AnthropicApiRunner.BetterWriting;
        UiTest.Named<TextBlock>(view, "AiNote").Text = "";
        Click(ButtonNamed(view, "Save AI provider"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.StartsWith("Saved", StringComparison.Ordinal));
        Assert.Equal(MadeUpKey, parts.Keys.AnthropicKey());
        Assert.Equal("claude-sonnet-5-5", AiSettingsStore.Load(ui.Database).WritingModel);
    });

    [Fact]
    public void A_key_that_wasnt_saved_stays_in_the_box() => Ui.Run(ui =>
    {
        var parts = new Parts(ui);
        var view = Open(ui, parts.Setup());
        UiTest.Named<RadioButton>(view, "AiUseOther").IsChecked = true;
        UiTest.Named<TextBox>(view, "AiBaseUrl").Text = "http://made-up.example/v1";
        UiTest.Named<TextBox>(view, "AiQuickModel").Text = "made-up-model";
        UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;
        Click(ButtonNamed(view, "Save AI provider"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.Contains("Nothing was saved", StringComparison.Ordinal));

        Assert.Null(parts.Keys.OpenAiKeyHost());
        Assert.Equal(MadeUpKey, UiTest.Named<PasswordBox>(view, "AiKey").Password);
    });

    [Fact]
    public void A_preset_fills_its_address_and_a_model_on_this_pc_asks_for_no_key() => Ui.Run(ui =>
    {
        var view = Open(ui, new Parts(ui).Setup());

        UiTest.Named<RadioButton>(view, "AiUseOther").IsChecked = true;
        Assert.Equal("https://api.openai.com/v1", UiTest.Named<TextBox>(view, "AiBaseUrl").Text);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "AiKeyPart").Visibility);

        UiTest.Named<ListBox>(view, "AiPresets").SelectedIndex = AiChoices.Presets.ToList().FindIndex(preset => preset.Key == "ollama");
        ui.Pump();

        Assert.Equal("http://localhost:11434/v1", UiTest.Named<TextBox>(view, "AiBaseUrl").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "AiKeyPart").Visibility);
        Assert.Equal(AiChoices.LocalTerms, UiTest.Named<TextBlock>(view, "AiOtherTerms").Text);
        Assert.Contains(UiTest.Named<ItemsControl>(view, "AiPresetSteps").ItemsSource.Cast<string>(), step => step.Contains("OLLAMA_CONTEXT_LENGTH", StringComparison.Ordinal));
    });

    [Fact]
    public void Changing_the_address_host_clears_the_saved_key() => Ui.Run(ui =>
    {
        var parts = new Parts(ui);
        var view = Open(ui, parts.Setup());
        UiTest.Named<RadioButton>(view, "AiUseOther").IsChecked = true;
        UiTest.Named<TextBox>(view, "AiQuickModel").Text = "made-up-model";
        UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;
        Click(ButtonNamed(view, "Save AI provider"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.StartsWith("Saved", StringComparison.Ordinal));
        Assert.Equal("api.openai.com", parts.Keys.OpenAiKeyHost());

        UiTest.Named<ListBox>(view, "AiPresets").SelectedIndex = AiChoices.Presets.ToList().FindIndex(preset => preset.Key == "openrouter");
        UiTest.Named<TextBlock>(view, "AiNote").Text = "";
        Click(ButtonNamed(view, "Save AI provider"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.StartsWith("Saved", StringComparison.Ordinal));

        Assert.Null(parts.Keys.OpenAiKeyHost());
        Assert.Contains("was removed, since the address changed", UiTest.Named<TextBlock>(view, "AiNote").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<DockPanel>(view, "AiKeySaved").Visibility);
    });

    [Fact]
    public void Test_it_says_its_working_and_lists_the_models() => Ui.Run(ui =>
    {
        static string Answer(string text) => JsonSerializer.Serialize(new
        {
            stop_reason = "end_turn",
            content = new[] { new { type = "text", text } },
            usage = new { input_tokens = 20, output_tokens = 5 },
        });
        var provider = new FakeProvider(HttpStatusCode.OK, Answer("""{"ok":true}"""), Answer("""{"items":[{"kind":"shopping","title":"Oat milk"}]}"""));
        var view = Open(ui, new Parts(ui, provider).Setup());
        UiTest.Named<RadioButton>(view, "AiUseAnthropic").IsChecked = true;
        UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;

        Click(UiTest.Named<Button>(view, "AiTest"));
        Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text.StartsWith("Working", StringComparison.Ordinal));

        Assert.Equal("Models it can use: claude-haiku-5-5, claude-sonnet-5-5.", UiTest.Named<TextBlock>(view, "AiModelsFound").Text);
        Assert.True(UiTest.Named<Button>(view, "AiTest").IsEnabled);
    });

    [Fact]
    public void Test_it_has_the_keyboard_again_once_the_answer_is_in() => Ui.Run(ui =>
    {
        var answers = new TaskCompletionSource();
        var view = Open(ui, new Parts(ui, new SlowProvider(answers.Task)).Setup());
        UiTest.Named<RadioButton>(view, "AiUseAnthropic").IsChecked = true;
        UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;
        var test = UiTest.Named<Button>(view, "AiTest");
        ui.Focus(test);

        Click(test);
        ui.Pump();
        Assert.False(test.IsEnabled);
        answers.SetResult();
        Until(ui, () => test.IsEnabled);
        ui.Pump();

        Assert.Same(test, System.Windows.Input.Keyboard.FocusedElement);
    });

    [Fact]
    public void A_turned_down_key_is_said_plainly_and_never_reaches_the_log() => Ui.Run(ui =>
    {
        var logged = new List<string>();
        var earlier = PlainProblem.Log;
        PlainProblem.Log = exception => logged.Add(exception.ToString());
        try
        {
            var echoed = $$$"""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key {{{MadeUpKey}}}"}}""";
            var view = Open(ui, new Parts(ui, new FakeProvider(HttpStatusCode.Unauthorized, echoed)).Setup());
            UiTest.Named<RadioButton>(view, "AiUseAnthropic").IsChecked = true;
            UiTest.Named<PasswordBox>(view, "AiKey").Password = MadeUpKey;

            Click(UiTest.Named<Button>(view, "AiTest"));
            Until(ui, () => UiTest.Named<TextBlock>(view, "AiNote").Text == "That key wasn't accepted.");

            Assert.NotEmpty(logged);
            Assert.DoesNotContain(logged, line => line.Contains(MadeUpKey, StringComparison.Ordinal));
            Assert.Contains(logged, line => line.Contains("authentication_error", StringComparison.Ordinal));
        }
        finally
        {
            PlainProblem.Log = earlier;
        }
    });

    [Fact]
    public void The_claude_plan_shows_its_steps_and_buttons_and_says_its_for_personal_use() => Ui.Run(ui =>
    {
        var opened = new List<Uri>();
        var view = Open(ui, new Parts(ui).Setup());
        view.OpenInBrowser = opened.Add;
        var signIns = 0;
        view.StartClaudeSignIn = () => signIns++;

        UiTest.Named<RadioButton>(view, "AiUseClaude").IsChecked = true;
        Click(ButtonNamed(view, "Open the Claude Code install page in your browser"));
        Click(ButtonNamed(view, "Open a terminal to sign in to Claude Code"));

        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "AiClaudePane").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "AiKeyPart").Visibility);
        Assert.Equal([new Uri("https://code.claude.com")], opened);
        Assert.Equal(1, signIns);
        Assert.Contains("For your own use", UiTest.Named<TextBlock>(view, "AiClaudeTerms").Text);
        Assert.Equal("claude-haiku-5-5", UiTest.Named<TextBox>(view, "AiQuickModel").Tag);
    });

    [Fact]
    public void The_sections_words_have_no_em_dashes() => Ui.Run(ui =>
    {
        var view = Open(ui, new Parts(ui).Setup());
        foreach (var provider in new[] { "AiUseClaude", "AiUseAnthropic", "AiUseOther" })
        {
            UiTest.Named<RadioButton>(view, provider).IsChecked = true;
            ui.Pump();
            var words = UiTest.Descendants<TextBlock>(UiTest.Named<StackPanel>(view, "AiSection")).Select(block => block.Text);
            Assert.DoesNotContain(words, text => text.Contains('\u2014'));
        }
    });
}
