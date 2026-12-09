using System.Net;
using System.Security.Authentication;
using System.Text;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;

namespace Waypoint.Core.Tests;

/// <summary>Reading Teller's API: the token, paging, and every problem sorted into what the person is asked to do.</summary>
public sealed class TellerClientTests
{
    private const string Token = "token_madeup123";

    private readonly FakeTeller _teller = new();

    private TellerClient Client() => new(new HttpClient(_teller));

    [Fact]
    public async Task Accounts_are_read_with_the_token_as_the_basic_auth_user_and_a_pinned_version()
    {
        _teller.Json("/accounts", new[] { FakeTeller.Account("acc_1", "enr_1", "Maplecrest Credit Union", "Everyday Checking", "depository", "checking", "4321") });

        var accounts = await Client().GetAccountsAsync(Token);

        var account = Assert.Single(accounts);
        Assert.Equal(("acc_1", "enr_1", "Maplecrest Credit Union", "4321", true), (account.Id, account.EnrollmentId, account.Institution, account.LastFour, account.Open));
        var request = Assert.Single(_teller.Requests);
        Assert.Equal($"Basic {Convert.ToBase64String(Encoding.UTF8.GetBytes(Token + ":"))}", request.Authorization);
        Assert.Equal(TellerClient.ApiVersion, request.Version);
    }

    [Fact]
    public async Task A_full_page_of_transactions_is_followed_by_the_older_ones_until_a_short_page()
    {
        var first = Enumerable.Range(0, TellerClient.PageSize).Select(i => FakeTeller.Transaction($"txn_a{i}", "acc_1", "2026-11-20", "-1.00", "MADE UP SHOP")).ToArray();
        var second = Enumerable.Range(0, 3).Select(i => FakeTeller.Transaction($"txn_b{i}", "acc_1", "2026-11-02", "-2.00", "MADE UP SHOP")).ToArray();
        _teller.Routes["/accounts/acc_1/transactions"] = request =>
            FakeTeller.Answer(HttpStatusCode.OK, System.Text.Json.JsonSerializer.Serialize(request.RequestUri!.Query.Contains("from_id=txn_a249") ? second : first));

        var transactions = await Client().GetTransactionsAsync(Token, "acc_1", new DateOnly(2026, 11, 1));

        Assert.Equal(TellerClient.PageSize + 3, transactions.Count);
        Assert.Equal(2, _teller.Requests.Count);
        Assert.Contains("start_date=2026-11-01", _teller.Requests[0].PathAndQuery);
        Assert.Contains($"count={TellerClient.PageSize}", _teller.Requests[0].PathAndQuery);
        Assert.DoesNotContain("from_id", _teller.Requests[0].PathAndQuery);
        Assert.Contains("from_id=txn_a249", _teller.Requests[1].PathAndQuery);
    }

    [Fact]
    public async Task A_page_that_repeats_itself_stops_the_paging()
    {
        var page = Enumerable.Range(0, TellerClient.PageSize).Select(i => FakeTeller.Transaction($"txn_{i}", "acc_1", "2026-11-20", "-1.00", "MADE UP SHOP")).ToArray();
        _teller.Json("/accounts/acc_1/transactions", page);

        var transactions = await Client().GetTransactionsAsync(Token, "acc_1", new DateOnly(2026, 11, 1));

        Assert.Equal(TellerClient.PageSize, transactions.Count);
        Assert.Equal(2, _teller.Requests.Count);
    }

    [Fact]
    public async Task Transactions_keep_their_sign_status_type_and_category()
    {
        _teller.Json("/accounts/acc_1/transactions", new[]
        {
            FakeTeller.Transaction("txn_1", "acc_1", "2026-11-20", "-12.34", "BRIGHTWATER BISTRO", "pending", category: "dining"),
        });

        var transaction = Assert.Single(await Client().GetTransactionsAsync(Token, "acc_1", new DateOnly(2026, 11, 1)));

        Assert.Equal(new TellerTransaction("txn_1", "acc_1", new DateOnly(2026, 11, 20), "BRIGHTWATER BISTRO", -12.34m, true, "card_payment", "dining", "BRIGHTWATER BISTRO"), transaction);
    }

