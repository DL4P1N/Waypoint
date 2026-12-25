using System;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;

namespace Waypoint.App;

/// <summary>
/// A button that can't be pressed again while its work runs. Windows takes the keyboard off a button that's switched
/// off, so a button that had it is given it back once it's on again, unless it went somewhere else meanwhile.
/// </summary>
internal sealed class BusyButton : IDisposable
{
    private readonly UIElement _button;
    private readonly bool _hadKeyboard;

    public BusyButton(UIElement button)
    {
        _button = button;
        _hadKeyboard = button.IsKeyboardFocusWithin;
        button.IsEnabled = false;
    }

    public void Dispose()
    {
        _button.IsEnabled = true;
        if (_hadKeyboard && IsNowhere())
        {
            _button.Focus();
        }
    }

    /// <summary>With the keyboard on nothing, or left on something the button is in, such as its window.</summary>
    private bool IsNowhere() =>
        (Keyboard.FocusedElement ?? FocusManager.GetFocusedElement(FocusManager.GetFocusScope(_button))) is not Visual on || on.IsAncestorOf(_button);
}
