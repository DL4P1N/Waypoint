# The phone's backup file

Settings, Backup on the phone writes one file. "Back up now" saves it where you pick, with Android's own file
picker or the iPhone's document picker (Files). The daily copies are the same file, kept in the app's own storage. The
app never sends a backup anywhere by itself.

Android and the iPhone write and read the same file, so a backup made on one phone restores on the other. Both use the
shared `WaypointDatabase`; the format's rules and words are shared code (`shared/.../backup/BackupFormat.kt`), Android
reads and writes the file with its own SQLite (`DatabaseCopy`), and the iPhone with SQLite bundled with the app
(`BackupSql`, `PhoneBackups`). Both bring an older file up to date before restoring it: Android with all of its
migrations, and the iPhone with the shared ones (`SharedMigrations`), run on its copy of the picked file. The iPhone
has had the database since version 16, so it says a file from before that is older than it can restore.

## Why a copy of the database, not JSON

The file is a plain SQLite database: a copy of the app's own, with one extra table that says what it is.

- **The PC does the same.** Its backups (`WaypointDatabase.Backups.cs`) are SQLite copies too, and it already reads
  SQLite with Microsoft.Data.Sqlite. Any SQLite tool can open the file.
- **Nothing is lost.** Every column of every table goes along, including each row's `uid`, `changed_at` and the
  `tombstones`, so a later import on the PC or a sync can match rows by uid. A JSON format would have to be kept in
  step with every new table by hand, and would quietly drop whatever it forgot.
- **Old backups keep working.** The file carries the schema version. Restoring an older one runs the app's own
  Room migrations on it first, exactly as the app's own database is upgraded.
- **No new library.** Writing and reading JSON would need a parser the app doesn't have.

## What's in the file

| Part | What it is |
|---|---|
| `PRAGMA user_version` | Room's schema version (`WaypointDatabase.VERSION`) when the copy was made |
| Every table of the app's database | Copied row by row in one transaction, so it's one consistent moment. Same `CREATE TABLE` text, same ids |
| `room_master_table` | Room's record of the schema, so the app can check the file before it uses it |
| Indexes | The same as the app's, including the unique index on each `uid` |
| `backup_info` | `key TEXT PRIMARY KEY, value TEXT`, described below |

Triggers are not copied. The app puts its own sync triggers in place each time it opens a database.

### backup_info

| key | Example | Meaning |
|---|---|---|
| `format` | `waypoint-backup` | Says the file is a Waypoint backup |
| `format_version` | `1` | This document's version. Raise it only if a reader would misread the file without knowing |
| `made_by` | `android` | Which app made it: `android` or `ios` |
| `app_version` | `1.0` | The app's version name |
| `schema_version` | `2` | The same as `user_version` |
| `made_at` | `2026-12-08T14:05:09.120Z` | When it was made, in UTC (ISO 8601) |

### The tables of the user's data

Every table listed in `Sync.TABLES` follows the sync rules in `CONTRIBUTING-android.md`:

- `uid TEXT NOT NULL`, unique, a random UUID that never changes. This is how the PC or a sync should match rows.
- `changed_at TEXT NOT NULL`, the UTC moment the row last changed.
- Links between rows (`item_id`, `parent_item_id`, `undoes_id`) use the local `id`. To turn one into a uid, join on
  the linked table in the same file.
- Dates are `yyyy-MM-dd`, times `HH:mm`, and local moments `yyyy-MM-ddTHH:mm:ss`, the PC's own text forms.
- `tombstones(table_name, uid, deleted_at)` lists rows that were deleted, so an import can pass the deletes on.

New tables added to the app later go into the file by themselves, since every table is copied.

### What's never in the file

- The sync pairing: the identity file and its key (Android's Keystore, the iPhone's Keychain) live outside the
  database.
- The PC's bank profiles (sync's private rows) and Android's calendar links, also kept outside it.
- The preferences that never leave a device (`sync/schema.json` `never_keys`: `teller_setup`, `pay_proposal`,
  `bank_profiles_copied`). A copy leaves those rows out, and a restore drops any a file has, with every other
  preference that isn't in `only_keys` and what sync's own tables in the file say about it.

## Names

The PC's names: `waypoint-yyyy-MM-dd-HHmmss.db` in the phone's local time, and
`waypoint-yyyy-MM-dd-HHmmss-before-restore.db` for the copy taken just before a restore. Two copies in the same
second get the next free second. A file is written as `<name>.partial` first and renamed when it's done, so a copy
cut short never looks finished.

## Daily copies

While "Keep a daily copy on this phone" is on (it is by default), the app makes one copy a day, the first time it
runs or a reminder fires that day. They're kept in the app's files folder, under `backups/`, with the PC's rules:

- Daily copies older than 14 days go, but the newest 14 always stay.
- Copies from before a restore are counted apart: all of them stay for 14 days, however many backups you look through,
  and the newest 3 after that. They never push out a daily one.

Uninstalling the app removes them, so "Back up now" is the way to keep one somewhere else.

## Restoring

1. The chosen file is copied into the app's own storage and checked before anything changes: SQLite must open it,
   `PRAGMA integrity_check` must say `ok`, and it must be a phone backup (`backup_info.format`, or Room's
   `room_master_table` with `items` and `item_history`). A file from a newer app (`user_version` or `format_version`
   higher than this app knows) is turned down, and so is a PC database (it has a `captures` table).
2. The app asks: "Replace everything in Waypoint with the backup from {day and time}?"
3. How things are right now is saved as a before-restore copy, which shows under "Copies on this phone".
4. An older file is brought up to date with the app's migrations.
5. In one transaction, every table of the app is emptied and filled from the file, each row keeping its id, uid and
   changed_at: `tombstones` first, then the tables in `Sync.TABLES`, then the ones kept on the phone only (such as
   `Sync.LOCAL_ONLY`'s reminder cards and "after this"), as the PC puts its whole file back. Only Room's
   `room_master_table` stays as it is. The rows that went leave tombstones, as any delete does, so a later sync knows
   they're gone. If anything fails, nothing changes.
6. Sync's restore rule (docs/design/sync-design.md 2.9): the phone keeps its own sync id and pairing, takes a new epoch, and
   every restored row is stamped fresh so it wins on every device; what was here but isn't in the backup is deleted
   everywhere. The PC's place in the phone's changes starts over. No new pairing is needed.
   On a phone that isn't paired (never paired, or after Stop syncing) nothing is stamped: a backup from a phone that synced keeps its own stamps, so when
   this phone pairs later, anything changed or deleted since the backup stays that way.
7. The alarms (Android) or notifications (iPhone) are set again for the restored reminders.

Settings, such as the accent theme and the text size, are kept in Android's preferences and aren't in the file yet.

## Reading it on the PC later

The PC's own restore checks for its `captures` table, so it turns a phone file down today rather than misreading
it. An importer on the PC should:

1. Check `backup_info.format` is `waypoint-backup` and `format_version` is one it knows.
2. Read the rows of each table, matching them to its own by `uid`, and use `changed_at` to see which side is newer.
3. Apply `tombstones` as deletes.
