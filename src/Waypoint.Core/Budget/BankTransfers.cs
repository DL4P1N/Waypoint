using System.Globalization;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Budget;

/// <summary>
/// Money bank sync saw leave checking that isn't spending or a card payment, posted, by Teller's transaction id, with
/// positive cents, and money it saw come back from savings, with negative cents. Told is set once its transfer's
/// "Added to your cushion" alert has gone out.
/// </summary>
public sealed record BankTransferRow(string Id, DateOnly On, long Cents, string Description, bool Told = false);

/// <summary>
/// Money bank sync saw waiting to leave checking: not posted yet, and already off the balance the bank gives. Card is
/// the card it pays, when it's a payment to one. Cents is positive.
/// </summary>
public sealed record BankPendingRow(DateOnly On, long Cents, string? Card = null);

/// <summary>
/// What bank sync saw leave checking, kept as one synced preference so the phone's transfer check confirms the same
/// transfers the PC does. Through is the last day bank sync read checking. Pending is what was still waiting to leave
/// at the last sync, which shows a bill or autopay due today as paid (<see cref="DueNow"/>) and nothing else: no
/// transfer is confirmed by it, and no balance moves. Only the PC writes it.
/// </summary>
public sealed record BankTransfers(DateOnly? Through, IReadOnlyList<BankTransferRow> Rows, IReadOnlyList<BankPendingRow>? Pending = null)
{
    public const string PreferenceKey = "bank_transfers";

    /// <summary>
    /// Rows older than this are dropped, since the transfer check never looks back that far, except ones that still
    /// move the cushion or savings (<see cref="With"/>).
    /// </summary>
    public const int KeepDays = TransferCheck.LookBackDays + 14;

    public static readonly BankTransfers None = new(null, []);

    /// <summary>The kept value, or none when it's missing or can't be read.</summary>
    public static BankTransfers Parse(string? json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            return None;
        }

        try
        {
            if (JsonNode.Parse(json) is not JsonObject root)
            {
                return None;
            }

            var through = Date(root["through"]);
            var rows = new List<BankTransferRow>();
            foreach (var node in root["rows"]?.AsArray() ?? [])
            {
                if (node is JsonObject row
                    && row["id"]?.GetValue<string>() is { Length: > 0 } id
                    && Date(row["on"]) is { } on
                    && row["cents"]?.GetValue<long>() is { } cents)
                {
                    rows.Add(new BankTransferRow(id, on, cents, row["description"]?.GetValue<string>() ?? "", row["told"]?.GetValue<bool>() ?? false));
                }
            }

            var pending = new List<BankPendingRow>();
            foreach (var node in root["pending"]?.AsArray() ?? [])
            {
                if (node is JsonObject row && Date(row["on"]) is { } on && row["cents"]?.GetValue<long>() is { } cents)
                {
                    pending.Add(new BankPendingRow(on, cents, row["card"]?.GetValue<string>()));
                }
            }

            return new BankTransfers(through, rows, pending.Count > 0 ? pending : null);
        }
        catch (Exception exception) when (exception is System.Text.Json.JsonException or InvalidOperationException or FormatException)
        {
            return None;
        }
    }

    public string ToJson()
    {
        var rows = new JsonArray();
        foreach (var row in Rows.OrderBy(row => row.On).ThenBy(row => row.Id, StringComparer.Ordinal))
        {
            rows.Add(new JsonObject
            {
                ["id"] = row.Id,
                ["on"] = row.On.ToString("O", CultureInfo.InvariantCulture),
                ["cents"] = row.Cents,
                ["description"] = row.Description,
                ["told"] = row.Told,
            });
        }

        var json = new JsonObject
        {
            ["through"] = Through?.ToString("O", CultureInfo.InvariantCulture),
            ["rows"] = rows,
        };

        // Left out with nothing waiting, so the value reads as it always has.
        if (Pending is { Count: > 0 })
        {
            var pending = new JsonArray();
            foreach (var row in Pending.OrderBy(row => row.On).ThenBy(row => row.Cents).ThenBy(row => row.Card, StringComparer.Ordinal))
            {
                var node = new JsonObject { ["on"] = row.On.ToString("O", CultureInfo.InvariantCulture), ["cents"] = row.Cents };
                if (row.Card is not null)
                {
                    node["card"] = row.Card;
                }

                pending.Add(node);
            }

            json["pending"] = pending;
        }

        return json.ToJsonString();
    }

    /// <summary>
    /// These plus a sync's rows read through <paramref name="through"/>: a row already kept keeps whether it was told,
    /// and rows too old to matter are dropped. Nothing else holds the money a row moved to the cushion or savings until
    /// that balance is set again, so those rows stay from <paramref name="movesFrom"/> on, however old they are.
    /// What's waiting to leave is only what this sync saw waiting: one that posted is among its rows now.
    /// </summary>
    /// <param name="movesFrom">The first day whose rows the cushion's or savings' balance is still worked out from, or null with neither.</param>
    /// <param name="pending">What the sync saw waiting to leave checking, or null to keep what was there.</param>
    public BankTransfers With(IEnumerable<BankTransferRow> synced, DateOnly through, DateOnly? movesFrom = null, IReadOnlyList<BankPendingRow>? pending = null)
    {
        var rows = Rows.ToDictionary(row => row.Id, StringComparer.Ordinal);
        foreach (var row in synced)
        {
            rows[row.Id] = row with { Told = rows.TryGetValue(row.Id, out var kept) && kept.Told };
        }

        var last = Through is { } before && before > through ? before : through;
        var from = last.AddDays(-KeepDays);
        return new BankTransfers(last, rows.Values
            .Where(row => row.On >= from || (row.On >= movesFrom && (CheckingImport.IsBrokerageDeposit(row.Description) || CheckingImport.IsSavingsTransfer(row.Description))))
            .ToList(), pending ?? Pending);
    }

    /// <summary>The rows of money out as sightings for the transfer check, from a day on.</summary>
    public IEnumerable<TransferSighting> Sightings(DateOnly from) =>
        Rows.Where(row => row.On >= from && row.Cents > 0).Select(row => new TransferSighting(row.On, row.Cents, row.Description, false, row.Id));

    private static DateOnly? Date(JsonNode? node) =>
        node?.GetValue<string>() is { } text && DateOnly.TryParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var day) ? day : null;
}
