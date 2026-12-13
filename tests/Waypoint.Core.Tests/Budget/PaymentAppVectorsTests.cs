using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/budget/payment-app-vectors.json, the cases the phone runs too, so payment app money answered
/// on either device (shared over purchases, the rest said, changed later) leaves the same shares, purchases and income.
/// Each case's rows go into a fresh database, its steps run in order, and the replies and what's left have to match.
/// With WAYPOINT_PAYMENT_VECTORS_OUT set to a path, what the PC gives is written there, which is how the expected
/// values are made.
/// </summary>
public sealed class PaymentAppVectorsTests
{
    private static readonly JsonSerializerOptions Written = new() { WriteIndented = false, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private static string Shared(params string[] parts) => Path.Combine([AppContext.BaseDirectory, "shared", "budget", .. parts]);

    [Fact]
    public void Every_shared_payment_app_case_gives_the_expected_answers()
    {
        var root = JsonNode.Parse(File.ReadAllText(Shared("payment-app-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 7, $"The shared file should hold at least 7 cases, has {cases.Count}");

        var actuals = new JsonObject();
        var failures = new List<string>();
        foreach (var testCase in cases)
        {
            var name = testCase!["name"]!.GetValue<string>();
            var actual = Run(testCase);
            actuals[name] = actual.DeepClone();
            var expected = testCase["expected"]?.AsObject() ?? [];
            foreach (var (key, value) in actual)
            {
                if (!JsonNode.DeepEquals(expected[key], value))
                {
                    failures.Add($"{name}.{key}:\n  expected {expected[key]?.ToJsonString(Written)}\n  actual   {value?.ToJsonString(Written)}");
                }
            }
        }

        if (Environment.GetEnvironmentVariable("WAYPOINT_PAYMENT_VECTORS_OUT") is { Length: > 0 } output)
        {
            File.WriteAllText(output, actuals.ToJsonString(Written));
        }

        Assert.True(failures.Count == 0, $"{failures.Count} differences:\n{string.Join("\n", failures)}");
    }

    private static JsonObject Run(JsonNode testCase)
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-payment-vectors-{Guid.NewGuid()}.db");
        try
        {
            var database = new WaypointDatabase(path);
            BudgetVectorsTests.Load(path, testCase["tables"]!.AsObject());
            var today = DateOnly.Parse(testCase["today"]!.GetValue<string>(), CultureInfo.InvariantCulture);

            var replies = new JsonArray();
            foreach (var step in testCase["steps"]!.AsArray())
            {
                replies.Add(Do(database, step!, today));
            }

            return Describe(database, path, today, replies);
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    /// <summary>One step, as the phone runs it too. The reply is what the app says, or for split, the shares it gives.</summary>
    private static JsonNode? Do(WaypointDatabase database, JsonNode step, DateOnly today)
    {
        string Key() => step["key"]!.GetValue<string>();
        return step["do"]!.GetValue<string>() switch
        {
            "share" => database.SharePayment(Key(), Pairs(step["shares"]!), step["rest"]?.GetValue<string>()).Text,
            "pick" => database.MatchRepaymentTo(Key(), step["item"]!.GetValue<long>()).Text,
            "typed" => database.MatchRepaymentNamed(Key(), step["text"]!.GetValue<string>(), today).Text,
            "income" => database.CountRepaymentAsIncome(Key()).Text,
            "moved" => database.ClearRepaymentById(Key()).Text,
            "reopen" => database.ReopenRepayment(Key()).Text,
            "split" => new JsonArray(PaymentAppAnswers.Split(step["cents"]!.GetValue<long>(), Pairs(step["picked"]!))
                .Select(share => (JsonNode)new JsonArray(share.ItemId, share.Cents)).ToArray()),
            var other => throw new InvalidDataException($"No step called {other}."),
        };
    }

    private static List<(long, long)> Pairs(JsonNode node) =>
        node.AsArray().Select(pair => (pair![0]!.GetValue<long>(), pair[1]!.GetValue<long>())).ToList();

    /// <summary>What both apps compare after the steps.</summary>
    private static JsonObject Describe(WaypointDatabase database, string path, DateOnly today, JsonArray replies)
    {
        using var connection = new SqliteConnection($"Data Source={path}");
        connection.Open();
        return new JsonObject
        {
            ["replies"] = replies,
            ["left"] = Rows(connection, $"SELECT i.id, i.amount_cents - {WaypointDatabase.RepaidSql("i")} FROM items i WHERE i.kind = 'Expense' ORDER BY i.id"),
            ["income"] = new JsonArray(database.GetOtherIncome(today.Year)
                .Select(income => (JsonNode)new JsonArray(income.Date.ToString("O", CultureInfo.InvariantCulture), income.Source, income.AmountCents)).ToArray()),
            ["waiting"] = new JsonArray(database.GetWaitingRepayments().Select(money => (JsonNode)JsonValue.Create(money.MessageId)!).ToArray()),
            ["answered"] = new JsonArray(database.GetAnsweredRepayments(today).Select(money => (JsonNode)JsonValue.Create(PaymentAppAnswers.Answered(money))!).ToArray()),
            ["shares"] = Rows(connection, "SELECT s.repayment_key, s.item_id, s.cents FROM repayment_shares s JOIN repayments r ON r.answer_id = s.answer_id ORDER BY s.repayment_key, s.item_id"),
        };
    }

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
