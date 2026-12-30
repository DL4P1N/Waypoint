# Sync between the PC and the phone

Status: built. The PC, the Android app and the iPhone app all sync this way. Written 2026-12-08 as a design, against
`main` at 0ae73d2 and the Android foundation merged after it (`android/CONTRIBUTING-android.md`, `data/Sync.kt`). The
phones' sync engine lives in the shared module (`android/shared/.../sync/`), and both phones use it.

## Decisions at a glance

- **Peer to peer, no account, no server.** The phone talks straight to the PC on the home network. Server mode was
  retired on 2026-12-09 (section 4), so there is no server peer either.
- **Transport:** one TLS connection on TCP port 5281, carrying length-prefixed JSON messages. The PC listens with
  `TcpListener` and `SslStream`, which are in the base .NET runtime, so the PC needs no web server and no new runtime.
  The phone is always the client.
- **Crypto:** TLS 1.2 or 1.3 with the PC's self-signed certificate pinned by the SHA-256 fingerprint in the QR code.
  The QR also carries a one-time pairing key that the phone proves it holds (HMAC-SHA256). Pairing gives the phone its
  own device key, which it uses to log in afterwards. Only platform crypto on both sides.
- **Discovery:** mDNS (`_waypoint-sync._tcp`, Windows `DnsServiceRegister`, Android `NsdManager`, iPhone Bonjour), with the last
  address that worked and the QR's addresses as fallbacks.
- **Changes:** every synced row has a `uid`. Each device keeps a change log in the database, filled by triggers, with
  a local sequence number for cursors and a hybrid logical clock (HLC) stamp for conflicts.
- **Conflicts:** the newest change wins **per field group**, not per row. Groups are fields that only make sense
  together (a date with its time and reminders). On top of that: Done beats a concurrent edit of the same occurrence,
  Done beats Past, two closes of one occurrence become one, notes edited in two places keep both versions, and
  same-name lists join.
- **Settings at pairing:** when a phone pairs and a setting is set differently on it and on the PC, the phone asks
  whose settings to keep (2.3). Everything else is kept from both.
- **Reminders** travel inside their item, as one list, not as rows. That stops two devices from each making a copy
  of the same reminder.
- **PC schema:** a `uid` column on each synced table, filled for existing rows, plus four `sync_*` tables and
  generated `sync_*` triggers. All of it is made the first time a phone pairs, so a PC that never pairs is unchanged.
  The existing `stamp_*` triggers stay as they are; their pattern is reused.
- **Hand-off:** when a reminder comes due, the phone asks the PC (3 seconds at most). If the PC has had keyboard,
  mouse or controller input in the last 2 minutes, the PC shows its card and the phone posts a silent notice, then
  checks again every 5 minutes. No answer, or nobody at the PC, means the phone rings.
- **Teller** tokens and certificates never sync. Bank data does, once budget comes to the phone.

---

## 1. Data model

### 1.1 What syncs

Phase 1 is what the phone has today: To do, reminders and History. Phase 2 follows the phone pages being built now.
Phase 3 is budget.

| PC table | Android | Syncs | Phase | Notes |
| --- | --- | --- | --- | --- |
| `items` | `items` | Yes | 1 | Kinds Task, Deadline, Reminder, Event, Exam show on the phone. Note, Shopping and Expense are held on the phone (1.2) until its pages take them. |
| `reminders` | `reminders` | Inside its item | 1 | The item's `schedule` group carries the full list. See 1.3. |
| `item_history` | `item_history` | Yes | 1 | Rows. Two closes of one occurrence become one (2.7). |
| `calendar_events` | new `calendar_events` | Yes | 2 | One row per occurrence a PC read from its calendar links, with a uid of its own (rows from the old single feed keep the feed's UID). Each device reads its own links, but the iPhone reads none and shows these ([iphone.md](iphone.md#calendar-events)). |
| `calendar_reminders` | inside its event | Inside its event | 2 | Same as reminders. |
| `lists`, `list_entries` | lists branch | Yes | 2 | A list name is unique, so two lists made with one name join (2.7). Shopping is `items` kind Shopping on the PC. |
| `note_folders` | notes branch | Yes | 2 | |
| `items` kind Note | notes branch | Yes | 2 | Recommend the phone keeps notes as `items` kind Note, as the PC does. |
| `todo_filters` | `todo_filters` | Yes | 2 | |
| `activation_sessions`, `handoffs` | cards branch | Yes | 2 | The PC's `task_ref` text (`item:12`, `feed:4`) becomes a uid on the wire. |
| `waiting_on` | `waiting_on` | Inside its item | 2 | One per item, so it's the item's `waiting` group. |
| `dose_taken` | `dose_taken` | Yes | 2 | One per item and day: same item and day join (2.7). |
| `reminder_answers` | find branch (`reminder_answers`) | Yes | 2 | Rows, added and rarely changed. `item_ref` becomes a uid; the phone keeps `item_id`. The phone learns the suggestion's hard times of day from them. The short-lived `not_now_declined` and `todo_suggestion_skipped` preferences stay on each device, as the PC keeps them. |
| `feedback` | `feedback` | Yes | 2 | Rows, added and rarely changed. `item_ref` becomes a uid; the phone keeps it as `item_id`. |
| `work_hours`, `work_dates` | `work_hours`, `work_dates` | Yes | 2 | Settings, Work hours on both. |
| `bedtime_marks` | `bedtime_marks` | Yes | 2 | One per morning and step: same pair joins. |
| `preferences` (listed keys) | `preferences` | Yes, per key | 2 | Only the keys in 1.8. The phone's table holds only those, each row's uid is `pref:<key>`, and its own device settings stay in SharedPreferences. |
| Budget tables (1.9) | budget tables | Yes | 3 | |
| `captures`, `capture_progress` | | No | | Where typing came from on this PC. An item from another device gets a capture made here, already sorted, with origin `Sync`. |
| `conversation` | | No | | Ask's chat on this PC. |
| `sent_reminders`, `discord_*` (7 tables), `sent_once`, `undelivered_notices`, `held_notices` | | No | | The sender's own delivery records. |
| `note_files`, `pc_note_files`, `note_jobs`, `note_sources`, `note_suggestions`, `transcription_jobs`, `recordings`, `recording_marks` | | No | | Files, audio and AI jobs on this machine. `note_sources` text could sync later. |
| `after_this`, `bedtime_sent` | `reminder_cards`, `after_this` | No | | What this device showed. |
| `change_stamps`, `sync_*` | `tombstones`, `sync_*` | No | | Bookkeeping. |

### 1.2 Records on the wire

A record is one row's full state, split into **groups**. A group is a set of columns that merge as one unit, with
one stamp. Most groups are a single column. `sync/schema.json` (new, shared by both apps, see 7) lists every synced
table, its groups, its references, and the columns that never leave a device.

```json
{
  "t": "items",
  "u": "0b6f9a8e-3c1d-4e1f-9a37-2d5a8c4e7b10",
  "born": "1765201509120-0000-3f2a9c1b",
  "gone": null,
  "g": {
    "kind": { "s": "1765201509120-0000-3f2a9c1b", "v": { "kind": "Task" } },
    "text": { "s": "1765201509120-0000-3f2a9c1b", "v": { "title": "Made up errand", "body": null, "edited_at": null } },
    "schedule": {
      "s": "1765203001044-0002-77d0e1aa",
      "b": "1765201509120-0000-3f2a9c1b",
      "v": {
        "due_date": "2026-12-09", "due_time": "16:00", "end_time": null, "usual_date": null,
        "recurrence": null, "repeat_minutes": null, "remind_before": 15,
        "reminders": [ { "at": "2026-12-09T15:45:00", "message": null, "follow_up": false } ]
      }
    },
    "close": { "s": "1765201509120-0000-3f2a9c1b", "v": { "done": false, "done_at": null, "canceled": false } }
  }
}
```

- `s` is the group's stamp (2.8). `b` is its **base**: the stamp of the last value from another device that this
  device's own edits started from. It's left out when there is none. 2.7 uses it to tell edits made one after the
  other from edits made at the same time.
- A record always carries every group it has, so applying it twice changes nothing.
- Column names are the PC's. Android already uses them. A reference column drops `_id` and holds the target's uid:
  `parent_item_id` is sent as `parent_item`. Text that holds a PC id (`item:12`) is sent as the uid it names.
- Values are typed by `schema.json`: text as a string, numbers as numbers, flags as `true`/`false` (both databases keep
  0/1), dates `yyyy-MM-dd`, times `HH:mm`, moments as local wall time `yyyy-MM-ddTHH:mm:ss`, and instants as UTC
  `...Z`. Moments stay local on purpose: a 9:00 reminder rings at 9:00 wherever each device is, as both apps already do.
- A deleted record is `{"t", "u", "born", "gone": <stamp>}`.
- **A note deleted on the PC** stays there canceled, so Undo can bring it back. The phone's notes have no `canceled`, so
  the phone holds the note whole, out of its list, until `canceled` is false again. If its `text` is newer than the
  delete, someone typed in it on a phone afterwards, and phones go on showing it.
- **A column the sender doesn't have is left out**, and the receiver keeps its own value for it.
- **Held values.** A column the receiver has no place for (Android's `remind_before` on the PC, `amount_cents` on the
  phone) is kept in `sync_fields.held` and sent on unchanged, so nothing is lost when it passes through. The phone's Budget
  forecast reads a to-do's held `amount_cents` from there, so a repeating to-do with an amount is a bill on the phone
  as it is on the PC. A record the
  receiver can't show yet (an Expense item on the phone, a table it doesn't have) is kept whole in `sync_held` and
  passed on. When a later version gains the column, table or kind, it takes the held values in, with their stamps.
  The phone does this as each merge starts (PhoneCodec.adoptHeldFields and SyncAdopt): a held field moves into its
  new column or child table, and a record held whole that it can now show waits to be let out by that merge.
- **What a newer version sends an older PC** (2026-12-28). The phone is often updated first, so the PC keeps what it
  doesn't know yet and passes it on to the other phones:
  - *A table* `schema.json` doesn't list: the record is kept whole in `sync_held` and is in the change log, so the
    feed sends it on as it came. Deleted, only the delete stays, in the change log. The table's name has to be
    written as `schema.json` writes them, the uid and every stamp well formed, and nothing else in it is looked at.
  - *A group or a field* it doesn't list, in a table it does: kept in `sync_fields.held` beside the record's row and
    sent on with it. A change made on the PC to that group keeps the field, as it keeps any held value.
  - *A value* it doesn't know in a field it does (a kind, a way of repeating, what a History row did, a filter's
    sort, a day of the week): the row is written as it came and sent on as it is. Whatever reads that table leaves
    the row out (`WaypointDatabase.Knows`, `Recurrence.TryParse`): it's never shown as some other kind or brought
    back on days the PC would be guessing at, and nothing rings for it. The row isn't kept out of its table as the
    phones keep a kind they can't show, for two reasons. An older version started again after a roll-back finds such
    rows already in its tables, written by the newer version on this same PC, so reading past them has to be safe
    whatever sync does. And the PC's rows point at each other by row id, from tables that never sync too, so taking
    one out and putting it back later would cut those links.

  The version that knows them takes them in when it first opens the database (`WaypointDatabase.TakeInHeld`, run when
  the sync triggers have changed, which they do whenever `schema.json` gives the PC a table, group or column): a held
  value goes into its column with its group's stamp, and a record held whole goes into its table through a merge of
  nothing. Neither gets a new change number, since every other device already has it. A whole record whose parent or
  required value isn't here, or that the database won't take, stays whole and is tried again by each merge. It's
  never left waiting outside the change log, where it would read as deleted.
- **What a newer PC sends an older phone.** Groups, fields and kinds it doesn't know are kept as above. A record of a
  table its `schema.json` doesn't list is left out of the merge (`RoomSyncStore.stage`), since a phone only syncs with
  the PC, which has it. The tables a version knows are kept with its cursor (`SyncSchema.takesIn`, beside the settings
  of 1.8), so the first sync after an update that knows more of them reads the PC's feed from the start.

### 1.3 `items`, field by field

| Group | Wire fields | PC | Android |
| --- | --- | --- | --- |
| `kind` | `kind` | `kind` | `kind` |
| `text` | `title`, `body`, `edited_at` | same. For a note, `body` is `COALESCE(items.body, captures.text)`, as the Notes page reads it | same |
| `made` | `created_at` (UTC, never changes) | its capture's `created_at` | held for now |
| `schedule` | `due_date`, `due_time`, `end_time`, `usual_date`, `recurrence`, `repeat_minutes`, `remind_before`, `reminders` | columns, and its `reminders` rows (`remind_before` held) | columns, and its `reminders` rows |
| `close` | `done`, `done_at`, `canceled` | same | same |
| `dose` | `dose` | `dose` | `dose` |
| `steps` | `parent_item`, `parent_event` | `parent_item_id`, `parent_event_id` | `parent_item_id` (`parent_event` held) |
| `filter` | `filter`, `course` | `filter_id`, `course` | held |
| `folder` | `folder` | `folder_id` | held |
| `about` | `about` | `about` | held |
| `money` | `amount_cents`, `category`, `one_off`, `reimbursed_cents`, `import_key` | same | held (phase 3) |
| `waiting` | `waiting`: `{who, topic, since, follow_up_on, email, replied_at, reply_from, reply_subject}` or null | the item's `waiting_on` row | the item's `waiting_on` row |
| never sent | | `id`, `capture_id`, `client_id`, `generated_at`, `generated_hash` | `id`, `changed_at` (set from the newest stamp on apply) |

**Why reminders ride inside the item.** Both apps rewrite an item's reminders wholesale: Done on a repeating item,
Reopen, Reschedule and Edit all delete them and make new ones, and firing one deletes or moves it. As rows with their
own uids, two devices finishing the same repeating item would each make the next reminder, with different uids, and
it would ring twice. As one sorted list in the `schedule` group, the newest list wins and there is exactly one. The
`reminders` rows keep their uids on Android (the convention stays), but sync doesn't send them as rows. Applying a
`schedule` group replaces the item's reminder rows. The list is sorted by `at`, then `message`, then `follow_up`,
so equal sets compare equal.

**Why the date, time and reminders are one group.** Reminders are planned from the date and time
(`ReminderPlan`). Taking the date from one device and the reminders from another would leave reminders for a day the
item isn't on.

### 1.4 Other tables

- **`item_history`**: groups `entry` (`happened_at`, `action`, `source`, `item`, `kind`, `title`, `course`, `due_date`,
  `next_due_date`, `usual_date`, `reminders`, `undoes`) and `shown` (`hidden`). `item` points into `items`,
  `calendar_events` or `list_entries`, picked by `source`. `undoes` is the uid of the row it undoes. **The two apps
  write `reminders` differently**: the PC as JSON (`[{"At":..., "Message":...}]`), Android as lines
  (`moment<TAB>message`). On the wire it's `[{"at", "message"}]` and each side converts.
