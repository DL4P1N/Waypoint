using System.Globalization;
using System.Text.Json.Nodes;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/budget/typed-money-vectors.json, which the phones' TypedMoneyVectorsTest runs too, so a
/// money box reads the same on both.
/// </summary>
public sealed class TypedMoneyVectorsTests
{
    [Theory]
    [InlineData("en-US")]
    [InlineData("de-DE")]
    public void Every_shared_case_reads_as_expected_whatever_the_region(string region)
    {
        var cases = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "budget", "typed-money-vectors.json")))!["cases"]!.AsArray();
        Assert.True(cases.Count >= 40, $"The shared file should hold at least 40 cases, has {cases.Count}");

        var culture = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = new CultureInfo(region);
        try
        {
            foreach (var testCase in cases)
            {
                var typed = testCase!["typed"]!.GetValue<string>();
                var asks = testCase["asks"]?.GetValue<string>();
                Assert.Equal((typed, testCase["cents"]?.GetValue<long>()), (typed, TypedMoney.ToCents(typed)));
                Assert.Equal((typed, asks), (typed, TypedMoney.Question(typed)));
                Assert.Equal((typed, asks ?? "Try an amount like 20.00."), (typed, TypedMoney.Problem(typed, "Try an amount like 20.00.")));
            }
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
        }
    }
}
