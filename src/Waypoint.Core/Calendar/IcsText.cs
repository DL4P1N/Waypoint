using System.Text;

namespace Waypoint.Core.Calendar;

/// <summary>One content line, such as <c>DTSTART;TZID=America/Chicago:20261214T090000</c>, split into its parts.</summary>
/// <param name="Name">The property name, in capitals.</param>
/// <param name="Parameters">Parameter names in capitals. Values are trimmed, with their quotes taken off.</param>
/// <param name="Value">Everything after the first colon that isn't inside quotes, as written.</param>
internal sealed record IcsProperty(string Name, IReadOnlyDictionary<string, string> Parameters, string Value)
{
    public string? Parameter(string name) => Parameters.TryGetValue(name, out var value) ? value : null;
}

/// <summary>One VEVENT's own lines, or those of one part of a VTIMEZONE. Lines inside its VALARM blocks are left out, so an alarm's DESCRIPTION can't replace the event's.</summary>
internal sealed class IcsComponent
{
    public List<IcsProperty> Properties { get; } = [];

    public IcsProperty? First(string name)
    {
        foreach (var property in Properties)
        {
            if (property.Name == name)
            {
                return property;
            }
        }

        return null;
    }

    public IEnumerable<IcsProperty> All(string name) => Properties.Where(property => property.Name == name);

    public string? Value(string name) => First(name)?.Value;

    /// <summary>STATUS:CANCELLED, in any case.</summary>
    public bool Cancelled => string.Equals(Value("STATUS")?.Trim(), "CANCELLED", StringComparison.OrdinalIgnoreCase);
}