- **`lists`**: `name`, `position`, `archived` (`archived_at`), `made` (`created_at`).
- **`list_entries`**: `list`, `text`, `check` (`done`, `done_at`), `removed` (`removed_at`), `made` (`added_at`).
- **`note_folders`**: `name`, `parent`, `position`, `course`, `made`.
- **`calendar_events`**: `feed` (`title`, `course`, `due_date`, `due_at`, `calendar`, `event_uid`, `occurrence`,
  `ends_at`, `end_date`, `location`, `repeats`) and `type` (`type`, `guess`, `confidence`, `type_source`, `hidden`)
  written by the reader, and the user's own groups `close` (`done`, `done_at`, `canceled`, `reopened`), `override`
  (`due_override`, `due_override_at`), and `nudges` (`nudges` plus the embedded `calendar_reminders` list). Which typed
  item an event is shown as is worked out again on each PC, so it stays there.
- **`calendars`**: one group per column, without the link or how reading it went. **`calendar_type_rules`**:
  `calendar`, `rule` (`scope`, `key`), `type`, `hidden`, `remind`, `label` (`title`), `made`, `removed`; both apps keep them, two devices correcting the same series join on calendar, scope and key, and each device applies them to the events it reads. **`regular_schedule`**: one group per column; both apps keep it in a table of the same shape (the PC moved its `class_schedule` preference into it once).
- **`activation_sessions`**: one group per column, `task` as a uid. **`handoffs`**: one group per column.
- **`dose_taken`**, **`bedtime_marks`**, **`reminder_answers`**, **`feedback`**, **`work_hours`**, **`work_dates`**:
  one group per column. Each gets a `uid` column.
- **Preferences**: one record per listed key, with uid `pref:<key>` and one group, `value`.
- **A table the phone gains later.** A record the phone held whole because it had no table for it is written into
  that table at the next merge after an update brings one, so nothing has to be sent again. The PC does the same when
  the updated version opens, and at each merge after (1.2).

### 1.5 Sync bookkeeping

Both sides get the same four tables, inside the user database, made the first time sync is turned on.

```sql
CREATE TABLE sync_clock (                 -- one row: this device's clock and counters
  id INTEGER PRIMARY KEY CHECK (id = 1),
  device TEXT NOT NULL,                   -- 8 hex characters, from this device's id
  wall INTEGER NOT NULL,                  -- HLC milliseconds since 1970, UTC
  counter INTEGER NOT NULL,               -- HLC counter
  seq INTEGER NOT NULL,                   -- the last local change number
  applying INTEGER NOT NULL DEFAULT 0     -- 1 only inside the write that applies another device's changes
);
CREATE TABLE sync_rows (                  -- every synced record this device knows, live or deleted
  table_name TEXT NOT NULL,
  uid TEXT NOT NULL,
  born TEXT NOT NULL,                     -- stamp of the insert, and of every group never changed since
  hlc TEXT NOT NULL,                      -- newest stamp of anything in the record
  gone TEXT,                              -- stamp of the delete, or NULL while it's live
  seq INTEGER NOT NULL,                   -- this device's change number for its latest change, for cursors
  via TEXT,                               -- the device it came from, while it's unchanged here since
  PRIMARY KEY (table_name, uid)
);
CREATE INDEX sync_rows_seq ON sync_rows (seq);
CREATE TABLE sync_fields (                -- one row per group changed since birth, or with held values
  table_name TEXT NOT NULL,
  uid TEXT NOT NULL,
  grp TEXT NOT NULL,
  stamp TEXT NOT NULL,
  base TEXT,
  held TEXT,                              -- JSON of the group's columns this device has no place for
  PRIMARY KEY (table_name, uid, grp)
);
CREATE TABLE sync_held (                  -- whole records this device can't show yet, or waiting for a parent
  table_name TEXT NOT NULL,
  uid TEXT NOT NULL,
  record TEXT NOT NULL,
  waiting_for TEXT,                       -- what it waits for: a parent's uid, value:<field>, or write:<SQLite code>
  PRIMARY KEY (table_name, uid)
);
```

**What does not go in the database:** the device's identity and keys, the group's members and their addresses, and
each peer's cursor. A restore brings back an older database, and it must not un-pair the device or bring a removed
phone back. They live in:

- PC: `sync.json` in the data folder, with the device key and the TLS private key in `sync.key`, encrypted to the
  Windows user with DPAPI (`UserProtection`, as the other saved sign-ins are). Backups copy only `waypoint.db`, so
  neither is in them.
- Phone: an app-private file left out of Auto Backup (`data_extraction_rules.xml` on API 31 and up,
  `full_backup_content` below), with the device key encrypted by a non-exportable Android Keystore AES key that never
  leaves the phone. A phone restored from a backup has the database but no identity, so it starts unpaired and says
  so (2.9).

Android's `tombstones` table and its triggers stay as they are, so the page rules don't change. Sync reads
`sync_rows.gone` instead. A later migration can retire `tombstones` once nothing reads it. Android's `changed_at`
also stays. Sync sets it to the newest stamp's time when it applies a change, so it reads the same on every device.

**Why not just `changed_at`.** It's wall-clock time, so a phone a few minutes slow loses edits it made after seeing
the PC's. It's per row, so two edits to different fields of one row can't both win. It can't tell a local edit from a
change sync applied, which a device must pass on to its other peers but must not stamp as new. And it gives no order
for cursors: two changes in one millisecond, or a clock set back, would be skipped.

### 1.6 Triggers, and the existing `stamp_*` triggers

Each synced table gets three generated triggers (insert, update, delete). Each one, unless `applying = 1`:

1. ticks the clock in `sync_clock` (2.8) and takes the next `seq`;
2. on insert: gives the row a uid if it has none (PC only, see below) and writes its `sync_rows` entry with
   `born = hlc = stamp`;
3. on update: for each group with a column where `OLD.c IS NOT NEW.c`, writes `sync_fields` with the new stamp and
   the base (the old base if the group's last stamp was this device's, otherwise the last stamp), keeping `held`;
   then moves `sync_rows.hlc` and `seq` and clears `via`;
4. on delete: sets `sync_rows.gone`, `hlc` and `seq`.

Embedded children (`reminders`, `calendar_reminders`, `waiting_on`) get triggers that stamp their parent's group
instead. The column list comes from `PRAGMA table_info` and `schema.json`. A column a page adds later syncs in a
group of its own until it's listed, so nothing is silently lost, and `SyncSchemaTest` (7) fails until `schema.json`
lists it in a group or as never sent, so someone decides on purpose.

```sql
-- PC, items, the text group only. Other groups add one INSERT each. {stamp} and {base} are expressions on sync_clock.
CREATE TRIGGER sync_3be1f0a2_items_update AFTER UPDATE ON items
WHEN (SELECT applying FROM sync_clock) = 0 AND OLD.uid IS NOT NULL
 AND (OLD.title IS NOT NEW.title OR OLD.body IS NOT NEW.body OR OLD.edited_at IS NOT NEW.edited_at OR ...)
BEGIN
  UPDATE sync_clock SET counter = CASE WHEN {now_ms} > wall THEN 0 ELSE counter + 1 END,
                        wall = max(wall, {now_ms}), seq = seq + 1;
  INSERT OR REPLACE INTO sync_fields (table_name, uid, grp, stamp, base, held)
    SELECT 'items', NEW.uid, 'text', {stamp}, {base}, (SELECT held FROM sync_fields
           WHERE table_name = 'items' AND uid = NEW.uid AND grp = 'text')
    FROM sync_clock WHERE OLD.title IS NOT NEW.title OR OLD.body IS NOT NEW.body OR OLD.edited_at IS NOT NEW.edited_at;
  UPDATE sync_rows SET hlc = {stamp}, seq = (SELECT seq FROM sync_clock), via = NULL
    WHERE table_name = 'items' AND uid = NEW.uid;
END;
```

`{now_ms}` is `CAST(strftime('%s','now') AS INTEGER) * 1000 + CAST(substr(strftime('%f','now'), 4) AS INTEGER)` and a
stamp is `printf('%013d-%04x-%s', wall, counter, device)`. The triggers use nothing newer than SQLite 3.18, which
Android 8 (API 26) ships: no UPSERT, no `RETURNING`, no window functions, and no JSON functions inside triggers.

Platform details:

- **PC.** `ALTER TABLE ADD COLUMN` can't take a random default, so the insert trigger gives the uid:
  `UPDATE items SET uid = <uuid SQL> WHERE rowid = NEW.rowid AND uid IS NULL`. That update fires the update trigger,
  which ignores it because `OLD.uid` is null. Microsoft.Data.Sqlite leaves recursive triggers off.
- **Android.** The existing `sync_<table>_new_uid` trigger already gives the uid, and Room turns recursive triggers
  on, so the order the triggers fire in can't be relied on. The sync insert trigger logs the birth only
  `WHEN NEW.uid <> ''`. The update trigger logs a birth when `OLD.uid = '' AND NEW.uid <> ''`. The `changed_at`
  stamping update changes no synced group, so it logs nothing. The sync triggers go in `Sync.installTriggers`, which
  already rebuilds every trigger on each open.
- **Applying another device's changes** happens in one write: set `applying = 1`, write rows and the `sync_*` tables
  directly with the incoming stamps and new local `seq` numbers, set `applying = 0`, commit. SQLite has one writer at
  a time, so nothing else is written in between, and a crash rolls the flag back with the rest.

**Can the `stamp_*` triggers be reused?** Not as the change log. They move one shared count, `notes`, for anything a
note's file or forum post shows. They carry no row identity and no clock, can't tell a local change from an applied
one, and fire on tables that never sync (`pc_note_files`, `discord_posts`, `preferences`). What is reused is how they're
managed. `CreateChangeStamps` names each trigger with a hash of all their SQL, drops stale ones and makes missing ones
in one write. The sync triggers do the same through a shared helper, under the prefix `sync_`. They **must not** start
with `stamp_`, because `CreateChangeStamps` drops every `stamp_` trigger it doesn't know. The `_stampEpoch` idea, a
new id after a restore, is also reused for the change feed's epoch (2.6). The notes stamp itself keeps working and
also moves when sync applies a note change, so the notes folder and the Discord notes forum pick up phone edits.

### 1.7 Giving existing PC rows uids

Done once, in one write, the first time a phone pairs:

1. `AddColumnIfMissing(table, "uid", "TEXT")` for each synced table that has none.
2. `UPDATE <table> SET uid = <uuid SQL> WHERE uid IS NULL`, using the same random v4 SQL as `Sync.NEW_UID_SQL` on
   Android, then `CREATE UNIQUE INDEX IF NOT EXISTS <table>_uid ON <table> (uid)`.
3. Make the four `sync_*` tables. Write `sync_rows` for every row, all with one birth stamp and increasing `seq`.
4. Install the triggers.

`calendar_events` keeps its feed `uid`. Preferences use `pref:<key>`. A PC with years of History takes a few seconds,
behind "Getting ready to sync...". Waiting until pairing means a PC that never pairs runs exactly as today, and a
trigger mistake can't reach anyone who isn't syncing. Once on, the log stays on even after un-pairing, so pairing
again later merges cleanly.

### 1.8 What stays on one device

- **PC `settings.json`**: the calendar feed address, the Discord and alert email setup. Classes and
  bedtime have a base in it with the Settings page's choices laid over it in `preferences`. When sync is turned on,
  the PC writes the classes and bedtime in use into those preferences, so the phone gets them even if they were only
  ever in the file.
