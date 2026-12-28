using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Budget.Teller;

/// <summary>
/// One account at a linked bank, and the budget account it counts as. Pending is the IDs of the pending charges it last
/// listed, so another account that counts as the same one doesn't take them for dropped. Null until a sync has seen them.
/// </summary>
public sealed record TellerLinkedAccount(string Id, string Label, AccountKind Kind, string BudgetName, DateOnly? SyncedThrough = null, IReadOnlyList<string>? Pending = null);

/// <summary>
/// One linked bank (a Teller enrollment). Nothing here is secret: its access token is kept apart, in
/// <see cref="TellerSecrets"/>. Problem is set while the bank needs something, such as logging in again.
/// </summary>
public sealed record TellerLink(
    string EnrollmentId,
    string Institution,
    DateOnly LinkedOn,
    DateTimeOffset? SyncedAt = null,
    TellerProblemKind? Problem = null,
    string? ProblemCode = null,
    IReadOnlyList<TellerLinkedAccount>? Accounts = null)
{
    public IReadOnlyList<TellerLinkedAccount> Accounts { get; init; } = Accounts ?? [];

    /// <summary>What's wrong, said plainly, or null.</summary>
    public string? ProblemText => Problem is { } kind ? TellerProblems.Describe(kind, ProblemCode, Institution) : null;
}

/// <summary>
/// Bank sync's settings that aren't secret, kept in the database's preferences: the application ID (which Teller
/// shows in the browser anyway), when the certificate runs out, the linked banks, and how many bank logins this PC
/// has made, since a free development account gets 100.
/// </summary>
public sealed record TellerState(
    string? ApplicationId = null,
    DateTime? CertificateUntil = null,
    bool CertificateTurnedDown = false,
    int LoginsUsed = 0,
    IReadOnlyList<TellerLink>? Links = null)
{
    public IReadOnlyList<TellerLink> Links { get; init; } = Links ?? [];
}

/// <summary>What linking needs to open Teller Connect, or why it can't yet.</summary>
public sealed record TellerLinkStart(string? ApplicationId, string? EnrollmentId, string? Problem);

/// <summary>
/// Bank sync with Teller. Each person uses their own free Teller developer account, in its development
/// environment, and Waypoint talks to Teller straight from this PC with that person's own certificate. There's no
/// server in between and no shared key. It reads accounts, balances, and transactions, and puts them in the budget
/// the way alert emails and CSV imports do, so the same purchase from more than one of them counts once.
/// </summary>
public sealed class TellerSync
{
    public const string StateKey = "teller_setup";

    /// <summary>How often the PC syncs while it's open. Teller itself reads each bank about once a day.</summary>
    public static readonly TimeSpan Interval = TimeSpan.FromHours(3);

    /// <summary>How far back the first sync of an account reads.</summary>
    public const int FirstLookBackDays = 30;

    /// <summary>How far before the last sync later syncs read again, since a pending charge can post with an earlier date.</summary>
    public const int OverlapDays = 10;

    public const string NotSetUp = "Not set up. The steps are under Settings, Budget.";

    public const string ReadyToLink = "Set up. Link a bank under Settings, Budget.";

    private static readonly JsonSerializerOptions Options = new() { Converters = { new JsonStringEnumConverter() } };

    private readonly WaypointDatabase _database;
    private readonly TellerSecrets _secrets;
    private readonly Func<HttpMessageHandler>? _handler;
    private readonly Func<DateTimeOffset> _clock;
    private readonly Action<Exception> _log;
    private readonly SemaphoreSlim _syncing = new(1, 1);
    private readonly Lock _stateGate = new();

    /// <param name="secrets">Where the certificate, key, and access tokens are kept. The PC encrypts it to the Windows user.</param>
    /// <param name="handler">For tests: answers in place of Teller, with no certificate.</param>
    public TellerSync(WaypointDatabase database, ITokenStore secrets, Func<HttpMessageHandler>? handler = null, Func<DateTimeOffset>? clock = null, Action<Exception>? log = null)
    {
        _database = database;
        _secrets = new TellerSecrets(secrets);
        _handler = handler;
        _clock = clock ?? (() => DateTimeOffset.Now);
        _log = log ?? (_ => { });
    }

