using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;
using Forms = System.Windows.Forms;

namespace Waypoint.App;

/// <summary>
/// Settings, Budget: bank sync with Teller, set up in four plain steps, then each linked bank with Link again and
/// Remove. The secrets never pass through here except on their way into <see cref="TellerSync"/>, which keeps them
/// encrypted. Linking opens Teller Connect in the default browser, served from this PC only (see
/// <see cref="TellerConnectServer"/>).
/// </summary>
public partial class SettingsView
{
    public const string TellerSite = "https://teller.io/";

    /// <summary>Said when bank sync wasn't set up for the page, so there's nothing to show or change.</summary>
    public const string BankSyncUnavailable =
        "Bank sync isn't available in this copy of Waypoint, but CSV import still works.";

    /// <summary>What the section says before anything is set up, pointing at the steps right under it.</summary>
    public const string NotSetUpHere = "Not set up yet. Follow the four steps below.";

    private TellerSync? _bank;
    private TellerConnectServer? _connect;

    /// <summary>
    /// Whether the next link uses http://localhost rather than http://127.0.0.1. It switches after Connect fails to
    /// load, in case Teller only takes one of the two names.
    /// </summary>
    private bool _connectOnLocalhost;

    /// <summary>Opens a web address in the default browser. Tests replace it, so nothing opens.</summary>
    internal Action<Uri> OpenInBrowser { get; set; } = uri =>
        System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(uri.AbsoluteUri) { UseShellExecute = true });

    /// <summary>Asks for teller.zip and gives its path, or null. Tests replace it.</summary>
    internal Func<string?> PickTellerZip { get; set; } = () =>
    {
        using var dialog = new Forms.OpenFileDialog { Filter = "Teller zip (*.zip)|*.zip", Title = "Pick the teller.zip you downloaded" };
        return FileDialogs.Shared.Show(dialog.ShowDialog, Forms.DialogResult.Cancel) == Forms.DialogResult.OK ? dialog.FileName : null;
    };

    /// <summary>Asks before a bank is removed. Tests replace it.</summary>
    internal Func<string, bool> ConfirmRemove { get; set; } = institution => NoteConfirmWindow.Ask(
        Application.Current?.MainWindow,
        "Remove this bank?",
        $"Remove {institution} from bank sync?",
        "What it already added to the budget stays. Linking it again later uses another of your 100 free bank logins.",
        "Remove",
        "Keep it");

    /// <summary>The page shows bank sync from this, or says it needs local mode when it's null.</summary>
    public void ConnectBankSync(TellerSync? sync)
    {
        _bank = sync;
        if (sync is not null)
        {
            sync.Changed += () => Dispatcher.BeginInvoke(ShowBankSync);
        }

        ShowBankSync();
    }

    /// <summary>The steps, the linked banks, and what's said about them, without touching anything being typed.</summary>
    private void ShowBankSync()
    {
        if (_bank is not { } bank)
        {
            BankSyncState.Text = BankSyncUnavailable;
            BankSyncSteps.Visibility = Visibility.Collapsed;
            TellerLinksLabel.Visibility = Visibility.Collapsed;
            NoTellerLinks.Visibility = Visibility.Collapsed;
            TellerLinks.ItemsSource = null;
            TellerSyncNow.Visibility = Visibility.Collapsed;
            TellerLogins.Visibility = Visibility.Collapsed;
            return;
        }

        var state = bank.State;
        BankSyncState.Text = bank.IsSyncing ? "Syncing..." : bank.Describe() switch
        {
            TellerSync.NotSetUp => NotSetUpHere,
            TellerSync.ReadyToLink => "Set up. Link a bank with step 4.",
            var line => line,
        };
        BankSyncSteps.Visibility = Visibility.Visible;
        if (!TellerAppId.IsKeyboardFocusWithin && TellerAppId.Text.Length == 0)
        {
            TellerAppId.Text = state.ApplicationId ?? "";
        }

        TellerCertificateState.Text = bank.HasCertificate
            ? state.CertificateUntil is { } until ? $"Picked. Good until {until.ToString("MMM d, yyyy", CultureInfo.InvariantCulture)}." : "Picked."
            : "Not picked yet.";
        TellerLink.IsEnabled = state.ApplicationId is not null && bank.HasCertificate;

        var rows = state.Links.Select(link => new TellerLinkRow(link)).ToList();
        TellerLinksLabel.Visibility = Visibility.Visible;
        KeptRows.Fill(
            TellerLinks,
            rows,
            row => string.Join('\u001f', [row.EnrollmentId, row.Institution, row.State, .. row.Accounts.Select(account => $"{account.Id} {account.Kind} {account.Line} {account.BudgetName}")]),
            () => TellerLink);
        NoTellerLinks.Visibility = rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        TellerSyncNow.Visibility = rows.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        TellerSyncNow.IsEnabled = !bank.IsSyncing;
        TellerLogins.Visibility = state.LoginsUsed == 0 ? Visibility.Collapsed : Visibility.Visible;
        TellerLogins.Text = $"Bank logins made from this PC: {state.LoginsUsed} of the {TellerProblems.DevelopmentLoginLimit} a free Teller account gets.";
    }

    private void ShowTeller(string text) => ShowNote(TellerNote, text);

    private void OnTellerSiteOpened(object sender, RoutedEventArgs e) => Open(new Uri(TellerSite));

    private void Open(Uri address)
    {
        try
        {
            OpenInBrowser(address);
        }
        catch (Exception exception) when (exception is System.ComponentModel.Win32Exception or InvalidOperationException)
        {
            ShowTeller($"The browser didn't open. {Waypoint.Core.PlainProblem.Report(exception)} Open {address.GetLeftPart(UriPartial.Authority)} yourself.");
        }
    }

    private void OnTellerAppIdSaved(object sender, RoutedEventArgs e)
    {
        if (_bank is not { } bank)
        {
            ShowTeller(BankSyncUnavailable);
            return;
        }

        ShowTeller(bank.SaveApplicationId(TellerAppId.Text));
        ShowBankSync();
    }

    private void OnTellerZipPicked(object sender, RoutedEventArgs e)
    {
        if (_bank is not { } bank)
        {
            ShowTeller(BankSyncUnavailable);
            return;
        }

        if (PickTellerZip() is not { } path)
        {
            return;
        }

        try
        {
            using var zip = File.OpenRead(path);
            ShowTeller(bank.UseZip(zip));
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            ShowTeller($"That file couldn't be opened. {Waypoint.Core.PlainProblem.Report(exception)}");
        }

        ShowBankSync();
    }

    private async void OnTellerLinkClicked(object sender, RoutedEventArgs e) => await LinkAsync(null);

    private async void OnTellerLinkedAgain(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { DataContext: TellerLinkRow row })
        {
            await LinkAsync(row.EnrollmentId);
        }
    }

    /// <summary>
    /// Opens Teller Connect in the browser and waits for it, without holding the window. Only one is open at a
    /// time, so starting again stops the last one, and its address can't be used anymore.
    /// </summary>
    private async Task LinkAsync(string? enrollmentId)
    {
        if (_bank is not { } bank)
        {
            ShowTeller(BankSyncUnavailable);
            return;
        }

        var start = bank.BeginLink(enrollmentId);
        if (start.Problem is { } problem)
        {
            ShowTeller(problem);
            return;
        }

        if (_connect is { } earlier)
        {
            _connect = null;
            await earlier.DisposeAsync();
        }

        TellerConnectServer server;
        try
        {
            server = TellerConnectServer.Start(start.ApplicationId!, start.EnrollmentId);
        }
        catch (System.Net.Sockets.SocketException exception)
        {
            ShowTeller($"Waypoint couldn't open the page for Teller Connect. {Waypoint.Core.PlainProblem.Report(exception)}");
            return;
        }

        _connect = server;
        ShowTeller("Teller Connect is open in your browser. Finish there, then come back here.");
        Open(_connectOnLocalhost ? server.LocalhostAddress : server.Address);
        var result = await server.Result;
        await server.DisposeAsync();
        if (!ReferenceEquals(_connect, server))
        {
            return;
        }

        _connect = null;
        switch (result.End)
        {
            case TellerConnectEnd.Linked:
                ShowTeller("Linked. Reading it now...");
                ShowTeller(await Task.Run(() => bank.FinishLinkAsync(result.Enrollment!)));
                break;
            case TellerConnectEnd.Closed:
                // Teller doesn't tell the page when the free logins run out, so near the limit it's named as a likely reason.
                ShowTeller(bank.State.LoginsUsed >= TellerProblems.DevelopmentLoginLimit - 5
                    ? "Teller Connect was closed before a bank was linked. If Teller said there are no logins left, your free Teller account has used all 100. Link again still works for banks that are already linked."
                    : "Teller Connect was closed before a bank was linked.");
                break;
            case TellerConnectEnd.Failed:
                _connectOnLocalhost = !_connectOnLocalhost;
                ShowTeller("Teller Connect stopped in the browser before a bank was linked. Check that you're online, then choose the button again. The next try uses a different local address, in case Teller wants that one.");
                break;
            case TellerConnectEnd.TimedOut:
                ShowTeller("Nothing came back from the browser for a while, so linking stopped. Choose the button again when you're ready.");
                break;
        }

        ShowBankSync();
    }

    private async void OnTellerRemoved(object sender, RoutedEventArgs e)
    {
        if (_bank is not { } bank || sender is not FrameworkElement { DataContext: TellerLinkRow row } || !ConfirmRemove(row.Institution))
        {
            return;
        }

        ShowTeller($"Removing {row.Institution}...");
        ShowTeller(await Task.Run(() => bank.RemoveLinkAsync(row.EnrollmentId)));
        ShowBankSync();
    }

    private void OnTellerAccountChange(object sender, RoutedEventArgs e)
    {
        if (_bank is not { } bank || sender is not FrameworkElement { DataContext: TellerAccountRow row } button)
        {
            return;
        }

        var names = bank.BudgetNamesFor(row.Kind).Where(name => !string.Equals(name, row.BudgetName, StringComparison.OrdinalIgnoreCase)).ToList();
        var entries = names.Select(name => new RowMenuEntry(name, () =>
        {
            ShowTeller(bank.SetBudgetName(row.Id, name));
            ShowBankSync();
        })).ToList();
        if (entries.Count == 0)
        {
            ShowTeller("There's no other account of this kind for it to count as.");
            return;
        }

        RowMenu.Open(button, PlacementMode.Bottom, entries, () => { });
    }

    private async void OnTellerSyncNow(object sender, RoutedEventArgs e)
    {
        if (_bank is not { } bank)
        {
            return;
        }

        using (new BusyButton(TellerSyncNow))
        {
            ShowTeller("Syncing...");
            ShowTeller(await Task.Run(() => bank.SyncAsync()));
        }

        ShowBankSync();
        _changed();
    }

    /// <summary>One linked bank as the page lists it.</summary>
    internal sealed class TellerLinkRow(TellerLink link)
    {
        public string EnrollmentId { get; } = link.EnrollmentId;

        /// <summary>Which row it is when the list is filled again.</summary>
        public string Key => EnrollmentId;

        public string Institution { get; } = link.Institution;

        public string State { get; } = link.ProblemText
            ?? (link.SyncedAt is { } at
                ? $"Synced {at.LocalDateTime.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture)}."
                : "Not synced yet.");

        public string AgainLabel => $"Link {Institution} again";

        public string RemoveLabel => $"Remove {Institution}";

        public IReadOnlyList<TellerAccountRow> Accounts { get; } = link.Accounts.Select(account => new TellerAccountRow(account)).ToList();
    }

    /// <summary>One account at a linked bank, and the budget account it counts as.</summary>
    internal sealed class TellerAccountRow(TellerLinkedAccount account)
    {
        public string Id { get; } = account.Id;

        public AccountKind Kind { get; } = account.Kind;

        public string BudgetName { get; } = account.BudgetName;

        public string Line { get; } = string.Equals(account.Label, account.BudgetName, StringComparison.OrdinalIgnoreCase)
            ? account.Label
            : $"{account.Label}, counts as {account.BudgetName}";

        public string ChangeLabel => $"Change what {account.Label} counts as";
    }
}
