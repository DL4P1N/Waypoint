using System.Globalization;
using System.Reflection;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Schedule;
using Waypoint.Core.Transcription;

namespace Waypoint.Core.Tests;

/// <summary>
/// What's stored, synced, matched or sent reads the same whatever the PC's regional format is. German has its own
/// day names, Finnish writes 9.30, Swedish has a minus sign of its own, Thai and Saudi Arabian count other years, and in Turkish a capital I isn't
/// an i.
/// </summary>
public sealed class CultureTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 1, 18, 5, 0);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-culture-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;

    public CultureTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(_path);
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
        TempFolders.Delete(_folder);
    }

    public static TheoryData<string> Regions => ["de-DE", "fi-FI", "sv-SE", "th-TH", "ar-SA", "tr-TR"];

    private static T In<T>(string region, Func<T> work)
    {
        var before = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = new CultureInfo(region);
        try
        {
            return work();
        }
        finally
        {
            CultureInfo.CurrentCulture = before;
        }
    }

    /// <summary>
    /// Patterns made as the app is built take the letters of the PC it's built on, and the installer builds it on the
    /// user's own. The two that other work is changing are left out.
    /// </summary>
    [Fact]
    public void Patterns_that_ignore_case_match_the_same_letters_on_every_PC()
    {
        const BindingFlags all = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance | BindingFlags.DeclaredOnly;
        var loose = typeof(WaypointDatabase).Assembly.GetTypes()
            .Where(type => type.Namespace?.StartsWith("Waypoint.Core.Budget", StringComparison.Ordinal) != true && type != typeof(Doses))
            .SelectMany(type => type.GetMembers(all))
            .Where(member => member.GetCustomAttribute<GeneratedRegexAttribute>() is { } pattern
                && pattern.Options.HasFlag(RegexOptions.IgnoreCase) && !pattern.Options.HasFlag(RegexOptions.CultureInvariant))
            .Select(member => $"{member.DeclaringType!.Name}.{member.Name}");

        Assert.Empty(loose);
    }

    [Theory]
    [InlineData("REMIND ME TO CALL JO FRIDAY AT 3")]
    [InlineData("DINNER CHRISTMAS EVE AT 6")]
    [InlineData("I DID THE DISHES")]
    [InlineData("SPENT $12 ON DINNER")]
    [InlineData("WHAT IS DUE FRIDAY?")]
    public void Typed_capitals_read_the_same_in_Turkish(string typed) =>
        Assert.Equal($"{In("en-US", () => LocalCaptureExtras.Read(typed, Now))}", $"{In("tr-TR", () => LocalCaptureExtras.Read(typed, Now))}");

    private static void SameAsEnglish(string region, Func<string> work) => Assert.Equal(In("en-US", work), In(region, work));

    [Theory]
    [MemberData(nameof(Regions))]
    public void The_week_ahead_names_exam_days_in_the_language_of_the_rest(string region)
    {
        var exam = new StoredItem(1, ItemKind.Exam, "Exam 2", new DateOnly(2026, 11, 2), null, false);

        Assert.StartsWith("Exams: Exam 2 (Mon)", In(region, () => Briefing.BuildWeek(Now, [exam])));
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void A_cards_share_of_its_limit_reads_the_same(string region)
    {
        // German and Finnish write 35 % with a space of their own, which the phones never do.
        var day = new DateOnly(2026, 11, 2);
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 35000, day, 100000));
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam Card", AccountKind.Card, 5500, day, 100000));

        var rows = In(region, () => _database.GetBudgetReport(day).Single(section => section.Title == "CARDS").Rows);

        Assert.Equal(["$350.00 of $1,000.00, 35%", "$55.00 of $1,000.00, 6%", "$405.00 of $2,000.00, 20%"], rows.Select(row => row.Value));
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void What_the_ai_is_sent_is_the_same(string region)
    {
        var meeting = new ClassMeeting("CS 101", "ABC 100", [DayOfWeek.Monday], new TimeOnly(9, 30), new TimeOnly(10, 45), 15);
        var first = new ClassOccurrence(meeting, new DateTime(2026, 11, 2, 9, 30, 0));
        StoredItem[] items =
        [
            new(1, ItemKind.Deadline, "Essay", new DateOnly(2026, 11, 3), null, false),
            new(2, ItemKind.Event, "Made up talk", new DateOnly(2026, 11, 4), null, false, DueAt: new DateTimeOffset(new DateTime(2026, 11, 4, 15, 30, 0))),
        ];
        var context = new AssistantContext(
            Now,
            items,
            [],
            NextClass: first,
            Bedtime: new BedtimePlan(new DateTime(2026, 11, 1, 23, 15, 0), new DateTime(2026, 11, 2, 7, 45, 0), first),
            NextShift: new WorkShift(new DateOnly(2026, 11, 3), new TimeOnly(13, 0), new TimeOnly(17, 30)),
            Conversation: [new Exchange(Now.AddMinutes(-10), "a note", "a reply", ["item:1"])],
            Waiting: [new WaitingItem(3, "Hear back from Sam Lee", "Sam Lee", null, Now, new DateOnly(2026, 11, 12))]);
        var remote = context with { NextShift = new WorkShift(new DateOnly(2026, 11, 3), new TimeOnly(13, 0), new TimeOnly(17, 30), 0) };

        SameAsEnglish(region, () => AiSorter.BuildPrompt("essay is due friday", Now, context));
        SameAsEnglish(region, () => AiSorter.BuildPrompt("essay is due friday", Now, remote));
        SameAsEnglish(region, () => AiSorter.BuildNudgePrompt(items, Now, new ClassSchedule(new DateOnly(2026, 8, 24), new DateOnly(2026, 12, 11), [meeting], [])));
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public async Task Bank_sync_asks_for_the_same_days(string region)
    {
        var teller = new FakeTeller();
        teller.Json("/accounts/acc_1/transactions", Array.Empty<object>());

        await In(region, () => new TellerClient(new HttpClient(teller)).GetTransactionsAsync("token_madeup123", "acc_1", new DateOnly(2026, 11, 1)));

        Assert.Contains("start_date=2026-11-01", Assert.Single(teller.Requests).PathAndQuery);
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void A_bank_file_imported_again_after_the_region_changes_adds_nothing(string region)
    {
        var day = new DateOnly(2026, 11, 2);
        CheckingRow[] checking = [new(day, "MADE UP SHOP", -1250, CheckingKind.Spending), new(day, "MADE UP TRANSFER", -4000, CheckingKind.Other)];
        ImportedTransaction[] payments = [new(day, "ONLINE PAYMENT RECEIVED", -15000)];
        ImportedTransaction[] card = [new(day, "MADE UP REFUND", -900)];
        bool Import()
        {
            _database.ImportChecking(checking);
            _database.AddCardPayments("Contoso Card", payments);
            _database.ImportTransactions("Contoso Card", card);
            return true;
        }

        In("en-US", Import);
        var before = Keys();
        In(region, Import);

        Assert.NotEmpty(before);
        Assert.Equal(before, Keys());
    }

    /// <summary>An older Waypoint wrote a key's amount with the PC's own minus sign, which is another one in these.</summary>
    [Theory]
    [InlineData("sv-SE")]
    [InlineData("fi-FI")]
    [InlineData("ar-SA")]
    public void A_bank_file_first_imported_by_an_older_waypoint_with_another_minus_sign_adds_nothing(string region)
    {
        var day = new DateOnly(2026, 11, 2);
        CheckingRow[] checking =
        [
            new(day, "MADE UP SHOP", -1250, CheckingKind.Spending), new(day, "MADE UP SHOP", -1250, CheckingKind.Spending),
            new(day, "MADE UP CAFE \u22125 OFF", -700, CheckingKind.Spending), new(day, "MADE UP TRANSFER", -4000, CheckingKind.Other),
        ];
        ImportedTransaction[] payments = [new(day, "PAYMENT SENT BACK", -15000)];
        ImportedTransaction[] card = [new(day, "MADE UP REFUND", -900), new(day, "MADE UP BOOKS", 2100)];
        void Import()
        {
            _database.ImportChecking(checking);
            _database.AddCardPayments("Contoso Card", payments);
            _database.ImportTransactions("Contoso Card", card);
        }

        // One of them was a purchase typed before, and is still kept out of the budget by its key.
        _database.AddExpense("Made up shop", 1250, null, day, day.ToDateTime(new TimeOnly(12, 0)));
        Import();
        var before = Keys();
        var spent = _database.GetSpending(day, day).Sum(row => row.AmountCents);
        var minus = CultureInfo.GetCultureInfo(region).NumberFormat.NegativeSign;
        Assert.NotEqual("-", minus);
        Execute(string.Join(';', new[] { "checking_activity", "card_payments", "items", "import_matches" }
            .Select(table => $"UPDATE {table} SET import_key = replace(import_key, '|-', '|{minus}') WHERE import_key IS NOT NULL")));
        Assert.NotEqual(before, Keys());

        _ = new WaypointDatabase(_path);
        Assert.Equal(before, Keys());
        Import();

        Assert.Equal(before, Keys());
        Assert.Equal(spent, _database.GetSpending(day, day).Sum(row => row.AmountCents));
    }

    [Fact]
    public void A_paired_phone_hears_of_the_keys_that_were_put_right()
    {
        var day = new DateOnly(2026, 11, 2);
        _database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        _database.AddExpense("Made up shop", 1250, null, day, day.ToDateTime(new TimeOnly(12, 0)));
        _database.ImportChecking([new(day, "MADE UP SHOP", -1250, CheckingKind.Spending)]);
        _database.AddCardPayments("Contoso Card", [new(day, "PAYMENT SENT BACK", -15000)]);
        string[] tables = ["card_payments", "checking_activity", "import_matches", "items"];
        Execute(string.Join(';', tables.Select(table => $"UPDATE {table} SET import_key = replace(import_key, '|-', '|\u2212') WHERE import_key IS NOT NULL")));
        var last = Column("SELECT MAX(seq) FROM sync_rows").Single();

        _ = new WaypointDatabase(_path);

        Assert.Equal(tables, Column($"SELECT DISTINCT table_name FROM sync_rows WHERE seq > {last} ORDER BY 1"));
    }

    [Fact]
    public void A_bank_row_already_there_under_both_minus_signs_is_left_alone()
    {
        _database.ImportChecking([new(new DateOnly(2026, 11, 2), "MADE UP SHOP", -1250, CheckingKind.Spending)]);
        Execute("UPDATE checking_activity SET import_key = replace(import_key, '|-', '|\u2212'); UPDATE items SET import_key = replace(import_key, '|-', '|\u2212')");
        var older = Keys();
        _database.ImportChecking([new(new DateOnly(2026, 11, 2), "MADE UP SHOP", -1250, CheckingKind.Spending)]);
        var both = Keys();
        Assert.Equal(older.Count * 2, both.Count);

        _ = new WaypointDatabase(_path);

        Assert.Equal(both, Keys());
    }

    private void Execute(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private List<string> Keys() =>
        Column("SELECT import_key FROM checking_activity UNION ALL SELECT import_key FROM card_payments UNION ALL SELECT import_key FROM items WHERE import_key IS NOT NULL ORDER BY 1");

    private List<string> Column(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var keys = new List<string>();
        while (reader.Read())
        {
            keys.Add(reader.GetString(0));
        }

        return keys;
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void Payments_a_day_apart_on_two_devices_still_join(string region)
    {
        var cases = SyncVectors.Cases("merge").Where(vector => vector.File.EndsWith("payment-app-money-join.json", StringComparison.Ordinal)).ToList();

        Assert.NotEmpty(cases);
        In(region, () =>
        {
            cases.ForEach(SyncVectorRunner.Run);
            return true;
        });
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void Study_notes_name_the_exam_day_the_same(string region)
    {
        var exam = new StudyExam("Midterm", "BIO", new DateOnly(2026, 11, 10));
        var material = new StudyMaterial([new StudyNote(1, "Lecture 1", "text", [], false)], [], false);

        SameAsEnglish(region, () => StudyGuide.ToMarkdown(exam, material, new StudyQuestions([new PracticeQuestion("Q?", "A.")], []), "BIO 101"));
        SameAsEnglish(region, () => SelfTest.ToMarkdown(exam, [new SelfTestPrompt("Cells", "Lecture 1", "Parts")], ["Lecture 1"], "BIO 101"));
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public async Task Typed_notes_and_kept_audio_are_named_the_same(string region)
    {
        var noteId = _database.CreateNote("Lecture", "My own words", Now);
        _database.AddNoteSource(noteId, NoteSourceKind.Document, "slides.txt", "Cell parts", Now);
        await In(region, () => new NoteMaker(_database, new MadeUpWriter(), null).WriteAsync(noteId, null, true, Now));

        var original = Path.Combine(_folder, "lecture.m4a");
        File.WriteAllBytes(original, [1, 2, 3]);
        var job = _database.GetTranscriptionJob(_database.AddTranscriptionJob(noteId, original, false, Now))!;
        _database.SaveTranscriptionJob(job with { Status = TranscriptionStatus.Done }, Now);
        _database.AddTranscriptSource(noteId, "Transcript of lecture.m4a", "Welcome back.", "{}", Now, null);
        var audio = new NoteAudio(_database, _folder, () => Now);
        await In(region, () => audio.KeepAsync(noteId));

        Assert.Contains(_database.GetNoteSources(noteId), source => source.Name == "Typed notes, Nov 1");
        Assert.Equal("2026-11-01 1805 lecture.m4a", Path.GetFileName(_database.GetTranscriptionJob(job.Id)!.KeptAudioPath));
    }

    private sealed class MadeUpWriter : INoteWriter
    {
        public Task<WrittenNotes> WriteAsync(IReadOnlyList<NoteSource> sources, NoteWriteContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult(new WrittenNotes("## Cell parts", []));
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void Deleting_can_be_undone(string region)
    {
        _database.CompleteCapture(_database.AddCapture("Essay"), [new SortedItem(ItemKind.Deadline, "Essay", new DateOnly(2026, 11, 9), null)]);

        In(region, () =>
        {
            _database.UndoDelete(_database.DeleteItem(_database.GetOpenItems()[0], Now)!, Now);
            return true;
        });

        Assert.Equal("Essay", Assert.Single(_database.GetOpenItems()).Title);
    }

    [Theory]
    [MemberData(nameof(Regions))]
    public void A_paused_task_says_when_it_comes_back_the_same(string region)
    {
        string Pause()
        {
            _database.CompleteCapture(_database.AddCapture("Essay"), [new SortedItem(ItemKind.Deadline, "Essay", new DateOnly(2026, 11, 9), null)]);
            _database.StartActivation(ItemRef.Format(_database.GetOpenItems()[0]), "Open the prompt", [], Activation.TypedMethod, Now);
            return _database.PauseSession(null, new DateTime(2026, 11, 4, 9, 30, 0), Now).Text;
        }

        Assert.Contains("on Wednesday, Nov 4 at 9:30 AM", In(region, Pause));
    }
}
