# Waypoint for everyone: calendar links and local event types

Note (2026-12-09): server mode and `src/Waypoint.Server` have since been retired, so the server parts of this plan (server runs, `/api` routes, server-mode settings) no longer apply.

Status (2026-12-10, since overtaken by the notes below): S0, P1, P2, A1 and most of A2 and A3 are built. P3 is built on the PC: the `calendars` and
`calendar_type_rules` tables, the move from the single feed (4.3, without step 5's classes and step 6's filters, which
come with the class import), `CalendarLinkSync`, per-calendar and window-aware storage of every occurrence, showing an
event once (2.4, 2.5), reminders by type (2.7), and Settings → Schedule's calendar list (add, rename, remove with Undo,
refresh now). Still to come: P4 commitments on the PC, P5's per-calendar settings, "What is this?" and Check these, the
`regular_schedule` table on the PC and the class import, and P6.

Status (2026-12-10, later): on both the PC and the phone, each calendar has its own Usually, Minutes to get there,
Reminders and Time to leave (2.4); calendar rows on To do and Week have "What is this?", Hide this series, Also for N
like it and, on matched rows, Not the same (3.4, 2.5); Settings → Schedule has Check these and Hidden. Corrections are
`calendar_type_rules`, which now syncs both ways and is applied straight away and on every read on each device. The
phone has reminders by type (2.7). The PC has its own `regular_schedule` table, which syncs, and moved its classes
into it once (4.3 steps 5 and 6, with a `-before-schedule` copy, one write, the `regular_schedule_migration`
preference); class filters are now Group filters. Bedtime, Time to leave, Week, the briefing and the top bar read the
regular schedule, and calendar classes and exams with Time to leave on get leave alerts on the PC.

Status (2026-12-12): calendar classes, work shifts, appointments and exams now set bedtime and count on the next-action
card on the PC (P4); plain events and deadlines don't, and a work shift never gets a leave alert. "Remind me before ▸"
on a calendar row sets `remind_before` for the whole series on both apps, in place of the type's own reminders, with
Undo. The phone shows the same event in two calendars once, names each calendar row's type on To do, and gives a
matched class one leave alert. Each calendar is now a filter on To do and Week on both apps, in Settings order, with
its course codes one step in under the first calendar that has them (2.4); they're worked out when read, so nothing
new is stored or synced. Calendar events are under their calendar, no longer under Personal.

Status (2026-12-13): on both apps, a typed item standing in for a calendar event now follows it when a read moves its
date, if the item is open, one-time and still on the old date, with the undo bar "Moved Paper 2 to Friday, as {calendar}
says." Undo puts it back and sets the event's local `item_stays`, so it never follows again. Such an item is under its
event's calendar and group in the filters, not Personal. To do shows "Nothing from your calendars in the next 7 days."
when a calendar has been read on that device and nothing in a calendar falls from today through 6 days on.

Today Waypoint assumes its user is a student: a class schedule with term dates, one Canvas-style feed whose events are all treated as assignments, "Time to leave" for classes, a "School" color mark, and an AI sorter that is told it works for "a student". This plan makes the frame general:

- **Calendar links.** Any number of calendar subscription links, each with a name, from Google, Outlook, iCloud, Canvas, a work rota app or any `.ics` / `webcal://` link.
- **A local guesser** sorts each event into one of six types: **Class, Exam, Deadline, Work shift, Appointment, Event**. It uses no AI and the same rules on the PC and the phone. Corrections stick to the whole series.
- **Regular schedule** replaces typed classes. It holds anything that happens every week.
- **Commitments.** Everything that used to start from "your first class" starts from "your first commitment": bedtime, Time to leave, the top bar, briefings and late-night check-ins.
- **School tools stay** (exams, study windows, practice questions, class folders, lecture recording), but they show up only when there is school data to use them on.

Paths below are relative to the repo root. Line numbers are from commit `0ae73d2`.

Contents

