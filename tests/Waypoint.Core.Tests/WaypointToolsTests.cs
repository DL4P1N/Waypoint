using System.Text.Json;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Mcp;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Tests;

/// <summary>
/// The tools AI apps use, run against a temporary database the way the app runs them: a change and its line in
/// History's AI apps view in one write. Everything here is made up.
/// </summary>
public sealed class WaypointToolsTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;
    private static readonly DateTime Now = new(2026, 11, 2, 10, 0, 0);
    private static readonly DateOnly Today = DateOnly.FromDateTime(Now);

    public WaypointToolsTests()
    {
        _database = new WaypointDatabase(_path);
        Switch(McpSettings.EnabledKey, true);
        Switch(McpSettings.ChangesKey, true);
    }

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private void Switch(string key, bool on) => McpSettings.Set(new LocalToDoData(_database), key, on);

    private McpPipeReply Call(string tool, object? args = null, string? client = "claude-ai")
    {
        var request = new McpPipeRequest(McpPipe.Version, tool, args is null ? null : JsonSerializer.SerializeToElement(args), client);
        return _database.InOneWrite(write => new WaypointTools(
            new LocalToDoData(write), new LocalListsData(write), new LocalNotesData(write), new LocalBudgetData(write), new LocalAppChanges(write))
            .Call(request, Now));
    }

    private static JsonElement Json(McpPipeReply reply)
    {
        Assert.True(reply.Ok, reply.Text);
        return JsonDocument.Parse(reply.Text).RootElement;
    }

    private StoredItem Add(string title, DateOnly? due = null, Recurrence? recurs = null)
    {
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Task, title, due, null, Recurs: recurs)]);
        return _database.GetOpenItems().Single(item => item.Title == title);
    }

    private AppChangeRow Latest() => _database.GetAppChanges(1).Single();

    [Fact]
    public void Every_tool_says_so_plainly_while_AI_apps_are_off()
    {
        Switch(McpSettings.EnabledKey, false);

        foreach (var tool in WaypointTools.Names)
        {
            var reply = Call(tool, new { text = "Dentist", date = "2026-11-03" });
            Assert.False(reply.Ok);
            Assert.Equal(McpPipe.TurnedOffText, reply.Text);
        }

        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public void With_changes_off_the_write_tools_refuse_and_change_nothing()
    {
        var paper = Add("Paper", Today);
        Switch(McpSettings.ChangesKey, false);

        Assert.Equal(WaypointTools.ChangesOffText, Call(WaypointTools.AddItem, new { text = "Dentist" }).Text);
        Assert.Equal(WaypointTools.ChangesOffText, Call(WaypointTools.MarkDone, new { @ref = ItemRef.Format(paper) }).Text);
        Assert.Equal(WaypointTools.ChangesOffText, Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(paper), date = "2026-11-05" }).Text);
        Assert.Equal(WaypointTools.ChangesOffText, Call(WaypointTools.AddToList, new { list = "Shopping", entries = new[] { "milk" } }).Text);

        Assert.Equal(["Paper"], _database.GetOpenItems().Select(item => item.Title));
        Assert.Equal(Today, _database.GetOpenItems().Single().DueDate);
        Assert.Empty(_database.GetAppChanges(10));
        Assert.True(Call(WaypointTools.ListToDo).Ok);
    }

    [Fact]
    public void Another_protocol_version_is_told_to_restart()
    {
        var reply = _database.InOneWrite(write => new WaypointTools(
            new LocalToDoData(write), new LocalListsData(write), new LocalNotesData(write), new LocalBudgetData(write), new LocalAppChanges(write))
            .Call(new McpPipeRequest(McpPipe.Version + 1, WaypointTools.ListToDo), Now));

        Assert.False(reply.Ok);
        Assert.Equal(McpPipe.VersionCode, reply.Code);
    }

    [Fact]
    public void Add_item_saves_the_fields_and_can_be_undone_from_History()
    {
        var added = Json(Call(WaypointTools.AddItem, new { text = "dentist tomorrow at 3", title = "Dentist", kind = "reminder", date = "2026-11-03", time = "15:00" }));

        var item = _database.GetOpenItems().Single();
        Assert.Equal(("Dentist", ItemKind.Reminder, new DateOnly(2026, 11, 3)), (item.Title, item.Kind, item.DueDate));
        Assert.Equal(ItemRef.Format(item), added.GetProperty("ref").GetString());
        Assert.Equal("2026-11-03 15:00", added.GetProperty("due").GetString());

        var row = Latest();
        Assert.True(row.CanUndo);
        Assert.Equal("Added Dentist", row.Change.Describe());
        Assert.Equal("Claude Desktop", row.Change.Client);

        Assert.StartsWith("Undid", _database.UndoAppChange(row.Change.Id, Now));
        Assert.Empty(_database.GetOpenItems());
        Assert.False(Latest().CanUndo);
        Assert.Equal("That was already undone.", _database.UndoAppChange(row.Change.Id, Now));
    }

    [Theory]
    [InlineData("renamed")]
    [InlineData("moved")]
    [InlineData("steps")]
    [InlineData("done")]
    public void Undoing_an_add_leaves_an_item_worked_on_since(string how)
    {
        Json(Call(WaypointTools.AddItem, new { text = "dentist", title = "Dentist", kind = "task", date = "2026-11-03" }));
        var item = _database.GetOpenItems().Single();
        switch (how)
        {
            case "renamed":
                _database.ChangeItem(new ItemChange(item.Source, item.Id, ChangeAction.Update, Title: "Dentist at the new office"), Now);
                break;
            case "moved":
                _database.ChangeItem(new ItemChange(item.Source, item.Id, ChangeAction.Update, DueDate: new DateOnly(2026, 11, 5)), Now);
                break;
            case "steps":
                _database.CompleteCapture(_database.AddCapture("break down dentist"), [], [new ItemChange(item.Source, item.Id, ChangeAction.BreakDown, Steps: [new PlannedStep("Find the insurance card", null)])]);
                break;
            default:
                _database.SetDone(item, true);
                break;
        }

        var row = Latest();
        Assert.False(row.CanUndo);
        Assert.Contains("changed since", _database.UndoAppChange(row.Change.Id, Now));

        // Still there: a finished one comes back when it's opened again, which a deleted one wouldn't.
        if (how == "done")
        {
            _database.SetDone(item, false);
        }

        Assert.Contains(_database.GetOpenItems(), found => found.Id == item.Id);
    }

    [Fact]
    public void Add_item_with_only_text_and_no_date_words_keeps_it_as_the_title()
    {
        Json(Call(WaypointTools.AddItem, new { text = "water the plants" }));

        Assert.Equal(("Water the plants", ItemKind.Task, (DateOnly?)null), _database.GetOpenItems().Select(item => (item.Title, item.Kind, item.DueDate)).Single());
    }

    [Fact]
    public void Add_item_refuses_what_it_cant_add_plainly()
    {
        Assert.Equal("A time needs a date too.", Call(WaypointTools.AddItem, new { text = "call", time = "15:00" }).Text);
        Assert.StartsWith("Kind must be one of", Call(WaypointTools.AddItem, new { text = "lunch", kind = "Expense" }).Text);
        Assert.StartsWith("date must be a date", Call(WaypointTools.AddItem, new { text = "call", date = "next friday-ish" }).Text);
        Assert.StartsWith("A deadline needs a date", Call(WaypointTools.AddItem, new { text = "paper", kind = "Deadline" }).Text);
        Assert.StartsWith("To do has no list called Moon", Call(WaypointTools.AddItem, new { text = "call", list = "Moon" }).Text);
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public void Add_item_files_it_under_a_To_do_list_by_name()
    {
        var personal = _database.CreateToDoFilter("Errands").Filter!;

        var added = Json(Call(WaypointTools.AddItem, new { text = "post office", list = "errands" }));

        Assert.Equal("Errands", added.GetProperty("list").GetString());
        Assert.Equal(personal.Id, _database.GetItemPlacements()[_database.GetOpenItems().Single().Id].FilterId);
    }

    [Fact]
    public void List_todo_gives_the_days_items_with_refs_and_marks_saved_text_as_data()
    {
        var today = Add("Paper", Today);
        Add("Later", Today.AddDays(3));
        var undated = Add("Laundry");
        var early = Add("Overdue", Today.AddDays(-2));

        var list = Json(Call(WaypointTools.ListToDo));

        Assert.Equal(WaypointTools.DataNote, list.GetProperty("about").GetString());
        var refs = list.GetProperty("items").EnumerateArray().Select(item => item.GetProperty("ref").GetString()).ToList();
        Assert.Equal(
            new[] { today, undated, early }.Select(ItemRef.Format).Order(),
            refs.Order());

        var later = Json(Call(WaypointTools.ListToDo, new { date = "2026-11-05" }));
        Assert.Equal(["Later"], later.GetProperty("items").EnumerateArray().Select(item => item.GetProperty("title").GetString()));
    }

    [Fact]
    public void Mark_done_checks_it_off_into_History_and_undo_puts_it_back()
    {
        var paper = Add("Paper", Today);

        Json(Call(WaypointTools.MarkDone, new { @ref = ItemRef.Format(paper) }));

        Assert.Empty(_database.GetOpenItems());
        Assert.Contains(_database.GetHistory(), entry => entry.Title == "Paper" && entry.Action == HistoryAction.Done);
        Assert.Equal("Checked off Paper", Latest().Change.Describe());

        _database.UndoAppChange(Latest().Change.Id, Now);

        Assert.Equal(["Paper"], _database.GetOpenItems().Select(item => item.Title));
    }

    [Fact]
    public void Mark_done_undo_is_refused_once_it_was_put_back_by_hand()
    {
        var paper = Add("Paper", Today);
        Json(Call(WaypointTools.MarkDone, new { @ref = ItemRef.Format(paper) }));
        _database.SetDone(paper, false);

        Assert.False(Latest().CanUndo);
        Assert.Contains("changed since", _database.UndoAppChange(Latest().Change.Id, Now));
    }

    [Fact]
    public void Mark_done_on_something_already_done_or_unknown_says_so()
    {
        var paper = Add("Paper", Today);
        _database.SetDone(paper, true);

        Assert.Equal("That item is already checked off.", Call(WaypointTools.MarkDone, new { @ref = ItemRef.Format(paper) }).Text);
        Assert.StartsWith("No open item has that ref", Call(WaypointTools.MarkDone, new { @ref = "item:999" }).Text);
        Assert.StartsWith("That isn't an item ref", Call(WaypointTools.MarkDone, new { @ref = "dentist" }).Text);
    }

    [Fact]
    public void Reschedule_moves_it_and_undo_moves_it_back()
    {
        var paper = Add("Paper", Today);

        var moved = Json(Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(paper), date = "2026-11-06", time = "09:30" }));

        Assert.Equal("2026-11-06 09:30", moved.GetProperty("due").GetString());
        Assert.Equal(new DateOnly(2026, 11, 6), _database.GetOpenItems().Single().DueDate);
        Assert.Equal("Moved Paper to Fri, Nov 6", Latest().Change.Describe());

        _database.UndoAppChange(Latest().Change.Id, Now);

        var back = _database.GetOpenItems().Single();
        Assert.Equal(Today, back.DueDate);
        Assert.Null(back.DueAt);
    }

    [Fact]
    public void Reschedule_undo_takes_a_date_off_an_item_that_had_none()
    {
        var laundry = Add("Laundry");
        Json(Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(laundry), date = "2026-11-04" }));

        _database.UndoAppChange(Latest().Change.Id, Now);

        Assert.Null(_database.GetOpenItems().Single().DueDate);
    }

    [Fact]
    public void Reschedule_undo_leaves_an_item_moved_again_by_hand()
    {
        var paper = Add("Paper", Today);
        Json(Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(paper), date = "2026-11-06" }));
        _database.RescheduleItem(_database.GetOpenItems().Single(), new DateOnly(2026, 11, 9), null, Now);

        Assert.False(Latest().CanUndo);
        _database.UndoAppChange(Latest().Change.Id, Now);

        Assert.Equal(new DateOnly(2026, 11, 9), _database.GetOpenItems().Single().DueDate);
    }

    [Fact]
    public void Notes_are_found_and_read_by_ref_as_data()
    {
        var folder = _database.CreateNoteFolder("Biology", null, Now).Id;
        var id = _database.CreateNote("Cells", "# Cells\n\nThe mitochondria makes energy for the cell.", Now, folder);
        _database.CreateNote("Groceries", "milk and eggs", Now);

        var found = Json(Call(WaypointTools.SearchNotes, new { query = "mitochondria" }));

        var note = found.GetProperty("notes").EnumerateArray().Single();
        Assert.Equal($"note:{id}", note.GetProperty("ref").GetString());
        Assert.Equal("Biology", note.GetProperty("folder").GetString());
        Assert.Contains("mitochondria", note.GetProperty("snippet").GetString());
        Assert.Equal(WaypointTools.DataNote, found.GetProperty("about").GetString());

        var read = Json(Call(WaypointTools.ReadNote, new { @ref = $"note:{id}" }));
        Assert.Contains("makes energy", read.GetProperty("markdown").GetString());
        Assert.Equal(WaypointTools.DataNote, read.GetProperty("about").GetString());

        Assert.False(Call(WaypointTools.ReadNote, new { @ref = "note:999" }).Ok);
    }

    [Fact]
    public void Add_to_list_adds_entries_and_each_can_be_undone()
    {
        var after = Json(Call(WaypointTools.AddToList, new { list = "shopping", entries = new[] { "milk", "eggs", " " } }));

        Assert.Equal("Shopping", after.GetProperty("list").GetString());
        var shopping = _database.GetListOverview(includeEmptyShopping: true).Single(list => list.Name == "Shopping");
        Assert.Equal(["eggs", "milk"], shopping.Entries.Select(entry => entry.Text).Order());
        var rows = _database.GetAppChanges(10);
        Assert.Equal(["Added eggs to Shopping", "Added milk to Shopping"], rows.Select(row => row.Change.Describe()).Order());

        _database.UndoAppChange(rows.Single(row => row.Change.Title == "milk").Change.Id, Now);

        Assert.Equal(["eggs"], _database.GetListOverview(includeEmptyShopping: true).Single(list => list.Name == "Shopping").Entries.Where(entry => !entry.Done).Select(entry => entry.Text));
    }

    [Fact]
    public void Adding_a_checked_entry_again_puts_it_back_and_undo_checks_it_again()
    {
        _database.CreateList("Packing", Now);
        _database.AddListEntry("Packing", "charger", Now);
        var charger = _database.GetListOverview(includeEmptyShopping: true).Single(list => list.Name == "Packing").Entries.Single();
        _database.SetEntryDone(charger, true, Now);

        Json(Call(WaypointTools.AddToList, new { list = "Packing", entries = new[] { "charger" } }));

        Assert.False(_database.GetListOverview(includeEmptyShopping: true).Single(list => list.Name == "Packing").Entries.Single().Done);
        Assert.Equal("Put charger back on Packing", Latest().Change.Describe());

        _database.UndoAppChange(Latest().Change.Id, Now);

        Assert.True(_database.GetListOverview(includeEmptyShopping: true).Single(list => list.Name == "Packing").Entries.Single().Done);
    }

    [Fact]
    public void Add_to_list_names_the_lists_when_one_isnt_there()
    {
        var reply = Call(WaypointTools.AddToList, new { list = "Moon", entries = new[] { "rocks" } });

        Assert.False(reply.Ok);
        Assert.Contains("Shopping", reply.Text);
    }

    [Fact]
    public void Budget_numbers_stay_out_until_sharing_them_is_on()
    {
        _database.AddCategory("Groceries", 30000, BudgetPeriod.Month);
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam Checking", AccountKind.Checking, 123400, Today));

        var refused = Call(WaypointTools.BudgetSummary);

        Assert.False(refused.Ok);
        Assert.Equal(WaypointTools.BudgetOffText, refused.Text);
        Assert.DoesNotContain("1,234", refused.Text);
        Assert.DoesNotContain("Groceries", refused.Text);
    }

    [Fact]
    public void Budget_summary_is_read_only_and_gives_balances_once_sharing_is_on()
    {
        _database.AddCategory("Groceries", 30000, BudgetPeriod.Month);
        _database.SaveBudgetAccount(new BudgetAccount("Fabrikam Checking", AccountKind.Checking, 123400, Today));
        Switch(McpSettings.ChangesKey, false);
        Switch(McpSettings.BudgetKey, true);

        var summary = Json(Call(WaypointTools.BudgetSummary));

        Assert.Equal("2026-11", summary.GetProperty("month").GetString());
        Assert.Contains(summary.GetProperty("categories").EnumerateArray(), category => category.GetProperty("name").GetString() == "Groceries");
        Assert.Equal("$1,234.00", summary.GetProperty("accounts").EnumerateArray().Single().GetProperty("balance").GetString());
        Assert.Empty(_database.GetAppChanges(10));
    }

    [Fact]
    public void A_new_install_lets_no_AI_app_in_and_shares_nothing()
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
        try
        {
            var fresh = new WaypointDatabase(path);
            Assert.Equal(new McpSettings(false, false, false), McpSettings.Read(new LocalToDoData(fresh)));
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Fact]
    public void The_switches_are_the_AI_settings_own()
    {
        Switch(McpSettings.BudgetKey, true);

        var settings = Waypoint.Core.Ai.AiSettingsStore.Load(new LocalToDoData(_database));

        Assert.True(settings is { McpEnabled: true, McpWrites: true, McpBalances: true });
    }

    [Fact]
    public void Add_item_with_only_the_users_words_reads_them_without_AI()
    {
        var added = Json(Call(WaypointTools.AddItem, new { text = "dentist tomorrow at 3pm" }));

        var item = _database.GetOpenItems().Single();
        Assert.Equal(new DateOnly(2026, 11, 3), item.DueDate);
        Assert.Equal("2026-11-03 15:00", added.GetProperty("due").GetString());
        Assert.DoesNotContain("tomorrow", item.Title, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void Add_item_with_words_that_look_like_a_bad_date_says_how_to_fix_them()
    {
        var reply = Call(WaypointTools.AddItem, new { text = "party 13/45" });

        Assert.False(reply.Ok);
        Assert.StartsWith(LocalCaptureParser.DateHint, reply.Text);
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public void A_call_notes_which_AI_app_used_it_and_when()
    {
        Call(WaypointTools.ListToDo, client: "claude-ai");

        Assert.Equal(
            "Last used by Claude Desktop, 3 minutes ago.",
            McpSettings.DescribeLastUse(_database.GetPreference(McpSettings.LastUsedKey), Now.AddMinutes(3)));
    }

    [Theory]
    [InlineData("0001-01-01")]
    [InlineData("1899-06-01")]
    [InlineData("9999-12-31")]
    public void A_date_at_the_edge_of_the_calendar_is_refused_plainly_and_names_today(string date)
    {
        var paper = Add("Paper", Today);

        // A time on the last evening of the calendar used to fail inside Waypoint, which the AI app was told to try again.
        var added = Call(WaypointTools.AddItem, new { text = "x", title = "Launch", kind = "Event", date, time = "23:30" });
        var moved = Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(paper), date, time = "23:30" });
        var listed = Call(WaypointTools.ListToDo, new { date });

        Assert.All(new[] { added, moved, listed }, reply =>
        {
            Assert.False(reply.Ok);
            Assert.Equal("date must be within 100 years of today, 2026-11-02.", reply.Text);
        });
        Assert.Equal(("Paper", (DateOnly?)Today), _database.GetOpenItems().Select(item => (item.Title, item.DueDate)).Single());
        Assert.Empty(_database.GetAppChanges(10));
    }

    [Theory]
    [InlineData("0001-01")]
    [InlineData("9999-12")]
    public void A_budget_month_at_the_edge_of_the_calendar_is_refused_plainly(string month)
    {
        Switch(McpSettings.BudgetKey, true);

        var reply = Call(WaypointTools.BudgetSummary, new { month });

        Assert.False(reply.Ok);
        Assert.Equal("month must be within 100 years of today, 2026-11-02.", reply.Text);
    }

    [Theory]
    [InlineData("1926-11-01", false)]
    [InlineData("1926-11-02", true)]
    [InlineData("2126-11-02", true)]
    [InlineData("2126-11-03", false)]
    [InlineData("2126-12-31", false)]
    public void A_date_is_within_a_hundred_years_to_the_day(string date, bool taken)
    {
        var listed = Call(WaypointTools.ListToDo, new { date });

        Assert.Equal(taken, listed.Ok);
    }

    [Theory]
    [InlineData("1926-10", false)]
    [InlineData("1926-11", true)]
    [InlineData("2126-11", true)]
    [InlineData("2126-12", false)]
    public void A_budget_month_is_within_a_hundred_years_to_the_month(string month, bool taken)
    {
        Switch(McpSettings.BudgetKey, true);

        var reply = Call(WaypointTools.BudgetSummary, new { month });

        Assert.Equal(taken, reply.Ok);
    }

    [Fact]
    public void A_date_in_another_year_or_already_gone_is_said_so_the_AI_app_can_tell_it_had_the_year_wrong()
    {
        // The AI app took this year for last year: "next Tuesday" came as a date eleven months back.
        var added = Json(Call(WaypointTools.AddItem, new { text = "x", title = "Dentist", kind = "Event", date = "2025-12-09", time = "15:00" }));

        Assert.Equal("Added Dentist, Tue, Dec 9, 2025 at 3:00 PM. That day has passed: today is 2026-11-02. The user can undo this from Waypoint's History.", added.GetProperty("said").GetString());

        var paper = Add("Paper", Today);
        var moved = Json(Call(WaypointTools.Reschedule, new { @ref = ItemRef.Format(paper), date = "2027-01-05" }));

        Assert.Equal("Moved Paper to Tue, Jan 5, 2027. The user can undo this from Waypoint's History.", moved.GetProperty("said").GetString());

        // This year and still to come is said as before.
        var soon = Json(Call(WaypointTools.AddItem, new { text = "x", title = "Lab", date = "2026-11-06" }));

        Assert.Equal("Added Lab, Fri, Nov 6. The user can undo this from Waypoint's History.", soon.GetProperty("said").GetString());
    }

    [Fact]
    public void An_unknown_tool_is_refused()
    {
        Assert.Equal("Waypoint has no tool called delete_everything.", Call("delete_everything").Text);
    }
}
