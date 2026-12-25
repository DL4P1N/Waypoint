namespace Waypoint.Core.Theme;

/// <summary>How big text is on this PC. Name is what's saved, and Scale is how many times its normal size it's shown.</summary>
public sealed record TextSize(string Name, string Label, double Scale)
{
    /// <summary>What a screen reader says for the choice, rather than the record's fields.</summary>
    public override string ToString() => Label;
}

/// <summary>The sizes under Settings, Look, the same four as the phones'. Each device keeps its own pick.</summary>
public static class TextSizes
{
    public static readonly TextSize Small = new("small", "Small", 0.9);
    public static readonly TextSize Normal = new("normal", "Normal", 1);
    public static readonly TextSize Large = new("large", "Large", 1.15);
    public static readonly TextSize ExtraLarge = new("extra_large", "Extra large", 1.3);

    public static IReadOnlyList<TextSize> All { get; } = [Small, Normal, Large, ExtraLarge];

    /// <summary>The size saved under this name, or Normal for none or one this version doesn't know.</summary>
    public static TextSize Find(string? name) => All.FirstOrDefault(size => size.Name == name) ?? Normal;
}
