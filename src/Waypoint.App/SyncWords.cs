using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;

namespace Waypoint.App;

/// <summary>What the PC says about sync with a phone (docs/design/sync-design.md 6.4), in one place so tests check the words.</summary>
internal static class SyncWords
{
    public const string Off = "Sync is off. Waypoint keeps everything on this PC.";
    public const string NoPhone = "Sync is on, but no phone is paired now. Pair a phone to sync with it.";
    public const string Trial = "This is a trial copy, so it doesn't listen for your phone. Pairing works in the installed Waypoint.";
    public const string GettingReady = "Getting ready to sync...";
    public const string StartedOverOnOpen = "This PC couldn't read its sync key, so sync started over. Pair your phone again.";

    public const string PairSteps = "On your phone, open Waypoint, go to Settings, then Sync with your PC, and scan this code.";
    public const string PairOnce = "This code works once, for the next 10 minutes.";
    public const string TypedSteps = "Or type this code on your phone, in Settings, then Sync with your PC:";
    public const string PairFirewall = "Windows may ask whether Waypoint can use your network. Choose Allow access, with Private networks ticked, so your phone can reach this PC at home.";
    public const string PairTrial = "This is a trial copy, so it doesn't listen for your phone. This code is only here to look at.";
    public const string RanOut = "This code has run out. Show a new one to pair.";

    public const string FirewallBlocked = "Windows Firewall is blocking Waypoint. Open Windows Security, then Firewall & network protection, then Allow an app through firewall, and tick Private for Waypoint.";
    public const string FirewallAdmin = "Changing it needs an administrator's password on this PC.";
    public const string PublicNetwork = "Windows treats this Wi-Fi as a public network, so it blocks your phone. If this is your home Wi-Fi, set it to Private in Settings, then Network & internet.";

    public const string DiscordQuestion = "Your phone will ring for reminders now. Keep sending them to Discord too?";
    public const string KeepDiscord = "Keep Discord";
    public const string PhoneOnly = "Phone only";
    public const string AlsoDiscord = "Also send reminders to Discord";

    public const string StartOverQuestion = "Start over?";
    public const string StartOverDetail = "Every paired phone stops syncing until you pair it again. Nothing is deleted.";

    /// <summary>"Paired with Pixel. ..." for one phone, or both names for more.</summary>
    public static string Paired(IReadOnlyList<string> names) => names.Count switch
    {
        0 => NoPhone,
        1 => $"Paired with {names[0]}. Your phone and this PC now keep the same To do list, reminders and History.",
        _ => $"Paired with {string.Join(", ", names.Take(names.Count - 1))} and {names[^1]}. Your phones and this PC now keep the same To do list, reminders and History.",
    };

    public static string RemoveQuestion(string name) => $"Remove {name}?";

    public const string RemoveDetail = "It stops syncing with this PC right away. What's already on the phone stays there. If the phone is lost, this is the way to cut it off.";

    /// <summary>A phone's row: "Pixel · Synced at 3:15 PM".</summary>
    public static string Row(string name, DateTimeOffset? syncedAt, DateTime now)
    {
        if (syncedAt is not { } at)
        {
            return $"{name} · Not synced yet";
        }

        var local = at.ToLocalTime().DateTime;
        var time = local.ToString("h:mm tt", CultureInfo.InvariantCulture);
        return local.Date == now.Date ? $"{name} · Synced at {time}"
            : local.Date == now.Date.AddDays(-1) ? $"{name} · Synced yesterday at {time}"
            : $"{name} · Synced {local.ToString("MMM d", CultureInfo.InvariantCulture)} at {time}";
    }

    /// <summary>The note under a phone's row, from how its last session went, or null when there's nothing to say.</summary>
    public static string? Note(string name, PhoneSeen seen) => seen.Refused switch
    {
        "clocks" => $"This PC's clock and {name}'s are more than a day apart, so they won't sync until the clocks are right.",
        "update" => $"Update Waypoint on this PC or on {name} so they can sync again.",
        "removed" => $"{name} was removed, so it doesn't sync with this PC.",
        not null => null,
        null when seen.CutOff => CutOff(name),
        null when seen.ClockFixed => ClockFixed(name),
        null when seen.ClockApartMinutes is { } minutes => $"This PC's clock and {name}'s are {Minutes(minutes)} apart. Sync still works, but which change is newest may come out wrong until they agree. Turn on Set time automatically on both.",
        _ => null,
    };

    /// <summary>The latest sync stopped partway, such as when the phone left the Wi-Fi. The row's time is the last one that finished.</summary>
    public static string CutOff(string name) => $"The latest sync with {name} didn't finish. Nothing is lost: it starts again next time.";

    /// <summary>After this PC's clock, more than a day ahead, was put right (docs/design/sync-design.md 2.8), said once.</summary>
    public static string ClockFixed(string name) =>
        $"This PC's clock was more than a day ahead. Changes made while it was wrong now count as made just now, so {name} takes them.";

    /// <summary>"9:41 left." for the pairing code.</summary>
    public static string Left(TimeSpan left) =>
        left <= TimeSpan.Zero ? RanOut : $"{(int)left.TotalMinutes}:{left.Seconds:00} left.";

    private static string Minutes(long minutes) => minutes == 1 ? "1 minute" : $"{minutes} minutes";
}
