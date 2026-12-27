using System.Globalization;
using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Tests;

public sealed class FindAnywhereTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public FindAnywhereTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static DateOnly Today => DateOnly.FromDateTime(DateTime.Now);

    private FindSources Local() => new(
        new LocalToDoData(_database),
        new LocalListsData(_database),
        new LocalNotesData(_database),
        new LocalHistoryData(_database),
        new LocalBudgetData(_database));

    private StoredItem Add(ItemKind kind, string title) =>
        _database.AddByHand(new HandAddedItem(kind, title, Today), DateTime.Now).Item!;

    [Fact]
    public void One_search_finds_to_dos_list_entries_notes_history_and_purchases_in_page_order()
    {
        Add(ItemKind.Task, "Call the dentist");
        _database.AddToList("Errands", ["dentist forms"], 0, DateTime.Now);
        _database.CreateNote("Dentist questions", "ask about the cleaning", DateTime.Now);
        _database.SetDone(Add(ItemKind.Task, "Book dentist cleaning"), true);
        _database.AddExpense("Smile Dentist", 4500, "Health", Today, DateTime.Now);
        Add(ItemKind.Task, "Return library books");

        var found = FindAnywhere.Search("dentist", Local());

        Assert.Equal(
            [FoundPage.ToDo, FoundPage.Lists, FoundPage.Notes, FoundPage.History, FoundPage.Budget],
            found.Select(thing => thing.Page));
        Assert.Equal("Call the dentist", found[0].Title);
        Assert.NotNull(found[0].Item);
        Assert.Equal("Errands", found[1].Entry!.List);
        Assert.Equal("Notes, Errands list", found[1].Where);
        Assert.NotNull(found[2].NoteId);
        Assert.Equal("Book dentist cleaning", found[3].History!.Title);
        Assert.StartsWith("History, finished ", found[3].Where);
        Assert.Equal(4500, found[4].Purchase!.AmountCents);
        Assert.EndsWith("$45.00", found[4].Where);
    }

    [Fact]
    public void Shopping_shows_once_under_lists_and_notes_only_under_notes()
    {
        _database.AddListEntry(WaypointDatabase.ShoppingList, "oat milk", DateTime.Now);
        _database.CreateNote("Milk alternatives", "oat, soy", DateTime.Now);

        var found = FindAnywhere.Search("milk", Local());

        Assert.Equal([FoundPage.Lists, FoundPage.Notes], found.Select(thing => thing.Page));
        Assert.Equal(WaypointDatabase.ShoppingList, found[0].Entry!.List);
        Assert.Equal("Notes, Shopping list", found[0].Where);
    }

    [Fact]
    public void A_checked_entry_says_which_list_and_that_it_is_checked()
    {
        _database.AddToList("Packing", ["socks"], 0, DateTime.Now);
        _database.SetEntryDone(_database.GetListEntries("Packing").Single(), true, DateTime.Now);

        var found = FindAnywhere.Search("socks", Local());

        Assert.Equal("Notes, Packing list, checked", found.Single(thing => thing.Page == FoundPage.Lists).Where);
    }

    [Fact]
    public void Every_word_has_to_match_and_a_single_letter_finds_nothing()
    {
        Add(ItemKind.Task, "Pay rent");
        Add(ItemKind.Task, "Pay phone bill");

        Assert.Equal(["Pay phone bill"], FindAnywhere.Search("pay phone", Local()).Select(thing => thing.Title));
        Assert.Empty(FindAnywhere.Search("p", Local()));
        Assert.Empty(FindAnywhere.Search("  ", Local()));
    }

    [Fact]
    public void Each_page_shows_a_few_so_one_busy_page_cant_crowd_out_the_rest()
    {
        for (var i = 0; i < 10; i++)
        {
            Add(ItemKind.Task, $"Study chapter {i}");
        }

        _database.CreateNote("Study plan", "chapters", DateTime.Now);

        var found = FindAnywhere.Search("study", Local());

        Assert.Equal(FindAnywhere.PerPage, found.Count(thing => thing.Page == FoundPage.ToDo));
        Assert.Contains(found, thing => thing.Page == FoundPage.Notes);
    }

    private sealed class FakeCalendar(string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body) });
    }

    /// <summary>A made-up event at <paramref name="hour"/> o'clock for an hour, <paramref name="days"/> from today, each week <paramref name="weeks"/> times.</summary>
    private static string Timed(string uid, string title, int days, int hour, int weeks = 1)
    {
        var start = DateTime.Today.AddDays(days).AddHours(hour);
        var repeat = weeks > 1 ? $"RRULE:FREQ=WEEKLY;COUNT={weeks}\r\n" : "";
        return $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{start.AddHours(1).ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\n{repeat}UID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";
    }

    /// <summary>A made-up all-day event <paramref name="days"/> from today, <paramref name="length"/> days long.</summary>
    private static string AllDay(string uid, string title, int days, int length = 1) =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{DateTime.Today.AddDays(days):yyyyMMdd}\r\nDTEND;VALUE=DATE:{DateTime.Today.AddDays(days + length):yyyyMMdd}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";

    /// <summary>Reads a made-up calendar with these events, then sets each one's type by its UID.</summary>
    private async Task Read(string events, params (string Uid, EventType Type)[] types)
    {
        var id = _database.AddCalendar("Made-up calendar", "https://example.test/made-up.ics", null, DateTime.Now);
        await new CalendarLinkSync(new HttpClient(new FakeCalendar($"BEGIN:VCALENDAR\r\n{events}END:VCALENDAR\r\n")), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);
        foreach (var (uid, type) in types)
        {
            _database.CorrectSeries(EventId(uid), type, hide: false, DateTime.Now);
        }
    }

    private long EventId(string uid)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT id FROM calendar_events WHERE event_uid = $uid ORDER BY due_date LIMIT 1";
        command.Parameters.AddWithValue("$uid", uid);
        return (long)command.ExecuteScalar()!;
    }

    private FindSources WithWeek() => Local() with { Week = new LocalToDoData(_database) };

    private static string Day(int days) => Today.AddDays(days).ToString("MMM d", CultureInfo.InvariantCulture);

    // The phones' FindAnywhereTest has the same cases.
    [Fact]
    public async Task A_calendar_event_is_found_once_under_to_do_when_to_do_lists_it_and_under_week_when_it_doesnt()
    {
        await Read(
            Timed("review", "Made-up review session", 0, 20)
            + Timed("seminar", "Made-up review seminar", 1, 16, weeks: 3)
            + AllDay("concert", "Made-up review concert", 12)
            + AllDay("old", "Made-up review last week", -7),
            ("review", EventType.Appointment), ("seminar", EventType.Class), ("concert", EventType.Event), ("old", EventType.Event));

        var found = FindAnywhere.Search("review", WithWeek());

        Assert.Equal(
            [
                ("Made-up review session", $"To do, {Day(0)}", FoundPage.ToDo),
                ("Made-up review seminar", $"Week, {Day(1)}, 4:00 PM", FoundPage.Week),
                ("Made-up review concert", $"Week, {Day(12)}", FoundPage.Week),
            ],
            found.Select(thing => (thing.Title, thing.Where, thing.Page)));

        // Each is the calendar's own event, which To do opens on its week.
        Assert.All(found, thing => Assert.Equal(ItemSource.Calendar, thing.Item!.Source));
        Assert.Equal(Today.AddDays(1), found[1].Item!.DueDate);

        // A search that isn't given the calendars keeps to what To do lists.
        Assert.Equal(["Made-up review session"], FindAnywhere.Search("review", Local()).Select(thing => thing.Title));
    }

    [Fact]
    public async Task A_weekly_event_on_to_do_now_isnt_under_week_as_well_and_two_courses_with_one_title_are_two()
    {
        await Read(
            Timed("checkup", "Made-up checkup", 1, 9, weeks: 2)
            + Timed("lab-a", "Made-up lab [CS 220]", 2, 14, weeks: 2)
            + Timed("lab-b", "Made-up lab [CHEM 101]", 3, 10),
            ("checkup", EventType.Appointment), ("lab-a", EventType.Class), ("lab-b", EventType.Class));

        // Tomorrow's is on To do, so next week's isn't found again.
        Assert.Equal([("Made-up checkup", $"To do, {Day(1)}")], FindAnywhere.Search("checkup", WithWeek()).Select(thing => (thing.Title, thing.Where)));
        Assert.Equal([$"Week, {Day(2)}, 2:00 PM", $"Week, {Day(3)}, 10:00 AM"], FindAnywhere.Search("made-up lab", WithWeek()).Select(thing => thing.Where));
    }

    [Fact]
    public async Task An_event_that_shows_as_a_typed_item_is_hidden_or_done_isnt_found_as_an_event()
    {
        var typed = _database.AddByHand(new HandAddedItem(ItemKind.Event, "Made-up zine party", Today.AddDays(22)), DateTime.Now).Item!;
        await Read(
            AllDay("party", "Made-up zine party", 22)
            + AllDay("club", "Zine club for beginners", 22)
            + AllDay("talk", "Long zine talk tonight", 22)
            // One of several days that began before today is found on today while it goes on.
            + AllDay("fair", "Autumn zine fair weekend", -2, length: 5),
            ("party", EventType.Event), ("club", EventType.Event), ("talk", EventType.Event), ("fair", EventType.Class));
        _database.CorrectSeries(EventId("club"), EventType.Event, hide: true, DateTime.Now);
        _database.SetDone(_database.GetCalendarWeek(Today.AddDays(22), Today.AddDays(22)).Single(item => item.Title == "Long zine talk tonight"), true);

        var found = FindAnywhere.Search("zine", WithWeek());

        // The one checked off is in History, as anything finished is.
        Assert.Equal(
            [("Made-up zine party", $"To do, {Day(22)}"), ("Autumn zine fair weekend", $"Week, {Day(0)}"), ("Long zine talk tonight", $"History, finished {Day(0)}")],
            found.Select(thing => (thing.Title, thing.Where)));
        Assert.Equal(typed.Id, found[0].Item!.Id);
        Assert.Equal(ItemSource.Capture, found[0].Item!.Source);
        Assert.Equal(Today, found[1].Item!.DueDate);
    }

    [Fact]
    public async Task Week_shows_at_most_six_events()
    {
        await Read(
            string.Concat(Enumerable.Range(1, 9).Select(i => AllDay($"talk-{i}", $"Made-up talk {i}", 20 + i))),
            Enumerable.Range(1, 9).Select(i => ($"talk-{i}", EventType.Event)).ToArray());

        Assert.Equal(FindAnywhere.PerPage, FindAnywhere.Search("talk", WithWeek()).Count(thing => thing.Page == FoundPage.Week));
    }

    [Fact]
    public void Purchases_are_found_in_any_month_by_merchant_or_category_newest_first()
    {
        _database.AddExpense("Chipotle", 1200, "Food", Today.AddMonths(-3), DateTime.Now);
        _database.AddExpense("Chipotle", 1400, "Food", Today, DateTime.Now);
        _database.AddExpense("Shell", 4000, "Gas", Today, DateTime.Now);

        Assert.Equal([1400, 1200], _database.SearchPurchases("chipotle", 10).Select(row => row.AmountCents));
        Assert.Equal(["Shell"], _database.SearchPurchases("shell", 10).Select(row => row.Title));
        Assert.Equal(2, _database.SearchPurchases(_database.SearchPurchases("chipotle", 1)[0].Category, 10).Count(row => row.Title == "Chipotle"));
        Assert.Single(_database.SearchPurchases("chipotle", 1));
        Assert.Empty(_database.SearchPurchases("", 10));
    }
}
