using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/budget/vectors.json, the cases the phone's BudgetPage.read runs too, so both apps read the
/// same rows into the same Budget page. Each case's rows go into a fresh database as the PC keeps them, and
/// BudgetPage.Read has to give the expected values. With WAYPOINT_BUDGET_VECTORS_OUT set to a path, what the PC gives is
/// written there, which is how the expected values are made.
/// </summary>
public sealed class BudgetVectorsTests
{
    private static readonly JsonSerializerOptions Written = new() { WriteIndented = false, Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>
    /// A phone that hasn't been sent the PC's bank profiles: no wording ties checking rows to savings or the brokerage,
    /// which it calls "brokerage". A case with its own profiles is read with those, as the PC's file gives them.
    /// </summary>
    private static BankProfiles PhoneProfiles => new()
    {
        Checking = new CheckingProfile { SavingsDescriptors = [] },
        Brokerage = new BrokerageProfile { Name = "brokerage", CheckingDescriptors = [] },
    };

    [Fact]
    public void Every_shared_case_reads_as_expected()
    {
        var root = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "budget", "vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 8, $"The shared file should hold at least 8 cases, has {cases.Count}");

        var culture = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = new CultureInfo("en-US");
        try
        {
            var actuals = new JsonObject();
            var failures = new List<string>();
            foreach (var testCase in cases)
            {
                var name = testCase!["name"]!.GetValue<string>();
                using var profiles = BankProfiles.Use(testCase["profiles"] is { } document ? BankProfiles.Parse(document.GetValue<string>()) : PhoneProfiles);
                var actual = Run(testCase);
                actuals[name] = actual.DeepClone();
                var expected = testCase["expected"]!.AsObject();
                foreach (var (key, value) in actual)
                {
                    if (!JsonNode.DeepEquals(expected[key], value))
                    {
                        failures.Add($"{name}.{key}:\n  expected {expected[key]?.ToJsonString(Written)}\n  actual   {value?.ToJsonString(Written)}");
                    }
                }
            }

            if (Environment.GetEnvironmentVariable("WAYPOINT_BUDGET_VECTORS_OUT") is { Length: > 0 } output)
            {
                File.WriteAllText(output, actuals.ToJsonString(Written));
            }

            Assert.True(failures.Count == 0, $"{failures.Count} differences:\n{string.Join("\n", failures)}");
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
        }
    }

    private static JsonObject Run(JsonNode testCase)
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-budget-vectors-{Guid.NewGuid()}.db");
        try
        {
            var database = new WaypointDatabase(path);
            Load(path, testCase["tables"]!.AsObject());
            var today = DateOnly.Parse(testCase["today"]!.GetValue<string>(), CultureInfo.InvariantCulture);
            var month = DateOnly.Parse(testCase["month"]!.GetValue<string>(), CultureInfo.InvariantCulture);
            Func<string>? undo = null;
            var replies = new JsonArray((testCase["steps"]?.AsArray() ?? []).Select(step => (JsonNode)Do(database, step!, today, ref undo)).ToArray());
            var page = BudgetPage.Read(database, month, today);
            var searches = new JsonArray();
            foreach (var query in testCase["searches"]!.AsArray())
            {
                var words = query!.GetValue<string>();
                searches.Add(new JsonObject { ["query"] = words, ["rows"] = Rows(database.SearchPurchases(words, 50)) });
            }

            var described = Describe(page, searches);
            if (replies.Count > 0)
            {
                described["replies"] = replies;
            }

            return described;
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    /// <summary>One change made from the Budget page before it's read, as the phone's forms make it too. The reply is what the app says, and <paramref name="undo"/> takes back the last change that offered to.</summary>
    private static string Do(WaypointDatabase database, JsonNode step, DateOnly today, ref Func<string>? undo)
    {
        if (step["do"]!.GetValue<string>() == "categorize_every")
        {
            var (reply, moved) = database.CategorizeMerchant(step["id"]!.GetValue<long>(), step["category"]!.GetValue<string>());
            undo = moved is null ? undo : () => database.UndoCategorizeMerchant(moved).Text;
            return reply.Text;
        }

        string? Text(string key) => step[key]?.GetValue<string>();
        long Cents() => step["cents"]!.GetValue<long>();
        long? MaybeCents() => step["cents"]?.GetValue<long>();
        return Text("do") switch
        {
            "balance" => database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.SetBalance, Text("account")!, Cents(), null), today),
            "limit" => database.SetCardLimit(Text("card"), MaybeCents(), today, Text("close"), Text("autopay")).Text,
            "bill" => database.SetBill(Text("name"), Cents(), null, [Text("day")!], null, Text("account"), today).Text,
            "afford" => database.CheckAffordable(Cents(), Text("card"), today).Text,
            "categorize" => database.CategorizePurchase(step["id"]!.GetValue<long>(), Text("category")!).Text,
            "undo" => undo!(),
            "remove_account" => database.RemoveAccount(Text("name"), today).Reply.Text,
            "expense" => database.AddExpense(Text("title")!, Cents(), null, today, today.ToDateTime(new TimeOnly(12, 0))).Text,
            var other => throw new InvalidDataException($"No step called {other}."),
        };
    }

