using System.Text;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Turning a bank file's bytes into text: UTF-8 when the bytes are, and Windows-1252 otherwise, by a table that's the
/// same on every PC and phone. The phones' StatementTextTest has the same cases. Made-up files only.
/// </summary>
public sealed class StatementTextTests
{
    private static byte[] Bytes(params int[] values) => values.Select(value => (byte)value).ToArray();

    [Fact]
    public void Bytes_that_arent_utf8_are_read_as_windows_1252()
    {
        var file = StatementText.Decode([.. "CAF"u8, 0xC9, .. " LUNA "u8, 0x96, .. " "u8, 0x80, .. "5"u8]);
        Assert.Equal("CAF\u00C9 LUNA \u2013 \u20AC5", file.Text);

        // How it read before, for the keys rows were kept under then.
        Assert.Equal("CAF\uFFFD LUNA \uFFFD \uFFFD5", file.Before);
    }

    [Fact]
    public void Every_byte_has_one_reading_whatever_the_pcs_own_code_page()
    {
        var text = StatementText.Decode(Bytes([0xFF, .. Enumerable.Range(0x80, 0x80)])).Text[1..];
        Assert.Equal("\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F"
            + "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178", text[..0x20]);
        Assert.Equal(string.Concat(Enumerable.Range(0xA0, 0x60).Select(value => (char)value)), text[0x20..]);
    }

    [Fact]
    public void Utf8_and_marked_files_read_as_they_did()
    {
        const string Text = "Date,CAF\u00C9 \u2013 \u20AC";
        Assert.Equal(new BankFile(Text), StatementText.Decode(Encoding.UTF8.GetBytes(Text)));
        Assert.Equal(new BankFile(Text), StatementText.Decode([0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(Text)]));
        Assert.Equal(new BankFile(Text), StatementText.Decode([0xFF, 0xFE, .. Encoding.Unicode.GetBytes(Text)]));
        Assert.Equal(new BankFile(Text), StatementText.Decode([0xFE, 0xFF, .. Encoding.BigEndianUnicode.GetBytes(Text)]));
    }

    [Fact]
    public void A_file_with_a_nul_and_no_mark_is_refused()
    {
        using var temp = new TempDatabase();
        var text = StatementText.Decode(Encoding.Unicode.GetBytes("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n")).Text;
        Assert.Equal(StatementText.NotText, Assert.Throws<FormatException>(() => temp.Database.ImportStatement(text)).Message);
    }

    [Fact]
    public void A_row_kept_with_replacement_characters_isnt_added_again()
    {
        using var temp = new TempDatabase();
        byte[] bytes = [.. "Transaction Date,Description,Amount\n03/02/2026,CAF"u8, 0xC9, .. " LUNA,10.00\n03/03/2026,PIE SHOP,3.00\n"u8];
        var today = new DateOnly(2026, 3, 11);

        // As the file was imported before it was read as Windows-1252.
        Assert.Equal(2, temp.Database.ImportStatement(Encoding.UTF8.GetString(bytes), today: today).Added);

        var file = StatementText.Decode(bytes);
        var again = temp.Database.ImportStatement(file.Text, today: today, before: file.Before);
        Assert.Equal((0, 2), (again.Added, again.Skipped));
    }
}
