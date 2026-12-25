using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;

namespace Waypoint.Core.Data;

/// <summary>
/// The key of a row from a bank file ends in its amount. Before December 24, 2026 the minus in it was the PC's own, which in Swedish,
/// Finnish, Arabic and some others isn't "-", so the same file imported again would count all its rows twice.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>
    /// Writes those keys the way they're made now. It runs on every open, so a backup from before is put right too. A row
    /// already there under both keys was counted twice before this, and is left for the person to delete.
    /// </summary>
    private void NormalizeOldBankKeys()
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var old = new List<(string From, string To)>();
        using (var find = connection.CreateCommand())
        {
            // The minus sign, and the marks that turn text around, which some regions put before theirs.
            find.CommandText = """
                SELECT import_key FROM (
                    SELECT import_key FROM items WHERE import_key IS NOT NULL
                    UNION SELECT import_key FROM checking_activity
                    UNION SELECT import_key FROM card_payments)
                WHERE instr(import_key, char(8722)) OR instr(import_key, char(8206)) OR instr(import_key, char(8207)) OR instr(import_key, char(1564))
                """;
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                var key = reader.GetString(0);
                if (OldMinus().Replace(key, "|-") is var plain && plain != key)
                {
                    old.Add((key, plain));
                }
            }
        }

        foreach (var (from, to) in old)
        {
            Rename(connection, "UPDATE OR IGNORE checking_activity SET import_key = $to WHERE import_key = $from", from, to);
            Rename(connection, "UPDATE OR IGNORE card_payments SET import_key = $to WHERE import_key = $from", from, to);
            if (Rename(connection, "UPDATE items SET import_key = $to WHERE import_key = $from AND NOT EXISTS (SELECT 1 FROM items WHERE import_key = $to)", from, to) > 0)
            {
                Rename(connection, "UPDATE OR IGNORE import_matches SET import_key = $to WHERE import_key = $from", from, to);
            }
        }

        transaction.Commit();

        static int Rename(SqliteConnection connection, string sql, string from, string to)
        {
            using var command = connection.CreateCommand();
            command.CommandText = sql;
            command.Parameters.AddWithValue("$from", from);
            command.Parameters.AddWithValue("$to", to);
            return command.ExecuteNonQuery();
        }
    }

    /// <summary>
    /// The minus before the amount at the end of a key, with the number that tells like rows apart after it, or the part
    /// a deleted row's key was moved aside with. One in the bank's own words isn't touched.
    /// </summary>
    [GeneratedRegex(@"\|[\u200E\u200F\u061C]*[-\u2212](?=[0-9]+(?:\|[0-9]+)?(?:\u0001|$))", RegexOptions.CultureInvariant)]
    private static partial Regex OldMinus();
}