    /// <summary>What both apps compare, in the shape the vectors keep it.</summary>
    private static JsonObject Describe(BudgetPage page, JsonArray searches) => new()
    {
        ["safe_to_spend"] = page.SafeToSpend,
        ["safe_to_spend_reason"] = page.SafeToSpendReason,
        ["hero_note"] = $"{Briefing.Money(BudgetReport.LeftThisWeek(page.ThisMonth))} left this week  ·  {Briefing.Money(BudgetReport.LeftThisMonth(page.ThisMonth))} left this month",
        ["left_this_week"] = BudgetReport.LeftThisWeek(page.ThisMonth),
        ["left_this_month"] = BudgetReport.LeftThisMonth(page.ThisMonth),
        ["categories"] = new JsonArray(page.Categories.Select(category => (JsonNode)new JsonArray(category.Name, category.MonthlyCents, category.Period.ToString())).ToArray()),
        ["month"] = Details(page.Month),
        ["this_month"] = Details(page.ThisMonth),
        ["report"] = Sections(page.Report),
        ["attention"] = new JsonArray(BudgetReport.Attention(page.Report).Select(line => (JsonNode)BudgetReport.ShortAttention(line)).ToArray()),
        ["review"] = Section(page.Review),
        ["top_merchants"] = Section(BudgetReport.TopMerchants(page.Month)),
        ["outcomes"] = Section(page.Outcomes!),
        ["tip"] = page.Tip,
        ["pay_line"] = page.PayLine,
        ["pay_form"] = page.PayForm is { } form
            ? new JsonObject
            {
                ["pattern"] = form.Pattern,
                ["days"] = new JsonArray(form.Days.Select(day => (JsonNode)day).ToArray()),
                ["next"] = Day(form.Next),
                ["cents"] = form.Cents,
                ["hourly_rate"] = form.HourlyRate?.ToString("0.00", CultureInfo.InvariantCulture),
                ["calendar_through"] = Day(form.CalendarThrough),
            }
            : null,
        ["current_accounts"] = new JsonArray(page.CurrentAccounts.Select(account => (JsonNode)new JsonArray(account.Name, account.Kind.ToString(), account.BalanceCents)).ToArray()),
        ["cards_at_month_end"] = new JsonArray(page.CardsAtMonthEnd.Select(row => (JsonNode)new JsonArray(row.Label, row.Value)).ToArray()),
        ["stale_balances"] = page.StaleBalances,
        ["goal"] = page.Goal is { } goal
            ? new JsonObject
            {
                ["saved_cents"] = goal.SavedCents,
                ["set_aside_cents"] = goal.SetAsideCents,
                ["per_paycheck_cents"] = goal.PerPaycheckCents,
                ["per_month_cents"] = goal.PerMonthCents,
                ["next_payday"] = Day(goal.NextPayday),
                ["has_savings_account"] = goal.HasSavingsAccount,
            }
            : null,
        ["goal_line"] = page.GoalLine,
        ["summary"] = Sections(page.Summary),
        ["trend"] = new JsonArray(page.Trend.Select(snapshot => (JsonNode)new JsonArray(Day(snapshot.Day), snapshot.AssetsCents, snapshot.OwedCents)).ToArray()),
        ["trend_months"] = Section(page.TrendMonths),
        ["credit_scores"] = Section(page.CreditScores),
        ["bills"] = new JsonArray(page.Bills.Select(bill => (JsonNode)bill).ToArray()),
        ["bills_line"] = page.BillsLine,
        ["wait_list"] = new JsonArray(page.WaitList.Select(item => (JsonNode)item.Description).ToArray()),
        ["default_wait_hours"] = page.DefaultWaitHours,
        ["searches"] = searches,
    };