    /// <summary>Runs after a sync or a change to the setup, so the window can show it. It may run on any thread.</summary>
    public event Action? Changed;

    /// <summary>A scheduled transfer a sync just confirmed from checking, once each, for its "Added to your cushion" alert.</summary>
    public event Action<TransferStatus>? TransferConfirmed;

    /// <summary>A problem that stops every bank, such as being offline, from the last sync, or null.</summary>
    public string? LastProblem { get; private set; }

    public bool IsSyncing => _syncing.CurrentCount == 0;

    public bool HasCertificate => _secrets.HasCertificate;

    public TellerState State => Read(_database.GetPreference(StateKey));

    private static TellerState Read(string? json)
    {
        if (json is not { Length: > 0 })
        {
            return new TellerState();
        }

        try
        {
            return JsonSerializer.Deserialize<TellerState>(json, Options) ?? new TellerState();
        }
        catch (JsonException)
        {
            return new TellerState();
        }
    }

    /// <summary>
    /// The budget accounts linked bank accounts count as, from the kept state. Removing one of these from the budget
    /// would only last until the next sync, which adds a missing account again.
    /// </summary>
    public static IReadOnlyList<string> LinkedNames(string? stateJson) =>
        Read(stateJson).Links.SelectMany(link => link.Accounts).Select(account => account.BudgetName).ToList();

    private TellerState Update(Func<TellerState, TellerState> change)
    {
        lock (_stateGate)
        {
            var state = change(State);
            _database.SetPreferences([(StateKey, JsonSerializer.Serialize(state, Options)), .. ForPhones(state)]);
            return state;
        }
    }

    /// <summary>
    /// The account names the phones are sent, to save with the state: nothing until a bank has been linked, and an
    /// empty list once the last one is taken off.
    /// </summary>
    private (string Key, string Value)[] ForPhones(TellerState state)
    {
        var names = LinkedAccounts.Write(state.Links.SelectMany(link => link.Accounts).Select(account => account.BudgetName));
        return names == LinkedAccounts.None && _database.GetPreference(LinkedAccounts.PreferenceKey) is null ? [] : [(LinkedAccounts.PreferenceKey, names)];
    }

    /// <summary>
    /// Sends the phones the linked names again after a sync, though they're the same. A phone on a version from before
    /// them refuses the record and its sync moves past it, so once it's updated it would otherwise wait for a change.
    /// </summary>
    private void SendLinkedNamesAgain() => _database.SendPreferenceAgain(LinkedAccounts.PreferenceKey);

    private void Raise()
    {
        try
        {
            Changed?.Invoke();
        }
        catch (Exception exception)
        {
            _log(exception);
        }
    }

    /// <summary>Step 2: the application ID from the Teller dashboard, such as app_abc123.</summary>
    public string SaveApplicationId(string? applicationId)
    {
        var id = applicationId?.Trim() ?? "";
        if (id.Length == 0)
        {
            return "Paste your application ID from the Teller dashboard first.";
        }

        if (!id.StartsWith("app_", StringComparison.Ordinal) || id.Length > 100 || id.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '_'))
        {
            return "That doesn't look like a Teller application ID. It starts with app_ and is on the Teller dashboard's Application page.";
        }

