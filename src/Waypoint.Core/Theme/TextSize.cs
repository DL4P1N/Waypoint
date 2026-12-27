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

    /// <summary>"Small, Normal, Large, and Extra large".</summary>
    public static string Labels => $"{string.Join(", ", All.Take(All.Count - 1).Select(size => size.Label))}, and {All[^1].Label}";

    /// <summary>
    /// The size words ask for: one by name ("large", "extra large text", "the biggest"), or the next one up or down
    /// from <paramref name="current"/> ("bigger", "a bit smaller"), which is <paramref name="current"/> itself at either
    /// end. Null when the words name no size.
    /// </summary>
    public static TextSize? Asked(string? words, TextSize current)
    {
        if (Step(words) is var step && step != 0)
        {
            var index = All.ToList().IndexOf(current) + step;
            return All[Math.Clamp(index, 0, All.Count - 1)];
        }

        var said = Plain(words);
        return said switch
        {
            "extra large" or "extralarge" or "extra big" or "xl" or "x large" or "very large" or "very big" or "largest" or "biggest" or "huge" or "max" or "maximum" => ExtraLarge,
            "large" or "big" => Large,
            "normal" or "default" or "medium" or "regular" or "standard" => Normal,
            "small" or "smallest" or "tiny" or "little" => Small,
            _ => null,
        };
    }

    /// <summary>1 for "bigger", -1 for "smaller", and 0 for anything else.</summary>
    public static int Step(string? words) => Plain(words) switch
    {
        "bigger" or "larger" or "up" or "increase" or "more" or "too small" => 1,
        "smaller" or "down" or "decrease" or "less" or "too big" or "too large" => -1,
        _ => 0,
    };

    /// <summary>The words in lower case, without the ones that only say it's about text: "the text size", "a bit", "font".</summary>
    private static string Plain(string? words) =>
        string.Join(' ', (words ?? "").ToLowerInvariant().Split([' ', '_', '-', ',', '.', '!'], StringSplitOptions.RemoveEmptyEntries)
            .Where(word => word is not ("the" or "a" or "text" or "size" or "font" or "letters" or "bit" or "little" or "much" or "one" or "step" or "notch" or "make" or "it" or "to" or "please")));
}
