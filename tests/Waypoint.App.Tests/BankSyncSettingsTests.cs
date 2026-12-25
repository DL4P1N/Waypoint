using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Budget.Teller;
using Waypoint.Core.Calendar;
using Waypoint.Core.Email;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

/// <summary>Settings, Budget: the four setup steps, linking in the browser, and each linked bank's buttons. All made up.</summary>
public sealed class BankSyncSettingsTests
{
    private const string Enrollment = """{"accessToken":"token_madeup_fabrikam","user":{"id":"usr_1"},"enrollment":{"id":"enr_9","institution":{"name":"Fabrikam Savings Bank"}}}""";

    /// <summary>A made-up Teller with one checking account and nothing in it.</summary>
    private sealed class QuietTeller : HttpMessageHandler
    {
        public int Deletes;

        /// <summary>When it's set, every answer waits for this.</summary>
        public Task? Answers;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            if (Answers is { } answers)
            {
                await answers;
            }

            var path = request.RequestUri!.AbsolutePath;
            if (request.Method == HttpMethod.Delete)
            {
                Interlocked.Increment(ref Deletes);
                return new HttpResponseMessage(HttpStatusCode.NoContent);
            }

            var body = path switch
            {
                "/accounts" => """[{"id":"acc_q1","enrollment_id":"enr_9","institution":{"id":"fabrikam","name":"Fabrikam Savings Bank"},"name":"Everyday Checking","type":"depository","subtype":"checking","last_four":"2468","status":"open"}]""",
                "/accounts/acc_q1/balances" => """{"account_id":"acc_q1","ledger":"410.00","available":"402.50"}""",
                _ => "[]",
            };
            return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
        }
    }

    private sealed class MemoryTokens : ITokenStore
    {
        public string? Value;

        public string? Load() => Value;

        public void Save(string token) => Value = token;
    }

    private static SettingsView Open(UiTest ui, TellerSync? sync)
    {
        var view = new SettingsView { OpenInBrowser = _ => { }, ConfirmRemove = _ => true };
        view.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        view.ConnectBankSync(sync);
        ui.Host(view);
        view.Load();
        view.ShowSection("budget");
        ui.Pump();
        return view;
    }

    private static string TellerZip()
    {
        using var rsa = RSA.Create(2048);
        var request = new CertificateRequest("CN=Made-up Waypoint test", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        using var certificate = request.CreateSelfSigned(DateTimeOffset.Now.AddDays(-1), new DateTimeOffset(2045, 1, 1, 0, 0, 0, TimeSpan.Zero));
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-teller-{Guid.NewGuid():N}.zip");
        using var zip = ZipFile.Open(path, ZipArchiveMode.Create);
        using (var writer = new StreamWriter(zip.CreateEntry("certificate.pem").Open()))
        {
            writer.Write(certificate.ExportCertificatePem());
        }

        using (var writer = new StreamWriter(zip.CreateEntry("private_key.pem").Open()))
        {
            writer.Write(rsa.ExportPkcs8PrivateKeyPem());
        }

        return path;
    }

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

    [Fact]
    public void Budget_is_a_settings_section_found_by_its_words()
    {
        Assert.Equal("budget", SettingsView.Find("teller")?.Key);
        Assert.Equal("budget", SettingsView.Find("bank sync")?.Key);
        Assert.Equal("feedback", SettingsView.Sections[^1].Key);
    }

    [Fact]
    public void Without_bank_sync_set_up_the_section_says_it_isnt_available() => Ui.Run(ui =>
    {
        var view = Open(ui, null);

        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "BudgetSection").Visibility);
        Assert.Equal(SettingsView.BankSyncUnavailable, UiTest.Named<TextBlock>(view, "BankSyncState").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "BankSyncSteps").Visibility);
    });

    [Fact]
    public void The_steps_go_in_order_and_linking_waits_for_the_id_and_the_zip() => Ui.Run(ui =>
    {
        var sync = new TellerSync(ui.Database, new MemoryTokens(), () => new QuietTeller());
        var opened = new List<Uri>();
        var view = Open(ui, sync);
        view.OpenInBrowser = opened.Add;
        var zip = TellerZip();
        view.PickTellerZip = () => zip;
        try
        {
            Assert.Equal(SettingsView.NotSetUpHere, UiTest.Named<TextBlock>(view, "BankSyncState").Text);
            Assert.False(UiTest.Named<Button>(view, "TellerLink").IsEnabled);

            UiTest.Call(view, "OnTellerSiteOpened", view, new RoutedEventArgs());
            Assert.Equal(new Uri(SettingsView.TellerSite), Assert.Single(opened));

            UiTest.Named<TextBox>(view, "TellerAppId").Text = "app_madeup42";
            UiTest.Call(view, "OnTellerAppIdSaved", view, new RoutedEventArgs());
            Assert.Equal("Saved.", UiTest.Named<TextBlock>(view, "TellerNote").Text);
            Assert.False(UiTest.Named<Button>(view, "TellerLink").IsEnabled);

            UiTest.Call(view, "OnTellerZipPicked", view, new RoutedEventArgs());
            Assert.StartsWith("Saved. Your certificate is good until", UiTest.Named<TextBlock>(view, "TellerNote").Text);
            Assert.StartsWith("Picked. Good until", UiTest.Named<TextBlock>(view, "TellerCertificateState").Text);
            Assert.True(UiTest.Named<Button>(view, "TellerLink").IsEnabled);
            Assert.Equal("Set up. Link a bank with step 4.", UiTest.Named<TextBlock>(view, "BankSyncState").Text);
        }
        finally
        {
            File.Delete(zip);
        }
    });

    [Fact]
    public void Sync_now_has_the_keyboard_again_once_the_bank_answers() => Ui.Run(ui =>
    {
        var teller = new QuietTeller();
        var view = OpenAndLink(ui, teller);
        var now = UiTest.Named<Button>(view, "TellerSyncNow");
        ui.Focus(now);
        var answers = new TaskCompletionSource();
        teller.Answers = answers.Task;

        now.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, now));
        ui.Pump();
        Assert.False(now.IsEnabled);
        answers.SetResult();
        Until(ui, () => now.IsEnabled);
        ui.Pump();

        Assert.Same(now, System.Windows.Input.Keyboard.FocusedElement);
    });

    /// <summary>Settings with the made-up bank linked, through the page and the browser's side of it.</summary>
    private static SettingsView OpenAndLink(UiTest ui, QuietTeller teller)
    {
        var sync = new TellerSync(ui.Database, new MemoryTokens(), () => teller);
        sync.SaveApplicationId("app_madeup42");
        var zip = TellerZip();
        try
        {
            using var file = File.OpenRead(zip);
            sync.UseZip(file);
        }
        finally
        {
            File.Delete(zip);
        }

        var view = Open(ui, sync);
        var opened = new List<Uri>();
        view.OpenInBrowser = opened.Add;

        UiTest.Call(view, "OnTellerLinkClicked", view, new RoutedEventArgs());
        ui.Pump();
        var page = Assert.Single(opened);
        Assert.Equal("127.0.0.1", page.Host);
        Assert.StartsWith("/connect/", page.AbsolutePath);

        using (var http = new HttpClient())
        {
            var done = new Uri(page, page.AbsolutePath.Replace("/connect/", "/done/"));
            var answer = Task.Run(() => http.PostAsync(done, new StringContent(Enrollment, Encoding.UTF8, "application/json"))).GetAwaiter().GetResult();
            Assert.Equal(HttpStatusCode.OK, answer.StatusCode);
        }

        var note = UiTest.Named<TextBlock>(view, "TellerNote");
        Until(ui, () => note.Text.StartsWith("Linked Fabrikam Savings Bank.", StringComparison.Ordinal));
        return view;
    }

    [Fact]
    public void Linking_opens_the_browser_on_this_pc_and_lists_the_bank_with_link_again_and_remove() => Ui.Run(ui =>
    {
        var teller = new QuietTeller();
        var view = OpenAndLink(ui, teller);
        var note = UiTest.Named<TextBlock>(view, "TellerNote");
        var rows = UiTest.Named<ItemsControl>(view, "TellerLinks");
        Assert.Single(rows.ItemsSource.Cast<object>());
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "NoTellerLinks").Visibility);
        Assert.Contains("1 of the 100", UiTest.Named<TextBlock>(view, "TellerLogins").Text);
        var buttons = UiTest.Descendants<Button>(rows).Select(button => button.Content as string).ToList();
        Assert.Contains("Link again", buttons);
        Assert.Contains("Remove", buttons);
        Assert.Contains("Everyday Checking ending 2468", UiTest.Descendants<TextBlock>(rows).Select(text => text.Text).First(text => text.StartsWith("Everyday", StringComparison.Ordinal)));
        Assert.Equal(40250, ui.Database.GetBudgetAccounts().Single(account => account.Name == "Fabrikam Savings Bank Everyday Checking").BalanceCents);

        var remove = UiTest.Descendants<Button>(rows).First(button => (button.Content as string) == "Remove");
        remove.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, remove));
        Until(ui, () => note.Text.StartsWith("Removed Fabrikam Savings Bank.", StringComparison.Ordinal));
        Assert.Equal(1, teller.Deletes);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "NoTellerLinks").Visibility);
    });

    [Fact]
    public void Every_line_in_the_budget_section_is_plain_with_no_long_dashes() => Ui.Run(ui =>
    {
        var view = Open(ui, new TellerSync(ui.Database, new MemoryTokens(), () => new QuietTeller()));
        var section = UiTest.Named<StackPanel>(view, "BudgetSection");

        foreach (var text in UiTest.Descendants<TextBlock>(section).Select(block => block.Text))
        {
            Assert.DoesNotContain((char)0x2014, text);
            Assert.DoesNotContain((char)0x2013, text);
        }
    });
}
