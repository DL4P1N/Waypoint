using System;
using System.Windows;
using System.Windows.Media;
using System.Windows.Threading;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// Settings, Sync, Pair a phone (docs/design/sync-design.md 2.3, 6.1, 6.4): a QR code for the phone to scan, or the same as a
/// typed code, live once for 10 minutes. The listener runs while it's open. If no phone has paired two minutes in,
/// Windows Firewall and the network are checked, and what's in the way is said. Closing it cancels the codes.
/// </summary>
public partial class PairPhoneWindow : Window
{
    /// <summary>How long without a phone before the firewall and network are looked at.</summary>
    public static readonly TimeSpan HelpAfter = TimeSpan.FromMinutes(2);

    /// <summary>
    /// How long after a phone used the code without logging in the window offers a new one. A phone's first login
    /// follows its pairing at once, so by then the pairing was cut off, and the code only works for that same phone.
    /// </summary>
    public static readonly TimeSpan NewCodeAfterUse = TimeSpan.FromSeconds(10);

    private readonly PcSync _sync;
    private readonly IFirewallCheck _firewall;
    private readonly Func<DateTimeOffset> _now;
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromSeconds(1) };
    private DateTimeOffset _shownAt;
    private DateTimeOffset _expires;
    private bool _checked;
    private DateTimeOffset? _usedAt;
    private FirewallFinding _finding;

    internal PairPhoneWindow(Window? owner, PcSync sync, IFirewallCheck firewall, Func<DateTimeOffset>? now = null)
    {
        InitializeComponent();
        WindowStyling.Apply(this);
        if (owner is { IsVisible: true })
        {
            Owner = owner;
        }
        else
        {
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            ShowInTaskbar = true;
        }

        _sync = sync;
        _firewall = firewall;
        _now = now ?? (() => DateTimeOffset.UtcNow);
        Steps.Text = SyncWords.PairSteps;
        Once.Text = SyncWords.PairOnce;
        TypedSteps.Text = SyncWords.TypedSteps;
        Network.Text = sync.Listens ? SyncWords.PairFirewall : SyncWords.PairTrial;
        sync.Paired += OnPaired;
        _timer.Tick += (_, _) => Tick();
        Closed += OnClosed;
        ShowNewCode();
        _timer.Start();
    }

    /// <summary>Opens a page or settings app for the help shown. Tests replace it, so nothing opens.</summary>
    internal Action<string> OpenTarget { get; set; } = target =>
        System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(target) { UseShellExecute = true });

    /// <summary>The phone that paired while it was open, if one did.</summary>
    internal SyncMember? PairedPhone { get; private set; }

    /// <summary>The countdown and the two-minute check. Runs every second; tests call it with a later clock.</summary>
    internal void Tick()
    {
        var now = _now();
        if (PairedPhone is not null)
        {
            return;
        }

        var left = _expires - now;
        Countdown.Text = SyncWords.Left(left);
        if (left <= TimeSpan.Zero)
        {
            QrFrame.Visibility = Visibility.Collapsed;
            Typed.Visibility = Visibility.Collapsed;
            TypedSteps.Visibility = Visibility.Collapsed;
            ShowText.Visibility = Visibility.Collapsed;
            Once.Visibility = Visibility.Collapsed;
            NewCode.Visibility = Visibility.Visible;
        }

        if (_sync.CodeUsed)
        {
            _usedAt ??= now;
            if (now - _usedAt >= NewCodeAfterUse)
            {
                NewCode.Visibility = Visibility.Visible;
            }
        }

        if (!_checked && _sync.Listens && now - _shownAt >= HelpAfter)
        {
            _checked = true;
            ShowHelp(_firewall.Check());
        }
    }

    private void ShowHelp(FirewallFinding finding)
    {
        _finding = finding;
        switch (finding)
        {
            case FirewallFinding.Blocked:
                Help.Text = $"{SyncWords.FirewallBlocked} {SyncWords.FirewallAdmin}";
                OpenHelp.Content = "Open Windows Security";
                break;
            case FirewallFinding.PublicNetwork:
                Help.Text = SyncWords.PublicNetwork;
                OpenHelp.Content = "Open network settings";
                break;
            default:
                Help.Visibility = Visibility.Collapsed;
                OpenHelp.Visibility = Visibility.Collapsed;
                return;
        }

        Help.Visibility = Visibility.Visible;
        OpenHelp.Visibility = Visibility.Visible;
    }

    private void ShowNewCode()
    {
        var text = _sync.BeginPairing();
        _usedAt = null;
        _shownAt = _now();
        _expires = _shownAt + SyncPairing.Lifetime;
        Qr.Source = QrImage.Draw(text, (Brush)FindResource("PrimaryText"), (Brush)FindResource("WindowBackground"));
        QrFrame.Visibility = Visibility.Visible;
        ShowText.Visibility = Visibility.Visible;
        Once.Visibility = Visibility.Visible;
        NewCode.Visibility = Visibility.Collapsed;
        Typed.Visibility = Visibility.Collapsed;
        TypedSteps.Visibility = Visibility.Collapsed;
        Tick();
    }

    private void OnShowTextClicked(object sender, RoutedEventArgs e)
    {
        Typed.Text = _sync.NewTypedCode();
        _expires = _now() + SyncPairing.Lifetime;
        TypedSteps.Visibility = Visibility.Visible;
        Typed.Visibility = Visibility.Visible;
        ShowText.Visibility = Visibility.Collapsed;
        Tick();
    }

    private void OnNewCodeClicked(object sender, RoutedEventArgs e) => ShowNewCode();

    private void OnOpenHelpClicked(object sender, RoutedEventArgs e) =>
        OpenTarget(_finding == FirewallFinding.PublicNetwork ? "ms-settings:network" : "windowsdefender://network");

    private void OnPaired(SyncMember phone)
    {
        PairedPhone = phone;
        _timer.Stop();
        CodePanel.Visibility = Visibility.Collapsed;
        Done.Text = SyncWords.Paired([phone.Name]);
        Done.Visibility = Visibility.Visible;
        NewCode.Visibility = Visibility.Collapsed;
        CloseButton.Content = "Done";
    }

    private void OnCloseClicked(object sender, RoutedEventArgs e) => Close();

    private void OnClosed(object? sender, EventArgs e)
    {
        _timer.Stop();
        _sync.Paired -= OnPaired;
        _ = _sync.EndPairingAsync();
    }
}
