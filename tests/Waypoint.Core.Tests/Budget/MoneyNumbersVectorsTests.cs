using System.Globalization;
using System.Text.Json.Nodes;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/budget/money-numbers-vectors.json, which the phones' MoneyNumbersVectorsTest runs too, so
/// a number set on one device means the same on the others.
/// </summary>
public sealed class MoneyNumbersVectorsTests
{
    private static JsonArray Cases(string kind) =>
        JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "budget", "money-numbers-vectors.json")))![kind]!.AsArray();

    private static MoneyNumbers Read(JsonNode testCase) => MoneyNumbers.Read(key => testCase["saved"]![key]?.GetValue<string>());

    [Fact]
    public void What_is_saved_is_used_and_anything_else_is_the_usual_number()
    {
        foreach (var testCase in Cases("read"))
        {
            var numbers = Read(testCase!);
            Assert.Equal(
                (testCase!.ToJsonString(), testCase["take_home"]!.GetValue<string>(), testCase["lag_days"]!.GetValue<int>(), testCase["minimum_cents"]!.GetValue<long>(), testCase["target_cents"]!.GetValue<long>(), testCase["top_cents"]!.GetValue<long>()),
                (testCase.ToJsonString(), numbers.Box(MoneyNumber.TakeHome), numbers.PayLagDays, numbers.CheckingMinimumCents, numbers.CushionTargetCents, numbers.CushionTopCents));
        }
    }

    [Theory]
    [InlineData("en-US")]
    [InlineData("de-DE")]
    public void What_is_typed_is_saved_or_says_why_not_whatever_the_region(string region)
    {
        var culture = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = new CultureInfo(region);
        try
        {
            foreach (var testCase in Cases("typed"))
            {
                var which = Enum.GetValues<MoneyNumber>().Single(number => MoneyNumbers.Key(number) == testCase!["box"]!.GetValue<string>());
                var typed = testCase!["typed"]!.GetValue<string>();
                var expected = new TypedNumber(testCase["value"]?.GetValue<string>(), testCase["says"]!.GetValue<string>());
                Assert.Equal((which, typed, expected), (which, typed, MoneyNumbers.Typed(which, typed)));
            }
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
        }
    }

    [Fact]
    public void Paychecks_use_the_share_and_the_days()
    {
        var paycheck = new ScheduledItem("Paycheck", 85000, [10, 25], true);
        foreach (var testCase in Cases("pay"))
        {
            DateOnly Day(string key) => DateOnly.Parse(testCase![key]!.GetValue<string>(), CultureInfo.InvariantCulture);
            decimal Number(string key) => decimal.Parse(testCase![key]!.GetValue<string>(), CultureInfo.InvariantCulture);
            var numbers = Read(testCase!);
            Assert.Equal(testCase!["cents"]!.GetValue<long>(), PayEstimate.Cents(Number("hours"), Number("rate"), numbers));
            Assert.Equal((Day("from"), Day("through")), PayEstimate.Period(paycheck, Day("payday"), numbers));
        }
    }
}