1. [Inventory of school-specific pieces](#1-inventory-of-school-specific-pieces)
2. [Calendar link design](#2-calendar-link-design)
3. [The guesser](#3-the-guesser)
4. [Data migration](#4-data-migration)
5. [Wording changes](#5-wording-changes)
6. [Build plan](#6-build-plan)
7. [Open questions](#7-open-questions)

---

## 1. Inventory of school-specific pieces

Decisions: **K** keep as it is, **G** generalize (new name and behaviour given), **R** remove, **H** keep but hide unless there is school data (at least one Class-type schedule entry or calendar series, or one open Exam).

Things to know first:

- There is **no `classes` table**. Classes live as JSON in the `preferences` row `class_schedule` (saved from Settings), laid over `schedule` in `settings.json`, combined by `ClassSetup.Combine`.
- The only school-shaped tables are `calendar_events`, `calendar_reminders`, `todo_filters` (source `Class`) and the `course` columns on `items`, `item_history` and `note_folders`.
- "School night" is never shown to the user. It is only the property `BedtimePlan.IsSchoolNight`.
- The "Getting set up" card has no school step today.
- The current ICS parser drops any event whose start has a `TZID` or a floating local time, and it ignores `DTEND`, `RRULE`, `EXDATE`, `RECURRENCE-ID` and `LOCATION`. So a Google or Outlook calendar would mostly come through empty. Canvas works because it sends UTC (`...Z`) and all-day dates.

### 1.1 Tables and columns

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.Core/Data/WaypointDatabase.Schema.cs:33-41` | `calendar_events (id, uid UNIQUE, title, course, due_date, due_at, done)` | G | Rebuilt once with `calendar_id`, `occurrence`, `ends_at`, `end_date`, `location`, `repeats`, `type`, `guess`, `confidence`, `type_source`, `hidden`, `matched_item_id`. The unique key becomes `(calendar_id, uid, occurrence)`. Ids are kept. See 4.3. |
| `Schema.cs:238-243` | `calendar_events.done_at, nudges, canceled, due_override, due_override_at, reopened` | K | Same columns, same meaning, copied as they are. |
| `Schema.cs:110-115, 246` | `calendar_reminders (id, event_id, remind_at, message, follow_up)` | K | Unchanged. Ids of events are kept, so every row still points at the right event. |
| `Schema.cs:181` | `items.parent_event_id` | K | Steps of a calendar event. Unchanged. |
| `Schema.cs:116-129` | `item_history.course` | G | Column kept, shown as the event's **group** (a course code, or a calendar's name). |
| `src/Waypoint.Core/Data/WaypointDatabase.Filters.cs:44-51` | `todo_filters.source` = `Class` / `Personal` / `Custom`, `todo_filters.course` | G | `Class` becomes `Group`. Filters are made for each calendar link, with course-code groups nested under it (Canvas). |
| `Filters.cs:53-55` | `items.course`, `items.filter_id`, `items.end_time` | G | `course` kept as the group code. No column rename. |
| `src/Waypoint.Core/Data/WaypointDatabase.NoteFolders.cs:51-58` | `note_folders.course` | H | A class notes folder. Kept for class groups only. |
| `src/Waypoint.Core/Data/WaypointDatabase.NoteJobs.cs:8-12` | `note_jobs.kind = 'Study'` | H | Practice questions stay, shown only with school data. |
| `src/Waypoint.Core/Data/WaypointDatabase.Recordings.cs:16-38` | `recordings`, `recording_marks` | G | Recording is general audio notes. The lecture wording goes. |
| `src/Waypoint.Core/Data/WaypointDatabase.NoteSources.cs:35-55` | `note_suggestions.kind` (task, deadline, exam, event) | K | Unchanged. |
| `src/Waypoint.Core/Data/WaypointDatabase.cs:328-337` | `ReadEvent`: every feed row is `ItemKind.Deadline` | G | Reads `type`. Deadline is Deadline, Exam is Exam, the rest are `ItemKind.Event` with `StoredItem.EventType` set. |
| `WaypointDatabase.cs:217-229` | `IsMovedFromFeed` (`due_override`) | K | Renamed in wording only: "Use calendar date". |
| `src/Waypoint.Core/Data/WaypointDatabase.CalendarEvents.cs:72-123` | `ReplaceCalendarEvents`: upsert by `uid`, delete what left the feed, log past ones as `Past` | G | Per calendar and per window (see 2.1). `Past` history only for Deadline and Exam. |
| preference `class_schedule` (`src/Waypoint.Core/Schedule/ClassSetup.cs:21`) | Page-saved term and classes | G | Moved once into the new `regular_schedule` table. Left in place, unread, for a downgrade. |
| preference `calendar_feed_url` (`src/Waypoint.Core/Calendar/CalendarFeedSetup.cs:14`) | The single feed link | G | Moved once into the new `calendars` table. Left in place, unread. |
| preference `offer_record_at_class_start` (`src/Waypoint.Core/Recording/ClassStartOffer.cs:11`) | Record offer at class start | H | Kept. Settings shows it only when there are classes. |
| preference `study_folder_links` (`src/Waypoint.Core/Notes/StudyMaker.cs:33`) | Exam to notes folder links | H | Kept. |
| `src/Waypoint.Core/Data/WaypointDatabase.Bedtime.cs:35-65` | `bedtime_sent`, `bedtime_marks`, `work_hours`, `work_dates` | K | Keyed by morning, not by class. |
| `src/Waypoint.Core/Data/WaypointDatabase.ImportMatches.cs:23` | `import_matches` | K | Budget only. Calendar matching gets its own column (2.5). |

### 1.2 Models, records and enums

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.Core/Capture/CaptureModels.cs:7-17` | `ItemKind` Task, Deadline, Shopping, Expense, Note, Reminder, Exam, Event | K | Unchanged. Exam and Deadline are general ("a test", "a bill due"). |
| new | `EventType` | new | Class, Exam, Deadline, Shift, Appointment, Event. Lives on calendar events and regular schedule entries. |
| `CaptureModels.cs:49-56` | `ItemSource.Calendar` | K | Means "from a calendar link". |
| `CaptureModels.cs:62-76, 34, 162-173` | `StoredItem.Course`, `SortedItem.Course`, `HistoryEntry.Course` | G | Kept as fields. Shown as "group". Adds `StoredItem.EventType`, `CalendarName`, `Location`, `EndsAt`. |
| `CaptureModels.cs:133` | `AssistantContext.NextClass` | G | `NextCommitment` (a `Commitment`). |
| `CaptureModels.cs:196-197` | `EventNudges` | G | Deadline nudges, for Deadline-type events only. |
| `CaptureModels.cs:88-97`, `src/Waypoint.Core/Capture/RowActions.cs:13` | `ChangeAction.UseFeedDate`, `RowAction.UseFeedDate` | K | Wording "Use calendar date". |
| `RowActions.cs:30` | `RowAction.Study` | H | Only for an Exam with a class group. |
| new | `RowAction.SetType`, `RowAction.HideSeries`, `RowAction.RemindBefore`, `RowAction.NotTheSame` | new | See 3.4 and 2.5. |
| `src/Waypoint.Core/Schedule/ClassSchedule.cs:4` | `ClassMeeting(Course, Room, Days, Start, End, TravelMinutes)` | G | `ScheduleEntry(Id, Name, Type, Place, Days, Start, End, TravelMinutes, LeaveAlerts, PlanNight, StartsOn, EndsOn, SkipDates)`. |
| `ClassSchedule.cs:7` | `ClassOccurrence` | G | `Commitment(Start, End, Title, Place, TravelMinutes, Type, Source, Ref, LeaveAlerts, PlanNight)`. |
| `ClassSchedule.cs:14-117` | `ClassSchedule` with TermStart, TermEnd, Meetings, NoClassDates, FirstWarningMinutes, `IsInClass`, `GetFirstClass`, `GetClasses`, `GetNextClass`, `Use` | G | `RegularSchedule` (entries, each with its own first and last day and skip dates) plus `Commitments`, which joins regular entries, work shifts, calendar events and typed exams. Methods: `IsBusy(now)`, `FirstOn(date)`, `On(date)`, `Next(now)`. Keeps the swap-in-place `Use`. |
| `src/Waypoint.Core/Schedule/ClassSetup.cs:11, 22-24` | `ClassesForm`, MaxClasses 30, MaxTravelMinutes 240, MaxNameLength 80 | G | `ScheduleForm`. Limits stay (30 entries). |
| `ClassSetup.cs:50-67` | `Combine` (page over file) | G | Used once, by the migration. After that the table is the only source. |
| `src/Waypoint.Core/Schedule/ClassAlertTracker.cs:3-52` | `ClassAlertStage {Warning, LeaveNow}`, `ClassAlertTracker` | G | `LeaveAlertTracker` over `Commitments.Next`, only for commitments with leave alerts on. |
| `src/Waypoint.Core/Schedule/WeekLayout.cs:6-14` | `WeekBlockKind {Class, Work, Event, Marker}` | G | `{Regular, Work, Event, Marker}`. A block carries its `EventType` for the color. |
| `src/Waypoint.Core/Schedule/StudyWindows.cs:7` | `StudyOpportunity` | H | Kept. Busy time comes from `Commitments`. |
| `src/Waypoint.Core/Schedule/Bedtime.cs:39-48` | `BedtimePlan(…, FirstClass, Shift)`, `IsSchoolNight`, `Commitment` | G | `BedtimePlan(…, Commitment? First)`. `IsSchoolNight` becomes `HasEarlyStart` (first commitment before noon). `Commitment` text is "work" for a shift, else the title. |
| `src/Waypoint.Core/Theme/ItemMarks.cs:5-11` | `ItemMark.School` | G | `ItemMark.Dated`, for Deadline and Exam. |
| `src/Waypoint.Core/Data/WaypointDatabase.Filters.cs:8-19` | `FilterSource.Class`, `ToDoFilter.Course` | G | `FilterSource.Group`. |
| `src/Waypoint.Core/Data/WaypointDatabase.NoteFolders.cs:8-17` | `NoteFolder.Course` | H | Class folders. |
| `src/Waypoint.Core/Notes/StudyGuide.cs:10-30`, `StudyMaker.cs:7-26` | Study records and `StudyStatus` | H | Kept. |
| `src/Waypoint.Core/Calendar/IcsParser.cs:6` | `CalendarEvent(Uid, Title, Course, DueDate, DueAt)` | G | `CalendarEvent(Uid, Occurrence, Title, Group, Start, End, AllDay, Location, Description, Repeats, Status)`. |
| `src/Waypoint.Core/Remote/NotesContracts.cs:37, 56, 68, 92` | `CourseRequest`, `StudyRequest`, `NoteJobState.Study` | H | Kept. |
| `src/Waypoint.Core/Remote/ISettingsData.cs:52-56, 129-131, 184, 205-207` | `GetClasses`, `SaveClasses`, `ClassesPath = "api/settings/classes"` | G | `GetSchedule`, `SaveSchedule`, `api/settings/schedule`. The old path answers for one release with Class-type entries only. |
| `src/Waypoint.Core/Remote/ServerSettingsFollow.cs:16-50` | PC follows the server's classes | G | Follows the server's regular schedule and calendars list. |

### 1.3 Settings

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.Core/WaypointSettings.cs:11` | `calendarFeedUrl` in `settings.json` | G | Still read. If there is no calendar yet it becomes a calendar named from its host, marked "from the setup file". `calendarLinks: [{ "name", "url" }]` is the new form. |
| `WaypointSettings.cs:12` | `schedule` (term, classes, `noClassDates`, `firstWarningMinutes`) | G | Read once by the migration. After that, `noClassDates` still adds skip days to Class entries, and `firstWarningMinutes` still sets the warning before leaving. Documented as legacy in README. |
| `WaypointSettings.cs:13-15` | `Bedtime`, `BriefingTime`, `WeeklyResetTime` | K | Their content changes (sections 1.4 and 5). |
| `src/Waypoint.App/SettingsView.xaml.cs:43` | Settings column entry "Classes" | G | **Schedule**, holding "Calendar links", "Regular schedule" and "Check these" (guesses Waypoint wasn't sure about). |
| `src/Waypoint.App/SettingsView.xaml:161-206` | Classes section: name, days, start, end, place, travel, term dates, Save, Cancel | G | Regular schedule editor: adds **Type** (Class, Work shift, Appointment, Event), **First and last day (optional)** per entry, **Time to leave** tick, **Plan my night around it** tick. |
| `SettingsView.xaml:346-356`, `SettingsView.xaml.cs:47, 581-640` | Connections: one "Calendar feed link" with Save, Remove, put back | G | Moves to Schedule as a list of calendar links (2.3). |
| `SettingsView.xaml:281-286` | "Offer to record when a class starts" | H | Shown only when there is a Class-type entry or series. |
| `SettingsView.xaml:208-266` | Bedtime section | K | Wording works already. The live note names the commitment. |
| `src/Waypoint.Core/Background/WaypointWorker.cs:41` | `CalendarSyncInterval` 1 hour | K | Per calendar, with back-off on failure (2.1). |

### 1.4 Features and logic

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.Core/Calendar/IcsParser.cs:12-102` | Parser. Takes `[COURSE]` suffix, skips CANCELLED, drops TZID and floating times | G | Parser v2 (2.2, 2.3). The `[COURSE]` suffix stays as the group and as a guesser signal. |
| `src/Waypoint.Core/Calendar/CalendarFeedSync.cs:3-28` | One feed, `GetStringAsync`, no ETag | G | `CalendarLinkSync`, one per calendar, conditional GET (2.1). |
| `src/Waypoint.Core/Calendar/CalendarFeedSetup.cs:16-38` | `Clean` (webcal to https), `NotALink` | K | Kept, plus host detection for the default name. |
| `src/Waypoint.Core/Background/WaypointWorker.CalendarFeed.cs:193-255` | Save, remove with Undo, put back | G | Add, rename, remove with Undo, refresh now, per calendar. |
| `src/Waypoint.Core/Capture/ItemGroups.cs:10, 27-35` | `FeedEventWords` and `IsScheduled` (title words decide if a feed row is an event) | R | Replaced by the guessed `type`. `IsScheduled` reads the type. |
| `ItemGroups.cs:186-197` | `ShortCourse` ("CS 220-01 Term 1" to "CS 220") | K | Used for group codes and the guesser's course-code signal. |
| `src/Waypoint.Core/Schedule/ClassSchedule.cs:40-114` | `IsInClass`, `GetClasses`, `GetNextClass` | G | `Commitments.IsBusy`, `On`, `Next`. |
| `src/Waypoint.Core/Schedule/ClassAlertTracker.cs:15-52`, `src/Waypoint.Core/Background/WaypointWorker.Reminders.cs:11-40` | Time to leave: warning at leave time minus 15, then "Time to leave" every 2 minutes until seen | G | Same timing, for any commitment with leave alerts on (2.7). |
| `src/Waypoint.Core/Schedule/Bedtime.cs:116-134` | `ForMorning`: first class, or a morning shift that leaves earlier | G | `ForMorning`: `Commitments.FirstOn(morning)` among commitments with **Plan my night around it** on. Same before-noon rule, same maths. |
| `src/Waypoint.Core/Schedule/BedtimeRoutine.cs:92-200` | Everything gated on `IsSchoolNight` | G | Gated on `HasEarlyStart`. |
| `src/Waypoint.Core/Schedule/LateCheckIns.cs:77, 242-245` | Window needs `IsSchoolNight`, "Tomorrow: {course} at {time}" | G | `HasEarlyStart`, "Tomorrow: {title} at {time}". |
| `src/Waypoint.Core/Schedule/StudyWindows.cs:21-157` | One free window a day for the soonest exam or deadline | H | Kept. Busy time from `Commitments`. Shown only for exams and deadlines, which is already true. |
| `src/Waypoint.Core/Schedule/WeekLayout.cs:87-123` | `ClassEntries`, `ItemEntry` | G | `RegularEntries` plus calendar events by type (2.6). |
| `src/Waypoint.Core/Capture/Briefing.cs:44-94` | "Class: X at 9:00 AM" line, week summary with "Exams:" | G | "First up: X at 9:00 AM" line from `Commitments.FirstOn(today)`. "Exams:" only when there are exams. |
| `src/Waypoint.Core/Capture/ReminderPlan.cs:12-21, 53-132` | Study sessions for typed exams | H | Kept for exams. |
| `ReminderPlan.cs:25, 186-194` | `ExamLeadTimes` 1 day and 45 minutes | K | Also used for Exam-type calendar events. |
| `ReminderPlan.cs:152-175` | `ForAssignment` (7 PM the evening before, max 3) | G | `ForDeadline`, used for Deadline-type events on both apps. |
| `src/Waypoint.Core/Capture/AssignmentNudges.cs:10-60` | AI-planned nudges for feed events due in 14 days | G | `DeadlineNudges`, PC only, Deadline type only. Without AI, `ForDeadline` is used. |
| `src/Waypoint.Core/Capture/ToDoFilters.cs:7-41`, `src/Waypoint.Core/Data/WaypointDatabase.Filters.cs:62-90, 259-280` | Class filters auto-made from course codes in the feed, items and schedule | G | Group filters: one per calendar link, course codes nested under their calendar, Class-type regular entries as groups. |
| `src/Waypoint.Core/Capture/NextAction.cs:6-34, 94-232, 163` | Classes as commitments ("class"), Deadline and Exam sitting minutes, `BusyLine` | G | Takes `Commitments`. `BusyLine` names the commitment. Exam and Deadline maths kept. |
| `src/Waypoint.Core/Capture/Activation.cs:61, 192-204`, `EnergyPicks.cs:18, 116, 121`, `SuggestionHabits.cs:81, 86` | Exam and Deadline in sessions and picks | K | Nothing school-only in the logic. |
| `src/Waypoint.Core/Capture/CaptureService.cs:16, 350-354, 617, 852` | Passes `ClassSchedule` and `GetNextClass` to the sorter | G | Passes `Commitments`. |
| `src/Waypoint.Core/Capture/ClaudeCliSorter.cs:28-57, 88-97, 134-135, 202-224, 246-285, 368-400` | Sorter and nudge prompts written for "a student", `<classes>` block, "Next class" | G | Persona "someone". `<schedule>` block lists regular entries with type. "Next commitment: {title} on {when}, leave by {time}". Exam and deadline rules stay. |
| `src/Waypoint.Core/Theme/ItemMarks.cs:20-52` | `School` mark, "Schoolwork" | G | `Dated` mark, "Has a due date". |
| `src/Waypoint.Core/Notes/ClassLinking.cs:9-60`, `NoteMaker.cs:31-163`, `NoteWriter.cs:8-70` | Notes land in the class in session, class-notes writer prompt | H | Kept. "Class in session" reads Class-type commitments. Writer prompt says "notes" and names the class only when there is one. |
| `src/Waypoint.Core/Notes/StudyGuide.cs`, `StudyMaker.cs` | Practice questions | H | Kept. |
| `src/Waypoint.Core/Recording/ClassStartOffer.cs:9-37`, `Recorder.cs:13-90`, `MarkNotes.cs:9, 38` | Record offer at class start, recordings titled after the class, "the lecture said" | G | Offer: H. Titles use the commitment in progress (a class or a meeting). "Around then the recording said". |
| `src/Waypoint.Core/Transcription/WhisperText.cs:8-39`, `TranscriptionQueue.cs:8, 105, 357-365`, `Background/WaypointWorker.VoiceNotes.cs:214-221` | Whisper hint "Classes:", "Assignments:" | G | "Names:" from group codes and schedule names, "Coming up:" from deadlines. |
| `src/Waypoint.Core/Background/TrialRun.cs:6, 25, 28` | Trial-run notes on class alerts | G | Wording follows. |

### 1.5 PC app (WPF)

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.App/ItemsWindow.xaml:46-59`, `ItemsWindow.xaml.cs:966-973, 1298-1313` | Top bar next class: "CS 101, Today 1:00 PM" over "Room · Leave by" | G | Next commitment: "Next: {title}, today 1:00 PM" over "{place} · Leave by 12:40 PM". Leave part only with leave alerts on. |
| `ItemsWindow.xaml.cs:280-291` | `Classes` plumbing, `ClassesChanged()` | G | `Commitments`, `ScheduleChanged()`. |
| `ItemsWindow.xaml.cs:985-986` | "Couldn't update the calendar…", "Couldn't plan assignment reminders yet…" | G | See section 5. |
| `ItemsWindow.xaml.cs:1323-1329` | Ask examples "paper due friday", "I finished the paper" | G | See section 5. |
| `ItemsWindow.xaml.cs:167-172` | To do `StudyRequested` opens Notes study | H | Kept. |
| `src/Waypoint.App/TodayView.xaml.cs:54-61` | To do + menu: Task, Deadline, Reminder, Event, **Exam**, Waiting on, Filter | K | Exam stays. It's a general word. |
| `src/Waypoint.App/AddItemWindow.xaml:73-78`, `AddItemWindow.xaml.cs:12-13, 31, 63, 176` | "Class or filter" picker | G | "Filter". Group codes listed with the other filters. |
| `src/Waypoint.App/TodayView.Filters.cs:31-47, 133-142` | One filter per class, then Personal, then custom | G | One per calendar link (with course codes nested), then Personal, then custom. |
| `src/Waypoint.App/TodayView.Rows.cs:181, 589, 597` | "Move to filter" only without a course, "Study for this exam", "Use feed date" | G | "Study for this exam" is H. "Use calendar date". New for calendar rows: "What is this? ▸", "Hide this series", "Remind me before ▸", "Not the same" (on matched rows). |
| `src/Waypoint.App/TodayView.Cards.cs:61-90` | Getting set up steps: first task, work hours, pay, Discord | G | Adds "Add a calendar link, if you use one" and "Add what happens every week, like classes, practice or shifts". |
| `TodayView.Cards.cs:153-239`, `TodayView.xaml:186-195` | Study window line and "Practice questions" button | H | Kept. |
| `TodayView.Cards.cs:228` | `NextAction.Commitments(now, _classes, shifts, …)` | G | `Commitments`. |
| `TodayView.Cards.cs:269-277` | Tonight card "Bed by {time} for {commitment}" | K | Commitment text now a title or "work". |
| `TodayView.xaml.cs:522-537` | Week view: class filter shows that class, Personal shows work | G | A calendar filter shows that calendar's events, Personal shows typed items, regular entries and work. |
| `src/Waypoint.App/WeekView.xaml.cs:18, 338, 368, 425` | Class blocks in accent, course codes kept whole, tooltip shows course | G | Blocks colored by type (2.6). Tooltip shows type, time, place, calendar. |
| `src/Waypoint.App/ReminderWindow.xaml:65-66`, `ReminderWindow.xaml.cs:149-152, 193-209` | "Skip these" tooltip "for this assignment", Exam "Got it", detail line ends with class | G | Tooltip "for this one". "Got it" kept for exams and appointments. Detail line ends with the group or calendar name. |
| `src/Waypoint.App/App.ReminderCards.cs:101, 117, 174-175` | Got it, Skip these on calendar reminders, nudges wait out the quiet night | K | Same, by type. |
| `src/Waypoint.App/RecordOfferWindow.xaml:6-15`, `RecordOfferWindow.xaml.cs:20`, `App.xaml.cs:498-509` | "Record this class?" card | H | Kept for classes only. |
| `src/Waypoint.App/RecordWindow.xaml:4`, `RecordWindow.xaml.cs:28` | "Record a lecture", "Record a lecture now?", "Microphone, for a class in the room" | G | General recording wording (section 5). |
| `src/Waypoint.App/LectureRecorder.cs` | Recorder (class name only) | G | Rename the class to `AudioRecorder`. Messages are already general. |
| `src/Waypoint.App/App.ServerBackups.cs:18` | "A lecture is recording…" | G | "A recording is running…" |
| `src/Waypoint.App/NotesView.xaml.cs:57, 60` | Notes + menu "Record lecture...", "Folder for a class" | G / H | "Record audio..." (G). "Folder for a class" (H). |
| `src/Waypoint.App/NotesView.Folders.cs:174-185, 216, 404-426` | Class folder picker, "Study for an exam" | H | Kept. |
| `src/Waypoint.App/NotesView.xaml:40-48, 195-202`, `NotesView.Study.cs` | Study button, practice questions | H | Kept (already only on class folders). |
| `src/Waypoint.App/NotesView.Editor.cs:340-347`, `NotesView.Saving.cs:158-169, 305-319` | New note during class goes in that class's folder | H | Kept, reads Class-type commitments. |
| `src/Waypoint.App/App.Sync.cs:56-73` | Server-mode classes and bedtime followed each sync | G | Follows schedule and calendars. |
| `src/Waypoint.App/App.xaml.cs:192, 197, 310-316, 647-648` | `Classes = _schedule`, hourly sync timer, log tags "Calendar", "Assignment reminders" | G | `Commitments`, per-calendar timer, "Calendars", "Deadline reminders". |
| `src/Waypoint.App/ThemeBrushes.cs:30` | `ItemMark.School` brush | G | `ItemMark.Dated`. |
| `src/Waypoint.App/WaitingWindow.xaml:49` | Email hint "name@school.edu" | G | "name@example.com". |

### 1.6 Server and Discord

| Where | What | Decision | New name and behaviour |
|---|---|---|---|
| `src/Waypoint.Server/SettingsRoutes.cs:36-37` | `GET/PUT /api/settings/classes` | G | `/api/settings/schedule`. Old path kept one release. |
| `SettingsRoutes.cs:47-51` | `GET/PUT/DELETE /api/settings/calendar`, `POST …/put-back` | G | `/api/settings/calendars` list, add, rename, remove, restore, refresh, `…/{id}/series` for Check these. Links are never read back. The old path maps to the first calendar for one release. |
| `src/Waypoint.Server/Api.cs:164-165` | `ServerStatus` `Calendar?.LastError`, `Nudges?.LastError` | G | One status per calendar. |
| `src/Waypoint.Server/BackgroundLoops.cs:9, 29-32` | Hourly `SyncCalendarAsync` | G | Per-calendar due times. |
| `src/Waypoint.Server/NotesRoutes.cs:26, 105, 135, 151-161, 211-231` | Class folders and study routes | H | Kept. |
| `src/Waypoint.Core/Discord/DiscordBridge.Commands.cs:56, 105, 141` | `/today` "Classes, what's due…", Exam choice | G | "Your schedule, what's due…". Exam choice kept. |
| `src/Waypoint.Core/Discord/DiscordViews.cs:75, 99-101` | "/today: classes, …", "• Exam: {title} ({course})" | G | "/today: your schedule, …". Exam line kept. |
| `src/Waypoint.Core/Background/WaypointWorker.DiscordSearch.cs:132-139, 178, 196` | "Class: {course}", "Class or filter", "There's no class or filter called…" | G | "Group:", "Filter", "There's no filter called…". |
| `src/Waypoint.Core/Background/WaypointWorker.DiscordHistory.cs:65, 135-137` | "Class: {course}" | G | "Group: {course}". |
| `src/Waypoint.Core/Background/WaypointWorker.Reminders.cs:22, 36` | "{Course} coming up / Leave by / Room", "Time to leave / Class / Room" | G | Section 5. |

### 1.7 README and tests

README (`README.md`):

| Line | Today | Decision |
|---|---|---|
| 6 | "**School**, for anyone with classes: course calendar sync, class schedules and alerts, lecture recording…" | G. Becomes a "Calendars and schedule" bullet, plus a short "For school" bullet for exams, study windows, practice questions and class folders. |
| 18, 236-246 | "Classes, work, and bedtime", "Calendar feed", "Classes" | G. "Schedule, work and bedtime", "Calendar links", "Regular schedule", "Event types". |
| 64-67 | "move the midterm to Friday", "I finished the paper", "break down Paper #2", "help me switch to studying" | G. Mix in non-school examples. |
| 89 | "an assignment's nudge from the calendar…", exam "Got it" | G. "a deadline's reminder from a calendar". |
| 124 | "A **syllabus** becomes exams and deadlines." | K. Still true. Add "a work rota becomes shifts". |
| 141, 146-150 | Study windows | H. Moved under "For school". |
| 161 | "**Course calendar dates** can be overridden" | G. "Calendar dates". |
| 218-230 | "Lecture recording", "Record lecture...", "Offer to record when a class starts", "Study" | G / H. "Recording", "Record audio...". |
| 256, 260, 268 | Bedtime and late check-ins "the night before a class or shift…" | G. "the night before your first commitment…" |
| 344, 647 | `/new` and Android "Add and edit" lists with "class or filter" | G. "filter". |
| 399 | Settings section list (also in the wrong order today) | G. Look, Work, Schedule, Bedtime, Notes and recording, Discord, Connections, Feedback. |
| 407-417, 456-457 | `calendarFeedUrl`, `schedule`, `noClassDates` examples and notes | G. Show `calendarLinks`. Mark `schedule` as read once. |
| 477, 618-623 | Server mode: classes and the feed on the server | G. "Schedule and calendars". |

Tests that change (made-up data only):

| Area | Files | Decision |
|---|---|---|
| Classes and schedule | `tests/Waypoint.Core.Tests/ClassSetupTests.cs` (10), `ClassScheduleTests.cs` (7), `ClassAlertTrackerTests.cs` (7), `tests/Waypoint.App.Tests/SettingsViewTests.cs` (about 5), `ServerSettingsClickTests.cs` | G. Become `RegularScheduleTests`, `CommitmentsTests`, `LeaveAlertTrackerTests`. Old cases kept as Class-type entries so the behaviour is proven unchanged. |
| Bedtime | `BedtimeTests.cs` (incl. `An_afternoon_class_is_not_a_school_morning`), `WindDownTests.cs` (incl. `The_earlier_of_class_and_shift_wins`), `LateCheckInsTests.cs`, `RoutinesTests.cs`, `WindDownUpgradeTests.cs`, `DiscordPhoneTests.LateNight*.cs` | G. Renamed to commitments. New cases for an appointment and a calendar shift setting the night. |
| Next action and week | `NextActionTests.cs` (37), `WeekLayoutTests.cs` (18), `tests/Waypoint.App.Tests/WeekViewTests.cs` | G. |
| Calendar | `CalendarFeedSettingsTests.cs` (9), `CalendarFeedSyncTests.cs` (7), `CalendarCardActionTests.cs` (2), `IcsParserTests.cs` (6), `ItemChangeTests.cs` (use feed date), `ReminderPlanTests.cs` (assignment nudges) | G. Plus the shared vector tests (3.5). |
| Filters | `ToDoFilterTests.cs` (16), `TodayViewTests.cs`, `NestedColumnTests.cs`, `AutomationNamesTests.cs` | G. |
| Exams and study | `ReminderWindowTests.cs`, `ReminderPlanTests.cs`, `ActivationTests.cs`, `StudyPlanTests.cs`, `StudyAndTimestampsTests.cs`, `ServerStudyClickTests.cs`, `NotesViewTests.cs`, `NotesPageTests.cs`, `NoteFolderTests.cs`, `NotesFromFilesTests.cs`, `FileDropTests.cs`, `tests/Waypoint.Server.Tests/NotesApiTests.cs`, `NoteJobsTests.cs` | K / H. Add one test each that the study entry points hide without school data. |
| Recording | `RecorderTests.cs` (40), `TranscriptionTests.cs`, `RecordWindowTests.cs`, `VoiceNoteTests.cs` | G. Wording and the commitment-in-progress title. |
| Server | `PagesApiTests.cs`, `ApiTests.cs`, `ServerAndPcTests.cs` | G. New routes, old routes for one release. |

### 1.8 Android today

History: the phone before this plan was built.
Small, since the phone app has no classes or feed yet:

| Where | What | Decision |
|---|---|---|
| `android/app/src/main/kotlin/io/github/dl4p1n/waypoint/core/Item.kt:8-14` | `ItemKind` with `Exam` | K |
| `core/QuickCapture.kt:43, 291` | "exam" or "midterm" with a date makes an Exam | K. Add "quiz", "test on", "final exam". |
| `core/ReminderPlan.kt:23, 64` | Exam leads 1 day and 45 minutes | K. Shared with Exam-type events. |
| `android/app/src/main/AndroidManifest.xml:4-5` | Comment "There is no internet permission: everything stays on the phone." | G. See 2.8. |
| `data/WaypointDatabase.kt` | Room version 1, three tables | G. Version 2 adds the calendar tables (4.6). |
| gap list #34 "Classes and exams" | Planned class schedule page | R. Replaced by this plan (6.3). |

---

## 2. Calendar link design

### 2.1 Fetching and refresh

- **Adding a link.** Paste, then **Add**. `webcal://` becomes `https://`. Waypoint fetches it once straight away and shows what it found: "Found 214 events. 180 look like deadlines, 30 like classes, 4 Waypoint isn't sure about." The name is filled from `X-WR-CALNAME`, else from the host (Canvas, Google Calendar, Outlook, iCloud, Calendar), and can be changed.
- **The link is a secret.** Anyone with it can read the calendar. It is never shown again after saving, only the host ("calendar.google.com, ends in …x7Qa"). It never goes into logs, Discord or error text. On the PC it stays in the database as today. On Android it lives in a small preferences file left out of Android backups (2.8).
- **Conditional GET.** Each calendar keeps `etag`, `last_modified` and `body_hash` (SHA-256 of the body). Requests send `If-None-Match` and `If-Modified-Since`. A `304`, or a `200` whose hash matches, only updates `checked_at` and skips all database work. Google and Outlook often ignore ETags, so the hash is what really saves the work.
- **Limits.** 30 second timeout, at most 5 redirects, https or http only, body capped at 10 MB, at most 5,000 events after expansion per calendar. A plain user agent, `Waypoint calendar reader`, and no cookies.
- **When.**
  - PC and server: each calendar is due an hour after its last good read. This matches today's `CalendarSyncInterval`.
  - Android: refresh when the app opens if the last read is over an hour old, plus one background read every 6 hours on an unmetered or any network (WorkManager, see 7).
  - Both: **Refresh now** on each calendar.
- **Failures.** A failed read keeps the last good events. It retries after 1, 2, 4, 8, then every 24 hours, and honors `Retry-After` on 429 and 503. Status reads "Read at 10:42 AM" or "Couldn't read it at 10:42 AM: the link was not found (404). Waypoint keeps what it had and tries again at 11:42 AM." After 7 days of failures, a single To do note: "{name} hasn't updated for a week. Check the link in Settings."
- **Removing.** Soft delete with Undo. The calendar and its events disappear from every page straight away. Done marks are kept so Undo brings everything back as it was. Rows are purged after 30 days.

### 2.2 Recurrence

The parser expands repeats itself. There are no libraries, so the C# and Kotlin parsers can be checked against the same fixtures.

- **Window.** Occurrences from 30 days ago to 180 days ahead. Each occurrence is one `calendar_events` row keyed by `(calendar_id, uid, occurrence)`, where `occurrence` is the original start written as `RECURRENCE-ID` would write it, or `''` for a one-off. User state (done, moved date, matched item) stays on the right occurrence across reads.
- **RRULE support.**
  - `FREQ` DAILY, WEEKLY, MONTHLY and YEARLY.
  - `INTERVAL`, `COUNT`, `UNTIL` (date or UTC), `WKST`.
  - `BYDAY`, including `2TU` and `-1FR` with MONTHLY or YEARLY.
  - `BYMONTHDAY`, including negative values, and `BYMONTH`.
  - `BYSETPOS`, picked from each period's sorted dates. `BYHOUR`, `BYMINUTE` and `BYSECOND` only when they repeat `DTSTART`'s time.
- **Unsupported parts** (`BYWEEKNO`, `BYYEARDAY`, any other `BYHOUR` and below, SECONDLY to HOURLY): only the first occurrence is kept, and the calendar's status says "Some repeating events couldn't be read fully." A series that ended before the window doesn't.
- **RDATE** adds occurrences. **EXDATE** removes them. EXDATE can be several lines or a comma list, a date or a date-time, with or without `TZID`.
- **RECURRENCE-ID** overrides replace the matching occurrence, matched by instant. An override with `STATUS:CANCELLED` removes it. With `RANGE=THISANDFUTURE` every later one is removed, or moved, too. An override moved outside the window is dropped.
- **Caps.** At most 500 occurrences per series in the window. A series with no end stops at the window edge.
- **After a read.**
  - Rows in the window that are no longer there are deleted. One that came back under a new UID, with the same title and start, keeps its row.
  - The first empty read after one with events deletes nothing. A second in a row does.
  - Rows before the window are left alone, so done history isn't rewritten.
  - A past, not-done **Deadline or Exam** that vanished gets a `Past` history line, as today.
  - Classes, shifts and events that pass are not logged, since a weekly class would fill History.

### 2.3 Time zones

- A `DTSTART;VALUE=DATE` or an 8-digit value is **all-day**. It is stored as `due_date` (and `end_date`, exclusive as in ICS) with no time and no zone.
- `...Z` is UTC.
- `TZID=X` is resolved like this:
  1. Strip quotes and a leading `/` path such as `/mozilla.org/20050126_1/`.
  2. If `X` is an IANA name, use it.
  3. If it is a Windows name ("Eastern Standard Time", from Outlook), map it with the shared `windows-zones.json`, taken from CLDR. C# already has `Platform/TimeZones.Find`, which handles both on Windows and Linux. Kotlin uses the JSON with `java.time.ZoneId`.
  4. The same file has the names Windows shows ("Eastern Time (US & Canada)") and short names. `GMT-0500` and `tzone://Microsoft/Utc` are read too.
  5. If the file's `VTIMEZONE` for it is plain offsets or yearly rules, use the known zone whose clocks do the same.
  6. If it is still unknown, use `X-WR-TIMEZONE`, then the device zone, and say so in the status: "Some times may be off: the calendar uses a time zone Waypoint doesn't know (X)."
- A **floating** time (no `Z`, no `TZID`) uses `X-WR-TIMEZONE`, else the device zone.
- **Expansion happens in the event's own zone**, so "every Monday 9:00 Chicago" stays 9:00 across DST. Each occurrence is then stored as an instant (`due_at`, ISO with offset, as today) plus its local `due_date` in the device zone. A time that falls in a DST gap moves forward an hour, as `java.time` and .NET both do. A time that falls twice takes the earlier one.
- `DTEND` or `DURATION` gives the end. Without either, a timed event is zero length (a strong deadline signal) and an all-day event is one day.
- When the device zone changes, local dates are worked out again from the stored instants on the next read. Android already reschedules alarms on a zone change.

### 2.4 Several calendars

- New `calendars` table (4.2). Every calendar has a name, an optional **Usually** type ("Most events here are…", also the fallback when the guesser is unsure), **Minutes to get there**, **Reminders from this calendar** on or off, **Time to leave** on or off, and a position.
- A Canvas link (host ends in `instructure.com`) starts as Usually: Deadline. A holidays calendar starts with reminders off. Everything else starts with no Usually.
- **Same event in two calendars** (a shared Google calendar plus an Outlook invite). Rows with the same `uid` and `occurrence` in two calendars show once, from the calendar higher in the list. Rows with no shared UID but the same normalized title and the same start also show once.
- **Filters.**
  - Each calendar is a filter on To do and Week.
  - Course codes (Canvas `[CS 220]`, or a course-code title) appear as filters nested under their calendar, replacing today's class filters.
  - Class-type regular entries are groups too, so typed items can be put in "CS 220" as now.

### 2.5 De-duplication with typed items

How it relates to today's code:

- `IcsParser` grows into parser v2.
- `CalendarFeedSync` becomes `CalendarLinkSync`, one per calendar.
- `ReplaceCalendarEvents` becomes per calendar and window-aware.
- `ItemGroups.FeedEventWords` is deleted, because the guessed type replaces it.
- `AssignmentNudges` becomes `DeadlineNudges`.
- `due_override` and "Use calendar date" keep working unchanged.
- `items.parent_event_id` (steps of an event) keeps working.

Matching:

- **Typed item and calendar event.** After each read, every open typed Task, Deadline, Exam, Event or Reminder from 30 days ago onward is compared with the events not yet matched, also when the read found the calendar as it was, since an item may have been typed since. (The phones also match whenever the items change.) They match when all of these hold:
  1. Same local date. For an event with a moved date, the moved date.
  2. The titles match after normalizing (lowercase, course suffix and punctuation removed): one contains the other, or the word overlap is at least 0.6. Words are compared after dropping "the", "a", "my", "due" and "for".
  3. Both untimed, or the start times within 60 minutes.
  4. Compatible kinds: Deadline with Deadline or Task, Exam with Exam, Event or Reminder with Class, Appointment, Event or Shift.
- **What a match does.**
  - The event's `matched_item_id` points at the typed item.
  - To do and Week show **one row: the typed item**, since the user wrote it and it carries their reminders and steps. Its detail line gets "Also on {calendar}".
  - If the calendar moves its date and the user never moved the typed item, the typed item follows, with an undo bar: "Moved Paper 2 to Friday, as {calendar} says."
  - Done on either marks both. Deleting the one row takes it off To do without the calendar's copy coming up in its place, and Undo brings the row back.
  - Nothing is ever deleted, and a later read never changes what the user typed: the item's title, time, steps and reminders stay when the calendar renames the event, moves its time on the same day, or drops it.
- **Not the same.** A row menu entry on matched rows splits them and stores `match_source = 'refused'`, so they are never matched again.
- **Regular schedule and a calendar.** A regular entry and a calendar event are the same thing on a day when the event starts that day, their times overlap by at least a quarter of the shorter one or they start within 10 minutes of each other, and they share a course code, a normalized title, or a place (a place only counts for two classes, a class and an exam, two shifts or two appointments; two plain events can be in one place). Any timed event but a deadline can be the one, from a calendar still in use and a series that isn't hidden.
  - **The calendar's event is what counts that day**, once, everywhere: Home, To do, Week, the next class, bedtime, Time to leave, busy time and the morning summary. It has that day's real title, time and place. It keeps what only the entry knows: its minutes to get there and Time to leave (one alert, using the longer of the entry's way there and the calendar's), and Plan my night (on when the entry has it on, or the event is a class, shift, appointment or exam). It counts as an exam when the calendar says exam, and otherwise as the entry's own type. With no place or end in the calendar, the entry's place and length are used. An event stands in for one entry; of several events, the one starting closest to the entry's start.
  - **Canceled or moved.** The regular entry fills in only where the calendar doesn't speak for it. On a day with no such event, the entry still gives way when the calendar has it every week on that weekday, seen in an earlier week and in a later one: the same repeating event up to 5 weeks off, or separate events with one title up to 2 weeks off. Exams and other one-off events of the course say nothing about the weeks between them. The calendar leaving the day out (EXDATE, a canceled override, or an override moved to another time) is how it says canceled or moved, and a moved class shows once, at its new time, as the calendar's event. That event is still the typed entry when its series first had it at the entry's time on the day it was left out of (the occurrence's key keeps that time): it keeps the entry's minutes to get there, Time to leave and Plan my night at the new time. This holds on a no-class date and outside the term too, where nothing typed happens: a make-up class the calendar moved there is the typed class. The key is on the series' own clock, and no time zone is kept with it, so for a calendar in another time zone the key is read by how far the series' other occurrences are from theirs: the distance most of them share, two at least. Before a calendar's series starts, after it ends, and on weekdays the calendar never lists, the entry shows as typed. Hiding the series or removing the calendar brings the entry back.
  - Two different things at the same time (a dentist's appointment during a class) are both kept, and Week puts them side by side.
  - **Checked off.** A calendar event the user marked done counts for nothing after that, on the PC and the phones: it isn't busy time, bedtime doesn't plan around it, it gets no Time to leave and isn't the next thing, and the entry it stands in for doesn't come back in its place. The phones' Week still draws it, crossed out, with its time free; the PC's Week leaves it out.
  - **Week's filters.** The event that stands in for a typed class shows under every filter the class itself shows under, as well as its own calendar's, so with a filter picked the class is there once on every day it meets. On the PC that is the class's own course filter and a calendar with that course under it; on the phones those two and Personal, where the regular schedule is.
  - **Read once.** On the PC the schedule reads the calendars' events once and keeps them for every question it's asked (next class, in class now, Week, bedtime, Time to leave). The database counts every change to a calendar or an event, whoever makes it (a calendar read, a correction, Done, a calendar's settings, a sync, a restore), and the schedule reads again as soon as that count has moved. What's kept is by day, so a new day needs no new read. When the count can't be read nothing is kept.
  - Both apps follow these rules and run `shared/calendar/tests/schedule-vectors.json` (the PC's `SameCommitment.cs`, the phones' `Commitments.kt`).
  - Not built: Settings showing "CS 220 is also in {calendar}" with **Remove from regular schedule**, and "Also on {calendar}" on a matched typed row's detail line (the row's menu has Not the same, which is how it shows).

### 2.6 How events look on To do and Week

| Type | To do | Week | Done box |
|---|---|---|---|
| Deadline | A row on its due day, like today's feed rows. Overdue stays until done, for the 30 days a read looks back, never red. | Top strip on its day, or a marker at the due time when it has one. | Yes |
| Exam | A row under **Scheduled** on its day, from the time it's within 14 days. | A block when it has an end, else a marker, colored "Soon" within 3 days. | Yes |
| Appointment | Under **Scheduled**, today and tomorrow only. | A block. | Yes |
| Event | Under **Scheduled**, today and tomorrow only. | A block, or top strip if all-day. | Yes |
| Class | Not on To do. In the top bar as the next commitment. | A block, accent color (today's class color). | No |
| Work shift | Not on To do. In the top bar. | A block, Work color (as typed shifts today). | No |
| Hidden series | Nowhere. Listed in Settings → Schedule → Hidden, with **Show again**. | Nowhere. | n/a |

**Find anywhere** (the PC's `FindAnywhere.cs`, the phones' `find/FindAnywhere.kt`, with the same test cases) finds each event once:

- One that To do lists now is found under To do, as To do has it ("To do, Dec 8").
- Any other that's still to come, up to the 180 days a read looks ahead, is found under Week with its day and time ("Week, Dec 14, 2:00 PM"). A Class or Work shift is found this way, and so is an Appointment or Event more than a day off. One of several days that has begun is found on today.
- The same title in the same course on several days is one line, its next time, and none under Week when To do has one of them now. So a weekly class or appointment never fills the results.
- One that shows as a typed item is found as that item. A hidden series isn't found, and one that's done is in History.
- A found event opens Week on its day (on the PC, To do's week view on that week).
- The typed regular schedule isn't searched.

The Android **Up next widget** lists To do's calendar rows among its own, by the same rules as the table above, and its box marks the event done. The iPhone's widget does the same without boxes.

Row detail line, one plain line:

- Deadline: "Due 11:59 PM · ENGL 101 · Canvas"
- Appointment: "Appointment · 2:00 PM to 3:00 PM · 412 Oak Ave · Personal"
- Low confidence: "Event · 6:00 PM · Family · Not sure what this is". A right-click opens "What is this? ▸".

Rows keep the 3 px mark bar: Urgent for a Deadline or Exam due today, Soon for an Exam within 3 days, **Dated** (was School) for other Deadlines and Exams, quiet otherwise.

### 2.7 Reminders by type

Calendar events never get reminders when their calendar's **Reminders** is off, when the series is hidden, or when the guess is below the threshold and the calendar has no Usually type.

| Type | Default reminders | Card buttons |
|---|---|---|
| Deadline | 7 PM the evening before (`ForDeadline`, today's `ForAssignment` fallback). On the PC with AI set up, up to 3 planned nudges instead (today's `AssignmentNudges`), with the evening before standing in until they're planned. | Done, Start, 10 more minutes, **Skip these** |
| Exam | 1 day before and 45 minutes before (`ExamLeadTimes`). Study windows and practice questions as today. | **Got it** |
| Appointment | 7 PM the evening before ("Tomorrow: Dentist at 10:00 AM"). Then Time to leave when there are minutes to get there, else 30 minutes before. One that is also a regular schedule entry with Time to leave keeps the evening before, and the entry's heads-up and Time to leave are its only alerts for getting there (the longer of the two ways there). Remind me before on its series is always kept. With its calendar's reminders off, Time to leave still comes, with its heads-up, as for a class. | Got it |
| Class | Only Time to leave, when the calendar or the entry has it on. | Got it |
| Work shift | Only Time to leave, when the calendar's minutes to get there (default: Work commute) is above 0. A work-from-home shift gets none. | Got it |
| Event | None. "Remind me before ▸ 15 minutes / 1 hour / The evening before" on the row sets it for the whole series. | Got it |

Time to leave keeps today's timing: a "{Title} coming up, leave by {time}" warning 15 minutes before leaving (setting kept), then "Time to leave" every 2 minutes until seen or until it starts. Commitments that count for bedtime: Class, Shift, Appointment and Exam from calendars, regular entries with **Plan my night around it** on (default on for Class, Shift and Appointment), work shifts, and typed Exams. Plain events don't set bedtime unless the user picks Appointment for them.

### 2.8 Android specifics

- **Off by default.** Settings → **Calendar links** shows a switch, **Read calendar links**, with this text:

  > Waypoint can show events from calendar links you paste here, like a Google, Outlook, iCloud or Canvas link. To do that it goes on the internet, only to fetch those links, when you open the app and every few hours. It sends nothing from your phone except the request for the calendar. Turn this off any time. Waypoint then stops fetching and keeps what it has until you remove a link.

- The manifest gains `android.permission.INTERNET`. It is granted at install and can't be asked at run time. The opt-in sync adds it too, so whichever lands first adds it. The comment at `AndroidManifest.xml:4-5` changes to: "Internet is used only for calendar links and sync, and only after they are turned on in Settings."
- Fetching uses `HttpURLConnection` (no new dependency). The background read uses WorkManager (see 7).
- Links are stored in `calendar_links.xml` shared preferences, excluded in `backup_rules.xml` and `data_extraction_rules.xml`. Room keeps only id, name and host.
- Calendar events become notifications through the existing `ReminderAlarms`, with the same types as 2.7. The kind shows as the subtext ("Appointment").

---

## 3. The guesser

One set of rules, data in `shared/calendar/runtime/rules.json`, logic written twice (C# `Waypoint.Core/Calendar/EventGuesser.cs`, Kotlin `core/calendar/EventGuesser.kt`), proven equal by the same vectors. English words only for now.

### 3.1 Inputs

- The title. The Canvas `[CODE]` suffix is split off into `group`.
- Start, end, all-day, and whether it repeats (has `RRULE`, or the same series appears weekly 3 or more times).
- Location, and the first 500 characters of the description, used only to spot video links.
- The calendar: its name, host and Usually type.
- User rules (3.4).

### 3.2 The rules

Text is lowercased, with punctuation turned to spaces. Matching is by whole words.

**Step 0, user rules.** A series rule (same calendar and UID) gives that type, confidence 100, and stops. A title rule (same calendar, same title stem) gives that type, confidence 90, and stops.

**Step 1, phrases.** Every phrase is matched against the whole text, overlaps allowed. Each type takes the highest phrase weight it matched. Then every word inside any matched phrase is removed before step 2. So "midterm review session" matches both "midterm review" and "review session", and "midterm" never reaches the word step.

| Type | Weight | Phrases |
|---|---|---|
| Event | 5 | review session, help session, study session, study group, office hours, exam review, midterm review, final review, no class, no school, spring break, fall break, winter break, reading day, open house |
| Deadline | 5 | sign up, signup, turn in, last day to, payment due, rent due, due date |
| Exam | 6 | final exam, midterm exam |
| Appointment | 6 | eye exam, eye doctor, blood test |
| Shift | 5 | on call, clock in |

**Step 2, words.** Each type takes the highest word weight it matched.

| Type | Weight | Words |
|---|---|---|
| Exam | 5 | exam, exams, midterm, midterms, quiz, quizzes, finals, mcat, lsat, gre |
| Exam | 4 | final, except in a title that also has project, paper, draft, presentation, report, essay or grades |
| Exam | 3 | test, tests |
| Deadline | 5 | due, deadline |
| Deadline | 4 | submit, submission, assignment, homework, hw, essay, renew, renewal, expires, application, bill |
| Deadline | 3 | paper, taxes |
| Deadline | 2 | project, report |
| Class | 4 | lecture, lec, lab, seminar, recitation, tutorial, discussion, class |
| Shift | 4 | shift, work |
| Shift | 3 | training |
| Appointment | 4 | appointment, appt, dentist, dental, doctor, dr, therapy, therapist, counseling, checkup, haircut, vet, clinic, physio, orthodontist, interview, flight |
| Event | 3 | party, birthday, concert, wedding, festival, holiday, game, dinner, lunch, meetup, practice, meeting, webinar, trip |

**Step 3, course code.** A course code is a Canvas suffix, or the title (as typed) matching `\b[A-Z]{2,5}[ -]?\d{3,4}[A-Z]?\b`. If Exam or Deadline already has points, the higher of the two gets +1 (Exam on a tie). Otherwise Class gets +2.

**Step 4, shape.** Each one that applies adds its points.

| Rule | Points |
|---|---|
| S1: timed, and the end is missing or equal to the start, or it starts or ends at 11:59 PM | Deadline +2 |
| S2: repeats weekly and lasts 40 to 200 minutes | Class +2 with a course code, else Class +1 |
| S3: timed and lasts 3 to 12 hours | Shift +2 |
| S4: all-day, and Exam and Deadline have no points | Event +2, or +3 when it spans 2 or more days |
| S5: location starts with a number and a word (a street address), and it doesn't repeat | Appointment +1 |
| S6: location or description has a zoom.us, meet.google.com or teams.microsoft.com link | Event +1 |

**Step 5, calendar.**

| Rule | Points |
|---|---|
| C1: the calendar's Usually type is set | that type +3 |
| C2: timed, and the calendar name has work, shift or job, or the host is homebase, wheniwork, deputy, 7shifts or getsling | Shift +3 |
| C3: the calendar name has holiday or holidays | Event +3 |

**Step 6, base.** Event +1.

### 3.3 Confidence and threshold

- Rank the types by points. Ties go in this order: Exam, Deadline, Class, Shift, Appointment, Event.
- `margin = top − second`. A type with no points counts as 0.
- `confidence = min(100, 20 × margin)`. Everything is whole numbers, so both languages get exactly the same result.
- **Threshold: 60** (a margin of 3 or more).
  - At or above 60, the guess is used.
  - Below 60, the event takes the calendar's Usually type, or **Event** if there is none. The guess is kept as "maybe {type}" and the event is listed under **Check these**.
- Stored per row: `type` (what is used), `guess` (the top type), `confidence`, and `type_source` (`guess`, `user`, `title`, `ai` or `old`).
- **Optional AI on the PC only**, off by default: "Let Claude help sort calendar events Waypoint isn't sure about."
  - It sends only the titles, times and calendar names of Check these series, in one batch after a read.
  - Its answer is stored with `type_source = 'ai'` and confidence 70.
  - It never overrides a user rule, and the phone never uses it.

### 3.4 Corrections

- **Row menu "What is this? ▸"** offers Class, Exam, Deadline, Work shift, Appointment, Event, then **Hide this series**.
  - The pick applies to every occurrence of the series (same calendar and UID, so `RECURRENCE-ID` overrides come along).
  - The undo bar says "Every 'CS 220 Lecture' is a class now. Undo".
- **Similar titles.** If other series in the same calendar share the **title stem**, the undo bar also offers **Also for 3 like it**.
  - The stem is the title lowercased, with the course suffix removed, digit runs turned to `#` and spaces collapsed: "Quiz 4" and "Quiz 5" are both "quiz #".
  - That saves a title rule, so future quizzes in that calendar follow it too.
- **Settings → Schedule → Check these** lists series under the threshold, one line each: "Book club · Family · maybe Event". Each line has the six type buttons and Hide. A count shows on the Schedule entry ("Check these · 4") and nowhere else. There's no nagging.
- **Storage**, in the new `calendar_type_rules` table:

  ```sql
  CREATE TABLE calendar_type_rules (
      id INTEGER PRIMARY KEY,
      calendar_id INTEGER NOT NULL REFERENCES calendars(id),
      scope TEXT NOT NULL,          -- 'series' or 'title'
      key TEXT NOT NULL,            -- the UID, or the title stem
      type TEXT,                    -- NULL when the rule only hides or only sets a reminder
      hidden INTEGER NOT NULL DEFAULT 0,
      remind_before INTEGER,        -- minutes, from "Remind me before"; -1 means the evening before
      created_at TEXT NOT NULL,
      removed_at TEXT,
      UNIQUE (calendar_id, scope, key)
  );
  ```

  Rules are applied on every read and survive events moving or changing title, since a series rule is keyed by UID.

### 3.5 Sharing the rules between the apps

```
shared/calendar/
  runtime/rules.json          phrases, words, weights, exceptions, hosts (packed into both apps)
  runtime/windows-zones.json  Windows to IANA zone names (from CLDR)
  tests/guess-vectors.json    events with expected type, guess and confidence
  tests/ics/*.ics             parser fixtures: Canvas, Google, Outlook (Windows TZID), iCloud, DST, EXDATE, overrides
  tests/ics-vectors.json      per fixture: expected occurrences (uid, occurrence, start instant, all-day date, title, location)
```

- **C#.** `Waypoint.Core.csproj` embeds `runtime/*.json` as `EmbeddedResource`. `tests/Waypoint.Core.Tests` links `tests/**` with `CopyToOutputDirectory`. One `[Theory]` per vector file.
- **Kotlin.** `android/app/build.gradle.kts` adds `../../shared/calendar/runtime` as an `assets` source dir. JVM unit tests read `../../shared/calendar/tests/...` relative to the module folder, with the same one-test-per-vector loop. Parsing needs `kotlinx-serialization-json` (the plugin is already applied, but the JSON runtime isn't a dependency yet, see 7).
- **Vector format:**

  ```json
  {
    "version": 1,
    "timeZone": "America/Chicago",
    "calendars": {
      "canvas":   { "name": "Canvas", "host": "school.instructure.com", "usually": "Deadline" },
      "personal": { "name": "Personal", "host": "calendar.google.com" },
      "family":   { "name": "Family", "host": "p42-caldav.icloud.com" },
      "work":     { "name": "Work", "host": "outlook.office365.com" },
      "homebase": { "name": "Homebase", "host": "app.joinhomebase.com" },
      "holidays": { "name": "Holidays in United States", "host": "calendar.google.com" }
    },
    "cases": [
      {
        "id": "canvas-paper",
        "calendar": "canvas",
        "event": { "uid": "a1", "title": "Paper 2 outline [ENGL 101]", "start": "2026-12-11T23:59:00", "end": null, "allDay": false, "rrule": null, "location": null },
        "rules": [],
        "expect": { "type": "Deadline", "guess": "Deadline", "confidence": 100 }
      }
    ]
  }
  ```

  The two implementations must agree on all three fields of every case.
- **One rule for changes.** A change to `rules.json` or the logic lands with its vector changes, and both test suites must pass in the same PR. CI already runs both. If not, the shared-vectors task adds a step.

### 3.6 Example events (made up), with expected results

Calendars as in the vector header above: Canvas is Usually Deadline, and the others have no Usually. Times are local. "Used" is the type the app uses. "Guess" is the top type.

| # | Title | Calendar | When and shape | Points (top vs second) | Used | Guess | Conf. |
|---|---|---|---|---|---|---|---|
| 1 | Paper 2 outline [ENGL 101] | Canvas | Dec 11 11:59 PM, no end | Deadline 3+1+2+3=9 vs Event 1 | Deadline | Deadline | 100 |
| 2 | Quiz 4 [CHEM 110] | Canvas | Dec 10 11:59 PM, no end | Exam 5+1=6 vs Deadline 2+3=5 | Deadline (Usually) | Exam | 20 |
| 3 | CS 220 Lecture | Personal | Weekly Mon, Wed, Fri 9:00 to 9:50, "ABC 100" | Class 4+2+2=8 vs Event 1 | Class | Class | 100 |
| 4 | CHEM 110 Lab | Personal | Weekly Tue 2:00 to 4:50 PM | Class 4+2+2=8 vs 1 | Class | Class | 100 |
| 5 | MATH 221 Midterm | Personal | Dec 14 6:00 to 7:30 PM, "Room 120" | Exam 5+1=6 vs 1 | Exam | Exam | 100 |
| 6 | Final Exam: BIO 150 | Personal | Dec 16 8:00 to 10:00 AM | Exam 6+1=7 vs 1 | Exam | Exam | 100 |
| 7 | Final Project Due [ART 101] | Canvas | Dec 12 11:59 PM, no end | Deadline 5+1+2+3=11 vs 1 ("final" skipped) | Deadline | Deadline | 100 |
| 8 | Office Hours with Prof. Lee | Personal | Weekly Thu 3:00 to 4:00 PM | Event 5+1=6 vs Class 1 | Event | Event | 100 |
| 9 | Midterm Review Session [CS 220] | Canvas | Dec 9 5:00 to 6:30 PM | Event 5+1=6 vs Deadline 3 | Event | Event | 60 |
| 10 | Dentist | Personal | Dec 15 10:00 to 11:00 AM, "412 Oak Ave" | Appointment 4+1=5 vs 1 | Appointment | Appointment | 80 |
| 11 | Dr. Patel checkup | Personal | Dec 17 9:30 to 10:00 AM | Appointment 4 vs 1 | Appointment | Appointment | 60 |
| 12 | Haircut | Personal | Dec 19 1:00 to 1:30 PM | Appointment 4 vs 1 | Appointment | Appointment | 60 |
| 13 | Eye exam | Personal | Dec 21 9:00 to 9:45 AM | Appointment 6 vs 1 | Appointment | Appointment | 100 |
| 14 | Opening | Work | Dec 12 6:00 AM to 2:00 PM | Shift 3+2=5 vs 1 | Work shift | Shift | 80 |
| 15 | Shift: Front desk | Homebase | Dec 13 4:00 to 10:00 PM | Shift 4+2+3=9 vs 1 | Work shift | Shift | 100 |
| 16 | Work | Personal | Weekly Mon to Fri 9:00 AM to 5:00 PM | Shift 4+2=6 vs 1 | Work shift | Shift | 100 |
| 17 | Team meeting | Work | Weekly Tue 10:00 to 10:30, Zoom link | Event 3+1+1=5 vs Shift 3 | Event (fallback) | Event | 40 |
| 18 | Mom's birthday | Family | Dec 20, all-day | Event 3+2+1=6 vs 0 | Event | Event | 100 |
| 19 | Thanksgiving | Holidays | Nov 26, all-day | Event 3+2+1=6 vs 0 | Event | Event | 100 |
| 20 | Spring Break | Personal | Mar 15 to 19, all-day | Event 5+3+1=9 vs 0 | Event | Event | 100 |
| 21 | Rent due | Personal | Jan 1, all-day | Deadline 5 vs Event 1 | Deadline | Deadline | 80 |
| 22 | Car registration expires | Personal | Jan 31, all-day | Deadline 4 vs 1 | Deadline | Deadline | 60 |
| 23 | Submit FAFSA | Personal | Jan 15, all-day | Deadline 4 vs 1 | Deadline | Deadline | 60 |
| 24 | Pay electric bill | Personal | Dec 18, all-day | Deadline 4 vs 1 | Deadline | Deadline | 60 |
| 25 | Soccer practice | Family | Weekly Sat 10:00 to 11:30 AM | Event 3+1=4 vs Class 1 | Event | Event | 60 |
| 26 | Lunch with Sam | Personal | Dec 10 12:00 to 1:00 PM | Event 3+1=4 vs 0 | Event | Event | 80 |
| 27 | Job interview at Acme | Personal | Dec 11 2:00 to 3:00 PM, "200 Market St" | Appointment 4+1=5 vs 1 | Appointment | Appointment | 80 |
| 28 | Therapy | Personal | Weekly Wed 4:00 to 4:50 PM | Appointment 4 vs Class 1 | Appointment | Appointment | 60 |
| 29 | ENGL 101 | Personal | Weekly Tue, Thu 11:00 AM to 12:15 PM, "HUM 210" | Class 2+2=4 vs 1 | Class | Class | 60 |
| 30 | HW 7 [MATH 221] | Canvas | Dec 9 11:59 PM, no end | Deadline 4+1+2+3=10 vs 1 | Deadline | Deadline | 100 |
| 31 | Group project meeting | Personal | Dec 9 7:00 to 8:00 PM, Zoom link | Event 3+1+1=5 vs Deadline 2 | Event | Event | 60 |
| 32 | Chem test | Personal | Dec 10 10:00 to 11:00 AM | Exam 3 vs Event 1 | Event (fallback) | Exam | 40 |
| 33 | Calc final | Personal | Dec 16 8:00 to 10:00 AM | Exam 4 vs 1 | Exam | Exam | 60 |
| 34 | Training | Work | Dec 14 9:00 AM to 12:00 PM | Shift 3+2+3=8 vs 1 | Work shift | Shift | 100 |
| 35 | Flight to Denver | Personal | Dec 22 7:15 to 10:05 AM | Appointment 4 vs 1 | Appointment | Appointment | 60 |
| 36 | Payday | Work | Every other Fri, all-day | Event 2+1=3 vs 0 (C2 is timed only) | Event | Event | 60 |
| 37 | Holiday party | Work | Dec 18 6:00 to 9:00 PM | Shift 2+3=5 vs Event 3+1=4 | Event (fallback) | Shift | 20 |
| 38 | Exam 2 [PSYC 100] | Canvas | Dec 15 10:00 to 10:50 AM | Exam 5+1=6 vs Deadline 3 | Exam | Exam | 60 |
| 39 | Lab report due [CHEM 110] | Canvas | Dec 11 11:59 PM, no end | Deadline 5+1+2+3=11 vs Class 4 | Deadline | Deadline | 100 |
| 40 | Closing shift | Work | Dec 19 5:00 to 11:00 PM | Shift 4+2+3=9 vs 1 | Work shift | Shift | 100 |
| 41 | Book club | Family | Monthly 2nd Thu 7:00 to 8:30 PM | Event 1 vs 0 | Event | Event | 20 |
| 42 | MCAT | Personal | Jan 9 7:30 AM to 3:00 PM | Exam 5 vs Shift 2 (S3, 7.5 hours) | Exam | Exam | 60 |
| 43 | CS 220 Lecture, with a series rule saying Event | Personal | as #3 | user rule | Event | Event | 100 |
| 44 | Quiz 5 [CHEM 110], with a title rule "quiz #" to Exam | Canvas | Dec 17 11:59 PM, no end | user title rule | Exam | Exam | 90 |

Rows worth a second look: 2 (a Canvas quiz is unsure between Exam and Deadline, and falls back to the calendar's Usually), 9 (both "midterm review" and "review session" match, and their spans together cover "midterm", so no Exam points), 37 (a party on a work calendar is unsure and stays an Event) and 42 (a long exam also earns Shift points from its length, but still clears the threshold). The vectors file is the source of truth. When the shared-vectors task writes it, every row is recomputed by hand and by the first implementation, and any disagreement is settled in the rules before the second implementation starts.

---

## 4. Data migration

Designed from the schema only. No real database is opened at any point, by people or agents. All tests use a made-up database built in code.

### 4.1 Principles

- **Nothing is deleted.** Old preference rows (`class_schedule`, `calendar_feed_url`) stay in place, unread, so an older build still finds them.
- **Ids are kept.** `calendar_events.id` values are copied as they are. That keeps working:
  - `calendar_reminders.event_id`
  - `items.parent_event_id`
  - `feed:{id}` refs in history, conversation, sent reminders and Discord threads
- **Copy first, then migrate.** Before anything changes, a copy is made with the existing backup code: `waypoint-before-calendars.db`, kept until the user deletes it.
- **Runs once.** The preference `calendars_migration = 1` is set in the same transaction as the last step. A crash before that leaves the old tables untouched, and the next start tries again.
- **Server mode.** The server database migrates on the server, and the PC's local database migrates on the PC. The old routes stay for one release, so a PC and server one version apart still work (1.6).

### 4.2 New tables

```sql
CREATE TABLE calendars (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    url TEXT NOT NULL DEFAULT '',          -- '' for events kept from a link removed earlier
    usually TEXT,                          -- EventType or NULL
    travel_minutes INTEGER NOT NULL DEFAULT 0,
    reminders INTEGER NOT NULL DEFAULT 1,
    leave_alerts INTEGER NOT NULL DEFAULT 0,
    position INTEGER NOT NULL DEFAULT 0,
    etag TEXT, last_modified TEXT, body_hash TEXT,
    checked_at TEXT, changed_at TEXT, last_error TEXT,
    failures INTEGER NOT NULL DEFAULT 0, next_try_at TEXT,
    from_setup_file INTEGER NOT NULL DEFAULT 0,
    added_at TEXT NOT NULL, removed_at TEXT
);

CREATE TABLE regular_schedule (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    type TEXT NOT NULL,                    -- Class, Shift, Appointment, Event
    place TEXT,
    days TEXT NOT NULL,                    -- "Monday,Wednesday"
    start_time TEXT NOT NULL, end_time TEXT NOT NULL,   -- "HH:mm"
    travel_minutes INTEGER NOT NULL DEFAULT 0,
    leave_alerts INTEGER NOT NULL DEFAULT 1,
    plan_night INTEGER NOT NULL DEFAULT 1,
    starts_on TEXT, ends_on TEXT,          -- optional first and last day
    skip_dates TEXT,                       -- "2026-10-16,2026-11-26"
    position INTEGER NOT NULL DEFAULT 0,
    added_at TEXT NOT NULL, removed_at TEXT
);
-- plus calendar_type_rules from 3.4
```

### 4.3 Steps

1. **Back up** (4.1).
2. **Create** `calendars`, `regular_schedule` and `calendar_type_rules`.
3. **The feed link.**
   - Read `calendar_feed_url` from preferences, else `calendarFeedUrl` from `settings.json` (then `from_setup_file = 1`).
   - Insert calendar id 1. Its name comes from the host (Canvas for `instructure.com`). Usually: **Deadline**, because today every feed event is treated as a deadline. Reminders on. Time to leave off.
   - If `calendar_events` has rows but there is no link (it was removed earlier, and "what it already added stays"), insert "Earlier calendar" with `url = ''` instead. It is never fetched and its events stay.
4. **Rebuild `calendar_events`.** SQLite can't drop the `UNIQUE (uid)`, so this uses the documented table-rebuild steps:
   1. `PRAGMA foreign_keys = OFF` outside the transaction.
   2. `BEGIN`, then create `calendar_events_new` with the new columns and `UNIQUE (calendar_id, uid, occurrence)`.
   3. `INSERT INTO calendar_events_new (id, calendar_id, uid, occurrence, title, course, due_date, due_at, done, done_at, nudges, canceled, due_override, due_override_at, reopened, type, guess, confidence, type_source, repeats, hidden) SELECT id, 1, uid, '', title, course, due_date, due_at, done, done_at, nudges, canceled, due_override, due_override_at, reopened, CASE WHEN <old IsScheduled title words> THEN 'Event' ELSE 'Deadline' END, NULL, NULL, 'old', 0, 0 FROM calendar_events`.
   4. Drop the old table, rename the new one, recreate the indexes.
   5. `PRAGMA foreign_key_check` must return nothing, else roll back.
   6. `COMMIT`, then `PRAGMA foreign_keys = ON`.

   `type_source = 'old'` means the next read replaces the type with a guess. With Usually: Deadline, that gives the same result as today for anything the guesser isn't sure about.
5. **Classes to regular schedule.** Run `ClassSetup.Combine(settings.json schedule, preference class_schedule)` exactly as today. Each `ClassMeeting` becomes one row:

   | Old | New |
   |---|---|
   | `Course` | `name` |
   | `Room` | `place` |
   | `Days` | `days` |
   | `Start`, `End` | `start_time`, `end_time` |
   | `TravelMinutes` | `travel_minutes` |
   | `TermStart`, `TermEnd` | `starts_on`, `ends_on`. Empty when they were unset (the old MinValue..MaxValue). |
   | `NoClassDates` | `skip_dates` |
   | (fixed) | `type = 'Class'`, `leave_alerts = 1`, `plan_night = 1` |

   `FirstWarningMinutes` stays a global setting. Classes keep exactly today's alerts and bedtime.
6. **Filters.** `UPDATE todo_filters SET source = 'Group' WHERE source = 'Class'`. Positions and names are unchanged. Each existing course filter is nested under calendar 1 if its course appears there.
7. Set `calendars_migration = 1` and commit.
8. **First read.** The next read of calendar 1 replaces `type_source = 'old'` rows with guesses. A row whose new type differs from its old one is listed in Check these, so nothing changes silently: "4 events from Canvas look like exams now. Check these."

### 4.4 What the user sees afterwards

- Settings → Schedule shows "Canvas" (or the host name) under Calendar links, and the classes under Regular schedule, each marked Class with its days, times, place and term dates.
- To do looks the same. Canvas deadlines are still deadlines. Canvas events that used to count as scheduled (help sessions, office hours) are still events. Exams found by the guesser get exam alerts.
- Bedtime, Time to leave and the top bar work as before for classes.

### 4.5 Migration tests (made-up data)

- A fixture builder creates the **old** schema (SQL copied from `WaypointDatabase.Schema.cs` at `0ae73d2`) with:
  - two made-up classes ("CS 101", "ENGL 101") and term dates
  - a made-up feed link `https://example.instructure.com/feeds/calendars/user_made_up.ics`
  - 6 feed events: one done, one moved (`due_override`), one with nudges and `calendar_reminders`, one with a step item (`parent_event_id`), one past, one "Office Hours"
  - a class filter
  - history rows with `feed:` refs
- Tests:
  - After the migration, every id, done flag, override, reminder, step link and history row is unchanged.
  - The classes are regular entries with the same days and times.
  - The filter is a Group filter.
  - Running the migration twice is a no-op.
  - A failure injected at step 4.4 leaves the old database byte-for-byte as it was, and the next start succeeds.
  - The "removed link, events stay" case makes "Earlier calendar".
  - `settings.json`-only link and classes migrate with `from_setup_file = 1`.
  - Bedtime and leave times before and after migration are equal for 14 made-up mornings.

### 4.6 Android

The phone has no classes or feed, so there's nothing to carry over. Room goes from version 1 to 2 with a `Migration(1, 2)` that creates `calendars`, `calendar_events`, `calendar_type_rules` and `regular_schedule` with the PC's column names and text forms (as `items` already does). A `MigrationTestHelper` test checks it against `schemas/…/1.json`.

---

## 5. Wording changes

Plain words, no dashes as punctuation. Exam and study wording stays where it really is about an exam.

| Where | Before | After |
|---|---|---|
| Settings column | Classes | Schedule |
| Settings, schedule section title | Classes | Regular schedule |
| Empty state | No classes yet. | Nothing here yet. Add anything that happens every week, like a class, practice or a shift. |
| Form title | Add a class | Add to your schedule |
| Form title, editing | Change {course} | Change {name} |
| Name hint | Name, like CS 101 | Name, like CS 101 or Soccer practice |
| Automation names | Class name / Class days / Class start / Class end / Class place / Minutes to get to class | Name / Days / Starts / Ends / Place / Minutes to get there |
| Term label | The term's first and last day | First and last day (optional) |
| Term pickers | First day of the term / Last day of the term | First day / Last day |
| Cancel tooltip | Stop editing this class | Stop editing |
| Section note | Save keeps the class typed above, if there is one, and the term's days. Time to leave comes before each class, earlier by the minutes to get there, and changes are used straight away. | Save keeps what's typed above. Time to leave comes before each one that has it turned on, earlier by the minutes to get there. Changes are used straight away. |
| Validation | Give the class a name, like CS 101. | Give it a name, like CS 101 or Soccer practice. |
| Validation | Keep it to 30 classes or fewer. | Keep it to 30 or fewer. |
| Validation | No classes came with that, so nothing changed. | Nothing came with that, so nothing changed. |
| Saved | Saved. There are no classes now. / Saved. Waypoint uses these {n} classes straight away. | Saved. Your regular schedule is empty now. / Saved. Waypoint uses these {n} straight away. |
| Feed field label | Calendar feed link, for assignments and events | Calendar links |
| Feed hint | Paste the calendar's .ics or webcal link | Paste a calendar link from Google, Outlook, iCloud, Canvas or anywhere else |
| Bad link | That doesn't look like a feed link. Copy the whole link, which starts with https:// and often ends in .ics. | That doesn't look like a calendar link. Copy the whole link. It starts with https:// or webcal:// and often ends in .ics. |
| Feed saved | Saved. Reading the feed now, then every hour. | Added {name}. Reading it now, then every hour. |
| Feed removed | Removed. … what it already added stays. | Removed {name} and its events. Undo |
| No link | Paste the feed link first. | Paste a calendar link first. |
| Parser | The calendar feed didn't return a calendar. | That link didn't give back a calendar. Check that it's the whole link. |
| Status label | Calendar feed | Calendars |
| Top bar | CS 101, Today 1:00 PM / ABC 100 · Leave by 12:45 PM | Next: CS 101, today 1:00 PM / ABC 100 · Leave by 12:45 PM |
| Warning card | {Course} coming up / Leave by: {time} Room: {room} | {Title} coming up / Leave by {time}. {Place} |
| Leave card | Time to leave / Class: {course} Room: {room} | Time to leave / {Title}, {place} |
| Status bar | Couldn't update the calendar, so it may be out of date. It tries again every hour, and Settings shows more under Connections. | Couldn't read {name}, so it may be out of date. Waypoint tries again on its own, and Settings shows more under Schedule. |
| Status bar | Couldn't plan assignment reminders yet. Waypoint will try again on its own. | Couldn't plan deadline reminders yet. Waypoint will try again on its own. |
| Row menu | Use feed date | Use calendar date |
| Undo bar | {title} is back on its feed date | {title} is back on its calendar date |
| Card tooltip | No more reminders for this assignment. It stays on your list. | No more reminders for this one. It stays on your list. |
| Mark tip | Schoolwork | Has a due date |
| Add form picker | Class or filter | Filter |
| Ask examples | paper due friday / I finished the paper | dentist friday at 3 / I finished the report |
| Briefing | Class: CS 101 at 9:00 AM | First up: CS 101 at 9:00 AM, leave by 8:45 AM |
| Late check-in | Tomorrow: {course} at {time} | Tomorrow: {title} at {time} |
| Suggestion card | Class until 10:30 AM. A suggestion will be here after. | {Title} until 10:30 AM. A suggestion will be here after. |
| Discord `/today` | Classes, what's due, and safe to spend today | Your schedule, what's due, and safe to spend today |
| Discord help | /today: classes, what's due, and safe to spend | /today: your schedule, what's due, and safe to spend |
| Discord form | Class or filter / Leave empty for Personal | Filter / Leave empty for Personal |
| Discord card | Class: {course} | Group: {course} |
| Discord error | There's no class or filter called {place}. | There's no filter called {place}. |
| Notes + menu | Record lecture... | Record audio... |
| Record window title | Record a lecture | Record |
| Record question | Record a lecture now? | Record now? |
| Record source | Microphone, for a class in the room | Microphone, for people in the room |
| Mark note | Around then the lecture said: … | Around then the recording said: … |
| Restore blocked | A lecture is recording. Stop the recording first, then restore. | A recording is running. Stop it first, then restore. |
| Waiting form hint | name@school.edu | name@example.com |
| Sorter prompt | You sort quick notes that a student jots down into a personal assistant. | You sort quick notes that someone jots down into a personal assistant. |
| Nudge prompt | You plan reminders for a student's upcoming assignments from a course calendar. | You plan reminders for someone's upcoming deadlines from their calendars. |
| Sorter context | Next class: {course} on {…}, leave by {HH:mm} | Next commitment: {title} on {…}, leave by {HH:mm} |
| Whisper hint | Classes: … Assignments: … | Names: … Coming up: … |
| Getting set up (new) | (none) | Add a calendar link, if you use one |
| Getting set up (new) | (none) | Add what happens every week, like classes, practice or shifts |
| README line 6 | **School**, for anyone with classes: course calendar sync, class schedules and alerts, lecture recording and transcription, study windows, practice questions | **Calendars and schedule**: calendar links from anywhere, a regular weekly schedule, Time to leave and bedtime from your first commitment. **For school**: exams, study windows, practice questions and class folders, when you have classes. |
| Android manifest comment | There is no internet permission: everything stays on the phone. | Internet is used only for calendar links and sync, and only after they are turned on in Settings. |

Kept as they are: "Exam", "Got it", "Study for this exam", "Practice questions", "Folder for a class", "Record this class?", "Offer to record when a class starts", "Bed by {time} for {commitment}".

---

## 6. Build plan

Five parallel lanes after one small first task. Every task ships with its tests green on both apps' suites. No task opens or copies the user's real database.

### 6.1 Order

```
S0 shared vectors ──┬── P1 PC parser v2 ──┐
                    ├── P2 PC guesser ────┼── P3 PC storage + migration + sync ──┬── P5 PC UI
                    │                     │                                      └── P6 Server, Discord, prompts, README
                    │   P4 PC commitments (starts after S0, alongside P1/P2) ────┘
                    └── A1 Android parser + guesser ── A2 Android data + fetch ── A3 Android "Week and calendar" page
```

P4 and A1 don't touch the same files as P1 to P3, so they run at the same time.

### 6.2 Tasks

**S0. Shared rules and vectors** (small, first)
- Write `shared/calendar/runtime/rules.json`, `windows-zones.json`, `tests/guess-vectors.json` (the 44 cases in 3.6, plus edge cases for ties, the "final" exceptions and phrase removal), and `tests/ics/*.ics` with `ics-vectors.json`. The fixtures cover: Canvas UTC and all-day; Google with `TZID=America/Chicago` and weekly `RRULE` with `EXDATE` and a moved `RECURRENCE-ID`; Outlook with `TZID="Eastern Standard Time"`; iCloud floating times with `X-WR-TIMEZONE`; a DST week; a cancelled override; unsupported `BYSETPOS`; folded lines and escapes.
- Acceptance: a tiny loader test exists in both the C# and Kotlin suites and reads every file. Each vector is hand-checked in a comment column.

**P1. PC parser v2** (`src/Waypoint.Core/Calendar`)
- `IcsParser` v2 plus `RecurrenceExpander`: everything in 2.2 and 2.3.
- Acceptance: all `ics-vectors.json` cases pass. Today's 6 `IcsParserTests` still pass, or are updated only where the new fields appear. A 5,000-event file parses in under 1 second.

**P2. PC guesser** (`src/Waypoint.Core/Calendar/EventGuesser.cs`)
- Rules from `rules.json` (embedded), the scoring in 3.2 and 3.3, user rules, and the title stem.
- Acceptance: all `guess-vectors.json` cases match type, guess and confidence. Property test: adding a user series rule always gives that type with confidence 100.

**P3. PC storage, migration and sync** (`Data/`, `Calendar/`, `Background/WaypointWorker.CalendarFeed.cs`)
- Tables in 4.2, migration in 4.3, `CalendarLinkSync` with ETag, hash and back-off, per-calendar and window-aware `ReplaceCalendarEvents`, type rules, de-duplication (2.5), reminders by type (2.7).
- Acceptance:
  - All migration tests in 4.5.
  - A fake HTTP handler proves a 304 and a same-hash 200 make no writes.
  - The back-off schedule and `Retry-After` are honored.
  - Two calendars sharing a UID show once.
  - A typed "Paper 2" and a feed "Paper 2 [ENGL 101]" on the same day show as one row, and Done on either marks both.
  - "Not the same" stays split across reads.
  - Removing a calendar and pressing Undo restores done marks.

**P4. PC commitments** (`src/Waypoint.Core/Schedule`, `Capture/NextAction.cs`, `Briefing.cs`, `LateCheckIns.cs`, `ItemMarks.cs`, `WeekLayout.cs`)
- `RegularSchedule`, `Commitment`, `Commitments` (regular entries, work shifts, calendar events by type, typed exams), `LeaveAlertTracker`, and bedtime on `HasEarlyStart`.
- Acceptance:
  - Every existing class, bedtime, wind-down, late check-in, next-action and week test passes after being moved to Class-type entries, with the same expected times.
  - New cases: an 8 AM calendar appointment sets bedtime; a 9 AM plain event does not; a work-from-home calendar shift sets bedtime but gets no leave alert; an afternoon class is still not an early start.

**P5. PC UI** (`src/Waypoint.App`)
- Settings → Schedule (calendar links list with Add, Rename, Usually, Minutes to get there, Reminders, Time to leave, Refresh now, status line, Remove with Undo; regular schedule editor; Check these; Hidden).
- To do rows and menus (2.6, 3.4), Week colors by type, top bar next commitment, Getting set up steps, school-only pieces hidden without school data, every App string in section 5.
- Acceptance:
  - UI tests for adding a link (fake HTTP), correcting a type with "Also for 3 like it", hiding a series, Check these count.
  - Study and record entry points hidden with no Class data and shown with it.
  - Automation names updated in `AutomationNamesTests`.
  - Tab order kept.

**P6. Server, Discord, prompts, README** (`src/Waypoint.Server`, `Discord/`, `Capture/ClaudeCliSorter.cs`, `Notes/NoteWriter.cs`, `Transcription/WhisperText.cs`, `README.md`)
- New routes and one-release aliases (1.6), Discord wording, sorter and nudge prompts, the optional AI refinement of Check these (off by default), README sections.
- Acceptance: `PagesApiTests` and `ApiTests` cover new and old routes. A server-mode test shows the PC following the server's schedule and calendars. Prompt snapshot tests contain no "student". A README check finds no "feed link" or "Classes" section left.

**A1. Android parser and guesser** (`android/app/src/main/kotlin/…/core/calendar/`)
- A Kotlin port of P1 and P2, reading the same `rules.json` from assets.
- Acceptance: the same `ics-vectors.json` and `guess-vectors.json` pass as JVM unit tests. Can start right after S0. P1 and P2 being done first helps but isn't required.

**A2. Android data and fetch**
- Room v2 migration (4.6), the opt-in switch and its text (2.8), link storage outside backups, an `HttpURLConnection` fetcher with ETag, hash and back-off, a background read, `Commitments` in Kotlin, reminders by type through `ReminderAlarms`.
- Acceptance:
  - `MigrationTestHelper` 1 to 2.
  - With the switch off, no fetch is ever made (a test fetcher records calls).
  - Backup rules exclude `calendar_links.xml`.
  - Fake fetches of the shared ICS fixtures fill the tables as `ics-vectors.json` expects.
  - An appointment gets an evening-before notification.

**A3. Android "Week and calendar" page** (the agent about to be planned)
- **This plan replaces gap #34 "Classes and exams".** That agent builds:
  - the Week grid (gap #36) from `Commitments` and calendar events, colored by type
  - Settings → Calendar links and Regular schedule
  - calendar rows on To do (2.6)
  - "What is this? ▸" and Hide on rows
  - the top-bar date with the next commitment (gap #42)
- Bedtime (gap #35) and briefings (gap #38) come later and must use `Commitments`, never a class list.
- Acceptance: Compose tests for the opt-in screen text, adding a link, correcting a type (it sticks across a refresh), and the Week showing a made-up weekly class, a shift and an all-day event in the right places.

### 6.3 Fitting with the Android page wave

- **The To do parity agents** (gap list section 1) can carry on. The only shared files are `ItemGroups.kt` (add calendar rows behind a flag until A2 lands) and `ReminderPlan.kt` (A2 adds `forDeadline` and appointment leads next to the existing exam leads).
- **The Week and calendar agent** should be planned as A3 and started after A1. It can build its screens against an in-memory fake of A2's repository while A2 is in progress.
- **Nobody builds a "Classes" screen.** Regular schedule covers it.

---

## 7. Open questions

History: asked before this plan was built.
1. **New Android dependencies.**
   - `kotlinx-serialization-json`, so the phone reads the shared rules file. The plugin is already applied, but the JSON library isn't.
   - `androidx.work` (WorkManager), for the background calendar read every few hours. Without it, calendars refresh only when the app is opened.

   Is adding both OK?
2. **Calendar work shifts and pay.** A shift found in a calendar link sets bedtime and shows on Week. Should it also count toward the pay estimate, or should pay stay only from Work hours in Settings (the plan's default)?
3. **School tools.** The plan shows practice questions, study windows, class folders and the record-at-class-start offer only when there is a class or an exam. Is that right, or would you rather have one "School tools" switch in Settings?
4. **AI help on the PC.** Sorting unsure calendar events with Claude is off by default and sends only titles, times and calendar names. Keep it off by default?

## Decisions (2026-12-08)

1. **Android packages:** kotlinx-serialization-json and WorkManager are approved. Both are first-party Kotlin and AndroidX.
2. **Shifts and pay:** shifts found in a calendar don't count toward pay unless the user marks them "Count toward pay".
3. **School tools:** they show automatically when there's a class or an exam. There's no switch.
4. **AI help with unsure guesses:** off by default. It can be turned on in Settings > AI.