    [Theory]
    [InlineData(HttpStatusCode.NotFound, "enrollment.disconnected.user_action.mfa_required", "User MFA is required.", TellerProblemKind.LinkAgain)]
    [InlineData(HttpStatusCode.NotFound, "enrollment.disconnected.credentials_invalid", "Credentials changed.", TellerProblemKind.LinkAgain)]
    [InlineData(HttpStatusCode.NotFound, "enrollment.disconnected", "Disconnected.", TellerProblemKind.LinkAgain)]
    [InlineData(HttpStatusCode.Forbidden, "forbidden", "Access token is invalid or revoked.", TellerProblemKind.LinkAgain)]
    [InlineData(HttpStatusCode.BadRequest, "bad_request", "Missing certificate: Retry request using your Teller client certificate.", TellerProblemKind.Certificate)]
    [InlineData(HttpStatusCode.Unauthorized, "unknown_certificate", "Certificate revoked.", TellerProblemKind.Certificate)]
    [InlineData(HttpStatusCode.TooManyRequests, "rate_limited", "Slow down.", TellerProblemKind.Busy)]
    [InlineData(HttpStatusCode.BadGateway, "institution_unavailable", "The bank is down.", TellerProblemKind.BankDown)]
    [InlineData(HttpStatusCode.Gone, "account.closed", "Closed.", TellerProblemKind.Closed)]
    [InlineData(HttpStatusCode.UnprocessableEntity, "enrollment_limit", "Development enrollment limit reached.", TellerProblemKind.LoginLimit)]
    public async Task Each_error_answer_is_sorted_by_what_the_person_needs_to_do(HttpStatusCode status, string code, string message, TellerProblemKind kind)
    {
        _teller.Error("/accounts", status, code, message);

        var problem = await Assert.ThrowsAsync<TellerException>(() => Client().GetAccountsAsync(Token));

        Assert.Equal(kind, problem.Kind);
        Assert.Equal(code, problem.Code);
        Assert.DoesNotContain(Token, problem.Message);
    }

    [Fact]
    public async Task A_network_that_is_down_is_offline()
    {
        _teller.Throw = new HttpRequestException("No such host is known.");

        Assert.Equal(TellerProblemKind.Offline, (await Assert.ThrowsAsync<TellerException>(() => Client().GetAccountsAsync(Token))).Kind);
    }

    [Fact]
    public async Task A_secure_connection_turned_down_is_a_certificate_problem()
    {
        _teller.Throw = new HttpRequestException("The SSL connection could not be established.", new AuthenticationException("The remote certificate was rejected."));

        Assert.Equal(TellerProblemKind.Certificate, (await Assert.ThrowsAsync<TellerException>(() => Client().GetAccountsAsync(Token))).Kind);
    }

    [Fact]
    public async Task An_error_page_that_is_not_json_is_named_by_its_status()
    {
        _teller.Routes["/accounts"] = _ => new HttpResponseMessage(HttpStatusCode.ServiceUnavailable) { Content = new StringContent("<html>down</html>") };

        Assert.Equal(TellerProblemKind.BankDown, (await Assert.ThrowsAsync<TellerException>(() => Client().GetAccountsAsync(Token))).Kind);
    }

    [Fact]
    public void Every_problem_is_said_plainly_with_the_bank_and_no_dashes()
    {
        string?[] codes =
        [
            null, "enrollment.disconnected.user_action.mfa_required", "enrollment.disconnected.credentials_invalid",
            "enrollment.disconnected.account_locked", "enrollment.disconnected.user_action.web_login_required",
            "enrollment.disconnected.user_action.captcha_required", "enrollment.disconnected.user_action.contact_information_required",
            "enrollment.disconnected.enrollment_inactive",
        ];
        foreach (var kind in Enum.GetValues<TellerProblemKind>())
        {
            foreach (var code in codes)
            {
                var text = TellerProblems.Describe(kind, code, "Maplecrest Credit Union");
                Assert.EndsWith(".", text);
                Assert.DoesNotContain((char)0x2014, text);
                Assert.DoesNotContain((char)0x2013, text);
            }
        }

        Assert.Contains("security code", TellerProblems.Describe(TellerProblemKind.LinkAgain, "enrollment.disconnected.user_action.mfa_required", "Maplecrest Credit Union"));
        Assert.Contains("Link again", TellerProblems.Describe(TellerProblemKind.LinkAgain, null, "Maplecrest Credit Union"));
        Assert.Contains("100", TellerProblems.Describe(TellerProblemKind.LoginLimit, null, "Maplecrest Credit Union"));
    }

    [Fact]
    public async Task Removing_an_account_that_is_already_gone_is_not_a_problem()
    {
        _teller.Error("DELETE /accounts/acc_gone", HttpStatusCode.NotFound, "not_found", "Not found.");
        _teller.Routes["DELETE /accounts/acc_1"] = _ => new HttpResponseMessage(HttpStatusCode.NoContent);

        await Client().RemoveAccountAsync(Token, "acc_gone");
        await Client().RemoveAccountAsync(Token, "acc_1");

        Assert.All(_teller.Requests, request => Assert.Equal(HttpMethod.Delete, request.Method));
    }

    [Theory]
    [InlineData("credit", "credit_card", AccountKind.Card)]
    [InlineData("depository", "checking", AccountKind.Checking)]
    [InlineData("depository", "savings", AccountKind.Savings)]
    [InlineData("depository", "money_market", AccountKind.Savings)]
    public void Teller_account_types_become_budget_kinds(string type, string subtype, AccountKind kind) =>
        Assert.Equal(kind, TellerMapping.KindOf(new TellerAccount("acc_1", "enr_1", "Maplecrest Credit Union", "Account", type, subtype, "1111", true)));
}
