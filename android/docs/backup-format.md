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

`waypoint-yyyy-MM-dd-HHmmss-damaged.db`, with a `-wal` file beside it, isn't a backup. It's the app's own database
kept as it was, file for file, when a restore found it damaged (see Restoring) or, on Android, when SQLite reported
damage at any other time (see When Android finds the data damaged). It's never listed under "Copies on this phone"
and can't be restored there.

## Daily copies

While "Keep a daily copy on this phone" is on (it is by default), the app makes one copy a day, the first time it
runs or a reminder fires that day. They're kept in the app's files folder, under `backups/`, with the PC's rules:

- Daily copies older than 14 days go, but the newest 14 always stay.
- Copies from before a restore are counted apart: all of them stay for 14 days, however many backups you look through,
  and the newest 3 after that. They never push out a daily one.
- A damaged database that was kept goes once it's 14 days old.
- On Android, after damage made the app begin again empty, the copies from before it stay until a restore goes in,
  however old they get. Each day's copy of the empty database would otherwise push one of them out.

Uninstalling the app removes them, so "Back up now" is the way to keep one somewhere else.

## Restoring

1. The chosen file is copied into the app's own storage and checked before anything changes: SQLite must open it,
   `PRAGMA integrity_check` must say `ok`, and it must be a phone backup (`backup_info.format`, or Room's
   `room_master_table` with `items` and `item_history`). A file from a newer app (`user_version` or `format_version`
   higher than this app knows) is turned down, and so is a PC database (it has a `captures` table).
   A file that couldn't be copied in was never looked at, so it isn't called "not a Waypoint backup": a phone that's
   too full says so, and any other failed copy says the file couldn't be copied in.
2. The app asks: "Replace everything in Waypoint with the backup from {day and time}?" On a paired phone it adds
   "Changes made since the backup are undone on your other devices too. Anything added since then comes back from
   them at the next sync.", the PC's words for the same thing.
3. How things are right now is saved as a before-restore copy, which shows under "Copies on this phone".
4. An older file is brought up to date with the app's migrations.
5. In one transaction, every table of the app is emptied and filled from the file, each row keeping its id, uid and
   changed_at: `tombstones` first, then the tables in `Sync.TABLES`, then the ones kept on the phone only (such as
   `Sync.LOCAL_ONLY`'s reminder cards and "after this"), as the PC puts its whole file back. Only Room's
   `room_master_table` stays as it is. The rows that went leave tombstones, as any delete does; sync doesn't go by
   those (step 6). If anything fails, nothing changes.
6. Sync's restore rule (docs/design/sync-design.md 2.9): the phone keeps its own sync id and pairing, takes a new epoch, and
   every restored row is stamped fresh so it wins on every device. Nothing is deleted from the other devices: what
   was here but isn't in the backup is forgotten by the phone's change log, so the PC sends it back at the next sync.
   What was deleted here before the restore stays deleted, unless the backup holds it. The PC's place in the phone's
   changes starts over. No new pairing is needed.
   On a phone that isn't paired (never paired, or after Stop syncing) nothing is stamped: a backup from a phone that synced keeps its own stamps, so when
   this phone pairs later, anything changed or deleted since the backup stays that way.
7. The alarms (Android) or notifications (iPhone) are set again for the restored reminders.

### When the phone's own data is damaged

Step 3 reads every row, so it fails on a damaged database, and step 5 can't write into one. A restore is the way out
of that, so it goes on, another way:

1. Only when the before-restore copy fails because SQLite says the data is damaged (`SQLITE_CORRUPT` or
   `SQLITE_NOTADB`), the database file and its `-wal` are copied as they are to `...-damaged.db` under `backups/`.
   That stands in for the before-restore copy. Anything else that stops the copy, such as a full phone, stops the
   restore with nothing changed, and so does a damaged file that can't be kept. Android asks its own read-only
   opening of the file whether it's damaged before Room touches it, because Android deletes a database the moment
   Room meets damage in it.
2. The backup's rows go into a new, empty database in the app's work folder, with the same sync rule as step 6, from
   what sync knew in the damaged data as far as that could be read (docs/design/sync-design.md 2.9).
3. The new database is made one file (`wal_checkpoint(TRUNCATE)`, `journal_mode = DELETE`), checked with
   `integrity_check`, and renamed to wait: `<database>.restored` beside the database on the iPhone, and in
   `noBackupFilesDir` on Android. Up to that rename nothing has changed. The app says the restore finishes the next
   time Waypoint starts, and to close and open it again. It doesn't say "Restored".
4. At the next start, before the database is opened, a waiting file that's whole takes the database's place: the
   old `-wal`, `-shm` and `-journal` are deleted, then one rename, which either happened or didn't. One that isn't
   whole is dropped, and the old data stays. Then sync's cursors start over and the reminders are set again (step 7),
   once, even if the app is closed in between.

Damage that leaves every row readable but stops the write, such as in an index, ends the same way, with the usual
before-restore copy. A restore that goes straight in drops one that was still waiting.

### When Android finds the data damaged

Outside a restore, Android's own rule for a damaged database is to delete it the moment one of its statements meets
the damage, and to go on with a new, empty one. The app's own database is opened so that this never happens without
a copy (`KeepsDamagedData` in `WaypointDatabaseAndroid.kt`, `DamagedData`):

1. SQLite's own check is asked first, through a connection that deletes nothing. A file it finds whole is left alone.
2. The damaged file and its `-wal` are copied to `...-damaged.db` under `backups/`. The same damage is reported by
   every thread that meets it, and again at the next start if the app was closed in between: it is kept once, and an
   earlier kept file is never written over.
3. Only then is the file deleted, and the app begins again empty. The next page shown says so once, on its bar:
   "Waypoint's data on this phone was damaged, so Waypoint has started empty. To get it back, use Restore a backup
   in Settings." On a paired phone it says the next sync with the PC brings back everything that had synced
   (docs/design/sync-design.md 2.9), since a restore there would put the backup's older values on every device.
4. If the damaged file can't be kept, because the phone is full, say, it is left where it is. The only copy is
   never deleted. What reads it keeps failing until a restore replaces it.

Android also deletes a database when opening it fails twice with any SQLite error in the app's own set-up, damaged
or not. The app passes such an error on as another kind, so the file stays.

The iPhone has no such rule: its SQLite is the app's own, nothing deletes a damaged file there, and what reads it
fails until a restore replaces it.

Settings, such as the accent theme and the text size, are kept in Android's preferences and aren't in the file yet.

## Reading it on the PC later

The PC's own restore checks for its `captures` table, so it turns a phone file down today rather than misreading
it. An importer on the PC should:

1. Check `backup_info.format` is `waypoint-backup` and `format_version` is one it knows.
2. Read the rows of each table, matching them to its own by `uid`, and use `changed_at` to see which side is newer.
3. Apply `tombstones` as deletes.