- **Synced preference keys**: `class_schedule`, `bedtime_choices`, `bedtime_reminders` (the Bedtime reminders switch,
  `on` or `off`, no row until it's picked; a key of its own because an app from before it rewrites `bedtime_choices`
  whole. The PC writes `off` itself at a start with sync on when settings.json has no reminder minutes, and remembers
  that it did in a preference that never syncs. At a start where the minutes are back and nobody has picked since,
  here or on a phone, it writes an empty value, which every app reads as never picked, so bedtime is on again), `work_commute_minutes`, `hourly_rate`,
  `take_home_percent`, `pay_lag_days`, `checking_minimum_cents` and `cushion_target_cents` (the money numbers in
  Settings; no row, a blank or a value out of range means the usual one), `wait_hours`, and in phase 3 `monthly_budget_cents`, the `savings_goal_*` keys and `bank_profiles` (the PC's
  bank-profiles.json, sent one way, see 1.9), and `bank_transfers` (what bank sync on the PC saw leave checking, as
  JSON with `through` and rows of `id`, `on`, `cents`, `description`, `told`, where negative cents is money back from
  savings; only the PC writes it, and the phone's transfer check, savings and cushion read it), and `theme` and
  `theme_background` (the accent and background picked in Settings, Look on any device), and `pay_calendar_notice`
  (the last pay date the pay calendar running out was said for, so one device says it and the others don't), and
  `bank_linked_accounts` (the budget account names the PC's linked banks count as, a JSON list of names and nothing
  else about the bank; only the PC writes it, and a phone reads it to say why such an account can't be taken off the
  budget), and the four `date_order_*` keys (which comes first in the dates of checking's, each card's and the payment
  app's bank files, `day` or `month`, as a file showed or the person said, so a file reads the same on every device).
  Each key is a whole value, newest wins. The ones a person sets are also `asked_keys` in
  `sync/schema.json`: a new pairing asks whose to keep when they differ (2.3). The rest are in `asked_never`, each
  with why, and a test holds every synced key to one list or the other.
- **Only those keys, both ways.** They are `only_keys` in `sync/schema.json`, which both apps read. A `preferences`
  record whose uid isn't exactly `pref:<key>` for one of them is refused: by the merge on either side, when either
  reads its feed to send, when a phone stages what came in, and when a phone restores a backup. That covers a delete
  and a record already in `sync_held`. So a stolen phone or a crafted backup can't change the PC's own settings, such
  as where its AI requests go. The record is dropped before its stamps are read: the rest of the merge lands, the
  clock doesn't move, nothing is sent back, and the cursor moves past it, so it isn't sent again either. A device on
  an older version that still sends one syncs as before, without that record. The cases are in
  `vectors/merge/refused-preferences.json`. The same holds for a key an older version doesn't know yet: it's refused
  there, and the cursor moves past it. So each cursor keeps the list of keys the version that set it knew, and after
  an update that knows others the device reads the peer's feed from the start once, which brings the row it refused and
  changes nothing else. A version from before that needed the key stamped again, so the PC stamps
  `bank_linked_accounts` again after each bank sync, changed or not. A setting that doesn't sync is never kept for a
  later version either: it's refused before the merge looks at what it doesn't know (1.2), so it is in neither
  `sync_held` nor the change log, and is never passed on.
- **Device preferences** (never sync): the reminder card sound, the notes folder roots, every `discord_*`
  key, `late_checkin_*`, the one-time repair and backfill flags, `bedtime_snooze`, and how far the PC read email
  (`outlook_*`, `waiting_heard`).
- **Secrets** (never sync, never in the database): the Discord token, the alert email
  sign-in, Teller tokens and certificate, the sync device key and TLS key, and pairing codes.

### 1.9 Budget later, and Teller

The budget tables sync in phase 3 with the same rules. Tables keyed by name (`budget_categories`, `budget_accounts`,
`merchant_rules`) get a `uid` column so a rename is an edit, and the name joins like a list name. Imported rows
(`checking_activity`, `card_payments`, `import_matches`) are made with **uid `imp:<import_key>`**, so the same bank
transaction imported twice, by two devices or after a restore, is one row. `pay_deposits` joins by label and due date.
Expenses are already `items` kind Expense with the `money` group.

**Teller access tokens and the Teller certificate and private key never sync.**

- The certificate and key are the user's Teller app credentials. With them and a token, anyone can read every
  connected account. A copy on each device multiplies the ways to lose them, and the phone would gain internet use
  it doesn't need.
- Only one device should fetch from Teller. Two would double the requests and race each other's imports.
- So one device holds the **bank fetcher** role, a group setting like the sender (4.2): the PC, never the phone. Its
  credentials stay in the PC's secret store (DPAPI). The phone gets balances and transactions through sync, as data.
- Sync never carries the credentials, so a lost phone or a leaked sync key can never reach the bank.

**As built (2026-12-09).** Phase 3 is in `sync/schema.json` and `sync/vectors/wire/budget.json`:

- 14 budget tables sync with the PC's columns, and the phone has a table for each. Categories, accounts and
  merchant rules join by name (any case). `checking_activity`, `card_payments` and `import_matches` join by
  `import_key` instead of a uid `imp:<import_key>`: the same bank row read twice is still one record, with the uids
  sync already gives. `pay_deposits` joins by label and due date, `pay_calendar` by paycheck and date, and
  `net_worth_snapshots` by day.
- A purchase is still `items` kind Expense. On the phone it routes to its own `expenses` table, so To do never sees
  it. The `money` group gained `account`: the PC keeps it as the capture's text after "Imported: ", and card balances
  count a card's own purchases by it.
- On the phone, `import_matches.item_uid` keeps the purchase's uid itself, since a purchase isn't in the phone's
  `items`. A reference column of type TEXT holds a uid.
- The synced preference keys gained `monthly_budget_cents` and the four `savings_goal_` keys. `teller_setup` and
  `pay_proposal` never sync.
- `repayments` stayed on the PC at first. Since 2026-12-10 it syncs: see "Payment app money" below.
- The phone's Budget math is a port of the PC's, checked by `shared/budget/vectors.json`, which both apps run.

**Bank files on the phone (2026-12-10).** The phone's Budget page imports card and checking CSV files too, with a port of
the PC's importer (`StatementImport`), so it writes the same rows with the same import keys:

- Purchases (`items` kind Expense) now join by `import_key` as well, like `checking_activity`, `card_payments` and
  `import_matches`. The same file imported on the PC and the phone before they sync is one purchase, and the import
  match that pointed at the other moves with it. A purchase without an import key, typed by hand, never joins: the
  phone's join now skips a record whose first key field is null, as the PC's always did.
  `sync/vectors/merge/import-key-join.json` has the cases.
- A purchase with an `import_key` that someone deleted (so it's canceled) stays on the PC canceled, with its key, even
  when another device's record of it goes. It still reads as gone in sync. Without that, the next bank sync or the same
  file would add it again. One that goes without having been canceled went because a phone on a version from before
  2026-12-28 restored a backup that never had it (2.9), so its row and key go, and the next bank sync or file adds it
  again.
- A file imported on one device and synced to the other is already counted there, so importing it again says
  "Nothing new".
- The phone reads files with the profiles the PC sent, or the PC's built-in ones before it has, as a PC with no profile
  file does. `shared/budget/import-vectors.json` and its made-up files in `shared/budget/import` are run by both apps.

**Payment app money (2026-12-10).** Money is no longer read from email on the PC (email only notices replies for
waiting-on tasks). Money that came in through the payment app, from bank sync, a checking export or the app's own
export, is never taken as a repayment on its own: each one asks "What was it?" with three equal answers. `repayments`
now syncs, so the question and its answer are the same on both devices:

- `key` (the PC's `message_id`, the phone's `import_key`) says where it was read: `checking|<date>|<details>|<cents>|<n>`,
  `app|<id>` or `teller|<id>`. `same_money` (in the same group) is the money itself: `bank|<date>|<cents>|<n>` for a bank
  row from either a checking export or bank sync, n counting payments the device already kept that day for that amount,
  or the key for the app's export. Records join by `same_money` (2026-12-12), so the same money read on both before
  they sync asks once, even from a checking file on the phone and bank sync on the PC, and the newer answer stays.
  `sync/vectors/merge/payment-app-money-join.json` has the cases and `sync/vectors/wire/payment-app-money.json` the rows.
- **A day apart (2026-12-13).** A checking file can show a bank row on its transaction date and bank sync on its
  posting date (or a time zone moves it), so the same money read on each device before they sync had a different
  `same_money` and was asked twice. `repayments` now also joins by `join_near`: two live payments whose `same_money`
  starts `bank|`, with the same cents, `received_on` 1 to 2 days apart (the window a device already uses when it reads
  both itself), one a checking row and the other a bank sync row (`checking|` and `teller|` keys), each the other's
  only such payment. Two rows of one kind are two payments and never join this way, the payment app's own export
  (`app|<id>`) joins only by its own id, and a row that could be either of two isn't guessed at. In either join an
  answered copy beats one still pending, whatever their stamps (`join_keeps`), and is stamped by the join, so an answer
  given on one device applies to the other's copy.
- **Its other read (`also_key`, 2026-12-13).** A payment remembers the other read of the same money it took, in
  `also_key` in the `key` group, which syncs: a checking row's key for one read from bank sync, or a bank sync row's for
  one read from a checking file. Either join of a checking row and a bank sync row sets it to the other kind's key,
  stamped by the join (`join_near`'s `also`; a join of one kind keeps the newest `also_key` a member has). A payment
  with an `also_key` has its other read, so the only-candidate test never joins it and never counts it as one a row
  could be: two like payments within two days, one device seeing both from bank sync and the other only one from its
  checking file (or the other way round), stay two questions, in that merge and every later one. A payment whose key is
  exactly one other payment's `also_key` joins it instead, since that's the same money read again (the PC read both, the
  phone only the checking row, a day from bank sync's). A row that could still be either of two is left as its own
  question, never guessed at; nothing is lost, it's at worst asked twice.
- **Reading it on one device (2026-12-13).** Each device's own reading (the PC's `AddPaymentAppMoney`, the phone's
  `StatementImport`) sets `also_key` the same way. A read is already kept when a payment has its key or its `also_key`,
  so bank sync reading its last few days again asks nothing new. Otherwise it's the same money as a payment read the
  other way, same cents, within two days, that has no `also_key` yet (the nearest day, then the first kept), which
  takes it. A payment that already has its other read is another payment's, so a second like payment is always asked
  about; before, any like payment of the other kind within two days dropped it, so one could be lost. The worst it does
  now is pair the wrong two of two like payments, which still asks about each once. `also_key` is a new column on the
  PC and the phone's version 16. `shared/budget/import-vectors.json` (`payment_app_money_alike_in_checking`) runs it on
  both apps, and `sync/vectors/merge/payment-app-money-join.json` the joins.
- The `answer` group holds `status` (pending, repaid, income, moved, or matched from before), `rest` (what the money
  left after the shares was) and `answer_id`. One payment can pay back several purchases: `repayment_shares` has a row
  per purchase with its share and the `answer_id` of the answer it belongs to. Only the shares of the payment's current
  answer count, so when both devices answered before they synced, the newer answer stays with its own shares and the
  other's never count twice. A purchase's repaid part is `reimbursed_cents` plus the shares that count, never past what's
  left. Income, and the rest said to be income, count as other income.
- The PC's `card_message_id` (which Discord card asked) and its old `item_id` never sync. Older PC rows said matched
  (money added straight onto the purchase's `reimbursed_cents`) or cleared. A matched one stays matched with its money
  where it is, counted nowhere else and not asked again; a cleared one is called moved. That runs once, after a copy
  of the database kept apart from the daily ones, in one write with a preference set last.

**Bank profiles (2026-12-09).** `bank-profiles.json` holds the user's own bank names and statement wording, so it
syncs too, one way:

- **The PC's file is the source.** When sync is on, the PC copies the file's text, comments and all, into the
  synced preference `bank_profiles` at startup, when sync is turned on, and whenever the file changes (a file
  watcher), and starts using the new profiles itself without a restart. It keeps the SHA-256 of the text it last
  copied in `bank_profiles_copied`, which never syncs, so only a change to its own file is sent, and a value that
  arrived from another device isn't sent back over and over. A file that can't be read as profiles isn't copied and
  the profiles in use stay as they were. Taking the file away deletes the preference. Sync never writes to the file
  on its own (`BankProfilesSync`).
- **Only the PC that had the file can take it away (2026-12-30).** A backup holds the preference and the mark and
  not the file, so a new PC set up from one saw a file that was "gone" and deleted the profiles from every phone.
  The mark is now `{device id}:{hash}`. A missing file deletes the preference only when the mark names this PC's
  own sync device, which a backup restored on another PC never does, and neither does a mark from before this
  (a bare hash). Otherwise the copy is left untouched, the PC reads bank files with the built-in profiles, and
  Settings says so under Phone sync with **Put the file back**, which writes the file from the copy. It never
  writes over a file that's there, and the copy's contents are never shown or logged. A file that matches a mark
  from another device is taken as this PC's from then on.
- **The phone only reads it.** schema.json lists `pref:bank_profiles` under the preferences table's
  `android_private`, so the phone keeps that record's value out of its database, in `sync_private.xml`, which
  Android's backups leave out, as calendar links are. Only its stamps are in `sync_rows` and `sync_fields`.
  `PrivatePhoneDb` sits in front of the database for the codec and writes the value once the merge has committed. A
  phone restored from a backup has the stamps but not the value, so it reads the record as unknown and takes it again
  at the next sync. Nothing on the phone changes it, so it never goes back. It's never logged.
- **The phone's Budget uses it as the PC does:** a purchase's source is its account's short name, the profiles'
  merchant names come first, checking rows that read as a savings descriptor move the first savings account (export
  rows and `bank_transfers` rows alike, the same money in both once),
  rows that read as the brokerage's checking descriptor move the cushion unless a deposit email already did (export
  rows with their case, and the `bank_transfers` rows bank sync saw ignoring case, the same money in both once), and the
  brokerage's name counts in transfer names and is said in the transfer check. Until the PC has sent profiles, the
  phone uses the built-in ones, as a PC with no profile file does, which sends nothing: a checking export is kept under
  "Northwind Bank checking" and shown as "Checking" on both. The brokerage has no built-in name, since the page says
  it: both call it "your brokerage" until a file names it. `shared/budget/vectors.json` has cases with profiles and
  without, and `sync/vectors/wire/bank-profiles-record.json` has the record.
- Teller's tokens, certificate and setup still never sync. The profiles hold no secret: names, sender domains and
  wording.

---

## 2. Protocol

### 2.1 Transport

| Option | PC needs | Android | Verdict |
| --- | --- | --- | --- |
| HTTP with Kestrel in the PC app | The ASP.NET Core runtime on every PC. `install.ps1` only asks for the Desktop runtime today. | `HttpsURLConnection` | One more runtime for every user to install |
| HTTP with `HttpListener` | Admin rights for a URL reservation on LAN addresses (`netsh http add urlacl`), and `netsh` again to attach a TLS certificate | `HttpsURLConnection` | Admin prompts |
| **TLS socket with JSON messages** | Nothing new: `TcpListener`, `SslStream` | `SSLSocket` | **Chosen** |

- **Messages.** Each one is a 4-byte big-endian length, then that many bytes of UTF-8 JSON with a `type`. At most
  8 MiB. The client sends, the listener answers, in turn.
- **Port.** TCP 5281 on the PC. If 5281 is taken, it uses any free port and says which in mDNS, the QR and the
  member list.
- **Limits.** 4 logged-in sessions at once, 10 seconds to finish the TLS handshake and send the first message, 30
  seconds idle, 10 minutes per session. After 10 failed logins in a minute from one address, that address waits a
  minute.
- **Before login.** A connection whose first message isn't in yet waits in a pool of its own, 16 at most and 4 per
  address, and takes none of the 4 sessions, so connections that say nothing can't keep a phone out. The pool never
  turns a new connection away: an address past its 4 loses its own oldest one, and a full pool closes the oldest one
  of the address that has the most. A slow phone still has its 10 seconds, and with one connection of its own it's
  the last to lose its place. Before login a message may be at most 64 KiB (a real `pair` or `hello` is under 1 KiB).
  A `hello` that proves its key while 4 sessions are running is closed without an answer, and the phone tries again
  later.
- **Why not HTTP anyway.** HTTP's tooling (curl) is little help here, since every request needs a pinned
  certificate and a device key. The only thing kept from HTTP would be its parser, which is the riskiest code to write
  by hand. A length-prefixed message is a few lines on each side.

### 2.2 Discovery

- **PC.** While paired, registers `_waypoint-sync._tcp` with `DnsServiceRegister` (dnsapi.dll, Windows 10 and up,
  desktop apps; no extra package). The instance name is `Waypoint 3f2a`, never the PC's or user's name. TXT:
  `v=1`, and `g=` the first 8 hex characters of `SHA-256("waypoint group v1" || group id)`, so a phone can find its
  own PC among several in one house without the group id being broadcast.
- **Phone.** `NsdManager.discoverServices("_waypoint-sync._tcp")`, resolved with `registerServiceInfoCallback`
  (API 34 and up) or `resolveService` (below), keeping only services whose `g` matches. No permission or multicast
  lock is needed on API 26 to 36 (6.2).
- **Order of tries,** first success wins, 1.5 seconds per connect:
  1. the address that worked last;
  2. addresses found by mDNS just now;
  3. the addresses from the QR and the member list (LAN, then Tailscale `100.64.0.0/10`).

  LAN addresses are only tried on Wi-Fi or Ethernet, and Tailscale addresses only while a VPN is up, so the phone
  doesn't wait on dead routes over mobile data.
- **Trust.** Discovery only finds an address. The TLS pin (2.4) decides whether it's the real PC, so a spoofed mDNS
  answer only costs one failed try.

### 2.3 Pairing

**The QR**, shown in PC Settings, Sync, Pair a phone:

```text
waypoint://pair?v=1&g=<group id>&d=<PC device id>&n=<PC name>&f=<certificate SHA-256>
               &k=<pairing key>&i=<pairing id>&a=192.168.1.20,100.101.102.103&p=5281&e=<expiry, unix seconds>
```

Binary values are base64url without padding. The pairing key `k` is 32 random bytes and the pairing id `i` is 8. The
whole thing is about 250 characters, small enough for a code read off a screen. **The code works once, for 10
minutes**, and closing the window cancels it. A key that's used once and expires means a photo of the screen taken
later is useless.

**Flow:**

1. The phone reads the QR and shows "Pair with Desk PC?".
2. It makes its own device key `D`, 32 random bytes, and stores it as 1.5 says.
3. It connects to an address from the QR and checks that the certificate's SHA-256 equals `f`.
4. It sends `pair`: its device id, name, kind (`phone`), its verifier `V = SHA-256("waypoint device v1" || D)`, and
   `proof = HMAC-SHA256(k, "waypoint pair v1 phone" || i || g || f || device id || V)`. The fields are joined with
   length prefixes, defined in the vectors.
5. The PC checks the proof in constant time and that `i` is live and unused. It burns `i` (also after 5 wrong
   proofs), adds the phone to the members, and answers `paired`: the member list plus
   `HMAC-SHA256(k, "waypoint pair v1 pc" || the same fields)`. The phone checks it, which also proves the PC saw this
   QR.
6. The session goes on as a normal sync, and the first exchange merges both sides' data (2.6), except the settings
   a person sets, which wait until it's known whose to keep (below).

**A pairing cut off between steps 4 and 5.** The PC has taken the code and added the phone, but its answer may never
reach the phone, and then no phone holds that key. So the PC shows a phone as paired only at its first `hello`: until
then it's in `unconfirmed` in `sync.json`, beside the member list and never in it, the Pair a phone window keeps its
code up (and offers a new one after 10 seconds), and the phone isn't listed or counted for reminder sounds. It is
never taken off by itself: a phone that did hear the answer can log in whenever it next reaches the PC, which goes on
listening for it. The phone the code paired may send the same `pair` again while the code hasn't run out (same device
id and verifier), and is answered again with nothing added; anyone else is told `used`. The phone asks a second time
by itself on a new connection, and keeps that device id and key for its next try with that PC until one finishes, so
a new code replaces the PC's entry rather than adding one. Nothing on the wire changed: a phone or PC from before this
pairs as before (an older phone's cut-off pairing leaves an entry that is never shown).

**Whose settings to keep.** Both sides have settings of their own before they pair. Turning sync on stamps
everything the phone holds as changed just then, so by the newest change alone the phone's settings would replace the
PC's without anyone having said so. That is what used to happen: at a first pairing every setting the phone had a row
for won, even one that had been cleared. Now the phone asks, once it's paired and before any setting is merged:
"Which settings do you want to keep? Some are different on this phone and on Desk PC. Everything else, such as your
To do list, notes and lists, is kept from both." with **Your PC's settings** and **This phone's settings**.

- **What it covers.** The synced preferences a person sets, `asked_keys` in `sync/schema.json`: `class_schedule`,
  `bedtime_choices`, `bedtime_reminders`, `work_commute_minutes`, `hourly_rate`, `take_home_percent`,
  `pay_lag_days`, `checking_minimum_cents`, `cushion_target_cents`, `wait_hours`, `monthly_budget_cents`,
  the four `savings_goal_*` keys, `theme` and `theme_background`. The four goal keys are kept together, as one goal.
  The other synced keys are
  never asked about (`asked_never`): `bank_profiles`, `bank_transfers` and `bank_linked_accounts` are written only by
  the PC, `pay_calendar_notice` isn't something a person sets, and the `date_order_*` keys are about the files a bank
  gives, where the newest is right. Those sync as they always did, and so does every
  table of rows (To do, notes, lists, purchases, budget categories and accounts, calendars, work hours, the pay
  schedule): they merge from both sides as 2.6 says.
- **When it's asked.** Only when one of those settings is set on both and the two values differ. An empty value
  counts as not set, and so does a setting the PC has deleted. With nothing to choose between nothing is asked: the
  PC's settings apply, and a setting only the phone has is kept and sent. So a phone that's new isn't asked.
- **Whichever is chosen**, a setting only one side has is kept, and for the rest the chosen side's value wins on the
  PC, on this phone, and on every other phone at its next sync.
- **Until it's answered**, none of those settings is sent or merged, and everything else syncs as usual. The
  question stays under Settings, Sync with your PC, and on the pairing screen while that's open, however often the
  app is closed. An answer given while the PC is out of reach is kept, and the next sync that gets through applies it.
- **A second phone** is compared with what the PC holds then, which includes what the first phone sent. **Pairing
  again** (after Stop syncing, Remove, Start over or a restore) asks again only if a setting has come apart since.
  **A paired phone that began again empty** (2.9) is never asked: it takes the PC's.
- **How.** Nothing on the wire or on the PC changed. Where the question stands is in the phone's identity file
  (`settings`: `check`, `ask`, `pc`, `phone`, or not there), written as `check` in the same write as the pairing.
  While it's there the phone's feed leaves those settings out, and its merge drops them from what came in
  (`SettingsChoice`). The first merge has the PC's whole feed, so it can tell whether to ask. Once answered, the phone
  reads the PC's feed from the start once more, and in that merge's own write it stamps each of those settings it
  holds: older than anything real where the PC's stays, so the merge takes the PC's record whole and nothing is sent
  back, or anew and later than the PC's own stamp where the phone's stays, so it wins there even with the PC's clock
  ahead. The stamps made to lose never leave the phone. What the phone keeps goes to the PC in one more session
  straight after. The file is changed only after the merge has committed, and a merge that still has to decide or
  settle always reads the PC's feed from the start, so an app closed anywhere in between comes out the same.
- **Older versions.** An older phone with this PC pairs as before, its settings winning. This phone with an older PC
  asks as above: that PC only sees the phone's settings arrive one session later, already stamped to win or lose.

The key in the QR does exactly one job: it shows the phone scanned this code, in time. Every later session is
encrypted by TLS, the PC is proved by its pinned certificate, and the phone logs in with its own key. That gives
forward secrecy, lets one phone be removed without re-pairing the rest, and means a leaked QR expires on its own.

**The member list** belongs to the PC that made the group (the **admin**). It lists each device's id, name, kind,
verifier, certificate fingerprints (listeners only), addresses and port, and whether it's removed, with a version
number. Listeners take changes to it only from the admin's own session. A phone takes it from any listener it has
pinned. A phone never sends changes to it, so a stolen phone can't add a device.

**Un-pair.** On the phone, "Stop syncing" tells the PC if it can be reached (`leave`), then forgets its key and the
member list. Its data stays. On the PC, "Remove" marks the device removed, drops its verifier and closes any session
the phone has open. The listener also checks at every message after login, and again just before a merge, that the
device is still a member with the verifier it logged in with, and answers `refused` (`removed` or `unknown`) if not.
The change reaches the phone the next time it connects, and a removed phone that connects again is told so and
forgets its key.

**Pair again.** Same as the first time. The phone gets a new device id. Rows it already shares with the PC have the
same uids, so nothing doubles. After Stop syncing or Remove the change log is still there, so stamps aren't made
anew. Settings that differ by then are asked about as at any pairing.

**Start over** (PC, behind a confirmation): a new group id, a new TLS certificate, every member removed. Every device
pairs again. This is for "someone else may have been in".

**A tapped link.** If the phone's own camera app offers to open the `waypoint://pair` link, the app opens its pairing
screen too. It only takes such a link within 10 minutes of the user opening "Pair with your PC" in the app, so another
app can't start a pairing. While "Pair with ...?" is on screen or a pairing is under way, a link is ignored, so it
can't change which PC the Pair button is for. The app's own scanner isn't held to that, since the user just pointed it
at the code.

### 2.4 Encryption and authentication

| Option | Standard | .NET 10 | Android 8 to 16 | Forward secrecy | Notes |
| --- | --- | --- | --- | --- | --- |
| **TLS with the PC's self-signed certificate pinned by fingerprint, plus a device key login** | TLS 1.2 and 1.3 | `SslStream`, `CertificateRequest` | `SSLSocket`, own `X509TrustManager` | Yes | **Chosen** |
| Pre-shared key: AES-256-GCM messages with keys from HKDF, over plain HTTP | The parts are standard, the protocol would be ours | `AesGcm`, `HKDF` | `Cipher` AES/GCM, HKDF written by hand | Only with an ECDH handshake we'd design | Replay, nonces and the handshake would be ours to get right. Android would have to allow plain HTTP. |
| TLS-PSK | Yes | Not offered by `SslStream` | `PSKKeyManager`, deprecated in Android 10, no TLS 1.3 PSK | | Not available on both |
| Mutual TLS with a phone certificate from Android Keystore | Yes | Client certificate check | `KeyManager` with a Keystore key | Yes | Sound, but more parts than a key inside TLS. A possible later step. |

Details of the chosen option:

- **The PC's certificate**: ECDSA P-256, self-signed, made with `CertificateRequest` the first time sync is turned
  on, valid for 100 years. The pin is the only trust, so dates and names aren't checked: a phone with a wrong clock
  still connects. It's stored as PFX bytes inside `sync.key`. On Windows, SChannel can't serve a certificate whose key
  is ephemeral, so it's loaded with `X509CertificateLoader.LoadPkcs12(..., X509KeyStorageFlags.UserKeySet)`, not
  `EphemeralKeySet`.
- **The listener** offers TLS 1.2 and 1.3 and asks for no client certificate.
- **The phone's trust manager** throws unless the SHA-256 of the leaf certificate is one of the pins for that member.
  Because it checks the pin and uses a raw `SSLSocket`, no host name check is skipped and there is no
  "accept all" trust manager, which Play's scanner would flag. API 26 to 28 get TLS 1.2 with ECDHE-ECDSA-AES-GCM;
  API 29 and up get TLS 1.3.
- **Login**: the `hello` message carries the device id and `D`, inside TLS. The listener compares
  `SHA-256("waypoint device v1" || D)` with that member's verifier using `CryptographicOperations.FixedTimeEquals`,
  as the PC's other sign-ins are checked. A key sent inside a pinned TLS connection can't be seen or replayed by anyone else on the
  network.
- **Group trust**: every member can read and write all the data. A member that goes bad is beyond what any shared
  sync can stop. It still can't add members (2.3) or reach Teller (1.9).

### 2.5 A session

| Client sends | Listener answers | Purpose |
| --- | --- | --- |
| `hello` {protocol, schema, device, key, epoch, clock, yours: {epoch, seq}, app} | `welcome` {protocol, schema, device, epoch, clock, yours: {epoch, seq}, members_version, presence, sender} or `refused` {reason} | Login, versions, clocks, cursors. `yours` is how far each side has merged the other's feed. |
| `members` (admin only) | `ok` | A new member list |
| `push` {records, through, more} | `took` {through, merged} | The client's changes, in pages |
| `pull` {since, epoch, max} | `changes` {records, through, more, reset} | The listener's changes, in pages |
| `ring` {reminders: [{item, at, record, day, follow_up}]} | `ring` {answer: `pc` or `phone`, in_use, idle_seconds} | Hand-off (3). `day` and `follow_up` are optional |
| `check` {reminders: [{item, at}]} | `check` {each: `answered`, `showing` or `not_showing`, in_use} | Hand-off follow-up (3) |
| `leave` | `ok` | Un-pair |
| `bye` | | |

`presence` is `{in_use, idle_seconds, showing: [{item, at}]}`, so every session reports whether the PC is in use, as
asked. A newer member list comes with the `welcome` when `members_version` differs. Refusal reasons are `unknown`,
`removed`, `clocks` (2.8), and `update` (protocol too old or too new), each with plain words on screen (6.3).

### 2.6 Change exchange

- **Feed.** Each device's changes form a feed ordered by `sync_rows.seq`. Every local change and every applied
  change gets a new `seq`, so changes pass through a device to its other peers (phone to PC and back).
- **Epoch.** The feed has an epoch, a random id made when sync is turned on and again after a restore. A cursor is
  `{epoch, seq}`. A cursor with an old epoch gets `reset: true`, and the client reads the whole feed again from 0.
- **Cursors.** The receiver keeps how far it has merged each peer's feed and tells the peer in `hello` or `welcome`,
  so a sender always starts where the receiver really is. A cursor only moves after the merge has committed.
- **Pages.** At most 500 records or 1 MiB per page, in `seq` order. A record is sent as it is now, not as each change
  was made, so a row changed ten times is sent once. Several records can share one `seq`: a deleted item goes with all
  its History, as deleted, under one number. A cursor only counts whole numbers, so a page mustn't leave half of one
  behind. The PC's page goes past its limits to finish the number it's in (the phone takes a page of any size up to a
  message's 8 MiB). The PC refuses a push of more than 500 records, so the phone's page ends inside the number
  instead and the next goes on after its last record, in table then uid order (`SyncPage.after`). That needs nothing
  new in a message: the PC merges nothing until the last page, so only that page's `through` becomes its cursor, and
  a session cut off before then starts the push again.
- **A record too big for a message.** A message is 8 MiB at most (2.1), and a record is never split. One record of
  more than that, less 4 KiB for the rest of the message, such as a note with megabytes of pasted text, is passed over
  by the feed on either side and logged by count, so it doesn't hold back every change after it. It stays on the
  device that has it, and goes like any other change once it's smaller. Not built: saying so in Settings, Sync, and
  sending such a record in parts, which needs a new message.
- **No echo.** A merge sets `via` to the sending peer only when the result is exactly what that peer sent. A record
  whose `via` is the peer being sent to, and that hasn't changed here since, isn't sent back. If any local group won,
  `via` stays empty and the record goes back, so the sender learns the result.
- **Staging.** The receiver stages every page of a pull or push, in memory or a staging table, and merges them all in
  one write once the last page is in. Merging needs the whole set: a parent and its child, an item and the History
  row that closed it, two lists to join. A session that breaks before the end merges nothing. The phone keeps the pages it had while the
  app stays in memory (`SyncStore.keepStaged`), and its next session with the same PC asks only for what comes after
  them, so a long first sync cut off partway goes on from where it was. A record that changed on the PC in between
  comes again and its latest copy counts. Pages from a feed that has since started over (another epoch) or from
  another cursor are dropped. An app that was closed starts the download again; nothing is ever half merged.
  Measured on this PC's JVM with 23,450 records (10,000 items): the first pairing takes about 9 s, of which the
  merge decides in under 2 s and writes in about 4 s. Each record is written once, and again only when it names a row
  that wasn't there yet.
- **What a merge reads.** The PC's merge asks its database for each record as a rule needs it. The phone's merge is
  the same pure function over plain records, handed only what it can read or change (`MergeNeeds`): the records
  that came in and everything waiting, every record they name, the children of a record that is deleted, comes
  back or stops being shown, the records with the same join key, the History rows of the same item and due date, and
  the rows that undo them. It is run, asked what else its rules could have read given what it decided, and run again
  until nothing more is asked for. A name the phone keeps only as text (a held value, a record held whole) is found
  by searching that text. So one changed row costs a few reads, however much the phone holds. When more than a
  quarter of the phone's records come in at once (a first sync, a restore on the PC) it reads everything once
  instead. Held values and records that a newer version has a place for, and rows it now keeps whole, are found only
  by reading everything, so the first merge after an update or a restore does: the phone keeps what it last looked
  over as (the feed's epoch, the database version, `schema.json`, and a number in the code for rules that change
  without either) beside its database, where a restore doesn't reach. Tests decide every merge both ways and compare
  (`RoomSyncStore.comparedWithAll`): the merge vectors, `MergeNeedsTest`, and every random run of `SyncFuzzTest`.
- **Merge order.** Parent tables first, in `schema.json` order (`calendar_events`, `todo_filters`, `note_folders`,
  `lists`, `items`, `list_entries`, `item_history`, ...). Items that point at items go in two passes. Deletes go in
  reverse order, children first, since the PC's foreign keys never cascade.
- **Waiting records.** One record a device can't place never stops the merge. It waits in `sync_held`, only there,
  with `waiting_for` saying why, and is tried again after each merge, even one with nothing new:
  - the uid of a parent that hasn't arrived. A field the sender has no column for is read as its default to pick the
    table a reference points into, so a phone History row with no `source` waits for its item;
  - `value:<field>` for a field `schema.json` says is required, with no default, that this app keeps in its own table,
    when the record has no value for it;
  - `write:<SQLite error code>` when the database still won't take it (a constraint, or a type it won't hold). The
    write goes back to before that record, and anything pointing at it waits for it too.

  A waiting record keeps the merge's result, stamps and all. When a copy comes in again, the two are put together
  group by group before the merge, so a newer stamp wins whichever copy holds it. A record with a value that can't be
  read (it doesn't fit `schema.json`, or isn't a record at all) is skipped. Both are logged by table and uid only,
  never their values.
- **Left out, and the cursor.** The PC's cursor moves past a record its merge skipped, so the phone doesn't send it
  again. A later version may be able to take it, so the cursor is saved with a mark naming the build that skipped
  (`skipped` in `sync-cursors.json`), and the first build that isn't that one reads the phone's feed from the start
  once, as after an update that syncs more settings (1.8). What's already here merges as no change. The mark goes
  once such a merge leaves nothing out.
- **Room for what nobody can see.** Records of tables this version doesn't know can't be seen or deleted on the PC,
  so another device isn't let fill it with them: `sync_held` keeps at most 10,000 records whole, and about 32 MB of
  them (`SyncMerger.MaxHeldRecords`, `MaxHeldBytes`). Past either, a new one is skipped with a line in the log, the
  rest of the merge lands, and the cursor's mark brings it back after an update. One already kept still takes its
  changes while they fit the bytes. Groups and fields the PC doesn't know have no limit of their own: they belong to
  a record the person can see and delete, and one record is never more than a message carries.
- **Idempotency.** Merging the same record again changes nothing: equal stamps are a no-op. A push whose answer was
  lost is just sent again. There are no once-keys for data. `ring` and `check` are questions, so asking twice is harmless.
- **When sessions run.**
  - Phone: when the app opens, 5 seconds after a change, every 15 minutes via WorkManager while paired, and when Wi-Fi
    comes back with changes waiting (a one-time WorkManager job with a network constraint). A change seen while a
    sync runs or in the 3 seconds after it is checked again once that quiet is over, and syncs only if a change made
    here (a `sync_rows` row with no `via`) is newer than what the last sync could send, so what a merge wrote never
    starts another sync (`SyncOnChange`, shared by Android and the iPhone).
  - PC: it only answers. It never starts a session.
- **The first sync** after pairing is a union. Each side sends everything, and rows with different uids are all kept.
  The same task typed on both devices before pairing shows twice, and Delete fixes that. The settings a person sets
  are the exception: where they differ the phone asks whose to keep (2.3).
- **Retention.** A deleted record stays in the PC's `sync_rows` for 400 days, and after that until every paired
  device has merged the delete. Each phone says in `hello` how far it has merged the PC's feed (`yours`), the PC keeps
  that beside its cursors (`merged` in `sync-cursors.json`, for the feed's present epoch only), and once a day at a
  login it drops the deleted records older than 400 days whose change number every paired phone is past
  (`PcSyncStore.DropOldDeletes`). So a phone that was away longer than 400 days still gets every delete it missed, and
  an old copy it sends up loses to the delete as always: it can't bring a deleted thing back. A phone whose pairing was
  cut off before it ever logged in (2.3) holds nothing and isn't waited for. A removed phone isn't either. A deleted
  item the PC keeps out of sight for Undo keeps its record, and so does one waiting in `sync_held`.
  - *Why not drop at 400 days whatever the phones have, and have a late phone start over* (read the whole feed, drop its
    rows the PC no longer has, push only what changed since), as first planned: that has the phone delete rows on the
    strength of the PC not having them, which is wrong the day the PC's database was replaced or lost. Waiting for the
    phone deletes nothing on anyone's say-so. The cost is that a phone that is never coming back holds the old deletes
    until it's removed in Settings, Sync.
  - Not built: the phones keep their own deleted records for good, as before (they are small, and a first sync is a
    phone's only large one). And a phone paired again as a new device more than 400 days later, or restored from a
    backup older than that, is a union as any first sync is, so a thing deleted on the PC more than 400 days before can
    come back with it. Nothing is lost; Delete takes it away again.

### 2.7 Conflict rules

**The general rule**: for each group, the higher stamp wins. Stamps are compared as strings, which orders them by
time, then counter, then device, so every device picks the same winner. When the two values are equal, only the stamp
moves up to the higher one, and the row itself isn't written. The rules below refine this.

**`born`** can differ for one uid: a setting each device made by itself (`pref:<key>`), or any row after a restore,
which stamps what it brings back as born again. Whenever the merge puts two copies of a record together (both live,
both deleted, a delete that wins, a change that brings a deleted record back), `born` is the later of the two. A copy
that stays whole, because the incoming delete or change is older, stays as it is and goes back. So `born` ends the
same on every device. It never picks a value: each group carries its own stamp on the wire, and both apps keep a
group's stamp in `sync_fields` whenever it isn't `born`. `vectors/merge/born.json` has the cases.

**Concurrent** means neither change saw the other. Two values of a group are concurrent when their stamps differ,
they were stamped by different devices, the incoming base isn't the local stamp, and the local base isn't the
incoming stamp. A device's own edits are never concurrent with each other, however its syncs fell between them. Only
rules 3 and 6 ask this. Everywhere else the newer stamp simply wins.

A base that is a later stamp by the same device as the other value counts as that value too. The PC writes a note,
then changes it, and a phone changes that; a second phone that was away still has the first text. The edit coming
in was made over the PC's second version, which the PC made after its own first, so it was made knowing of what the
second phone has, and there is no copy. A base says nothing about another device's stamps, and the merge's own stamps
(device `00000000`) name no device, so those still count as concurrent. A device on a version from before 2026-12-27
still makes the copy.

1. **Edits to different groups never conflict.** A rename on the phone and a new date on the PC both stay.
2. **Done and an edit.** Done is the `close` group (`done`, `done_at`, `canceled` together), so edits to the title,
   date or anything else don't undo it, whatever their stamps. Only a newer Reopen or Undo, which writes `close`,
   brings the item back. This is why `canceled` sits in `close` with `done`: a later Done after a Delete reads as
   done, not as done and deleted.
3. **Done beats a concurrent change to the same occurrence.** On a repeating item, Done moves the `schedule` group on
   to the next date and logs a History close whose `next_due_date` is that date. If the other device changed the
   schedule at the same time, its change was made to an occurrence that is already finished. When the two `schedule`
   values are concurrent, the one whose `due_date` equals the `next_due_date` of
   a current close of this item wins, whatever the stamps. If both or neither do, the newer stamp wins.

   Why Done should win: finishing is the user's last word on that occurrence, and the edit can't matter any more. Doing
   it the other way brings back an occurrence the user has already finished, with no sign of why.

   An item that moved on by itself (Past, since nobody answered) isn't the user's word, so it doesn't beat an edit: its
   `schedule` is stamped as a settle (2.8), older than the Past close that names its date, and such a close doesn't count
   here. When both sides moved on, one of them by itself, the later `due_date` stays, so a device that was away can't
   bring back an occurrence that's over. A device on a version from before 2026-12-24 still lets Past win, so until all
   are updated such an item can differ between them, until its next change.
4. **Two closes of one occurrence become one.** Two current History closes (Done, Past, Canceled) of the same item
   for the same `due_date`, neither undone, are one close made twice. Done beats Past, since Past only means it moved
   on with no answer. Of two Pasts, one written on the day itself (`happened_at` no later than `due_date`: a dose's
   Skip) beats one written after it, for the same reason. Otherwise the newer stamp stays. (Skip's part is from
   2026-12-30. A version from before it keeps the newer Past, so when one of those makes the merge, a Skip made
   offline before another device's midnight still reads as Past, as it did; whichever device merges the two first
   decides, and the other takes its delete.) The other row is deleted, with that delete synced like any
   other, and anything that `undoes` it is pointed at the row that stayed. Every device picks the same row.
   **Which close is an item's latest**, the only one History's Undo puts back, is also the same on every device: the
   one for the latest day (`usual_date` when the occurrence was moved, else `due_date`), then the latest `happened_at`,
   then the greatest uid. A row's local number can't say, since rows that come by sync are written in uid order. Time
   alone can't either: a late Took it gives an older day's close the newest time, and catching up closes several days
   at one time. One thing comes before the day: while the item is finished or canceled now, a close with no
   `next_due_date` is the one that finished it, so it's the latest whatever day it was for. Its day can be earlier
   than an older occurrence's, or missing, when the repeat or the date was taken off or the occurrence was moved
   earlier. This only holds while the item is finished, because rows from before `next_due_date` was kept have none
   either. History's Undo names the row it was asked about, and is refused in the same write when that row is no
   longer the latest close.
5. **Deletes.** A delete wins over every change stamped before it. A change stamped after it brings the row back, as
   Undo does when it puts a row back with its uid. When a delete reaches a parent that still has live children here,
   the children go too, unless one is newer than the delete, which keeps the parent. A notes folder is only where notes
   are filed: a note still in a deleted folder, or one that comes in for it, goes to Unfiled, and a subfolder to the
   top, with the merge's own stamp, and the folder stays deleted. Most deletes in Waypoint are soft
   (`canceled`, `hidden`, `archived_at`, `removed_at`), so they're ordinary groups.
6. **Notes edited in two places keep both.** If a note's `text` group changed on two devices at the same time and the bodies differ, the newer
   stays in the note, and the other becomes a new note with "(from your phone)" or "(from your PC)" after its title.
   Its uid comes from the losing stamp, so every device makes the same copy and it can't appear twice.
7. **Same name, same thing.** Two live lists with the same name (case ignored, as the PC's unique index does) join.
   The one with the lower uid stays, the other's entries move to it, and the other is deleted. The same goes for
   budget categories and accounts by name, `dose_taken` by item and day, `bedtime_marks` by morning and step, and
   imported transactions by import key. A deleted list keeps its name, so when another list takes that name, the
   deleted one's is changed to "Packing (deleted 1a2b3c4d)", ending in its uid, and the two never join.
8. **Reminder answers.** Not now moves a reminder inside `schedule`. Done writes `close`. So Done on one device and Not
   now on the other ends done, and nothing rings, because both apps only ring for items that aren't done.
9. **Feed events.** The sender writes `feed`. Users write `close`, `override` and `nudges`. A new feed download never
   undoes a Done.
10. **Settings values** (classes, bedtime choices): the whole value, newest wins.
11. **Notes folders never end up inside each other.** Each app refuses to move a folder into itself or a folder inside
    it. But School moved into Work on the PC and Work into School on the phone are each fine where they're made, and
    together neither folder can be reached. So after a merge, when going up from a folder comes back to it, the move
    made first is undone: of the folders in that ring, the one whose `parent` has the oldest stamp goes to the top,
    with the merge's own stamp. The later move stays, and every device that sees the ring makes the same change.
    `vectors/merge/folder-loops.json` has the cases.

| Example (both offline, then they sync) | Result |
| --- | --- |
| Phone renames "Made up errand" at 10:05, PC moves it to Friday at 10:10 | Renamed, and on Friday |
| Phone marks it Done at 10:05, PC moves it to Friday at 10:10 | Done, dated Friday |
| Phone marks it Done at 10:05. The PC syncs, then Reopens it at 10:20 | Open (the Reopen saw the Done) |
| "Water plants" repeats weekly, due Dec 8. Phone Done at 10:05 (now Dec 15). PC moves Dec 8 to Dec 9 at 10:10 | Due Dec 15, with one Done for Dec 8 |
| The phone's 3:00 PM reminder goes off with nobody answering. The PC had moved the item to tomorrow at 1:00 PM | Tomorrow, with tomorrow's reminder |
| Both mark "Water plants" Done, PC at 10:05 and phone at 10:07 | Due Dec 15, one Done in History (the phone's) |
| The PC marks the Dec 8 occurrence Past just after midnight. The phone marked it Done at 11:55 PM | One Done |
| PC Deletes at 10:10, phone marks it Done at 10:05 | Deleted |
| PC Deletes at 10:05, phone marks it Done at 10:10 | Done, and in History |
| Phone Not now (reminder moves to 9:15) at 9:00, PC moves the item to tomorrow at 9:05 | Tomorrow, with tomorrow's reminders |
| Both type a new list "Packing" | One "Packing" with every entry |
| "Milk" checked on the phone at 6:00 PM, unchecked on the PC at 6:02 PM | Unchecked |
| One note edited on both | The newer text in the note, the other in a copy |
| The PC moves the folder School into Work at 10:05, the phone moves Work into School at 10:10 | Work is in School, and School is at the top |
| Classes saved on both | The newer schedule |
| Both press Took it for the Dec 8 dose | One record for Dec 8 |

### 2.8 Clocks

A **stamp** is a hybrid logical clock value written as `<13-digit ms since 1970 UTC>-<4 hex counter>-<8 hex device>`,
for example `1765201509120-0000-3f2a9c1b`. Fixed widths make string order equal to clock order.

- **A local change** (in the triggers): `wall = max(wall, now)`. The counter goes to 0 if `now` was larger, or up by
  one if not. A counter past `ffff` moves `wall` on by 1 ms.
- **A settle**: what the app does by itself because time passed. A reminder that went off is dropped or comes back later,
  a repeating item nobody answered moves on, and a dose's day ends. Its group (`schedule`, or `nudges` for a calendar event)
  is stamped one tick past the value it was worked out from, `<its ms>-<its counter + 1>-<this device>`, not with the time
  now. It's newer than that value on every device and older than any change made since, so a phone that was off for a
  week can't undo a move made on the PC when it catches up on its reminders. Only the app's own moves are stamped this
  way: Done, Not now and every edit get the time now. (`SyncSettle` on the phones, `SettleQuietly` on the PC.)
- **Receiving** (in the merge, before applying): `wall = max(wall, incoming wall, now)`, with the counter set by the
  usual HLC rule. So a change made after seeing another always stamps higher, even on a device whose clock is behind.
  This is what lets "the newest change wins" survive a phone a few minutes slow.
- **Clock checks** in `hello` and `welcome`:
  - More than 2 minutes apart: both sync, and both show the clock note (6.3). Edits made one after the other are
    still ordered right. Only truly simultaneous edits might pick the wrong winner.
  - More than 24 hours apart: refused with `clocks`, because one far-future stamp would pull every device's clock
    forward for good.
  - Any single record stamped more than 24 hours ahead of the receiver's clock stops the merge the same way. A
    device that finds its own clock row more than a day ahead of its real clock (its clock was wrong and has been
    fixed) re-stamps its unsent changes to now, once, and says so. Both apps do it the same way, at the start of
    each sync and merge (the phones' `ClockFix`; on the PC `RestampAhead`, when a phone logs in and in each merge):
    the clock row goes back to now, every stamp of its own (or the merge's) still past now is stamped again in the
    same order, and each record that changed gets a new `seq` with no `via`, so it's sent again. Other devices'
    stamps are left alone. On a phone, a stamp more than a day ahead counts as its own whatever device it names: a
    merge refuses those, so the phone made it under the id it had before it was removed and paired again. The phone shows the note on its sync status; the PC shows it under that phone's row
    until the next sync with it.
- Stamps are only for ordering. Values the user sees (`done_at`, `happened_at`, reminder times) stay local wall time,
  as today.

### 2.9 Restores, reinstalls and starting over

**A restore on the PC** (`RestoreBackup`):

Steps 2 to 4 happen on a working copy of the backup (`waypoint.db.restoring`), opened first the way a start opens it, so
an older version's tables are brought up to date before sync looks at them. The working copy then replaces the live
data in one write. If any step fails, or Waypoint is killed before that write, nothing has changed.

1. Before anything else, it reads the live `sync_clock`, every delete the change log holds, and each table's uids
   (for a backup from before sync, below).
2. In the working copy, `sync_clock` gets this device's id, a `wall`, `counter` and `seq` at least as high as before, and a
   new epoch. This sits next to the existing `ForgetChangeStamps()`.
3. Every live restored row gets one fresh stamp for every group (its `born` is set to it, and its `sync_fields` rows
   keep only their held values, with the same stamp), so the restored values win on every device.
4. Nothing is marked deleted: a restore takes nothing off the other devices. A uid that was live before and is
   missing now has no entry in the restored change log. This device no longer knows it, says nothing about it, and
   takes it back as something new from a device that still has it. Whoever made the row and however old it is, it
   stays: a phone that pairs and then restores its own copy from before pairing would otherwise delete everything
   only the PC ever had. It can't be told by a row's birth stamp whether it is newer than the backup, since turning
   sync on gives every old row a new one. The cost is that what was added since the backup comes back at the next
   sync, so a restore doesn't remove it everywhere. A row no other device has is gone, and is only in the copy saved
   before the restore.
   Every delete known before the restore is kept with the stamps it had, when the backup knows nothing of the uid or
   only an older delete of it. A device that hadn't heard of the delete still has its copy, and offers it again after
   the new epoch: without the delete it would come back as something new. A change made there after the delete still
   brings the row back (2.7, rule 5). A row the backup holds live comes back everywhere, deleted since or not:
   getting something back is what a restore is for. A delete in the backup's own change log keeps its stamps, so a row
   that was deleted when the backup was made and brought back since stays on the other devices and comes back here. A
   paired phone's restore does all of this the same way. It also covers a To do item deleted on the phone, which the
   phone keeps as a canceled row: no row that goes or comes in during a restore is logged as a change, and such an
   item gets no delete stamp of the restore's own. The PC's bank profiles, which a phone's backups leave out, stay
   as they are.
5. Every peer cursor goes back to 0.

**How what the backup lacks comes back.** The new epoch does it, with what was already there for a backup put in
place and for a phone that began again empty (both below). The restored device's cursors are at 0, so it reads every
peer's feed from the start. A peer that sees its feed has started over (another epoch than its cursor's) clears `via`
on what that device sent it (`OfferAgain` on the PC, `offerAgain` on a phone), so the feed also gives back the rows
the restored device made itself after the backup. A device with no cursor for the other does the same, since it
can't tell: a phone that paired again or restored a backup, a PC whose own epoch is new. Otherwise a PC restore
followed by a phone pairing again before its next sync would leave rows on that phone that the PC never gets back. A phone only syncs with the PC, so what another phone made comes
back from the PC, and what only a phone that's away has comes back when it next syncs. Until the next sync the
restored device shows only what the backup holds.

If the backup is from before sync, step 2 first turns sync on for it (1.7). Its rows have no uids, and the phones
already know them by the uids they were given since. So each row takes the uid the row with its row id had just before
the restore (`KeepUids`), and step 3 stamps it like any restored row. With new uids here the phones' copies, under
the old uids, would come back beside the restored ones: the same thing twice. A row id can be given out again after
its row is deleted, so the uid is only kept when the row is still the same one: made at the same moment, and for an
item from the same capture. Any other row gets a new uid, and the row that had the old one comes back from a phone as
the other row it is. The same goes for the rows of a table that began to sync after the backup was made.

The rule for the user: **a restore puts everything the backup holds back as it was, on every device, and deletes
nothing from the others.** What was added since the backup is missing on the restored device only until the next
sync. Changes made on the phone that hadn't reached the PC before the restore are kept only for rows the backup
doesn't have. Before a restore on a paired device the question says: "Changes made since the backup are undone on
your other devices too. Anything added since then comes back from them at the next sync."

**What restored values winning leaves behind.** Rows added since the backup stay, so some of them now sit beside
older values:

- History keeps the closes made since. An item the backup holds open is open again everywhere, with its later Done
  still in History; doing it again makes the two closes one (2.7, rule 4). A repeating item finished on another device
  since the backup stays moved on: that Done is still a current close, and it beats the restored schedule (rule 3).
  Finished on the restored device itself, it goes back to the occurrence the backup holds.
- A list, category or account whose restored name is the name of one made since joins it, with every entry kept
  (rule 7).
- A note edited on another device since the backup keeps the restored text, and the other becomes a copy (rule 6).
- Undoing a restore with the copy saved before it, after a sync, puts the values back, but what the first restore
  brought back from a delete stays, like anything else a restore doesn't hold.
- A device on a version from before 2026-12-28 still sends what its backup lacks as deleted when it restores.

**A backup put in place of a database that couldn't be opened** (`PutBack`). Nobody chose to go back in time, so nothing
is stamped again or marked deleted: the PC only takes a new epoch, both sides read each other's feed from the start,
and the newest of each thing wins. A phone that sees another epoch than its cursor's first clears `via` on what that PC
sent it, so the PC also gets back the changes it had made itself since the backup.

**A phone restored from Auto Backup, or a database copied in.** The database's `sync_clock.device` differs from the
identity file's, or the identity can't be decrypted. The phone treats this as a restore with steps 2 and 5 only (no
re-stamping, since it may be behind) and asks to pair again: "This phone was restored from a backup, so pair it with
your PC again." Its rows then merge by uid, and anything deleted elsewhere since goes, because those deletes are
newer.

**A restore over damaged data.** Damaged data is a good reason to restore, so a part of it that can't be read never
stops one. What sync knew is read up to the damage and kept. What's missed is only not passed on: a delete made here
that hadn't reached the other devices isn't sent, so the row stays on them and comes back at the next sync. The PC
does this in `ReadSyncBeforeRestore`. A phone does the same (`SyncRestore.beforeDespiteDamage`) when it
makes the restore ready as a new database for its next start (android/docs/backup-format.md); if the clock itself
can't be read, the device id comes from the identity file and the clock starts from now.

**A paired phone that began again empty.** Android deletes a database it finds damaged, and the app goes on with an
empty one, still paired (android/docs/backup-format.md). Nobody chose to delete anything, so nothing may be sent as
deleted, and everything should come back. The empty database has no change log, so the next sync turns it on as for a
new pairing: a new epoch, and no deletes in the feed. Two things make the rest come back. The phone's cursors start
over with the change log (`RoomSyncStore.turnOn`), so it reads the PC's feed from the start instead of from where the
old database had got to. And a PC that sees a phone's feed start over (another epoch than its cursor's) clears `via`
on what that phone sent it (`OfferAgain`), as a phone does for a PC: without that the feed would never send a phone
back the rows it made itself. After a phone's restore the same happens, and brings back what it made after the
backup. Such a phone isn't asked whose settings to keep (2.3). It is the same pairing, and what it has are
at most the few settings touched since it began again, so the PC's are taken, and one only the phone has is kept.

**A backup restored on a phone that isn't paired**: one that never paired, or that has synced and isn't paired now
(Stop syncing, or the PC removed it), whose change log is still in its database. Which it is comes from the identity
file, not from the change log. There is no "every device" to put back, and the backup may be
weeks old by the time the phone pairs. So a backup from a phone that synced keeps the stamps, births and deletes it came
with; only `via` is cleared, so everything is offered to the PC. The clock gets a device part of its own until pairing
gives it the real one, changes here are logged from the restore on, and its epoch is marked `unpaired:`, so restoring
again before pairing starts over rather than stamping the second file as a paired phone's restore would. A backup from a
phone that never synced has no stamps, so its rows are new when the phone pairs, like any phone's own.

**Trial runs on the PC** (`TrialRun`) never listen or sync, the same way they don't start alerts.

---

## 3. Reminder hand-off

**In use** means the PC has had keyboard, mouse or game controller input in the last 2 minutes
(`MinimumIdle(WindowsIdle, ControllerIdle)`, already used for late-night check-ins) and the session isn't locked
(tracked with `SessionSwitch`). The idle time is read on demand and kept nowhere, as now.

**When a reminder comes due on the phone** while it's paired with a PC:

1. The alarm fires (`setExactAndAllowWhileIdle`). Android puts the app on its temporary allowlist for about 10
   seconds, which lets it use the network even in Doze. `ReminderReceiver` uses `goAsync()`.
2. The phone opens a session to the PC (last good address first, LAN or Tailscale) and sends `ring` with the due
   reminders. Each one carries its item's record, so the PC can show a reminder the phone made a minute ago that
   hasn't synced yet, and the day it's for with its follow-up mark (see "Which day a card is for" below). The whole
   try is limited to 3 seconds. A dose whose day is already answered on the phone isn't sent, or rung, at all.
3. The PC:
   - If it's in use: merges the records, shows the cards now (not waiting for its next check), and answers `pc`. A
     reminder with nothing left to answer gets no card: its item is done or deleted, or it's a dose whose day is
     already taken or skipped here. The check then says `answered` for it, so the phone's quiet notice goes.
   - If not: answers `phone`.
4. The phone:
   - On `pc`: posts a **silent** notification on a low-importance channel, "Reminders shown on your PC", with the
     title and "Showing on your PC.". Done and Not now still work from it. It sets an exact alarm for 5 minutes
     later.
   - On `phone`, an error, a refusal or no answer in 3 seconds: **rings as usual**.
5. **The 5-minute check** sends `check`:
   - `answered`: the silent notification goes. The answer itself arrives by sync.
   - `showing` and the PC is in use: stays quiet and checks again in 5 minutes. One still unanswered after 15 minutes
     for a dose, or 2 hours for anything else, **rings** on the phone, and the checks stop: the card may be behind a
     full-screen game.
   - Anything else (the card was closed without an answer, nobody is at the PC, or the PC can't be reached): **rings
     now**.

**The PC's own side:**

- The PC still checks reminders from its own database on its own timer. With a phone paired, its card plays a sound
  only while it's in use. Shown while nobody is there, it's quiet, so the phone is the one that rings.
- When sync brings an answer from the phone (the item done, or the reminder moved or gone), the PC closes that card.
  That is the same "answered elsewhere" path `UnansweredCard.StillDue` already uses for Discord and To do. A dose's
  card also closes when the day it's for is taken or skipped, which changes no reminder when the dose had already
  moved on. A day that only went past at midnight isn't an answer, so a late card stays.
- An answer on the PC card syncs to the phone at its next session, and the phone clears its notification.

**Timing:**

| What | Value |
| --- | --- |
| In use | Last input under 2 minutes ago, and the session not locked |
| The phone's ask | 3 seconds in all, 1.5 seconds per connect |
| Check while the PC shows it | Every 5 minutes; still unanswered after 15 minutes (a dose) or 2 hours (the rest), the phone rings |
| A phone answer reaches the PC | At once if the PC can be reached (a session starts right after the answer), else at the next session |

**When they lose each other:**

- PC off, asleep, on another network, or blocked by its firewall: the phone rings.
- The phone off its home Wi-Fi, so the user is likely away from the PC too: it rings, and the PC card, if any, is
  quiet.
- The connection drops after `pc`: the 5-minute check can't reach the PC, so the phone rings then.
- At worst both alert. A reminder is never silenced without a PC that answered "in use" and keeps answering.

**The phone's side as built** (T6, 2026-12-09), for the PC's listener to match:

- An ask is its own short session: `hello`, `welcome`, then one `ring` or `check`, its answer, and `bye`. Nothing is
  pushed or pulled, so the listener answers right after `welcome`.
- `item` is the item's uid and `at` the reminder's moment, `yyyy-MM-ddTHH:mm:ss` in the phone's wall time. The
  record is the item as it is after the phone settled the reminder, so the fired reminder may already be gone from
  its `reminders` list or moved on. The PC shows the card from `{item, at}`, with `day` and `follow_up` when they
  come.
- Only `pc` keeps the phone quiet. With more than one PC, the phone asks them in turn (the one it synced with last
  first) and stops at the first `pc`; the checks go only to that PC.
- `check` answers one word per reminder, in the order asked. A list of another length counts as no answer, and
  `showing` with `in_use` false rings.
- The ask uses the address that worked last, then the member list's; never mDNS, which takes too long.
- On the API 36 emulator with Doze forced, the app's uid stayed blocked (`dozable-default` in `dumpsys netpolicy`)
  except for about 10 seconds after the reminder alarm went off, and the ask reached a stand-in listener on the host
  at `10.0.2.2` in that time. A process under instrumentation is never held back by Doze, so this was checked with
  the debug build's `HandOffProbeReceiver` instead.

**Which day a card is for** (2026-12-28). The record doesn't say which day a reminder was for, or whether Not now
brought it back: a reminder's `due_on` stays on its own device, and by the time the PC hears the ring its own copy of
a dose may be on another day (taken early on the PC, moved on at midnight, or a phone that rang late). So:

- Each reminder in a `ring` may carry `day` (`yyyy-MM-dd`, the day it's for) and `follow_up` (true for the one Not
  now or 10 more minutes brought back). Both are optional. A PC from before them takes no notice: the listener reads
  only the keys it knows, in `ring` as everywhere, and answers the same (`session/listener.json` has the case, which
  the older listener passes unchanged). A `day` or `follow_up` that can't be read counts as left out. The answers
  didn't change, and a phone reads an answer by its keys, so one with more in it reads the same.
- The PC builds the card from them: a dose's card is for `day` whatever day the PC's dose is on, and `follow_up`
  leaves Not now off the one that came back.
- A phone from before them sends neither. The PC then goes by its own reminder row when it still has it, and
  otherwise by the day the phone's record has the item on, but only when the dose's early and late rules (six hours)
  agree the moment belongs to that day. When they don't, as with Not now back after midnight from an older phone, the
  PC shows nothing and the check says `not_showing`, so the phone rings: a second reminder is better than a card
  that credits the wrong day.
- **Settled** means the day has an answer: it's marked taken, or the dose moved on from it as Done, or as Past
  written on that same day (Skip). Past written after the day (midnight) isn't one, and neither is a day with no
  word in History at all. The PC (`DoseDaySettled`) and the phones (`DoseStore.settled`) use the same rule. A settled
  day gets no card on the PC, and undoing the answer brings it back.
- An answer lands on the day the card is for, or changes nothing. Took it on a late card marks last night and leaves
  tonight's dose and reminder alone; Skip on a day that's already over changes nothing. Done on another repeating
  reminder's card, for a day the phone already moved it on from, turns that day's Past into Done and doesn't move
  the item again. The phone rings before its next sync, so that Past is mostly still to come: the PC then writes a
  Done for the day, and rule 4 makes the two one Done when the Past arrives.
- The Android phone drops a dose's card once its own day is settled: after each sync, before a ring, and at each
  check, by the day kept with the notification and with the hand-off's entry. It never drops one whose day isn't
  settled: tomorrow's, the one Not now is bringing back for a night nobody answered, or one for a day that only went
  past at midnight. If it can't tell, the card stays or the reminder rings.
- Anything on the phone that takes an item's notification down because it was answered there (To do's row, the
  widget, Home, a card button) also ends the checks on the PC for it, so it doesn't ring again 15 minutes later.

**A day that ended on another device first** (2026-12-30). Times are wall time, so a dose's day ends at whichever
device's midnight comes first: a PC three hours ahead moves a 10 PM dose on as Past when the travelling phone reads
9 PM. That move stands. Every device ends up with the same dose, the same reminders and the one Past, exactly as
before, and the merge, the records and the database didn't change. What changed is what a device still inside that
day does with it:

- **It still asks.** A day is still to ask about here while it isn't over by this device's clock, the dose has moved
  on from it, nothing is marked for it, and its close is a Past written after it by its writer's clock (not Skip, not
  Done). The device asks once, at the dose's own time, with the card that day would have had. Nothing is written for
  the ask and nothing is synced, so the other device has nothing to move on again and nothing goes back and forth.
  (`DoseStore.stillToAsk` on the phones, `GetDoseAsks` on the PC.)
- **Only one it saw coming.** A day that ended elsewhere after this device had already asked isn't asked about again.
  The iPhone's notification keeps its id (`dose:<item>@<day>/<time>`) and is only ever set for a time still ahead.
  Android keeps the ones still ahead in its own settings (`PendingDoseAsks`) and rings each once from its alarm. The
  PC keeps them while it runs, and shows nothing for a time that went by while it was off.
- **The answer is for that day, and beats the Past.** Took it marks the day and turns its Past into Done, as a late
  Took it always did. Skip changes that Past's time to now, so every device reads the day as skipped (settled); no
  second line is written. Not now brings the card back once, with the day kept on this device. Took it on To do
  counts for today while today is still to ask about. Undo of the Took it puts the dose back on that day with its
  reminder, as it does for any day.
- **The one Not now brought back has no day on the other device**, since `due_on` isn't synced. It's read as the dose
  whose time had last come by then (`Doses.cardDay`): back at 10:10 PM it's for that day, back at 12:03 AM for the
  night before. A version from before this read the first as the day before that, and credits a Took it on that
  copy of the card to the wrong day; the device that was asked is right either way.
- A version from before this doesn't ask: on it the dose still reads Past until another device answers. Two devices
  more than a couple of hours apart each ask at their own 10 PM unless the first was answered, as they always have.
- **Not now once the dose has moved on** (also 2026-12-30). On a card for a day the dose has left, at this device's
  own midnight or another's, Not now still brings it back once while a Took it would still count for that day: the
  day isn't over here, or its time was less than six hours ago (`Doses.comesBack`). The one it brings back is for
  that day, has no Not now, and leaves the next dose and its reminder alone. Later than that, or for a settled day,
  it says the reminder already moved on, as before. A card a phone handed to the PC does the same.

**Discord.** A PC that sends reminders to Discord keeps doing so. Once a phone pairs, the PC asks once: "Your phone
will ring for reminders now. Keep sending them to Discord too?" with **Keep Discord** and **Phone only**. It can be
changed later in Settings.

Class and bedtime alerts can use the same `ring` and `check` once the phone has them, keyed by the alert's own id.
With two PCs in a group, the phone asks each one it can reach and stays quiet if any says `pc`.

---

## 4. No server

Server mode, where the PC was a thin client of a Waypoint server on the user's own Linux box, was **retired on
2026-12-09** (decision 2, task T9). The server never became a sync peer: `src/Waypoint.Server`, its tests and
`deploy/linux` are gone, and so are the PC's thin-client parts (`ServerClient`, the `Server*Data` classes, the offline
notes queue, server backups, pairing with a server, the idle reports and the once-keys).

### 4.1 What a PC that was in server mode does

A PC whose `settings.json` still says `"server": { "mode": "Server" }` starts in Local mode on its own `waypoint.db`,
like any other PC. The `"server"` part of `settings.json` is ignored, and nothing in the data folder is deleted. There
is no server-mode key in `schema.json` or the vectors: settings.json never syncs (1.8).

### 4.2 Roles

Some work must happen on exactly one device. The **sender** sends to Discord and alert email, reads the calendar
feed, handles the payment app inbox, runs late-night check-ins and sorts Discord captures. The **bank fetcher** reads
Teller (1.9). With no server, the PC has both. Reminders don't need the sender: the PC and the phone ring from their
own data. Captures typed on the PC are sorted on the PC, and the items they make sync. Only Discord captures need the
sender.

---

## 5. Security

**Someone on the same Wi-Fi can:**

- see that a Waypoint PC is there (the mDNS name and the group hash, never a name or the group id);
- see when sessions happen and roughly how much is sent;
- open TLS connections to port 5281 and get the PC's public certificate;
- try logins, which the per-address wait slows to 10 a minute, against a 256-bit key;
- answer mDNS falsely or drop traffic, which only makes a sync fail. The phone then rings for itself, since a failed
  ask always means ring.

**They can't:**

- read or change anything synced. It's TLS with a pinned certificate, and the session keys give forward secrecy.
- pretend to be the PC (no private key) or the phone (no device key, which only ever travels inside pinned TLS);
- replay a session (TLS);
- pair a device of their own without seeing the QR during its 10 minutes and using it before the phone does. Even
  then, "Paired with ..." on the PC shows who paired, and Remove takes it away;
- reach the bank, since no Teller credential is in sync.

**A lost phone.** Remove it in PC Settings, Sync. Its key stops working on the PC at once, and a session it has open is
closed. Until then it can change what syncs, but none of the PC's own settings (1.8). What's already on the phone stays there, protected by the phone's lock and Android's file
encryption. The app doesn't add database encryption of its own, and can't wipe a phone it can't reach. If the phone
connects again, it's told it was removed and forgets its key.

**A lost PC.** Its database and keys are encrypted to the Windows user, as other sign-ins are. Start over on another
PC and pair the phone again.

**Key rotation.**

- Pairing keys are used once.
- Device keys change with Remove and pair again. Nothing needs them rotated on a timer, since they never cross the
  network outside TLS, and forward secrecy protects past sessions if one leaks.
- A listener can change certificate without re-pairing: the admin adds the new fingerprint to its member entry, both
  are accepted until every device has seen the list, then the old one is dropped.
- Start over replaces everything.

**At rest.**

| Device | Keys | Verifiers |
| --- | --- | --- |
| PC | DPAPI (`sync.key`) | SHA-256 only |
| Phone | Encrypted with a non-exportable Keystore key, left out of backups | |

**Parsing.** Every message is length-checked before reading. JSON is parsed strictly against `schema.json` types.
References are checked and text lengths capped. A held value is only data, never code. A session over its limits is
closed. What `schema.json` doesn't list is from a later version and is kept, not refused (1.2): the PC checks the
table's name, the uid and the stamps, reads nothing else of it, and never names the table in its log.

**Logs.** Never a key, QR, join code or record's contents: only counts, device ids and errors.

---

## 6. Firewall, permissions and wording

### 6.1 Windows Firewall

Windows asks the first time the PC app listens on the network, which happens when Pair a phone is opened (the
listener only runs while paired or pairing).

- The prompt is "Windows Firewall has blocked some features of this app", with **Private networks** ticked and
  **Public networks** not, and **Allow access**.
- On an account without admin rights, it needs an admin password. Cancel makes Windows add block rules.
- Before the listener starts, the pairing window says: "Windows may ask whether Waypoint can use your network. Choose
  Allow access, with Private networks ticked, so your phone can reach this PC at home."
- Leaving Public unticked is right: on a café's Wi-Fi the PC can't be reached at all.
- If no phone has connected two minutes after the QR was shown, the PC checks its firewall rules
  (`HNetCfg.FwPolicy2`) and the network's category (`NetworkListManager`) and says one of:
  - "Windows Firewall is blocking Waypoint. Open Windows Security, then Firewall & network protection, then Allow an
    app through firewall, and tick Private for Waypoint."
  - "Windows treats this Wi-Fi as a public network, so it blocks your phone. If this is your home Wi-Fi, set it to
    Private in Settings, then Network & internet."

`install.ps1` doesn't add a rule, since that would need it to run as admin.

### 6.2 Android permissions, API 33 to 36

| Permission | Why | Prompt |
| --- | --- | --- |
| `INTERNET` | Sync sockets | None (install time). No socket is opened until the phone is paired, and a test checks that. |
| `ACCESS_NETWORK_STATE` | Wi-Fi or VPN checks, WorkManager constraints | None |
| `NEARBY_WIFI_DEVICES` (flag `neverForLocation`) | Lets the phone reach the PC when Android 16's local network restriction is on. API 33 and later only. | When pairing starts, or when sync can't reach the PC (below) |
| `POST_NOTIFICATIONS` | Already asked for reminders | Already asked |
| `SCHEDULE_EXACT_ALARM` | Already used for reminders. The 5-minute check uses it too. | Already handled |
| `CAMERA` (camera features not required) | Reads the pairing QR inside the app (decision 1). Frames are read on the phone and never saved or sent. | When **Scan the code** is tapped, never before |
| Local network | On API 33 to 36, with the app targeting 36, `INTERNET` covers the home network and NSD with **no prompt**. Don't declare or ask for `ACCESS_LOCAL_NETWORK` while targeting 36. | None |

- `NEARBY_WIFI_DEVICES` is declared with `neverForLocation`: nothing scans for Wi-Fi networks or reads the Wi-Fi name,
  so no location is involved. It's asked for in two places, always from a button, never at app start and never while
  the phone is unpaired:
  - On Pair with your PC, under the pairing steps while it isn't granted: "To find and reach your PC on your Wi-Fi,
    Waypoint needs to see nearby devices. It doesn't use your location." with **Allow**, which opens the system prompt.
  - In Settings, Sync with your PC, only when a paired phone's last sync said "Not near your PC", with the same words
    and button.
  - If it's refused: "Nearby devices is off for Waypoint, so it may not be able to reach your PC. You can still pair
    with the code. To turn it on, open settings, then Permissions." with **Open settings** (the app's own page).
    Pairing by scanning or typing the code still works. The refusal is remembered, so the button goes straight to
    settings and doesn't ask again. Once it's granted, a paired phone syncs again at once.
- `CAMERA` refused: pairing goes on with the typed code, under "Waypoint isn't allowed to use the camera, so type the
  code instead." **Scan the code** asks again while Android allows it. Once it doesn't, the note has **Open settings**.
- **Android 16** devices can test the coming restriction with `adb shell am compat enable RESTRICT_LOCAL_NETWORK
  io.github.dl4p1n.waypoint` and a reboot. Run the sync tests that way too.
  - Tried on the API 36 emulator (2026-12-09): the flag only bites after the reboot. Then a session to the host at
    `10.0.2.2` was blocked and the phone said "Not near your PC", with no crash. Loopback and the phone's own NSD still
    worked, so the in-process tests pass either way. Granting `NEARBY_WIFI_DEVICES` (with `neverForLocation`) lifted
    the block; there is no `ACCESS_LOCAL_NETWORK` on that image. `NEARBY_WIFI_DEVICES` is now declared and asked for as
    above. `ACCESS_LOCAL_NETWORK` isn't declared, since the restriction is opt-in while the app targets 36.
  - Checked again with the permission declared (2026-12-09): with the flag on and the permission not granted, pairing
    with a stand-in PC at `10.0.2.2` said "Couldn't reach your PC". After granting it, the same pairing worked. With
    the flag off it worked either way.
- **When the app targets 37 (Android 17)**, local network access becomes a runtime permission,
  `ACCESS_LOCAL_NETWORK`, in the Nearby devices group. Declare it, and ask for it on the "Pair with Desk PC?" screen
  with: "To reach your PC, Android will ask to let Waypoint find nearby devices. Waypoint only talks to the PC you
  pair." A refusal leaves sync off and says why.
- NSD's system picker (`FLAG_SHOW_PICKER`) can find a device without the permission, but background syncs to a known
  address need it anyway. Whether Tailscale's `100.x` addresses count as local needs checking then.
- No foreground service and no battery exemption are needed.

### 6.3 Wording

Plain, kind, no em dashes. "Done" for finished, "Delete" for removing (and "Remove" only for taking a device off).

**PC, Settings, Sync:**

- Off: "Sync is off. Waypoint keeps everything on this PC." Button: **Pair a phone**.
- Pair a phone window: "On your phone, open Waypoint, go to Settings, then Sync with your PC, and scan this code.",
  then "This code works once, for the next 10 minutes." Button: **Cancel**.
- Paired: "Paired with Pixel. Your phone and this PC now keep the same To do list, reminders and History."
- Device row: "Pixel · Synced at 3:15 PM" with **Remove**. Confirm: "Remove Pixel? It stops syncing with this PC right
  away. What's already on the phone stays there. If the phone is lost, this is the way to cut it off." Buttons:
  **Cancel**, **Remove**.
- Clocks: "This PC's clock and Pixel's are 7 minutes apart. Sync still works, but which change is newest may come out
  wrong until they agree. Turn on Set time automatically on both."
- Refused for clocks: "This PC's clock and Pixel's are more than a day apart, so they won't sync until the clocks are
  right."
- Clock put right (2.8), under the phone's row after the sync that stamped the changes again: "This PC's clock was more
  than a day ahead. Changes made while it was wrong now count as made just now, so Pixel takes them."
- Cut off, under the phone's row when its latest sync stopped partway (the phone left the Wi-Fi): "The latest sync
  with Pixel didn't finish. Nothing is lost: it starts again next time." The row keeps the time of the last sync that
  finished, or "Not synced yet". The PC counts a sync as cut off when the session ends with a push still in pages, a
  pull with pages left, or a push with neither a whole pull nor `bye` after it. Once the last page of a pull has gone
  it counts as finished: what's left is the phone's own merge. A login, a ring or a check alone is never cut off.
- Start over: "Start over? Every paired phone stops syncing until you pair it again. Nothing is deleted."

**Phone, Settings, Sync with your PC:**

- Off: "Sync is off. Everything stays on this phone." Button: **Pair with your PC**.
- Before scanning: "On your PC, open Waypoint, go to Settings, then Sync, and choose Pair a phone. Then scan the code
  it shows." Button: **Scan the code**.
- Scanning (Android): "Point the camera at the code on your PC. It's in Settings, then Sync, under Pair a phone."
  Button: **Cancel**. A code that can't be used says why, in the words under Problems, and the camera keeps looking.
- Confirm: "Pair with Desk PC? Your phone and this PC will keep the same To do list, reminders and History. They talk
  only to each other, over your Wi-Fi, encrypted. Nothing goes to an account or anyone else's server." Buttons:
  **Cancel**, **Pair**.
- Working: "Pairing with Desk PC..." then "Paired with Desk PC. Your lists are being put together. The first time can
  take a minute."
- Settings set differently on the two (2.3), in place of those closing words and under the status line until it's
  answered: "Which settings do you want to keep? Some are different on this phone and on Desk PC. Everything else,
  such as your To do list, notes and lists, is kept from both." Buttons: **Your PC's settings**, **This phone's
  settings**.
- Problems:
  - "Couldn't reach your PC. Make sure Waypoint is open on it and both are on the same Wi-Fi, then try again."
  - "That code has run out. Show a new one on your PC and scan it again."
  - "That code was already used. Show a new one on your PC."
  - "This isn't the PC that made the code, so nothing was sent."
  - "This phone was removed on your PC. Pair it again to sync."
  - "Update Waypoint on your PC so they can sync again." (or "on this phone")
- Status: "Synced with Desk PC at 3:15 PM." or "Not near your PC. Changes wait here and sync when you're back on its
  Wi-Fi."
- Clock put right (2.8), after the sync that stamped the changes again: "This phone's clock was more than a day ahead.
  Changes made while it was wrong now count as made just now, so your PC takes them."
- Stop: **Stop syncing with Desk PC**. Confirm: "Stop syncing? Everything stays on this phone and on your PC. They just
  stop sharing changes. You can pair again any time." Buttons: **Cancel**, **Stop syncing**.
- Silent reminder: the title, then "Showing on your PC." Channel name: "Reminders shown on your PC".

---

## 7. Build plan

### 7.1 Shared contract first

Everything hangs on files both apps read, at the repo root:

- `sync/schema.json`: synced tables in merge order, groups, columns and types, references, embedded children, same-name
  keys, columns that never leave a device, the kinds each app shows, and a `schema` version.
- `sync/vectors/`: golden JSON cases that both test suites run, read straight from the repo (C# copies them to the
  test output; Gradle adds the folder to `src/test` resources).

| Vector set | Each case gives | Checks |
| --- | --- | --- |
| `hlc/*.json` | Clock state, `now`, an event or an incoming stamp | The next clock and stamp, counter overflow, the 24-hour guard |
| `wire/*.json` | A row as each database holds it | The canonical record, and back. History `reminders` both ways. Booleans, null against left out, sorted reminder lists. |
| `merge/*.json` | Local records with group stamps and bases, plus an incoming set | The resulting records, what's sent back, copies, joins, held values. One case per rule in 2.7, every row of its examples table, and the concurrency edge cases (one device's edits on both sides of a sync, a change relayed through a third device). |
| `crypto.json` | Keys and fields | Verifier, both pairing proofs (exact byte layout), certificate fingerprint, group hash, the uid for a note copy |
| `qr.json` | Payloads | Parse and format of `waypoint://pair` and `waypoint-join:`, including expired and malformed |
| `session/*.json` | A starting state and the client's messages | The listener's exact answers (C# runs the listener side, Kotlin the client side) |

Merge vectors describe state as records, not SQL, so each side runs them through a test adapter onto its real
database: the C# tests against `WaypointDatabase` on a temp file, the Kotlin ones against Room in memory
(instrumented) and against a pure model (JVM).

### 7.2 Tasks

Each task is its own worktree and branch. T0 comes first, then the rest run in parallel as far as this table allows.

| Task | Needs |
| --- | --- |
| T0 Contract | nothing |
| T1 PC data layer, T4 Android data layer | T0 |
| T2 PC listener and pairing | T1 |
| T5 Android network and pairing | T4 (and T2 for the end-to-end run only) |
| T3 PC app | T2 |
| T6 Android hand-off | T5 |
| T7 Across both apps | T1, T2, T4, T5 |
| T8 Server peer | dropped |
| T9 Leaving server mode | done: server mode removed |

**T0. Contract** (small, first). `sync/schema.json` for phase 1 and 2 tables, the vector sets above with every
expected value worked out by hand, and the shared interfaces: `ISyncStore` (read the feed, stage, merge, cursors) in
Waypoint.Core and its Kotlin twin. *Accept:* both test projects load every vector, and they fail as "not built" rather
than crash. Every phase 1 column on both sides is in `schema.json` (`SyncSchemaTest` on both).

**T1. PC data layer** (`src/Waypoint.Core/Sync/`, `Data/WaypointDatabase.Sync.cs`): turning sync on (1.7), the
`sync_*` tables, the generated `sync_` triggers through a helper shared with `CreateChangeStamps`, HLC, feed reading,
staging and merge with every rule in 2.7, embedded reminders, held values and records, the made capture with origin
`Sync`, the restore rule, and the `Changed` event the app refreshes from. *Accept:*

- every `hlc`, `wire` and `merge` vector passes;
- the whole existing test suite passes unchanged, with sync on and with it off;
- turning sync on for a made-up database of 10,000 items and 20,000 History rows takes under 3 seconds;
- a trigger test per table: insert, each group's update, delete, and nothing logged while applying;
- restore tests: restored values win, missing uids are forgotten and come back, cursors reset, and a pre-sync backup
  doesn't double;
- no trigger name starts with `stamp_`, and `ChangeStampTests` still pass.

**T2. PC listener and pairing** (`src/Waypoint.Core/Sync/Net/`): message framing, `SyncListener`, the certificate and
`sync.key` (behind an interface: DPAPI in the app), the identity file, the member list,
pairing codes, login, the session state machine with `ring` and `check` calling an `IPresence`, limits and waits.
*Accept:*

- every `crypto`, `qr` and `session` vector passes;
- an in-process client: a wrong pin fails before anything is sent, a wrong key gets `refused`, a used or expired code
  fails, and 5 wrong proofs burn the code;
- an oversized length, bad JSON, a slow sender and an idle connection each close the session cleanly;
- 4 sessions at once and a fifth turned away;
- connections that say nothing don't keep a slow phone out, and Remove closes a phone's open session.

*As built* (2026-12-09), for T3 and T8:

- `SyncService.Open(dataFolder, keys, store, presence, name)` loads or makes `sync.json` and `sync.key`, and listens on
  nothing until `StartListening()`. The PC app's keys are `SyncKeys.ForThisUser(dataFolder)` (DPAPI). If `sync.key` can't be read (another Windows user or PC), the
  group starts over, since the certificate can't be proved any more.
- `StartListening` asks for the identity's port (5281), takes any free port if that's taken, and writes this PC's
  addresses (home network first, then Tailscale) and port into its own member entry. `NewQr()` and
  `NewTypedCode()` make codes live for 10 minutes; `Pairing.Cancel()` is for closing the window. A typed code returns
  the TXT `t=` value to advertise while `Pairing.Codes` has a live typed code.
- `IPresence` is the app's side of the hand-off: `Read()` (idle seconds, locked, cards showing), `Show()` for a `ring`
  while in use (each with its record, which is also merged, so the card can show at once), and `StateOf()` for
  `check`. In use is under 120 seconds idle and not locked, worked out by the listener.
- A ring's records are merged without moving the cursor, and skipped while the same device has a push half staged
  in another session; the card still shows from `{item, at}`.
- Pairing burns every live code once one phone pairs. Refused logins and refused pairing codes count toward the
  per-address wait; a handshake the phone ends itself does not.
- `SyncService` raises `Paired`, `MembersChanged` and `SessionEnded` (device, merged, sent, clock note minutes, refusal)
  on the session's thread.

**T3. PC app** (`src/Waypoint.App`): the Settings Sync section, the Pair a phone window with its QR, the mDNS
advertiser (`DnsServiceRegister`), the firewall and network checks (6.1), the presence source (idle and lock), the
reminder card changes in 3 (quiet when not in use, shown on `ring`, closed when answered elsewhere), the Discord
question and status lines. *Accept:*

- UI tests in the style of `SettingsViewTests` for each screen and its words;
- with a fake idle, `ring` answers `pc` under 2 minutes and `phone` over, and the locked state counts as not in use;
- a card closes when a merged change answers it;
- trial runs neither listen nor advertise;
- the firewall help shows when a block rule is found (faked).

*As built* (2026-12-09):

- Settings, Sync (`SettingsView.Sync.cs`, words in `SyncWords`): Off, the PC's name for the phone (default "My PC"), Pair
  a phone, each phone's row with when it last synced (kept in `sync-seen.json`), its clock or refusal note and Remove,
  "Also send reminders to Discord" once a phone is paired and Discord is set up, and Start over.
- Pair a phone is what turns sync on (`PcSync.TurnOn`, off the window's thread). It first writes the classes and
  bedtime in use into their preferences (`SyncSettingsCopy`), which T1 left undone. If settings.json can't be read then, the copy waits for a start that can.
- The QR is drawn from Waypoint's own encoder (`QrCode`, golden matrices from an independent encoder in
  `tests/Waypoint.Core.Tests/QrGolden.json`), light modules from the theme's text color, dark from the window's.
- The listener runs while a phone is paired or the window is open, never in a trial run (`TrialRun.Listens`). mDNS is
  `DnsServiceRegister`, re-registered when `t=` comes or goes, and when the PC's
  own address changes: Windows says when it does, and 2 seconds later the member entry and the advert follow. A new QR
  always reads them again. `WAYPOINT_SYNC_ADDRESSES` (a comma list) replaces the
  addresses in the QR and member list, only for pairing from an emulator at `10.0.2.2`.
- Firewall: nothing adds a rule, as 6.1 says. Windows asks on the first listen. Two minutes into the window with no
  phone, `HNetCfg.FwPolicy2` is read (no admin needed): an enabled inbound block rule on the private profile for
  Waypoint's exe, or a public-only profile, shows 6.1's words with a button to Windows Security or network settings,
  and says changing a rule needs an administrator's password.
- Hand-off: `PcPresence` is `MinimumIdle(WindowsIdle, ControllerIdle)` and `SessionSwitch`. A ring shows each card
  through the worker (`WaypointWorker.ShowNow`, so it never shows twice), or, when the phone's record already cleared
  the reminder here, as a card for the item (`FindRingReminder`, id 0; Not now on it makes a reminder row). A card
  closes as answered one second after a merge if its item is done or gone, or it gained a reminder later than the card
  that it didn't have (Not now on the phone); a reminder only cleared leaves it up. With a phone paired, a card makes
  its sound only while the PC is in use.
- Discord: the first pairing on a PC with Discord set up asks Keep Discord or Phone only, kept in the device
  preference `discord_reminders_phone_only`. The PC stays the only sender.
- End to end with the phone app on the emulator (2026-12-09): paired through the QR link at `10.0.2.2`, then an item
  made on each side reached the other. It found that a phone History row, which has no `source`, failed the whole
  merge; it now takes the schema's default. A record either app can't place now waits in `sync_held` instead of
  failing the merge (2.6, Waiting records), and `merge/held-waiting.json` covers it on both apps.

**T4. Android data layer** (`data/sync/`): a Room migration for the `sync_*` tables, sync triggers added to
`Sync.installTriggers` once paired, HLC, feed, staging and merge on the same vectors, held kinds (Note, Shopping,
Expense), applying a `schedule` group to reminder rows, setting `changed_at` from stamps, and calling
`ReminderSync.rearm()` and clearing notifications after a merge. *Accept:*

- JVM tests run every `hlc`, `wire` and `merge` vector on the pure model;
- instrumented tests run the `merge` vectors on Room and check every table in `Sync.TABLES` for birth (uid given and
  uid left empty), group update, delete, and nothing logged while applying;
- the same instrumented tests pass on an **API 26 emulator**, for the old SQLite;
- the migration test still upgrades every version.

**T5. Android network, pairing and background** (`sync/`): framing, the pinned `SSLSocket`, the session client, NSD
and the order of tries, the identity file with its Keystore key and backup rules, WorkManager jobs, QR reading (after
open question 1), and the Settings section and pairing screens. *Accept:*

- the client side of the `session`, `crypto` and `qr` vectors passes;
- Compose tests for each screen and message in 6.3;
- a test that no socket or `NsdManager` is made while unpaired;
- a restored identity that can't be decrypted shows "pair again";
- runs with `RESTRICT_LOCAL_NETWORK` on an Android 16 emulator.

**T6. Android hand-off** (`alarms/`): `ring` before notifying, the quiet channel, the 5-minute check alarm, ringing on
any failure. *Accept:*

- JVM tests with a fake client and clock: unreachable rings, `phone` rings, `pc` posts quietly and sets the check,
  `answered` clears it, `not_showing` rings, the 2-hour stop, and several reminders in one ask;
- the whole ask is cut off at 3 seconds;
- on the emulator in forced Doze (`adb shell dumpsys deviceidle force-idle`), the ask still reaches a test listener.

**T7. Across both apps** (after T1, T2, T4, T5):

- *C# to C#:* two `WaypointDatabase` files with a `SyncListener` between them, in xUnit. Scripted edits on both,
  random edit orders with a fixed seed, and the assertion that both end with the same records.
- *C# to Android:* a small `tools/SyncPeer` console host runs the real C# listener on a temp database with a fixed
  certificate. An instrumented test on the emulator pairs with it (reaching the host as `10.0.2.2`), runs the scripted
  edits on both, syncs, and compares the records.
- *Convergence check* after every scenario: same uids, same group values, same deletes on every device.

**T8. Server peer:** dropped. With server mode retired there is no server to join the group.

**T9. Leaving server mode:** done (2026-12-09) by removing server mode outright rather than switching it to a peer.
The server project, its tests and deploy files, and the PC's thin-client code are gone, with no switch-over screen.
A PC still set to server mode starts in Local mode and says so once (4.1).

### 7.3 Order of landing

1. T0.
2. T1 and T4 together.
3. T2 and T5.
4. T3 and T6.
5. T7.

The phone can ship pairing with only phase 1 tables in `schema.json`. Each later page adds its tables to
`schema.json`, with vectors, in the same branch as the page.

---

## 8. Open questions

1. **Reading the QR on the phone.** Android has no QR reader an app can call. The options:
   - Google's code scanner (`play-services-code-scanner`): small, needs no camera permission, but it's Google Play
     services, not AndroidX, so it needs your OK, and it won't work on phones without Play services.
   - A QR decoder of our own with CameraX: no outside library, but much more work.
   - Showing the code as text too, to paste.

   The PC also has to draw the QR. A small encoder of our own is reasonable, with golden matrices in the vectors, or
   it could use QRCoder (MIT, one NuGet package). The recommendation is Google's scanner on the phone with the text as
   a fallback, and our own encoder on the PC. Is that all right?
2. **Can thin-client server mode be retired** once peer sync works, rather than kept beside it? Answered: yes, and
   with no server peer either (decision 2, section 4).

## Decisions (2026-12-08)

1. **Pairing on the phone:** Google's code scanner (Play services, no camera permission), plus a short typed code for phones without Google services. The PC draws the QR with a small encoder written in Waypoint.
   *Noted 2026-12-24:* the scanner's library also puts ML Kit's usage logging inside the app, which reports diagnostics and usage to Google ([ML Kit's data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)). That wasn't known when this was decided.
   *Changed 2026-12-25:* Google's scanner is gone. The app reads the QR itself, with CameraX for the camera and ZXing for the code, so scanning asks for the camera and needs no Google services. Nothing from Play services or ML Kit is left in the app. The typed code stays, for a phone with no camera or a refusal.
2. **Server mode:** thin-client server mode will be retired once peer sync is proven, and the server becomes another sync partner (T9).
   *Changed 2026-12-09:* server mode is retired completely, with no server peer. The end goal is no server. T9 is done
   by removing it (section 4).
