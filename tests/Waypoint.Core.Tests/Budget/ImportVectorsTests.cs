using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/budget/import-vectors.json, the cases the phone's StatementImport runs too, so a bank file
/// imported on either device leaves the same rows with the same import keys, and sync joins them. Each case's rows go
/// into a fresh database, its files are imported one after another as picking several does, and the reply and rows have
/// to match. With WAYPOINT_IMPORT_VECTORS_OUT set to a path, what the PC gives is written there, which is how the expected
/// values are made.
/// </summary>
public sealed class ImportVectorsTests
{
    private static readonly JsonSerializerOptions Written = new() { WriteIndented = false, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private static string Shared(params string[] parts) => Path.Combine([AppContext.BaseDirectory, "shared", "budget", .. parts]);

    [Fact]
    public void Every_shared_import_case_leaves_the_expected_rows()
    {
        var root = JsonNode.Parse(File.ReadAllText(Shared("import-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 6, $"The shared file should hold at least 6 cases, has {cases.Count}");

        var actuals = new JsonObject();
        var failures = new List<string>();
        foreach (var testCase in cases)
        {
            var name = testCase!["name"]!.GetValue<string>();
            using var profiles = BankProfiles.Use(testCase["profiles"] is { } document ? BankProfiles.Parse(document.GetValue<string>()) : new BankProfiles());
            var actual = Run(testCase);
            actuals[name] = actual.DeepClone();
            var expected = testCase["expected"]?.AsObject() ?? [];
            foreach (var (key, value) in actual)
            {
                // What's remembered about dates is only checked where a case is about it.
                if (key == "date_orders" && !expected.ContainsKey(key))
                {
                    continue;
                }

                if (!JsonNode.DeepEquals(expected[key], value))
                {
                    failures.Add($"{name}.{key}:\n  expected {expected[key]?.ToJsonString(Written)}\n  actual   {value?.ToJsonString(Written)}");
                }
            }
        }

        if (Environment.GetEnvironmentVariable("WAYPOINT_IMPORT_VECTORS_OUT") is { Length: > 0 } output)
        {
            File.WriteAllText(output, actuals.ToJsonString(Written));
        }

        Assert.True(failures.Count == 0, $"{failures.Count} differences:\n{string.Join("\n", failures)}");
    }

    private static JsonObject Run(JsonNode testCase)
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-import-vectors-{Guid.NewGuid()}.db");
        try
        {
            var database = new WaypointDatabase(path);
            BudgetVectorsTests.Load(path, testCase["tables"]!.AsObject());

            // As WaypointWorker.ImportStatementsReply: each file is its own import, and one that can't be read is said.
            var results = new List<ImportResult>();
            var problems = new List<string>();
            var today = DateOnly.Parse(testCase["today"]!.GetValue<string>(), CultureInfo.InvariantCulture);
            var monthFirst = testCase["month_first_region"]?.GetValue<bool>() ?? true;
            foreach (var (at, file) in testCase["files"]!.AsArray().Index())
            {
                var csv = StatementText.Read(Shared("import", file!.GetValue<string>()));
                var answer = DateOrders.Read(testCase["answers"]?[at]?.GetValue<string>());
                MinusIs? said = testCase["minus"]?[at]?.GetValue<string>() switch
                {
                    "purchases" => MinusIs.Purchases,
                    "refunds" => MinusIs.Refunds,
                    _ => null,
                };

                // Asked about its dates, then about its amounts, each answered once when the case has an answer.
                DateOrder? order = null;
                MinusIs? minus = null;
                while (true)
                {
                    try
                    {
                        results.Add(database.ImportStatement(csv.Text, today: today, monthFirstRegion: monthFirst, order: order, minus: minus, before: csv.Before));
                    }
                    catch (DateOrderUnclear) when (answer is not null && order is null)
                    {
                        order = answer;
                        continue;
                    }
                    catch (MinusUnclear) when (said is not null && minus is null)
                    {
                        minus = said;
                        continue;
                    }
                    catch (FormatException exception)
                    {
                        problems.Add(exception.Message);
                    }

                    break;
                }
            }

            return Describe(path, ImportReply.Describe(results, problems));
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    /// <summary>The rows both apps compare, in the shape the vectors keep them.</summary>
    private static JsonObject Describe(string path, string reply)
    {
        using var connection = new SqliteConnection($"Data Source={path}");
        connection.Open();
        return new JsonObject
        {
            ["reply"] = reply,
            ["purchases"] = Rows(connection, """
                SELECT i.due_date, i.title, i.amount_cents, i.category,
                       CASE WHEN substr(c.text, 1, 10) = 'Imported: ' THEN substr(c.text, 11) END, i.import_key
                FROM items i JOIN captures c ON c.id = i.capture_id
                WHERE i.kind = 'Expense' AND i.import_key IS NOT NULL ORDER BY i.id
                """),
            ["matches"] = Sorted(new JsonArray(Rows(connection, """
                SELECT m.import_key, COALESCE(i.import_key, 'item-' || i.id), m.typed
                FROM import_matches m JOIN items i ON i.id = m.item_id
                """).Select(row => (JsonNode)new JsonArray(row![0]!.DeepClone(), row[1]!.DeepClone(), row[2]!.GetValue<long>() == 1)).ToArray())),
            ["checking"] = Sorted(Rows(connection, "SELECT import_key, posted_on, description, cents FROM checking_activity")),
            ["card_payments"] = Sorted(Rows(connection, "SELECT import_key, account, paid_on, cents FROM card_payments")),
            ["pay_deposits"] = Rows(connection, "SELECT label, due_on, received_on, cents, typed_key FROM pay_deposits ORDER BY label, due_on"),
            ["wait_list"] = Rows(connection, "SELECT description, decision FROM wait_list ORDER BY id"),
            ["questions"] = Sorted(Rows(connection, "SELECT message_id, payer, cents, note, received_on, status, same_money, also_key FROM repayments")),
            ["date_orders"] = new JsonObject(Rows(connection, "SELECT key, value FROM preferences WHERE key LIKE 'date_order_%' ORDER BY key")
                .Select(row => KeyValuePair.Create(row![0]!.GetValue<string>(), row[1]?.DeepClone()))),
        };
    }

    /// <summary>Rows by their first value, in ordinal order, as the phone sorts them.</summary>
    private static JsonArray Sorted(JsonArray rows) =>
        new(rows.OrderBy(row => row!.AsArray()[0]!.GetValue<string>(), StringComparer.Ordinal).Select(row => row!.DeepClone()).ToArray());

    private static JsonArray Rows(SqliteConnection connection, string sql)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var rows = new JsonArray();
        while (reader.Read())
        {
            var row = new JsonArray();
            for (var i = 0; i < reader.FieldCount; i++)
            {
                row.Add(reader.IsDBNull(i)
                    ? null
                    : reader.GetValue(i) switch
                    {
                        string text => JsonValue.Create(text),
                        long number => JsonValue.Create(number),
                        var other => JsonValue.Create(Convert.ToString(other, CultureInfo.InvariantCulture)),
                    });
            }

            rows.Add(row);
        }

        return rows;
    }
}