        Update(state => state with { ApplicationId = id });
        Raise();
        return "Saved.";
    }

    /// <summary>Step 3: the teller.zip from the Teller dashboard. Its certificate and key are kept encrypted, never in plain text.</summary>
    public string UseZip(Stream zip)
    {
        TellerCertificatePair pair;
        DateTime until;
        try
        {
            (pair, until) = TellerCertificate.ReadZip(zip, _clock().LocalDateTime);
        }
        catch (TellerSetupException problem)
        {
            return problem.Message;
        }

        _secrets.SaveCertificate(pair);
        Update(state => state with { CertificateUntil = until, CertificateTurnedDown = false });
        if (LastProblem == TellerProblems.CertificateTurnedDown)
        {
            LastProblem = null;
        }

        Raise();
        return $"Saved. Your certificate is good until {until:MMM d, yyyy}.";
    }

    /// <summary>
    /// What Teller Connect needs to link a bank, or Link again when <paramref name="enrollmentId"/> is set. Problem
    /// says which step is missing, or that the free logins are used up.
    /// </summary>
    public TellerLinkStart BeginLink(string? enrollmentId = null)
    {
        var state = State;
        if (state.ApplicationId is not { } applicationId)
        {
            return new TellerLinkStart(null, null, "Save your application ID first.");
        }

        if (!HasCertificate)
        {
            return new TellerLinkStart(null, null, "Pick your teller.zip first.");
        }

        if (enrollmentId is null && state.LoginsUsed >= TellerProblems.DevelopmentLoginLimit)
        {
            return new TellerLinkStart(null, null, TellerProblems.LoginLimitReached);
        }

        return new TellerLinkStart(applicationId, enrollmentId, null);
    }

    /// <summary>
    /// Keeps a bank Teller Connect linked, or linked again, and syncs it straight away. A new bank counts toward the
    /// 100 free logins. Linking an already linked bank again keeps its accounts and clears its problem.
    /// </summary>
    public async Task<string> FinishLinkAsync(TellerEnrollment enrollment, CancellationToken cancellationToken = default)
    {
        _secrets.SaveToken(enrollment.EnrollmentId, enrollment.AccessToken);
        var today = DateOnly.FromDateTime(_clock().LocalDateTime);
        var again = false;
        Update(state =>
        {
            var existing = state.Links.FirstOrDefault(link => link.EnrollmentId == enrollment.EnrollmentId);
            again = existing is not null;
            var link = existing is null
                ? new TellerLink(enrollment.EnrollmentId, enrollment.Institution, today)
                : existing with { Problem = null, ProblemCode = null };
            return state with
            {
                LoginsUsed = state.LoginsUsed + (again ? 0 : 1),
                Links = [.. state.Links.Where(other => other.EnrollmentId != enrollment.EnrollmentId), link],
            };
        });
        Raise();

        var synced = await SyncAsync(enrollment.EnrollmentId, cancellationToken);
        return $"{(again ? $"{enrollment.Institution} is linked again." : $"Linked {enrollment.Institution}.")} {synced}";
    }

    /// <summary>
    /// Takes a bank off: Teller is asked to stop this app's access to its accounts, then its token and link are
    /// forgotten here. Purchases and balances already in the budget stay. Offline, it's still taken off here.
    /// </summary>
    public async Task<string> RemoveLinkAsync(string enrollmentId, CancellationToken cancellationToken = default)
    {
        var link = State.Links.FirstOrDefault(found => found.EnrollmentId == enrollmentId);
        if (link is null)
        {
            return "That bank isn't linked.";
        }

        var told = true;
        if (_secrets.Token(enrollmentId) is { } token && _secrets.Certificate() is { } pair && link.Accounts.Count > 0)
        {
            try
            {
                using var connection = Open(pair);
                var client = new TellerClient(connection.Http);
                foreach (var account in link.Accounts)
                {
                    await client.RemoveAccountAsync(token, account.Id, cancellationToken);
                }
            }
            catch (Exception exception) when (exception is TellerException or CryptographicException)
            {
                _log(exception);
                told = false;
            }
        }

        _secrets.RemoveToken(enrollmentId);
        Update(state => state with { Links = [.. state.Links.Where(other => other.EnrollmentId != enrollmentId)] });
        Raise();
        return told
            ? $"Removed {link.Institution}. What it already added to the budget stays."
            : $"Removed {link.Institution} here. Teller couldn't be told, so you can also remove it in the Teller dashboard. What it already added to the budget stays.";
    }

    /// <summary>Changes the budget account a bank account counts as, from the next sync on.</summary>
    public string SetBudgetName(string accountId, string budgetName)
    {
        var name = budgetName.Trim();
        if (name.Length == 0)
        {
            return "Pick an account for it to count as.";
        }

        var found = false;
        Update(state => state with
        {
            Links = state.Links.Select(link => link with
            {
                Accounts = link.Accounts.Select(account =>
                {
                    if (account.Id != accountId)
                    {
                        return account;
                    }

                    found = true;
                    return account with { BudgetName = name };
                }).ToList(),
            }).ToList(),
        });
        Raise();
        return found ? $"Saved. It counts as {name} from the next sync." : "That account isn't linked anymore.";
    }

    /// <summary>The account names a bank account of this kind could count as, for Settings to offer.</summary>
    public IReadOnlyList<string> BudgetNamesFor(AccountKind kind) =>
        ExistingNames().Where(found => found.Kind == kind).Select(found => found.Name)
            .Concat(State.Links.SelectMany(link => link.Accounts).Where(account => account.Kind == kind).Select(account => account.BudgetName))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .Order(StringComparer.OrdinalIgnoreCase)
            .ToList();

    private IEnumerable<(string Name, AccountKind Kind)> ExistingNames()
    {
        var profiles = BankProfiles.Current;
        return _database.GetBudgetAccounts().Select(account => (account.Name, account.Kind))
            .Append((profiles.Checking.Name, AccountKind.Checking))
            .Concat(profiles.Cards.Select(card => (card.Name, AccountKind.Card)));
    }

    /// <summary>
    /// Reads every linked bank, or just one, and puts what's new in the budget. Never throws for Teller's or the
    /// network's problems: they're kept, said plainly, and tried again next time. Only one sync runs at a time, and
    /// one asked for meanwhile waits for it.
    /// </summary>
    public async Task<string> SyncAsync(string? onlyEnrollmentId = null, CancellationToken cancellationToken = default)
    {
        await _syncing.WaitAsync(cancellationToken);
        try
        {
            Raise();
            return await SyncOnceAsync(onlyEnrollmentId, cancellationToken);
        }
        finally
        {
            _syncing.Release();
            Raise();
        }
    }

    private async Task<string> SyncOnceAsync(string? onlyEnrollmentId, CancellationToken cancellationToken)
    {
        var links = State.Links.Where(link => onlyEnrollmentId is null || link.EnrollmentId == onlyEnrollmentId).ToList();
        if (links.Count == 0)
        {
            return "";
        }

        // A bank linked before the phones were told of it, or a list a restored backup put back, is right from here on.
        Update(state => state);

        // Teller still has it all next time, so nothing is missed by waiting.
        if (BankProfiles.Current.Problem is not null)
        {
            return Stop(BankProfiles.Waits, certificate: false);
        }

        if (_secrets.Certificate() is not { } pair)
        {
            return "Pick your teller.zip first.";
        }

        Connection connection;
        try
        {
            connection = Open(pair);
        }
        catch (CryptographicException exception)
        {
            _log(exception);
            return Stop(TellerProblems.CertificateTurnedDown, certificate: true);
        }

        using (connection)
        {
            var client = new TellerClient(connection.Http);
            var added = 0;
            var problems = new List<string>();
            foreach (var link in links)
            {
                if (_secrets.Token(link.EnrollmentId) is not { } token)
                {
                    SaveLink(link with { Problem = TellerProblemKind.LinkAgain, ProblemCode = null });
                    problems.Add(TellerProblems.Describe(TellerProblemKind.LinkAgain, null, link.Institution));
                    continue;
                }

                try
                {
                    added += await SyncLinkAsync(client, link, token, cancellationToken);
                }
                catch (TellerException problem) when (problem.Kind is TellerProblemKind.Offline or TellerProblemKind.Certificate)
                {
                    _log(problem);
                    return Stop(problem.Kind == TellerProblemKind.Offline ? TellerProblems.Offline : TellerProblems.CertificateTurnedDown, problem.Kind == TellerProblemKind.Certificate);
                }
                catch (TellerException problem)
                {
                    _log(problem);
                    var failed = (State.Links.FirstOrDefault(found => found.EnrollmentId == link.EnrollmentId) ?? link) with { Problem = problem.Kind, ProblemCode = problem.Code };
                    SaveLink(failed);
                    problems.Add(failed.ProblemText!);
                }
            }

            LastProblem = null;
            Update(state => state with { CertificateTurnedDown = false });
            SendLinkedNamesAgain();
            foreach (var confirmed in _database.TakeTransferAlerts(DateOnly.FromDateTime(_clock().LocalDateTime)))
            {
                TransferConfirmed?.Invoke(confirmed);
            }

            var outcome = added switch
            {
                0 => "Synced. Nothing new.",
                1 => "Synced. 1 new purchase.",
                _ => $"Synced. {added} new purchases.",
            };
            return problems.Count == 0 ? outcome : $"{outcome} {string.Join(" ", problems)}";
        }
    }

    private string Stop(string problem, bool certificate)
    {
        LastProblem = problem;
        if (certificate)
        {
            Update(state => state with { CertificateTurnedDown = true });
        }

        return problem;
    }

    /// <summary>
    /// Saves what a sync found for one bank. What each account counts as is taken from what's saved at that moment,
    /// since Settings can change it while a sync is reading the bank.
    /// </summary>
    private void SaveLink(TellerLink link) =>
        Update(state => state with
        {
            Links = state.Links.Select(saved => saved.EnrollmentId != link.EnrollmentId ? saved : link with
            {
                Accounts = link.Accounts
                    .Select(account => saved.Accounts.FirstOrDefault(current => current.Id == account.Id) is { } current ? account with { BudgetName = current.BudgetName } : account)
                    .ToList(),
            }).ToList(),
        });

    /// <summary>
    /// Remembers what one account has pending as soon as it's read, since the bank is only saved once every account in
    /// it was read, and one that never can be would leave this one's pending charges unknown. An account that isn't
    /// saved yet waits for its bank.
    /// </summary>
    private void SavePending(string accountId, IReadOnlyList<string> pending) =>
        Update(state => state with
        {
            Links = state.Links.Select(link => link with
            {
                Accounts = link.Accounts.Select(account => account.Id == accountId ? account with { Pending = pending } : account).ToList(),
            }).ToList(),
        });

    /// <summary>One bank: its accounts, then each one's transactions and balance. Returns how many purchases were new.</summary>
    private async Task<int> SyncLinkAsync(TellerClient client, TellerLink link, string token, CancellationToken cancellationToken)
    {
        var now = _clock();
        var today = DateOnly.FromDateTime(now.LocalDateTime);
        var accounts = await client.GetAccountsAsync(token, cancellationToken);
        var known = link.Accounts.ToDictionary(account => account.Id, StringComparer.Ordinal);
        var taken = State.Links.Where(other => other.EnrollmentId != link.EnrollmentId).SelectMany(other => other.Accounts).Select(account => account.BudgetName).ToList();
        var kept = new List<TellerLinkedAccount>();
        var added = 0;

        // An account the bank gives no list of transactions for has no pending charges to remember. Left unknown, it
        // would keep another account that counts as the same card from ever settling its own.
        var unlisted = accounts.Where(account => !account.HasTransactions).Select(account => account.Id).ToHashSet(StringComparer.Ordinal);
        foreach (var account in accounts.Where(account => account.Open))
        {
            if (TellerMapping.KindOf(account) is not { } kind)
            {
                continue;
            }

            var linked = known.GetValueOrDefault(account.Id)
                ?? new TellerLinkedAccount(account.Id, TellerMapping.Label(account), kind, TellerMapping.DefaultName(account, kind, ExistingNames(), taken));
            taken.Add(linked.BudgetName);
            IReadOnlyList<CheckingRow> deposits = [];
            try
            {
                if (kind != AccountKind.Savings && account.HasTransactions)
                {
                    var from = linked.SyncedThrough is { } through ? through.AddDays(-OverlapDays) : today.AddDays(-FirstLookBackDays);
                    var transactions = await client.GetTransactionsAsync(token, account.Id, from, cancellationToken);
                    var mapped = TellerMapping.Map(kind, linked.BudgetName, transactions);

                    // Purchases go in before the balance is set, so the balance, set after them, is taken to hold them.
                    // An account that counted as this one until a Change may still have charges pending under its name.
                    var others = State.Links.SelectMany(other => other.Accounts)
                        .Where(other => other.Id != account.Id && other.Kind != AccountKind.Savings)
                        .Select(other => (
                            IsSame: string.Equals(other.BudgetName, linked.BudgetName, StringComparison.OrdinalIgnoreCase),
                            Pending: unlisted.Contains(other.Id) ? Array.Empty<string>() : (kept.FirstOrDefault(done => done.Id == other.Id) ?? other).Pending))
                        .ToList();
                    var elsewhere = others.Any(other => other is { IsSame: true, Pending: null }) ? null : others.SelectMany(other => other.Pending ?? []).ToHashSet(StringComparer.Ordinal);
                    added += _database.ImportBankPurchases(linked.BudgetName, mapped.Purchases, from, elsewhere, linked.Pending).Added;

                    // An empty answer drops nothing, so what was pending still is.
                    if (mapped.Purchases.Count > 0 || linked.Pending is null)
                    {
                        linked = linked with { Pending = mapped.Purchases.Where(row => row.Pending).Select(row => row.Id).ToList() };
                        SavePending(account.Id, linked.Pending);
                    }

                    foreach (var card in mapped.CardPayments.GroupBy(payment => payment.Card, StringComparer.OrdinalIgnoreCase))
                    {
                        _database.AddBankCardPayments(card.Key, card.Select(payment => (payment.Id, payment.Payment)).ToList());
                    }

                    // Never taken as a repayment: the Budget page asks what each one was.
                    foreach (var money in mapped.AppMoney)
                    {
                        _database.AddPaymentAppMoney(money);
                    }

                    if (kind == AccountKind.Checking)
                    {
                        _database.RecordBankTransfers(mapped.Transfers, today, mapped.Pending);
                        deposits = mapped.Deposits;
                    }
                }

                if (!account.HasTransactions && kind != AccountKind.Savings)
                {
                    linked = linked with { Pending = [] };
                }

                if (account.HasBalances)
                {
                    var balance = await client.GetBalancesAsync(token, account.Id, cancellationToken);
                    if (TellerMapping.BalanceCents(kind, balance) is { } cents)
                    {
                        _database.SetBalanceFromBank(linked.BudgetName, kind, cents, _clock());

                        // Read after the transactions, so this balance holds every paycheck among them, and only now
                        // can the forecast stop expecting one.
                        _database.ConfirmBankDeposits(deposits);
                    }
                }

                kept.Add(linked with { SyncedThrough = today });
            }
            catch (TellerException problem) when (problem.Kind == TellerProblemKind.Closed)
            {
                // A closed account is left out, and the bank's other accounts carry on.
            }
        }

        SaveLink(link with
        {
            Institution = accounts.FirstOrDefault()?.Institution ?? link.Institution,
            SyncedAt = now,
            Problem = null,
            ProblemCode = null,
            Accounts = kept,
        });
        return added;
    }

    /// <summary>One line for the Connections list and the Budget section. Tokens and keys are never in it.</summary>
    public string Describe()
    {
        var state = State;
        if (state.Links.Count == 0)
        {
            return state.ApplicationId is null || !HasCertificate ? NotSetUp : ReadyToLink;
        }

        if (LastProblem is { } problem)
        {
            return problem;
        }

        if (state.CertificateTurnedDown)
        {
            return TellerProblems.CertificateTurnedDown;
        }

        var troubled = state.Links.Where(link => link.Problem is not null).Select(link => link.ProblemText!).ToList();
        var count = state.Links.Count == 1 ? "1 bank" : $"{state.Links.Count} banks";
        var last = state.Links.Select(link => link.SyncedAt).Max();
        var when = last is { } at ? $" Last synced {at.LocalDateTime.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture)}." : "";
        return troubled.Count == 0
            ? $"Linked to {count}. It syncs every few hours while Waypoint is open.{when}"
            : $"Linked to {count}.{when} {string.Join(" ", troubled)}";
    }

    /// <summary>The client and, outside tests, the certificate it holds, disposed together.</summary>
    private sealed class Connection(HttpClient http, IDisposable? certificate) : IDisposable
    {
        public HttpClient Http { get; } = http;

        public void Dispose()
        {
            Http.Dispose();
            certificate?.Dispose();
        }
    }

    private Connection Open(TellerCertificatePair pair)
    {
        if (_handler is not null)
        {
            return new Connection(new HttpClient(_handler(), disposeHandler: true), null);
        }

        var certificate = TellerCertificate.Load(pair);
        return new Connection(TellerCertificate.CreateHttp(certificate), certificate);
    }
}