/// <summary>
/// The calendar's own lines, its events and its VTIMEZONE blocks, which are used only for a zone whose name isn't
/// known. Lines are read the same way the phone's reader reads them, so both see the same events in the same file.
/// </summary>
internal sealed record IcsDocument(
    IReadOnlyDictionary<string, IcsProperty> CalendarProperties,
    IReadOnlyList<IcsComponent> Events,
    IReadOnlyList<IcsZoneRules> Zones)
{
    /// <summary>Reads the lines of an iCalendar document, or throws when it isn't one, such as a sign-in page, or stops partway.</summary>
    public static IcsDocument Read(string text, CancellationToken stop = default)
    {
        if (!text.Contains("BEGIN:VCALENDAR", StringComparison.OrdinalIgnoreCase))
        {
            throw new FormatException("The calendar feed didn't return a calendar.");
        }

        if (!IsWhole(text))
        {
            throw new FormatException("The calendar feed stopped partway.");
        }

        var calendarProperties = new Dictionary<string, IcsProperty>(StringComparer.Ordinal);
        var events = new List<IcsComponent>();
        var open = new List<string>();
        IcsComponent? current = null;
        var zones = new List<IcsZoneRules>();

        foreach (var line in Unfold(text, stop))
        {
            if (Parse(line) is not { } property)
            {
                continue;
            }

            switch (property.Name)
            {
                case "BEGIN":
                {
                    var name = property.Value.Trim().ToUpperInvariant();
                    open.Add(name);
                    if (open.Count > IcsLimits.Depth)
                    {
                        throw new CalendarTooBigException();
                    }

                    if (name == "VEVENT")
                    {
                        current = new IcsComponent();
                    }
                    else if (name == "VTIMEZONE")
                    {
                        zones.Add(new IcsZoneRules());
                    }
                    else if (name is "STANDARD" or "DAYLIGHT" && open.Contains("VTIMEZONE"))
                    {
                        zones[^1].Parts.Add(new IcsComponent());
                    }

                    break;
                }

                case "END":
                {
                    var name = property.Value.Trim().ToUpperInvariant();
                    // END:VEVENT ends the event even when a block inside it, such as a VALARM, was never closed.
                    if (name == "VEVENT" && open.Contains("VEVENT"))
                    {
                        if (current is not null)
                        {
                            events.Add(current);
                            if (events.Count > IcsLimits.Events)
                            {
                                throw new CalendarTooBigException();
                            }
                        }

                        current = null;
                    }

                    // A missing END further in would otherwise swallow the rest of the file, so this closes up to the match.
                    var at = open.LastIndexOf(name);
                    if (at >= 0)
                    {
                        open.RemoveRange(at, open.Count - at);
                    }

                    break;
                }

                default:
                    if (open.Count > 0 && open[^1] == "VEVENT")
                    {
                        current?.Properties.Add(property);
                    }
                    else if (open.Count > 0 && open[^1] == "VCALENDAR")
                    {
                        calendarProperties.TryAdd(property.Name, property);
                    }
                    else if (open.Count > 0 && open[^1] == "VTIMEZONE" && property.Name == "TZID")
                    {
                        zones[^1].Name = property.Value.Trim().Trim('"');
                    }
                    else if (open.Count > 1 && open[^1] is "STANDARD" or "DAYLIGHT" && open[^2] == "VTIMEZONE")
                    {
                        zones[^1].Parts[^1].Properties.Add(property);
                    }

                    break;
            }
        }

        return new IcsDocument(calendarProperties, events, zones);
    }

    /// <summary>
    /// True when the last calendar in the text has its END:VCALENDAR line. A download cut off partway has none, and the
    /// events it's missing would otherwise look deleted.
    /// </summary>
    internal static bool IsWhole(string text) => LastLine(text, "END:VCALENDAR") > LastLine(text, "BEGIN:VCALENDAR");

    /// <summary>Where the last line starting with these words begins, or -1. The same words inside a line don't count.</summary>
    private static int LastLine(string text, string words)
    {
        var at = text.Length;
        while (at > 0 && (at = text.LastIndexOf(words, at - 1, StringComparison.OrdinalIgnoreCase)) >= 0)
        {
            if (at == 0 || text[at - 1] is '\r' or '\n' or '\uFEFF')
            {
                return at;
            }
        }

        return -1;
    }

    /// <summary>
    /// Joins folded lines: a line that starts with a space or tab carries on the one before. Lines end in CRLF, LF or
    /// CR. Empty lines are dropped. Each line is put together once, however many folds it has.
    /// </summary>
    internal static List<string> Unfold(string text, CancellationToken stop = default)
    {
        var lines = new List<string>();
        var joined = new StringBuilder();
        var start = text.Length > 0 && text[0] == '﻿' ? 1 : 0;
        var lineStart = start;
        for (var i = start; i <= text.Length; i++)
        {
            if (i < text.Length && text[i] != '\r' && text[i] != '\n')
            {
                continue;
            }

            if (i > lineStart)
            {
                var folded = joined.Length > 0 && text[lineStart] is ' ' or '\t';
                if (!folded)
                {
                    Finish();
                }

                var from = folded ? lineStart + 1 : lineStart;
                if (joined.Length + i - from > IcsLimits.LineLength)
                {
                    throw new CalendarTooBigException();
                }

                joined.Append(text, from, i - from);
            }

            if (i < text.Length - 1 && text[i] == '\r' && text[i + 1] == '\n')
            {
                i++;
            }

            lineStart = i + 1;
        }

        Finish();
        return lines;

        void Finish()
        {
            stop.ThrowIfCancellationRequested();
            if (joined.Length == 0)
            {
                return;
            }

            if (lines.Count >= IcsLimits.Lines)
            {
                throw new CalendarTooBigException();
            }

            lines.Add(joined.ToString());
            joined.Clear();
        }
    }

    private static readonly Dictionary<string, string> NoParameters = new(StringComparer.Ordinal);

    /// <summary>
    /// Splits a line into name, parameters and value at the first colon outside quotes, past the one in an unquoted
    /// <c>TZID=tzone://Microsoft/Utc</c>. A parameter without a name or an equals sign is skipped.
    /// </summary>
    internal static IcsProperty? Parse(string line)
    {
        var quoted = false;
        var colon = -1;
        for (var i = 0; i < line.Length; i++)
        {
            if (line[i] == '"')
            {
                quoted = !quoted;
            }
            else if (line[i] == ':' && !quoted && !line.AsSpan(0, i).EndsWith("=tzone", StringComparison.OrdinalIgnoreCase))
            {
                colon = i;
                break;
            }
        }

        if (colon <= 0)
        {
            return null;
        }

        var head = SplitOutsideQuotes(line[..colon]);
        Dictionary<string, string>? parameters = null;
        foreach (var parameter in head.Skip(1))
        {
            var equals = parameter.IndexOf('=');
            if (equals <= 0)
            {
                continue;
            }

            parameters ??= new Dictionary<string, string>(StringComparer.Ordinal);
            parameters[parameter[..equals].Trim().ToUpperInvariant()] = parameter[(equals + 1)..].Trim().Trim('"');
        }

        return new IcsProperty(head[0].Trim().ToUpperInvariant(), parameters ?? NoParameters, line[(colon + 1)..]);
    }

    private static List<string> SplitOutsideQuotes(string text)
    {
        var parts = new List<string>();
        var part = new StringBuilder();
        var quoted = false;
        foreach (var character in text)
        {
            if (character == '"')
            {
                quoted = !quoted;
                part.Append(character);
            }
            else if (character == ';' && !quoted)
            {
                parts.Add(part.ToString());
                part.Clear();
            }
            else
            {
                part.Append(character);
            }
        }

        parts.Add(part.ToString());
        return parts;
    }

    /// <summary>
    /// Undoes text escapes. An escaped newline becomes <paramref name="newline"/>: a space in SUMMARY and LOCATION, a
    /// line break in DESCRIPTION. A backslash before anything else is kept as written.
    /// </summary>
    internal static string Unescape(string value, string newline)
    {
        if (!value.Contains('\\'))
        {
            return value;
        }

        var builder = new StringBuilder(value.Length);
        for (var i = 0; i < value.Length; i++)
        {
            var character = value[i];
            if (character != '\\' || i + 1 >= value.Length)
            {
                builder.Append(character);
                continue;
            }

            var next = value[++i];
            switch (next)
            {
                case 'n' or 'N':
                    builder.Append(newline);
                    break;
                case '\\' or ',' or ';' or ':':
                    builder.Append(next);
                    break;
                default:
                    builder.Append(character).Append(next);
                    break;
            }
        }

        return builder.ToString();
    }
}
