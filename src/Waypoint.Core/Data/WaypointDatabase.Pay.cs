using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    private const string MainPayLabel = "Paycheck";
    private const string WaitHoursKey = "wait_hours";
    private const string HourlyRateKey = "hourly_rate";
    private const decimal MaxHourlyRate = 1000m;

    // Transfers and investment moves can look like a paycheck, so they never confirm one.
    private static bool IsNotPay(string description) =>
        description.Contains("TRANSFER", StringComparison.OrdinalIgnoreCase)
        || BankProfiles.Current.PaymentApp.Mentions(description)
        || CheckingImport.IsBrokerageDeposit(description);

    public IReadOnlyList<PayDeposit> GetPayDeposits()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT label, due_on, received_on, cents, typed_key FROM pay_deposits ORDER BY received_on";

        var deposits = new List<PayDeposit>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            deposits.Add(new PayDeposit(
                reader.GetString(0),
                DateOnly.Parse(reader.GetString(1), CultureInfo.InvariantCulture),
                DateOnly.Parse(reader.GetString(2), CultureInfo.InvariantCulture),
                reader.GetInt64(3),
                !reader.IsDBNull(4)));
        }

        return deposits;
    }

    /// <summary>
    /// The schedule plus any open repeating to-do that carries an amount, on the day it's due and each time it repeats
    /// after that (<see cref="BudgetMath.RepeatDates"/>). A to-do with the
    /// same name as a bill on the schedule is that bill, so it isn't counted twice. Once an hourly rate is set, the main
    /// paycheck is estimated from the shifts in each pay period (<see cref="GetPayShifts"/>), and keeps its flat amount for a period with none.
    /// Without one it keeps the flat amount, since a made-up rate would be a made-up paycheck. A transfer already seen
    /// leaving checking ahead of its date is left out for that date, since the balance is already down by it.
    /// A bill that fell due today, or since its balance was set, and that no bank has shown paid is marked as still
    /// owed (<see cref="DueNow.Bills"/>), and so is an open to-do that's due or overdue, which is unpaid until it's checked off.
    /// </summary>
    public IReadOnlyList<ScheduledItem> GetForecastSchedule(DateOnly? today = null)
    {
        var day = today ?? DateOnly.FromDateTime(DateTime.Now);
        var saved = GetSchedule();
        var main = MainPaycheck(saved);
        var rate = GetHourlyRate();
        var numbers = GetMoneyNumbers();
        var sent = saved.Any(TransferCheck.Watches)
            ? TransferCheck.SeenEarly(day, saved, GetScheduleAddedOn(), GetTransferSightings(day.AddDays(-TransferCheck.LookBackDays - 7)))
            : new Dictionary<long, IReadOnlySet<DateOnly>>();
        var schedule = saved
            .Select(item => main is not null && item.Id == main.Id && rate is { } perHour ? PayEstimate.WithEstimates(item, day, BudgetMath.ForecastDays, perHour, numbers, GetPayShifts()) : item)
            .Select(item => sent.TryGetValue(item.Id, out var dates) ? item with { Sent = dates } : item)
            .ToList();
        var billNames = schedule.Where(item => item.IsBill).Select(item => item.Label).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var toDos = GetBillToDos();
        var bills = GetOpenItems()
            .Where(item => item is { Source: ItemSource.Capture, Recurs: not null, DueDate: not null, AmountCents: > 0 } && toDos.ContainsKey(item.Id) && !billNames.Contains(item.Title))
            .Select(item => new ScheduledItem(item.Title, -item.AmountCents!.Value, [], Pattern: PayPattern.Once, Anchor: item.DueDate,
                Dates: BudgetMath.RepeatDates(item.Recurs!, item.DueDate!.Value, toDos[item.Id], day),
                Owed: item.DueDate <= day ? new HashSet<DateOnly> { item.DueDate!.Value } : null));
        return DueNow.Bills(day, schedule.Concat(bills).ToList(), GetBudgetAccounts(), GetPaidRows(day));
    }

    /// <summary>
    /// The open to-dos that can be bills, each with its usual date when it was moved off it: the kinds the phones
    /// count (BudgetStore.OPEN_KINDS), and none that was deleted. A shopping item or a note with an amount is no bill.
    /// </summary>
    private Dictionary<long, DateOnly?> GetBillToDos()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT id, usual_date FROM items
            WHERE done = 0 AND canceled = 0 AND kind IN ('Task', 'Reminder', 'Deadline', 'Exam', 'Event') AND recurrence IS NOT NULL AND amount_cents > 0
            """;
        var toDos = new Dictionary<long, DateOnly?>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            toDos[reader.GetInt64(0)] = reader.IsDBNull(1) ? null : DateOnly.Parse(reader.GetString(1), CultureInfo.InvariantCulture);
        }

        return toDos;
    }

    /// <summary>
    /// What the banks have shown in the last few weeks, through a day, for <see cref="DueNow"/>: rows going out in
    /// checking's exports, what bank sync saw leave checking or waiting to (its debit card purchases too), payments to each card, and
    /// the purchases on each card as the card's balance counts them. A checking row that's a payment to a card, the same
    /// cents as one within a few days, is left to the card's payments.
    /// </summary>
    private PaidRows GetPaidRows(DateOnly today)
    {
        var accounts = GetBudgetAccounts();
        var from = today.AddDays(-DueNow.RowDays);
        var seen = GetBankTransfers();
        var waiting = (seen.Pending ?? []).Where(row => row.On >= from && row.On <= today).ToList();
        var synced = seen.Rows.Where(row => row.Cents > 0 && row.On >= from && row.On <= today).Select(row => new PaidRow(row.On, row.Cents))
            .Concat(waiting.Where(row => row.Card is null).Select(row => new PaidRow(row.On, row.Cents)))
            .ToList();
        var exported = new List<PaidRow>();
        var payments = waiting.Where(row => row.Card is not null).Select(row => new PaidRow(row.On, row.Cents, row.Card)).ToList();
        var charges = new List<PaidRow>();

        using var lease = Connect(out var connection);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"""
                SELECT posted_on, -cents, NULL, 0 FROM checking_activity a
                WHERE cents < 0 AND posted_on >= $from AND posted_on <= $today AND import_key NOT LIKE 'typed|%' AND import_key NOT LIKE 'alert|%'
                  AND NOT EXISTS (SELECT 1 FROM card_payments p WHERE p.cents = -a.cents AND abs(julianday(p.paid_on) - julianday(a.posted_on)) <= {PaymentMatchDays})
                UNION ALL
                SELECT paid_on, cents, account, 1 FROM card_payments WHERE paid_on >= $from AND paid_on <= $today
                """;
            command.Parameters.AddWithValue("$from", Day(from));
            command.Parameters.AddWithValue("$today", Day(today));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                var row = new PaidRow(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetInt64(1), reader.IsDBNull(2) ? null : reader.GetString(2));
                (reader.GetInt64(3) == 0 ? exported : payments).Add(row);
            }
        }

        // A debit card purchase bank sync brought is money out of checking too. One from an export is already among its rows.
        foreach (var account in accounts.Where(account => account.Kind is AccountKind.Card or AccountKind.Checking))
        {
            using var command = connection.CreateCommand();
            command.CommandText = $"""
                SELECT i.due_date, i.amount_cents FROM items i JOIN captures c ON c.id = i.capture_id
                WHERE c.text = $source AND i.kind = 'Expense' AND i.canceled = 0 AND i.amount_cents > 0 AND i.due_date >= $from AND i.due_date <= $today
                  AND {OnCardSql("i")} AND ($card OR i.import_key LIKE $synced)
                """;
            command.Parameters.AddWithValue("$source", $"{SpendingRow.ImportedPrefix}{account.Name}");
            command.Parameters.AddWithValue("$from", Day(from));
            command.Parameters.AddWithValue("$today", Day(today));
            command.Parameters.AddWithValue("$card", account.Kind == AccountKind.Card);
            command.Parameters.AddWithValue("$synced", $"{BankKeyPrefix}%");
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                var day = DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture);
                (account.Kind == AccountKind.Card ? charges : synced).Add(account.Kind == AccountKind.Card ? new PaidRow(day, reader.GetInt64(1), account.Name) : new PaidRow(day, reader.GetInt64(1)));
            }
        }

        return new PaidRows(exported, synced, payments, charges);
    }

    /// <summary>
    /// A day's shifts as pay counts them: typed hours, and the shifts in calendars set to Usually Work shift
    /// (<see cref="PayShifts"/>). No other calendar's count, whatever a correction calls its events.
    /// </summary>
    private Func<DateOnly, IReadOnlyList<WorkShift>> GetPayShifts() =>
        GetWorkCalendarShifts() is { Count: > 0 } calendar ? PayShifts.Join(calendar, date => (GetShifts(date), HasDatedHours(date))) : GetShifts;

    private List<WorkCalendarShift> GetWorkCalendarShifts()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        // A shift checked off was worked, so it stays. A hidden, canceled or all-day one doesn't count.
        command.CommandText = """
            SELECT c.name, e.due_at, e.ends_at
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.removed_at IS NULL AND c.usually = 'Shift'
            WHERE e.type = 'Shift' AND e.hidden = 0 AND e.canceled = 0 AND e.due_at IS NOT NULL AND e.ends_at IS NOT NULL AND e.due_override IS NULL
            ORDER BY c.position, c.id, e.id
            """;
        var shifts = new List<WorkCalendarShift>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            shifts.Add(new WorkCalendarShift(
                reader.GetString(0),
                DateTimeOffset.Parse(reader.GetString(1), CultureInfo.InvariantCulture).LocalDateTime,
                DateTimeOffset.Parse(reader.GetString(2), CultureInfo.InvariantCulture).LocalDateTime));
        }

        return shifts;
    }

    /// <summary>Whether a date has hours typed for it alone, a day off included.</summary>
    private bool HasDatedHours(DateOnly date)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT EXISTS (SELECT 1 FROM work_dates WHERE work_date = $date)";
        command.Parameters.AddWithValue("$date", Day(date));
        return (long)command.ExecuteScalar()! != 0;
    }

    public OpReply SetPaySchedule(string? pattern, IReadOnlyList<string> days, long? cents, DateTime? next)
    {
        var current = MainPaycheck();
        var anchor = next is { } date ? DateOnly.FromDateTime(date) : (DateOnly?)null;
        var dayNumbers = days.Select(day => int.TryParse(day, out var number) ? number : 0).Where(day => day is >= 1 and <= 31).ToArray();

        PayPattern kind;
        switch (pattern?.Trim().ToLowerInvariant())
        {
            case "weekly":
            case "biweekly":
                kind = pattern.Trim().Equals("weekly", StringComparison.OrdinalIgnoreCase) ? PayPattern.Weekly : PayPattern.Biweekly;
                if (anchor is null)
                {
                    return new OpReply("What date is your next payday?", true);
                }

                // Saved back as the form showed it, the date is this schedule's own payday, so the weekday stays.
                anchor = current is { Anchor: not null } && current.Pattern == kind && IsOwnPayday(current, anchor.Value) ? current.Anchor : anchor;
                dayNumbers = [];
                break;
            case "twice_monthly":
                kind = PayPattern.MonthDays;
                if (dayNumbers.Length != 2)
                {
                    return new OpReply("Which two days of the month do you get paid?", true);
                }

                anchor = null;
                break;
            case "monthly":
                kind = PayPattern.MonthDays;
                // The 29th the form shows in February for a payday on the 31st is still the 31st.
                dayNumbers = dayNumbers.Length == 1 ? dayNumbers
                    : anchor is not { } first ? []
                    : current is { Pattern: PayPattern.MonthDays, Days.Length: 1 } && IsOwnPayday(current, first) ? current.Days
                    : [first.Day];
                if (dayNumbers.Length != 1)
                {
                    return new OpReply("Which day of the month do you get paid?", true);
                }

                anchor = null;
                break;
            default:
                return new OpReply("How often do you get paid: weekly, every other week, twice a month, or monthly?", true);
        }

        if ((cents ?? current?.AmountCents) is not { } amount)
        {
            return new OpReply("About how much is each paycheck?", true);
        }

        var item = new ScheduledItem(current?.Label ?? MainPayLabel, amount, dayNumbers, current?.EarlierOnWeekend ?? true, kind, anchor, current?.Id ?? 0);
        // The new schedule and clearing the old one's pay dates land together, so neither is kept without the other.
        using (Connect(out var connection))
        using (var transaction = Begin(connection))
        {
            SavePaycheck(connection, item);
            ClearPayCalendar(connection, item.Id);
            transaction.Commit();
        }

        var today = DateOnly.FromDateTime(DateTime.Now);
        return new OpReply($"{item.Label} is now {Briefing.Money(amount)} {Cadence(item)}, next expected {ShortDate(BudgetMath.NextOccurrence(item, today) ?? today)}");
    }

    /// <summary>
    /// Whether a date is one of this schedule's own paydays as the pay form shows them: where a payday lands once it has
    /// moved earlier for a weekend or a bank holiday, or a monthly one's usual day, which is the last day of a month too
    /// short for it. Only a date the person changed is anything else, and only that moves the schedule. The pay
    /// calendar doesn't count, since saving the schedule clears it.
    /// </summary>
    private static bool IsOwnPayday(ScheduledItem pay, DateOnly date) =>
        BudgetMath.Falls(pay with { Dates = null }, date)
        || (pay is { Pattern: PayPattern.MonthDays, Days.Length: 1 } && BudgetMath.OnDay(date.Year, date.Month, pay.Days[0]) == date);

    public OpReply SetPayAmount(long? cents)
    {
        if (cents is not { } amount)
        {
            return new OpReply("About how much is each paycheck?", true);
        }

        if (MainPaycheck() is not { } current)
        {
            // A calendar waiting on its amount is the schedule this answers.
            if (GetPayProposal(DateTime.Now) is { } proposal)
            {
                return ProposePayDates(proposal with { AmountCents = amount }, DateTime.Now);
            }

            return new OpReply("How often do you get paid: weekly, every other week, twice a month, or monthly?", true);
        }

        SavePaycheck(current with { AmountCents = amount });
        return new OpReply($"{current.Label} is now {Briefing.Money(amount)}");
    }

    /// <summary>An irregular deposit, expected once.</summary>
    public OpReply AddExpectedDeposit(string? name, long? cents, DateTime? at)
    {
        if (cents is not { } amount || at is not { } date)
        {
            return new OpReply("How much is coming, and on what date?", true);
        }

        var day = DateOnly.FromDateTime(date);
        var label = name ?? "Deposit";
        AddScheduledItem(new ScheduledItem(label, amount, [], Pattern: PayPattern.Once, Anchor: day));
        return new OpReply($"Expecting {Briefing.Money(amount)} from {label} on {ShortDate(day)}");
    }

    /// <summary>
    /// "I got paid" with no export yet. It raises checking through a typed row, which the real
    /// deposit replaces when it's imported, so the money only counts once. The row carries the moment it was typed
    /// (<see cref="BudgetMath.TypedPay"/>), so one typed on the day checking's balance was set, after it was set,
    /// still counts, and stops counting when the balance is set again.
    /// </summary>
    public OpReply ConfirmPayTyped(long? cents, DateOnly today, DateTime? now = null)
    {
        var at = now ?? DateTime.Now;
        var typedAt = DateOnly.FromDateTime(at) == today ? at : (DateTime?)null;
        var match = IncomeNear(GetSchedule(), today)
            .Select(item => (Item: item, Due: BudgetMath.ExpectedNear(item, today, null)))
            .Where(entry => entry.Due is not null)
            .OrderBy(entry => Math.Abs(entry.Due!.Value.DayNumber - today.DayNumber))
            .FirstOrDefault();
        if (match.Item is not { } item)
        {
            return new OpReply("I don't see a paycheck expected around now. If it's other income, tell me where it came from.", true);
        }

        var due = match.Due!.Value;
        if (GetPayDeposits().Any(deposit => deposit.Label == item.Label && deposit.DueOn == due))
        {
            return new OpReply($"Your {ShortDate(due)} {item.Label.ToLowerInvariant()} is already counted");
        }

        var amount = cents ?? item.AmountOn(due);
        var key = $"typed|{item.Label}|{due:O}";

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using (var activity = connection.CreateCommand())
        {
            activity.CommandText = "INSERT OR IGNORE INTO checking_activity (import_key, posted_on, description, cents) VALUES ($key, $date, $description, $cents)";
            activity.Parameters.AddWithValue("$key", key);
            activity.Parameters.AddWithValue("$date", today.ToString("O", CultureInfo.InvariantCulture));
            activity.Parameters.AddWithValue("$description", BudgetMath.TypedPay(item.Label, typedAt));
            activity.Parameters.AddWithValue("$cents", amount);
            activity.ExecuteNonQuery();
        }

        RecordDeposit(connection, item.Label, due, today, amount, key);
        transaction.Commit();
        return new OpReply($"Got it, {Briefing.Money(amount)} {item.Label.ToLowerInvariant()} counted");
    }

    /// <summary>What Until payday and "when do I get paid" say before there's a schedule, with the two ways to add one.</summary>
    public const string NoPaySchedule = "No pay schedule yet. Add one with + and Pay schedule on Budget.";

    /// <summary>
    /// The next paycheck first, with where its amount comes from, then how paydays are worked out and the last one
    /// that arrived.
    /// </summary>
    public string DescribePay(DateOnly today)
    {
        if (MainPaycheck() is not { } pay)
        {
            return NoPaySchedule;
        }

        var deposits = GetPayDeposits();
        var estimated = GetForecastSchedule(today).FirstOrDefault(item => item.Id == pay.Id) ?? pay;
        // One short line to read, then how it's worked out after a blank line, which the page shows smaller.
        string next;
        var how = "";
        if (BudgetMath.NextOccurrence(pay, today.AddDays(1), deposits) is not { } date)
        {
            next = $"{pay.Label}: about {Briefing.Money(pay.AmountCents)}.";
        }
        else if (estimated.Amounts?.ContainsKey(date) == true && GetHourlyRate() is { } rate)
        {
            next = $"Next pay: about {WholeDollars(estimated.AmountOn(date))} on {date.ToString("ddd, MMM d", CultureInfo.InvariantCulture)}.";
            how = $"How this is worked out: from your shifts at {Briefing.Money((long)(rate * 100))} an hour."
                + (PayEstimate.Explain(pay, date, rate, GetMoneyNumbers(), GetPayShifts()) is { } explained ? $" {explained}" : "") + " ";
        }
        else
        {
            next = $"Next pay: about {Briefing.Money(pay.AmountCents)} on {date.ToString("ddd, MMM d", CultureInfo.InvariantCulture)}.";
        }

        var cadence = pay.Dates is { Count: > 0 } dates && dates[^1] >= today
            ? $"Paydays are from your pay calendar through {ShortDate(dates[^1])}."
            : $"Paid {Cadence(pay)}.";
        var last = deposits.LastOrDefault(deposit => deposit.Label == pay.Label) is { } deposit
            ? $" Last confirmed {ShortDate(deposit.ReceivedOn)}, {Briefing.Money(deposit.Cents)}."
            : "";
        return $"{next}\n\n{how}{cadence}{last}";
    }

    /// <summary>
    /// The main paycheck as the pay schedule form starts out, or null with none yet. The rate is set when the next
    /// paycheck is estimated from shifts, so the form can say the amount is only the fallback.
    /// </summary>
    public PayScheduleForm? GetPayScheduleForm(DateOnly today)
    {
        if (MainPaycheck() is not { } pay)
        {
            return null;
        }

        var deposits = GetPayDeposits();
        var next = BudgetMath.NextOccurrence(pay, today.AddDays(1), deposits);
        var pattern = pay.Pattern switch
        {
            PayPattern.Weekly => "weekly",
            PayPattern.Biweekly => "biweekly",
            PayPattern.MonthDays when pay.Days.Length == 2 => "twice_monthly",
            PayPattern.MonthDays when pay.Days.Length == 1 => "monthly",
            _ => null,
        };

        // A monthly payday that moved earlier for a weekend still means its usual day of the month.
        // One moved back past the start of the month, like the 1st paid on the Friday before, belongs to the next month.
        if (pattern == "monthly" && next is { } moved)
        {
            var month = moved.Day > pay.Days[0] ? moved.AddMonths(1) : moved;
            var day = Math.Min(pay.Days[0], DateTime.DaysInMonth(month.Year, month.Month));
            next = new DateOnly(month.Year, month.Month, day);
        }

        var estimated = next is { } date && GetForecastSchedule(today).FirstOrDefault(item => item.Id == pay.Id)?.Amounts?.ContainsKey(date) == true;
        var calendar = pay.Dates is { Count: > 0 } dates && dates[^1] >= today ? dates[^1] : (DateOnly?)null;
        return new PayScheduleForm(pattern, pay.Days, next, pay.AmountCents, estimated ? GetHourlyRate() : null, calendar);
    }

    public OpReply CheckAffordable(long? cents, string? card, DateOnly today)
    {
        if (cents is not { } price)
        {
            return new OpReply("How much is it?", true);
        }

        var accounts = GetCurrentAccounts(today);
        var checking = accounts.FirstOrDefault(account => account.Kind == AccountKind.Checking);
        var answer = AffordCheck.Check(new AffordRequest(
            price,
            today,
            checking,
            checking is null ? null : LastCheckingSeen(checking),
            GetForecastSchedule(today),
            accounts.Where(account => account.Kind == AccountKind.Card).ToList(),
            GetPayDeposits(),
            card,
            accounts.FirstOrDefault(account => account.Kind == AccountKind.Cushion),
            GetSafeToSpend(today),
            GetSavingsGoalStatus(today),
            GetMoneyNumbers()));
        return new OpReply(answer.Text, true);
    }

    /// <summary>An estimate to the nearest dollar, since its cents would claim more than is known.</summary>
    private static string WholeDollars(long cents) => Math.Round(cents / 100m, MidpointRounding.AwayFromZero).ToString("$#,##0", CultureInfo.InvariantCulture);

    /// <summary>
    /// Dollars an hour, which paychecks are estimated from when there are shifts to go on, or null until the user sets
    /// one under Work hours.
    /// </summary>
    public decimal? GetHourlyRate() =>
        GetPreference(HourlyRateKey) is { } text && decimal.TryParse(text, NumberStyles.Number, CultureInfo.InvariantCulture, out var rate) && rate > 0
            ? rate
            : null;

    public OpReply SetHourlyRate(decimal? dollars)
    {
        if (dollars is not > 0 || dollars > MaxHourlyRate)
        {
            return new OpReply("How much do you make an hour?", true);
        }

        var rate = Math.Round(dollars.Value, 2);
        SetPreference(HourlyRateKey, rate.ToString(CultureInfo.InvariantCulture));
        return new OpReply($"Hourly rate is now {Briefing.Money((long)(rate * 100))}. Paychecks are estimated from your shifts at that rate.");
    }

    /// <summary>The take-home share, days to payday, checking minimum and cushion target in use: the usual ones until they're set.</summary>
    public MoneyNumbers GetMoneyNumbers() => MoneyNumbers.Read(GetPreference);

    /// <summary>Saves what was typed for one of the money numbers. An emptied box goes back to the usual number.</summary>
    public OpReply SetMoneyNumber(MoneyNumber which, string typed)
    {
        var number = MoneyNumbers.Typed(which, typed);
        // A blank is only written over a number that was set, so clearing an untouched box saves nothing.
        if (number.Value is { } value && (value.Length > 0 || GetPreference(MoneyNumbers.Key(which)) is { Length: > 0 }))
        {
            SetPreference(MoneyNumbers.Key(which), value);
        }

        return new OpReply(number.Text, number.Value is null);
    }

    public int GetDefaultWaitHours() =>
        GetPreference(WaitHoursKey) is { } text && int.TryParse(text, CultureInfo.InvariantCulture, out var hours) ? hours : BudgetMath.WaitHours;

    public OpReply SetDefaultWaitHours(string? text)
    {
        if (!int.TryParse(text, CultureInfo.InvariantCulture, out var hours) || hours <= 0)
        {
            return new OpReply("How many hours should the wait list wait?", true);
        }

        if (hours > BudgetMath.MaxWaitHours)
        {
            return new OpReply(BudgetMath.WaitTooLong, true);
        }

        SetPreference(WaitHoursKey, hours.ToString(CultureInfo.InvariantCulture));
        return new OpReply($"New wait list items will wait {hours} hours");
    }

    /// <summary>Waits that just ended, each returned once, whether or not anything comes of it.</summary>
    public IReadOnlyList<WaitItem> TakeWaitCheckIns(DateTime now)
    {
        var ready = GetWaitList().Where(item => item.ReadyAt <= now).ToList();
        if (ready.Count == 0)
        {
            return ready;
        }

        var unchecked_ = new List<WaitItem>();
        using var lease = Connect(out var connection);
        foreach (var item in ready)
        {
            using var command = connection.CreateCommand();
            command.CommandText = "UPDATE wait_list SET checked_in = 1 WHERE id = $id AND checked_in = 0";
            command.Parameters.AddWithValue("$id", item.Id);
            if (command.ExecuteNonQuery() > 0)
            {
                unchecked_.Add(item);
            }
        }

        return unchecked_;
    }

    public IReadOnlyList<string> GetSpendingPatterns(DateOnly today)
    {
        var month = new DateOnly(today.Year, today.Month, 1);
        var recent = today.AddDays(-31);
        return BudgetCoach.Patterns(today, GetCategories(), GetSpending(recent < month ? recent : month, today));
    }

    private static string Cadence(ScheduledItem item) => item.Pattern switch
    {
        PayPattern.Weekly => "every week",
        PayPattern.Biweekly => "every other week",
        PayPattern.Once => "once",
        _ when item.Days.Length == 0 => "every month",
        _ => $"on the {string.Join(" and ", item.Days.Select(Ordinal))} of each month",
    };

    /// <summary>A day of the month as it's said: 1st, 2nd, 3rd, 11th, 22nd.</summary>
    internal static string Ordinal(int day) =>
        day + (day % 100 is 11 or 12 or 13 ? "th" : (day % 10) switch { 1 => "st", 2 => "nd", 3 => "rd", _ => "th" });

    private static void SettleWait(SqliteConnection connection, long id, string decision)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE wait_list SET decision = $decision WHERE id = $id";
        command.Parameters.AddWithValue("$decision", decision);
        command.Parameters.AddWithValue("$id", id);
        command.ExecuteNonQuery();
    }

    private static void RecordDeposit(SqliteConnection connection, string label, DateOnly due, DateOnly received, long cents, string? typedKey)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO pay_deposits (label, due_on, received_on, cents, typed_key) VALUES ($label, $due, $received, $cents, $typed)
            ON CONFLICT (label, due_on) DO UPDATE SET received_on = excluded.received_on, cents = excluded.cents, typed_key = excluded.typed_key
            """;
        command.Parameters.AddWithValue("$label", label);
        command.Parameters.AddWithValue("$due", due.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$received", received.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$cents", cents);
        command.Parameters.AddWithValue("$typed", (object?)typedKey ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    private ScheduledItem? MainPaycheck() => MainPaycheck(GetSchedule());

    private static ScheduledItem? MainPaycheck(IReadOnlyList<ScheduledItem> schedule)
    {
        var income = schedule.Where(item => item.AmountCents > 0 && item.Pattern != PayPattern.Once).ToList();
        return income.FirstOrDefault(item => item.Label.Contains("pay", StringComparison.OrdinalIgnoreCase)) ?? income.FirstOrDefault();
    }

    /// <summary>Changes the main paycheck in place, so there's never a second one.</summary>
    private void SavePaycheck(ScheduledItem item)
    {
        using var lease = Connect(out var connection);
        SavePaycheck(connection, item);
    }

    private static void SavePaycheck(SqliteConnection connection, ScheduledItem item)
    {
        if (item.Id == 0)
        {
            AddScheduledItem(connection, item);
            return;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE budget_schedule SET amount_cents = $amount, days = $days, pattern = $pattern, anchor = $anchor WHERE id = $id";
        command.Parameters.AddWithValue("$amount", item.AmountCents);
        command.Parameters.AddWithValue("$days", string.Join(',', item.Days));
        command.Parameters.AddWithValue("$pattern", item.Pattern.ToString());
        command.Parameters.AddWithValue("$anchor", (object?)item.Anchor?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$id", item.Id);
        command.ExecuteNonQuery();
    }

    /// <summary>The expected pay a deposit fits. Near is set when its amount is close, and not only plausible.</summary>
    private sealed record PayMatch(ScheduledItem Item, DateOnly Due, bool Near);

    /// <summary>
    /// The deposits in an export, oldest first, each with the expected pay it fits best: one whose amount it's close
    /// to before one it's only plausibly the pay of (<see cref="BudgetMath.ExpectedAbout"/>), then the nearest in
    /// days. That comes from the schedule and work hours alone, so it's worked out before the import's write opens.
    /// </summary>
    private List<(CheckingRow Row, PayMatch? Expected)> PlanDeposits(IReadOnlyList<CheckingRow> rows)
    {
        var deposits = rows
            .Where(row => row.Kind == CheckingKind.Other && row.Cents > 0)
            .Where(row => !IsNotPay(row.Description))
            .OrderBy(row => row.Date)
            .ToList();
        if (deposits.Count == 0)
        {
            return [];
        }

        var schedule = GetSchedule();
        return deposits
            .Select(row => (row, IncomeNear(schedule, row.Date)
                .Select(item => BudgetMath.ExpectedNear(item, row.Date, row.Cents) is { } near ? new PayMatch(item, near, true)
                    : BudgetMath.ExpectedAbout(item, row.Date, row.Cents) is { } about ? new PayMatch(item, about, false)
                    : null)
                .Where(match => match is not null)
                .OrderBy(match => match!.Near ? 0 : 1)
                .ThenBy(match => Math.Abs(match!.Due.DayNumber - row.Date.DayNumber))
                .FirstOrDefault()))
            .ToList();
    }

    /// <summary>
    /// Ties real deposits to what was expected, so the forecast doesn't count them again. Rows are matched
    /// by date and amount, and the key on each expected date makes a repeated export change nothing. A typed paycheck
    /// goes to the deposit nearest its amount, whatever the dates' order, so another deposit a day earlier can't take
    /// its place and leave the real one unmatched. A payday goes to the deposit that fits it best: one close to its
    /// amount first, then the plausible one nearest it. One that was only plausible gives the payday up to a close one
    /// that comes later, so a refund that came first doesn't stay on record as the paycheck.
    /// <paramref name="fromExport"/> is for a checking export's rows, which
    /// count only after the day the balance was set; bank sync's balance already holds what it saw come in.
    /// </summary>
    private static void ConfirmDeposits(SqliteConnection connection, IReadOnlyList<(CheckingRow Row, PayMatch? Expected)> deposits, bool fromExport)
    {
        // The moment checking's balance was typed, when it says one for the day it's of (LateTypedPay).
        var setAt = fromExport && ReadBudgetAccounts(connection).FirstOrDefault(account => account.Kind == AccountKind.Checking) is { SetAt: { } at } checking
            && DateOnly.FromDateTime(at.LocalDateTime) == checking.UpdatedOn
            ? at.LocalDateTime
            : (DateTime?)null;

        var typedFor = deposits.Select(deposit => FindTyped(connection, deposit.Row)).ToList();
        var nearest = new Dictionary<string, int>(StringComparer.Ordinal);
        for (var index = 0; index < deposits.Count; index++)
        {
            if (typedFor[index] is { } found && (!nearest.TryGetValue(found.Key, out var best)
                || Math.Abs(deposits[index].Row.Cents - found.Cents) < Math.Abs(deposits[best].Row.Cents - found.Cents)))
            {
                nearest[found.Key] = index;
            }
        }

        // The typed ones first, so a deposit that lost one to a nearer amount can't be written over it as the same payday.
        // Then the ones close to what was expected, and last the ones that are only plausible, nearest the amount first.
        var order = Enumerable.Range(0, deposits.Count)
            .OrderBy(index => nearest.ContainsValue(index) ? 0 : deposits[index].Expected is not { Near: false } ? 1 : 2)
            .ThenBy(index => nearest.ContainsValue(index) || deposits[index].Expected is not { Near: false } about ? 0 : Math.Abs(deposits[index].Row.Cents - about.Item.AmountOn(about.Due)))
            .ToList();
        foreach (var index in order)
        {
            var (row, expected) = deposits[index];
            (string Label, DateOnly Due, string? Key)? typed = typedFor[index] is { } mine && nearest[mine.Key] == index ? (mine.Label, mine.Due, mine.Key) : null;
            var match = typed ?? (expected is { } near ? (near.Item.Label, near.Due, null) : ((string Label, DateOnly Due, string? Key)?)null);
            if (match is not { } found)
            {
                continue;
            }

            // A payday that has its real deposit keeps it, unless that one was only plausible and this one is close.
            if (found.Key is null && KnownDeposit(connection, found.Label, found.Due) is { } known
                && !(expected is { Near: true } && !BudgetMath.NearPay(expected.Item, expected.Due, known)))
            {
                continue;
            }

            // The payday may hold a typed paycheck this deposit didn't find by its own date: typed just before the
            // payday and deposited just after, each is near the payday and too far from the other. It's that payday's
            // paycheck all the same, so its typed stand-in leaves checking as the real one is kept, in this one write.
            if ((found.Key ?? TypedKeyOf(connection, found.Label, found.Due)) is { } key)
            {
                // Except one typed on the day the balance was set, after it was set, and deposited that same day: the
                // typed row is what counts it, as the real row of that day is taken to be in the balance already. So it
                // stays in the real one's place, with the real amount, until the balance is set again.
                var stays = setAt is { } set && row.Date == DateOnly.FromDateTime(set) && TypedAfter(connection, key, set);
                using var change = connection.CreateCommand();
                change.CommandText = stays
                    ? "UPDATE checking_activity SET cents = $cents WHERE import_key = $key"
                    : "DELETE FROM checking_activity WHERE import_key = $key";
                change.Parameters.AddWithValue("$key", key);
                if (stays)
                {
                    change.Parameters.AddWithValue("$cents", row.Cents);
                }

                change.ExecuteNonQuery();
            }

            RecordDeposit(connection, found.Label, found.Due, row.Date, row.Cents, null);
        }
    }

    /// <summary>Whether a typed paycheck's row is of the day given and was typed after that moment.</summary>
    private static bool TypedAfter(SqliteConnection connection, string key, DateTime moment)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT description FROM checking_activity WHERE import_key = $key AND posted_on = $day";
        command.Parameters.AddWithValue("$key", key);
        command.Parameters.AddWithValue("$day", DateOnly.FromDateTime(moment).ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() is string description && BudgetMath.TypedPayAt(description) is { } typed && typed > moment;
    }

    /// <summary>
    /// Ties money bank sync saw come into checking to the paychecks expected, by the same rules as a checking export's
    /// rows. Call it once checking's balance holds that money. Each sync reads the last days again, so a deposit already
    /// tied to a payday isn't tied to another, even when the pay schedule has changed since.
    /// </summary>
    public void ConfirmBankDeposits(IReadOnlyList<CheckingRow> rows)
    {
        var known = GetPayDeposits().Where(deposit => !deposit.Typed).ToLookup(deposit => (deposit.ReceivedOn, deposit.Cents));
        var deposits = PlanDeposits(rows.GroupBy(row => (row.Date, row.Cents)).SelectMany(alike => alike.Skip(known[alike.Key].Count())).ToList());
        if (deposits.Count == 0)
        {
            return;
        }

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        ConfirmDeposits(connection, deposits, fromExport: false);
        transaction.Commit();
    }

    /// <summary>
    /// The income on the schedule, with the main paycheck's estimates for paydays near a day, so a deposit is matched
    /// against what that check was expected to be and not only the flat amount.
    /// </summary>
    private List<ScheduledItem> IncomeNear(IReadOnlyList<ScheduledItem> schedule, DateOnly day)
    {
        var main = MainPaycheck(schedule);
        var rate = GetHourlyRate();
        var numbers = GetMoneyNumbers();
        return schedule
            .Where(item => item.AmountCents > 0)
            .Select(item => main is not null && item.Id == main.Id && rate is { } perHour
                ? PayEstimate.WithEstimates(item, day.AddDays(-BudgetMath.PayMatchDays), BudgetMath.PayMatchDays * 2, perHour, numbers, GetPayShifts())
                : item)
            .ToList();
    }

    /// <summary>
    /// A typed paycheck this deposit is the real version of. Typed amounts are rough, so only a very different one
    /// rules it out: a deposit from a quarter of what was typed to double it is that paycheck, as the person said one
    /// came. A smaller one could be a refund.
    /// </summary>
    private static (string Label, DateOnly Due, string Key, long Cents)? FindTyped(SqliteConnection connection, CheckingRow row)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT label, due_on, typed_key, cents FROM pay_deposits
            WHERE typed_key IS NOT NULL AND received_on BETWEEN $from AND $through
              AND cents BETWEEN $cents / $ratio AND $cents * $floor
            ORDER BY ABS(cents - $cents), received_on
            """;
        command.Parameters.AddWithValue("$cents", row.Cents);
        command.Parameters.AddWithValue("$ratio", BudgetMath.TypedPayRatio);
        command.Parameters.AddWithValue("$floor", BudgetMath.TypedPayFloor);
        command.Parameters.AddWithValue("$from", row.Date.AddDays(-BudgetMath.PayMatchDays).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", row.Date.AddDays(BudgetMath.PayMatchDays).ToString("O", CultureInfo.InvariantCulture));

        using var reader = command.ExecuteReader();
        return reader.Read()
            ? (reader.GetString(0), DateOnly.Parse(reader.GetString(1), CultureInfo.InvariantCulture), reader.GetString(2), reader.GetInt64(3))
            : null;
    }

    /// <summary>The checking key of the typed paycheck kept for this payday, or null when it has none or a real deposit.</summary>
    private static string? TypedKeyOf(SqliteConnection connection, string label, DateOnly due)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT typed_key FROM pay_deposits WHERE label = $label AND due_on = $due AND typed_key IS NOT NULL";
        command.Parameters.AddWithValue("$label", label);
        command.Parameters.AddWithValue("$due", due.ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() as string;
    }

    /// <summary>The cents of the real deposit kept for this payday, or null when it has none or only a typed one.</summary>
    private static long? KnownDeposit(SqliteConnection connection, string label, DateOnly due)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT cents FROM pay_deposits WHERE label = $label AND due_on = $due AND typed_key IS NULL";
        command.Parameters.AddWithValue("$label", label);
        command.Parameters.AddWithValue("$due", due.ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() as long?;
    }

    private DateOnly LastCheckingSeen(BudgetAccount checking)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT MAX(posted_on) FROM checking_activity WHERE import_key NOT LIKE 'typed|%' AND import_key NOT LIKE 'alert|%'";
        return command.ExecuteScalar() is string posted && DateOnly.Parse(posted, CultureInfo.InvariantCulture) is var last && last > checking.UpdatedOn
            ? last
            : checking.UpdatedOn;
    }
}
