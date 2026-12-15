using System.Windows;

namespace Waypoint.App;

/// <summary>
/// A page in the window's side list. Alert puts a small round red dot right after its name, such as on Budget while
/// a payment needs an answer. The dot fades in, and a screen reader hears it in the entry's name.
/// </summary>
public static class SideEntry
{
    public static readonly DependencyProperty AlertProperty = DependencyProperty.RegisterAttached(
        "Alert", typeof(bool), typeof(SideEntry), new PropertyMetadata(false));

    public static bool GetAlert(DependencyObject element) => (bool)element.GetValue(AlertProperty);

    public static void SetAlert(DependencyObject element, bool value) => element.SetValue(AlertProperty, value);
}
