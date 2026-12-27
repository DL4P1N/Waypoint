# Shared calendar files

The PC app (C#) and the Android app (Kotlin) each have their own calendar parser and event guesser. Both read the
files here, and both must pass the same vectors. The plan is `docs/design/general-calendar-plan.md`, sections 2 and 3.

```text
runtime/rules.json          the guesser's words, phrases, weights and threshold (packed into both apps)
runtime/windows-zones.json  Windows zone names (Outlook's TZID) to IANA names, from CLDR
tests/guess-vectors.json    made-up events with the type, guess, confidence and source each must get
tests/todo-vectors.json     which events To do lists, by type and day (plan 2.6)
tests/ics/*.ics             made-up calendar files (CRLF, kept byte for byte by .gitattributes)
tests/ics-vectors.json      every occurrence a parser must read from each .ics file
tests/schedule-vectors.json regular schedule entries and calendar events that are the same thing, and what counts each day
```

Everything here is made up: no real courses, schools, employers, people or places.

## How the apps use them

- **C#.** `Waypoint.Core.csproj` packs `runtime/*.json` as resources, read with `SharedCalendarFiles.Read`.
  `Calendar/EventGuesser.cs` is the reference guesser. `tests/Waypoint.Core.Tests` copies this whole folder next to
  the tests, and `SharedCalendarFilesTests` checks every file's shape and runs every guess vector.
  `Calendar/IcsParser.cs` reads calendars, and `IcsVectorTests` runs it over every ICS fixture.
- **Kotlin.** Add `../../shared/calendar/runtime` as an assets folder and read `../../shared/calendar/tests/...` from
  JVM unit tests, with one test per vector.
- **Changing anything.** A change to `rules.json` or to either guesser lands with its vector changes, and both test
  suites pass in the same change. Never edit an expected value to make a test pass without redoing its note by hand.

## rules.json

Every field is required unless marked optional. The C# reader refuses unknown fields.

| Field | Meaning |
|---|---|
| `types` | All six types. Their order breaks ties: Exam, Deadline, Class, Shift, Appointment, Event. |
| `threshold` | A guess at or above this confidence is used. Below it, the calendar's Usually type is used, else `fallback`. |
| `confidencePerPoint` | Confidence is `min(100, confidencePerPoint × margin)`. |
| `userRules.series`, `userRules.title` | Confidence given by a series rule (100) and a title rule (90). |
| `fallback` | The type used when unsure and the calendar has no Usually type. |
| `groupSuffix` | Splits "Paper 2 [ENGL 101]" into `title` and `group`. An empty group counts as none. |
| `phrases[]`, `words[]` | `{ type, weight, match[] }`. A word list may have `unlessTitleHas[]` (optional). |
| `courseCode` | `pattern` (searched in the title as typed, case kept), `datedTypes`, `datedPoints`, `classPoints`. |
| `shape` | S1 to S6, below. Minutes are inclusive bounds. |
| `calendar` | C1 to C3, below. |
| `base` | Points every event gets (Event +1). |

Regex patterns spell out `[0-9]` and `[ \t]` instead of `\d` and `\s`, which mean more in .NET than in Java, so both
read them the same way.

### The steps

Text is the title with the group suffix removed, lowercased, every character that isn't a letter or digit turned
into a space, then split on spaces. Calendar names are read the same way.

0. **User rules.** Only rules with a type count. A series rule whose key is the event's UID gives its type at
   `userRules.series` and stops. Otherwise a title rule whose key equals the title stem gives its type at
   `userRules.title` and stops. The stem is the title with the suffix removed, lowercased, `[0-9]+` runs turned to
   `#`, and runs of spaces, tabs and line breaks turned to one space, trimmed. Punctuation stays: "Quiz  12: Ch. 3"
   is "quiz #: ch. #".
1. **Phrases.** Every phrase is looked for at every position, overlaps allowed. Each type gets its highest matched
   weight. The words at the positions a match covers sit out step 2. Words elsewhere still count.
2. **Words.** From the words left, each type gets its highest matched weight. A list with `unlessTitleHas` is skipped
   when any of those words is anywhere in the title. Steps 1 and 2 add up.
3. **Course code.** There is one when there's a group, or `pattern` matches the title. If any of `datedTypes` has
   points, the one with most gets `datedPoints` (the first listed wins a tie, so Exam). Otherwise Class gets
   `classPoints`.
4. **Shape.** Lengths are real elapsed time between the start and end instants, in seconds, so they are right across
   a clock change. An end that isn't after the start counts as no length.
   - S1 `deadlineLike`: timed, and no length, or it starts or ends at `lateTime` (hour and minute, user's zone).
   - S2 `weeklyMeeting`: timed, repeats weekly, length within bounds. Weekly means the RRULE has `FREQ=WEEKLY` (any
     INTERVAL), or `seenWeekly` is true. `pointsWithCourseCode` when step 3 found a code.
   - S3 `longBlock`: timed, length within bounds.
   - S4 `allDay`: all-day, and no `datedTypes` has points after step 3. `multiDayPoints` when the end date is 2 or
     more days after the start date. No end date means one day.
   - S5 `address`: doesn't repeat (no RRULE and not `seenWeekly`), and the trimmed location matches `pattern`.
   - S6 `videoLink`: the location plus the first `descriptionChars` characters of the description, lowercased,
     contain one of `hosts`.
5. **Calendar.** C1: the calendar's Usually type gets `usuallyPoints`. C2 `workCalendar`: timed, and the calendar
   name has one of `nameWords`, or its lowercased host contains one of `hostContains`. C3 `holidayCalendar`: the
   calendar name has one of `nameWords`, timed or not.
6. **Base.** `base.type` gets `base.points`.

Then the types are ranked by points, ties in `types` order. The top is the guess, `margin` is top minus second, and
confidence follows. A user rule's guess is its type.

## guess-vectors.json

- `timeZone`: the zone the local times are in.
- `calendars`: `{ name, host, usually? }` by key.
- `cases[]`:
  - `id`.
  - `planRow` (optional): the row in the plan's table, 1 to 44.
  - `calendar`: a key into `calendars`.
  - `note`: the points, worked out by hand.
  - `event`: `uid`, `title` (with any suffix), `start`, `end`, `allDay`, `rrule`, `location`, plus `description` and
    `seenWeekly` (both optional). Timed values are local `yyyy-MM-ddTHH:mm:ss`. All-day values are `yyyy-MM-dd`, and
    `end` is the day after the last day.
  - `rules[]`: `{ scope: series | title, key, type, hidden? }`. A null type only hides.
  - `expect`: `type` (used), `guess` (top), `confidence`, and `source` (`guess`, `user` or `title`, as stored in
    `type_source`). All four must match.

## todo-vectors.json

- `today`: the day To do is looked at.
- `cases[]`: `id`, `type`, `date` (the event's first day), `endDate` (optional, the day after its last), `done`
  (optional), `note`, and `shows`: the day it's listed under, or null when it isn't on To do. A done one may still be
  crossed out on the page; the cases only cover one that's over.

The PC runs them in `CalendarToDoVectorTests` and Android in `CalendarTodoTest`. The iPhone's To do has no calendar rows.

## ics-vectors.json

- `deviceTimeZone`, `now`: the device's zone and the moment of the read.
- `windowStart`, `windowEnd`: `now` minus 30 days and plus 180 days. An occurrence is kept when its start is on or
  after the start and before the end. An all-day occurrence starts at midnight in the device zone.
- `fixtures[]`: `file`, `calendarName` (`X-WR-CALNAME`, or null), `unknownZones` (TZIDs that had to fall back),
  `partialRepeats` (true when an unsupported rule part cut a series short), `note`, and `occurrences[]`.
- Each occurrence, matched by `uid` and `occurrence` in any order:
  - `occurrence`: "" for a one-off. For a series, its original start written as the series' DTSTART writes it:
    `yyyyMMdd` for all-day, `yyyyMMddTHHmmssZ` for UTC, `yyyyMMddTHHmmss` for a TZID or floating time. An override
    keeps the key of the occurrence it replaces, whatever form its RECURRENCE-ID uses.
  - `title` (suffix split off, spaces collapsed) and `group`.
  - `allDay`. Timed: `start` and `end` as UTC instants (`end` equals `start` with no DTEND or DURATION), `date` is
    the start's date in the device zone, and `endDate` is null. All-day: `start` and `end` are null, `date` is the
    day, and `endDate` is exclusive (one day when there's no DTEND).
  - `location`, `description`. A backslash-escaped newline is a space in SUMMARY and LOCATION, and a line break in
    DESCRIPTION. Both are trimmed, and an empty one is null.
  - `repeats`: true for every occurrence of a series (RRULE, RDATE or RECURRENCE-ID).
  - `note` (optional): why, by hand.

## schedule-vectors.json

A regular schedule entry that a calendar also has counts once, as the calendar has it that day (plan 2.5). The PC's
`SameCommitment.cs` and the phones' `Commitments.kt` both run every case.

- `timeZone`: the device's zone. Every time in the file is local wall clock in it.
- `cases[]`: `id`, `note`, `entries[]`, `events[]` and `days[]`, and for some `noClassDates[]`: days nothing typed
  happens, on which a class the calendar moved there is still the typed class.
- `entries[]`, the regular schedule: `id`, `name`, `type`, `days` (weekday names), `start`, `end`, `place`,
  `travelMinutes`, `leaveAlerts` (Time to leave) and `planNight` (Plan my night around it).
- `events[]`, timed calendar events of any type but Deadline, none hidden: `id`, `title`, `group`, `place`, `type`,
  `start`, `end` (equal to `start` with no length), and its calendar's `calendarTravelMinutes` and
  `calendarLeaveAlerts`. A repeating event has `series`, and `original`: its occurrence key, when the series first
  had it on the series' own clock. That's another time zone's clock for a calendar in one, and is then read by how
  far the series' other keys are from their starts.
- `days[]`: a `date` and `expect[]`, what the regular schedule gives that day in start order: each entry as typed
  (`event` null), or as the event standing in for it (`event` is its id). An entry the calendar canceled or moved that
  day isn't listed, and neither are calendar events that stand in for nothing.
  - `entry`, `event`, `title`, `start`, `end`, `place`, `type`, `planNight`.
  - `leaveMinutes`: how long before the start Time to leave says to go, 0 with no alert. A work shift never gets one.

### Choices both parsers make

The vectors pin most of these down. Where they don't, the C# and Kotlin parsers still make the same choice:

- A changed occurrence (RECURRENCE-ID) replaces the series occurrence at the same instant. When there is none, its
  key is the RECURRENCE-ID written in the series' own form. It is read from its own lines only: with no DTEND or
  DURATION it has no length, and it borrows no title or place from the series.
- A canceled one with RANGE=THISANDFUTURE takes away every occurrence from that one on, except those with a change of
  their own. RANGE on a moved one isn't read: only the occurrence it names moves.
- COUNT counts the rule's occurrences before EXDATE takes any away.
- An X-WR-TIMEZONE that isn't known is listed in `unknownZones`, before any unknown TZID.
- DURATION days follow the wall clock in the event's zone (P1D across a clock change is 23 or 25 hours). DTEND gives
  the real elapsed time between DTSTART and DTEND.
- With the same UID twice and no RECURRENCE-ID, the first one is the event. An event with no UID gets
  `no-uid-{its place in the file}-{its DTSTART}`.
- END:VEVENT ends the event even when a block inside it, such as a VALARM, was never closed.
- A calendar past a limit is a failed read, which keeps the events already stored: a line of 1,000,000 characters,
  500,000 lines, 50,000 events, blocks 100 deep, 10,000,000 steps of work on repeats, or 40,000,000 characters of text
  over all its occurrences (`IcsLimits.cs` and `IcsLimits.kt`, which say why each is well above a real calendar). The
  PC also stops after 30 seconds. A title is cut at 1,000 characters, and at most 10 unknown zones are listed.
- Weekly detection (`seenWeekly`) groups events without an RRULE by title stem, weekday and local start time, and
  needs 3 dates in a row a week apart.

## windows-zones.json

`zones` maps each Windows zone name to the CLDR `windowsZones.xml` default (territory 001). It was read through the
ICU data in .NET, which comes from CLDR. CLDR data is under the Unicode License v3, noted in the file.

## On the phone

The phone reads its own calendar links (`android/.../data/calendar/ScheduleRepository.kt`) with the PC's fetch rules
(`CalendarLinkFetcher.cs`, ported as `core/calendar/CalendarFetch.kt`): https only with webcal mapped, at most 5
redirects and never down to http, 30 seconds, 10 MB, ETag and Last-Modified sent back, a SHA-256 of the body, and
waits of 1, 2, 4, 8, then 24 hours after failures, longer when a 429 or 503 says Retry-After. The link never goes in
an error, a log or the database: it lives in `calendar_links.xml`, which Android's backups leave out.

One rule sits on top of the shared guesser in both apps (`core/calendar/CalendarTyping.kt` on the phone,
`Calendar/CalendarTyping.cs` on the PC): a work shift is never guessed. A guessed Shift takes the calendar's Usually
type, else Event, unless the calendar is Usually Work shift or a correction says so. The guess itself stays Shift, so
the vectors here still hold.

## On the PC

The PC reads its calendar links with `Calendar/CalendarLinkSync.cs`, one calendar at a time and with the same fetch
rules, and keeps each occurrence as a `calendar_events` row keyed by calendar, the event's UID and the occurrence
(`Data/WaypointDatabase.CalendarEvents.cs`). A read replaces only the occurrences that start inside its window, so
done marks on older ones stay. The link is kept in the `calendars` table's `url` column, which never syncs and is
never shown: only the host is.
