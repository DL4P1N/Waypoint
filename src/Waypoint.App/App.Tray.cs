using System;
using System.Drawing;
using System.IO;
using System.Media;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using Waypoint.Core.Background;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;
using Forms = System.Windows.Forms;

namespace Waypoint.App;

/// <summary>The tray icon and its menu, and the recording item on it.</summary>
public partial class App
{
    /// <summary>Whether the balloon showing now is about something on To do, so clicking it opens there.</summary>
    private bool _balloonAboutToDo;

    /// <summary>
    /// The tray's way into the window: Home, the page that opens first, unless what was clicked is about something on
    /// To do, such as a dose's or a wait's balloon. If the window is already up, it stays on the page in use.
    /// </summary>
    internal static void OpenFromTray(ItemsWindow window, bool aboutToDo)
    {
        if (aboutToDo)
        {
            window.ShowList();
        }
        else
        {
            window.ShowHome();
        }
    }

    private void ShowRecordingState()
    {
        if (_recordItem is not null)
        {
            _recordItem.Text = _recorder?.IsRecording == true ? "Stop recording" : "Start recording";
        }

        RefreshStatus();
    }

    private void OnRecordItemClicked()
    {
        if (_recorder?.IsRecording == true)
        {
            _recorder.Stop();
        }
        else
        {
            _recorder?.AskToStart();
        }
    }

    /// <summary>The tray's tip when there's nothing else to say. A trial run's tip says so, from <see cref="TrialRun.TrayTip"/>.</summary>
    private const string TrayIdle = "Waypoint";

    private static string GetDataDirectory()
    {
        var directory = ChosenDataDirectory
            ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Waypoint");
        Directory.CreateDirectory(directory);
        return directory;
    }

    private Forms.ToolStripMenuItem? _askItem;

    /// <summary>The keys that open Ask Waypoint from anywhere, shown beside it on the tray menu once they work.</summary>
    public const string AskKeys = "Ctrl+Alt+Space";

    /// <summary>
    /// Ctrl+Alt+Space opens Ask Waypoint. When another app already has those keys, that's said once in Ask, and Ask
    /// Waypoint still opens from the tray menu.
    /// </summary>
    private void RegisterAskKey()
    {
        try
        {
            _askKey = new GlobalHotkey(
                () =>
                {
                    if (!_restoring)
                    {
                        _captureWindow.ShowForCapture();
                    }
                },
                GlobalHotkey.VkSpace);
            if (_askKey.Register())
            {
                if (_askItem is not null)
                {
                    _askItem.ShortcutKeyDisplayString = AskKeys;
                }

                return;
            }
        }
        catch (Exception exception)
        {
            LogError(exception);
        }

        _askKey?.Dispose();
        _askKey = null;
        _itemsWindow.ShowNotice(AskKeysTaken);
    }

    /// <summary>Said once when Ctrl+Alt+Space can't be had.</summary>
    public const string AskKeysTaken = "Another app already uses " + AskKeys + ", so Ask Waypoint opens from the tray menu instead.";

    /// <summary>The tray menu is Windows Forms, so it follows the text size with a font of its own.</summary>
    private static void SizeTrayMenu(Forms.ContextMenuStrip menu)
    {
        var usual = Forms.SystemInformation.MenuFont;
        menu.Font = TextScaling.Scale == 1 ? null! : new Font(usual.FontFamily, (float)(usual.SizeInPoints * TextScaling.Scale), usual.Style);
    }

    private Forms.NotifyIcon CreateTray()
    {
        var startWithWindows = new Forms.ToolStripMenuItem("Start with Windows") { Checked = StartupSetting.IsEnabled, CheckOnClick = true };
        startWithWindows.Click += (_, _) => StartupSetting.Set(startWithWindows.Checked);

        var menu = new Forms.ContextMenuStrip();
        PaintTrayMenu(menu, _palette ?? Themes.Default);
        SizeTrayMenu(menu);
        TextScaling.Changed += () => SizeTrayMenu(menu);
        menu.HandleCreated += (_, _) => WindowStyling.Apply(menu.Handle);
        _askItem = new Forms.ToolStripMenuItem("Ask Waypoint...", null, (_, _) => _captureWindow.ShowForCapture());
        menu.Items.Add(_askItem);
        menu.Items.Add("Open Waypoint", null, (_, _) => OpenFromTray(_itemsWindow, aboutToDo: false));
        menu.Items.Add(NextStepQuestion, null, (_, _) => Submit(NextStepQuestion, words => _itemsWindow.GiveBack(words)));
        // The same form as To do's Save my spot, so it works without sorting. Opened once the menu has closed, like Pair.
        menu.Items.Add("Save my spot...", null, (_, _) => Dispatcher.BeginInvoke(_itemsWindow.OpenSaveSpot));

        // Lines group the menu: what's used every day, recording, connecting money and email, backups, and
        // starting with Windows, then Exit on its own.
        menu.Items.Add(new Forms.ToolStripSeparator());

        _recordItem = new Forms.ToolStripMenuItem(_recorder?.IsRecording == true ? "Stop recording" : "Start recording");
        _recordItem.Click += (_, _) => OnRecordItemClicked();
        menu.Items.Add(_recordItem);
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("Import card or bank CSV...", null, (_, _) => ImportCsv());
        menu.Items.Add("Connect email", null, (_, _) => _ = ConnectEmailAsync());
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("Back up now", null, (_, _) => BackUpNow());
        menu.Items.Add("Restore a backup...", null, (_, _) => RestoreBackup());
        menu.Items.Add("Export notes...", null, (_, _) => ExportNotes());

        // The sign-in entry belongs to the installed copy. From a copy on its own data folder, unchecking it would
        // remove the real one, and checking it would point it at this copy, which starts without its data folder.
        if (ChosenDataDirectory is null)
        {
            menu.Items.Add(new Forms.ToolStripSeparator());
            menu.Items.Add(startWithWindows);
        }

        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => RequestExit());

        using var iconStream = typeof(App).Assembly.GetManifestResourceStream("waypoint.ico")!;
        var icon = new Icon(iconStream, Forms.SystemInformation.SmallIconSize);

        var tray = new Forms.NotifyIcon { Icon = icon, Text = Trial.TrayTip(TrayIdle, MaxTrayTextLength), Visible = true, ContextMenuStrip = menu };
        // Nothing opens during a restore. Waypoint starts again once it's done.
        tray.BalloonTipClicked += (_, _) =>
        {
            if (!_restoring)
            {
                OpenFromTray(_itemsWindow, _balloonAboutToDo);
            }
        };
        tray.MouseClick += (_, args) =>
        {
            if (args.Button == Forms.MouseButtons.Left && !_restoring)
            {
                OpenFromTray(_itemsWindow, aboutToDo: false);
            }
        };
        return tray;
    }
}
