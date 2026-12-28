using Waypoint.Core.Data;

namespace Waypoint.Core.Budget;

/// <summary>
/// Reads the payment app's own export, as the payment app profile's columns describe it. Only money that came in is
/// kept, each with who sent it and their note, to ask what it was. Money sent or moved out isn't. The phone's
/// PaymentAppExports reads the same, checked by shared/budget/import-vectors.json.
/// </summary>
public static class PaymentAppImport
{
    /// <summary>The app's exports can start with a line or two about the account before the column names.</summary>
    private const int HeaderSearchRecords = 5;

    public static bool IsExport(string csv) => FindHeader(CsvImport.AllRecords(csv).Take(HeaderSearchRecords).ToList()) is not null;

    /// <summary>
    /// The money that came in, and how many rows couldn't be read (no date or amount). Rows without an ID, such as a
    /// balance line, and rows whose status isn't done yet are passed over without counting as unreadable.
    /// </summary>
    /// <param name="dates">What's known about which comes first in the app's dates, and where what the file showed is put.</param>
    public static (IReadOnlyList<PaymentAppRepayment> Money, int Unreadable) Read(string csv, DateOnly? today = null, DateOrderKnown? dates = null)
    {
        var readOn = today ?? DateOnly.FromDateTime(DateTime.Now);
        var app = BankProfiles.Current.PaymentApp;
        var records = CsvImport.AllRecords(csv).ToList();
        if (FindHeader(records.Take(HeaderSearchRecords).ToList()) is not { } header)
        {
            return ([], 0);
        }

        var (at, columns) = header;
        var order = StatementShape.OrderOf(
            records.Skip(at + 1).Select(record => Cell(record.Cells, columns.Id).Length > 0 ? Cell(record.Cells, columns.Date) : ""),
            ',',
            readOn,
            string.Join('\n', records.Take(at + 1).SelectMany(record => record.Cells)),
            dates ?? new());
        var money = new List<PaymentAppRepayment>();
        var unreadable = 0;
        foreach (var record in records.Skip(at + 1))
        {
            var id = Cell(record.Cells, columns.Id);
            if (id.Length == 0)
            {
                continue;
            }

            var status = Cell(record.Cells, columns.Status);
            if (status.Length > 0 && app.CsvDoneStatuses.Count > 0 && !app.CsvDoneStatuses.Any(done => done.Trim().Equals(status, StringComparison.OrdinalIgnoreCase)))
            {
                continue;
            }

            if (!CsvImport.TryReadDate(Cell(record.Cells, columns.Date), readOn, out var day, order)
                || !CsvImport.TryReadAmount(Cell(record.Cells, columns.Amount).Replace(" ", "", StringComparison.Ordinal), out var value))
            {
                unreadable++;
                continue;
            }

            // Read by CsvImport.TryReadAmount, so it's within a trillion dollars.
            var cents = Cents.Of(value, MidpointRounding.ToEven)!.Value;
            if (cents <= 0)
            {
                continue;
            }

            var from = Cell(record.Cells, columns.From);
            var note = Cell(record.Cells, columns.Note);
            money.Add(new PaymentAppRepayment(WaypointDatabase.AppExportMoneyPrefix + id, from.Length > 0 ? from : app.Name, cents, note.Length > 0 ? note : null, day));
        }

        return (money, unreadable);
    }

    private sealed record Columns(int Id, int Date, int From, int Note, int Amount, int Status);

    /// <summary>The record with the column names, and where each column is. Note and status can be missing.</summary>
    private static (int At, Columns Columns)? FindHeader(List<CsvRecord> records)
    {
        var names = BankProfiles.Current.PaymentApp.CsvColumns;
        for (var at = 0; at < records.Count; at++)
        {
            var cells = records[at].Cells.Select(cell => cell.Trim().Trim('﻿')).ToList();
            int Find(string? name) => string.IsNullOrWhiteSpace(name) ? -1 : cells.FindIndex(cell => cell.Equals(name.Trim(), StringComparison.OrdinalIgnoreCase));
            var columns = new Columns(Find(names.Id), Find(names.Date), Find(names.From), Find(names.Note), Find(names.Amount), Find(names.Status));
            if (columns.Id >= 0 && columns.Date >= 0 && columns.From >= 0 && columns.Amount >= 0)
            {
                return (at, columns);
            }
        }

        return null;
    }

    private static string Cell(List<string> cells, int column) => column >= 0 && column < cells.Count ? cells[column].Trim() : "";
}