    private static JsonArray Details(IReadOnlyList<CategoryDetail> details) => new(details.Select(detail => (JsonNode)new JsonObject
    {
        ["name"] = detail.Name,
        ["cap"] = detail.CapCents,
        ["month_cents"] = detail.MonthCents,
        ["week_cap"] = detail.WeekCapCents,
        ["week_cents"] = detail.WeekCents,
        ["period"] = detail.Period.ToString(),
        ["rows"] = Rows(detail.Rows),
    }).ToArray());

    private static JsonArray Rows(IEnumerable<SpendingRow> rows) => new(rows.Select(row => (JsonNode)new JsonArray(
        Day(row.Date), row.Title, row.AmountCents, row.Category, row.OneOff, row.ReimbursedCents, row.Source,
        row.At?.ToString("HH:mm:ss", CultureInfo.InvariantCulture))).ToArray());

    private static JsonArray Sections(IEnumerable<ReportSection> sections) => new(sections.Select(section => (JsonNode)Section(section)).ToArray());

    private static JsonObject Section(ReportSection section) => new()
    {
        ["title"] = section.Title,
        ["rows"] = new JsonArray(section.Rows.Select(row => (JsonNode)new JsonArray(row.Label, row.Value, row.Flagged, row.Note)).ToArray()),
    };

    private static string? Day(DateOnly? day) => day?.ToString("O", CultureInfo.InvariantCulture);

    /// <summary>A wall time as the PC stores a moment: a DateTimeOffset in this machine's zone.</summary>
    private static string Moment(string wall)
    {
        var at = DateTime.Parse(wall, CultureInfo.InvariantCulture);
        return new DateTimeOffset(at, TimeZoneInfo.Local.GetUtcOffset(at)).ToString("O", CultureInfo.InvariantCulture);
    }

    /// <summary>Writes a case's rows straight into the tables, the way they'd sit after the PC kept them.</summary>
    internal static void Load(string path, JsonObject tables)
    {
        using var connection = new SqliteConnection($"Data Source={path}");
        connection.Open();
        using var transaction = connection.BeginTransaction();

        foreach (var (table, node) in tables)
        {
            if (table == "preferences")
            {
                foreach (var (key, value) in node!.AsObject())
                {
                    Insert(connection, "preferences", new Dictionary<string, object?> { ["key"] = key, ["value"] = value!.GetValue<string>() });
                }

                continue;
            }

            foreach (var row in node!.AsArray())
            {
                var columns = row!.AsObject().ToDictionary(pair => pair.Key, pair => Value(pair.Value));
                switch (table)
                {
                    case "items":
                        // Each item has its own capture, which says where a purchase came from and when it was written down.
                        var account = columns["account"] as string;
                        var created = Moment((string)columns["created_at"]!);
                        Insert(connection, "captures", new Dictionary<string, object?>
                        {
                            ["id"] = columns["id"],
                            ["text"] = account is null ? columns["title"] : $"{SpendingRow.ImportedPrefix}{account}",
                            ["created_at"] = created,
                            ["sorted_at"] = created,
                        });
                        columns.Remove("account");
                        columns.Remove("created_at");
                        columns["capture_id"] = columns["id"];
                        Insert(connection, "items", columns);
                        break;
                    case "budget_accounts":
                        if (columns["set_at"] is string setAt)
                        {
                            columns["set_at"] = Moment(setAt);
                        }

                        Insert(connection, table, columns);
                        break;
                    default:
                        Insert(connection, table, columns);
                        break;
                }
            }
        }

        transaction.Commit();
    }

    private static object? Value(JsonNode? node) => node is null
        ? null
        : node.GetValueKind() switch
        {
            JsonValueKind.String => node.GetValue<string>(),
            JsonValueKind.Number => node.GetValue<long>(),
            JsonValueKind.True => 1L,
            JsonValueKind.False => 0L,
            _ => throw new InvalidDataException($"Unexpected value {node}"),
        };

    private static void Insert(SqliteConnection connection, string table, IReadOnlyDictionary<string, object?> columns)
    {
        using var command = connection.CreateCommand();
        var names = columns.Keys.ToList();
        command.CommandText = $"INSERT INTO {table} ({string.Join(", ", names)}) VALUES ({string.Join(", ", names.Select((_, i) => $"$v{i}"))})";
        for (var i = 0; i < names.Count; i++)
        {
            command.Parameters.AddWithValue($"$v{i}", columns[names[i]] ?? DBNull.Value);
        }

        command.ExecuteNonQuery();
    }
}
