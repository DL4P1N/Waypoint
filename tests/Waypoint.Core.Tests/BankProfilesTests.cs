using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

public sealed class BankProfilesTests : IDisposable
{
    private static readonly DateOnly Anchor = new(2026, 10, 1);

    // Names other than the built-in ones, the way an install with its own bank-profiles.json has them.
    private static readonly BankProfiles Own = BankProfiles.Parse("""
        {
          "checking": { "name": "Woodgrove Bank checking" },
          "card": { "name": "Litware", "paymentDescriptors": ["LITWARE"], "creditDescriptors": ["LITWARE BONUS"] },
          "rewardsCard": { "name": "Proseware Visa", "shortName": "Proseware", "paymentDescriptors": ["PROSEWARE"], "typeColumn": "Kind" },
          "brokerage": { "name": "Adatum", "checkingDescriptors": ["ADATUM INV"] },
          "paymentApp": { "name": "Wingtip", "checkingDescriptors": ["WINGTIP"] }
        }
        """);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    [Fact]
    public void A_list_set_to_null_is_empty_and_one_holding_null_is_refused()
    {
        var profiles = BankProfiles.Parse("""
            {
              "checking": { "csvHeaders": null, "savingsDescriptors": null },
              "card": { "paymentDescriptors": null, "creditDescriptors": null, "exportPaymentDescriptors": null, "csvDateHeaders": null },
              "brokerage": { "checkingDescriptors": null },
              "paymentApp": { "checkingDescriptors": null }
            }
            """);
        Assert.Empty(profiles.Checking.CsvHeaders);
        Assert.Empty(profiles.Card.PaymentDescriptors);
        Assert.Empty(profiles.Brokerage.CheckingDescriptors);

        // Used, they find nothing rather than end the import. No column names means no file is checking's.
        using (BankProfiles.Use(profiles))
        {
            Assert.False(CheckingImport.IsChecking("Date,Details,Amount,Balance\n03/02/2026,FEE,-4.00,96.00\n"));
            Assert.Single(CsvImport.Read("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n").Purchases);
            Assert.Single(CheckingImport.Read("Date,Details,Amount,Balance\n03/02/2026,CONTOSO CARD AUTOPAY,-4.00,96.00\n").Rows);
        }

        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "card": { "paymentDescriptors": ["CONTOSO", null] } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "paymentApp": { "csvDoneStatuses": null } }"""));
    }

    [Fact]
    public void Imports_land_on_the_accounts_the_profile_names()
    {
        using var _ = BankProfiles.Use(Own);
        var database = new WaypointDatabase(_path);
        database.SaveBudgetAccount(new BudgetAccount("Woodgrove Bank checking", AccountKind.Checking, 80000, Anchor));
        database.SaveBudgetAccount(new BudgetAccount("Litware", AccountKind.Card, 30000, Anchor, 250000, 9, 3));
        database.SaveBudgetAccount(new BudgetAccount("Proseware Visa", AccountKind.Card, 5000, Anchor, 100000, 20, 15));

        const string checking = """
            "Date","Details","Amount","Balance"
            "10/08/2026","LITWARE PAYMENT 261008","-150.00","800.00"
            "10/08/2026","PROSEWARE PAYMENT 261008","-25.00","950.00"
            "10/06/2026","CONTOSO CARD PAYMENT 261006","-10.00","975.00"
            "10/05/2026","WINGTIP PAYMENT 261005","-4.00","985.00"
            """;
        var rows = CheckingImport.Parse(checking);
        Assert.Equal(["Litware", "Proseware Visa", null, null], rows.Select(row => row.Card));
        Assert.Equal([CheckingKind.CardPayment, CheckingKind.CardPayment, CheckingKind.Other, CheckingKind.Spending], rows.Select(row => row.Kind));
        database.ImportStatement(checking);

        database.ImportStatement("""
            Posted On,Purchase Date,Category,Description,Amount
            10/03/2026,10/03/2026,Restaurants,CAFE,20.00
            10/04/2026,10/04/2026,Rewards,LITWARE BONUS,-5.00
            """);
        database.ImportStatement("""
            Transaction Date,Description,Amount,Kind
            10/04/2026,BOOKSTORE,-30.00,DEBIT
            """);

        // Nothing new is made: each purchase and payment goes to the account already there under that name.
        var accounts = database.GetCurrentAccounts(new DateOnly(2026, 10, 31));
        Assert.Equal(["Litware", "Proseware Visa", "Woodgrove Bank checking"], accounts.Select(account => account.Name).Order());
        Assert.Equal(30000 - 15000 + 2000 - 500, accounts.Single(account => account.Name == "Litware").BalanceCents);
        Assert.Equal(5000 - 2500 + 3000, accounts.Single(account => account.Name == "Proseware Visa").BalanceCents);

        var spending = database.GetSpending(Anchor, new DateOnly(2026, 10, 31));
        Assert.Equal("Litware", spending.Single(row => row.Title == "CAFE").Source);
        Assert.Equal("Proseware", spending.Single(row => row.Title == "BOOKSTORE").Source);
        Assert.Equal("Checking", spending.Single(row => row.Title == "Wingtip").Source);
    }

    [Fact]
    public void Transfers_and_short_names_follow_the_profile()
    {
        using var _ = BankProfiles.Use(Own);

        Assert.True(SavingsPlan.IsTransfer("Adatum on the 3rd"));
        Assert.False(SavingsPlan.IsTransfer("Fabrikam on the 3rd"));
        Assert.Equal("Proseware", SpendingRow.SourceOf(SpendingRow.ImportedPrefix + "Proseware Visa"));
        Assert.Equal("Checking", SpendingRow.SourceOf(SpendingRow.ImportedPrefix + "Woodgrove Bank checking"));
        Assert.Equal("Litware", SpendingRow.SourceOf(SpendingRow.ImportedPrefix + "Litware"));
    }

    [Fact]
    public void Statement_wording_follows_the_profile()
    {
        using var _ = BankProfiles.Use(BankProfiles.Parse("""
            {
              "checking": {
                "purchasePrefix": "^DEBIT BUY(?: ON \\d{1,2}-\\d{1,2})?\\s*",
                "referenceSuffix": "\\s+TRACE#\\d+.*$"
              },
              "card": { "exportPaymentDescriptors": ["EASY SETTLE"], "csvDateHeaders": ["Swiped On"] }
            }
            """));

        var rows = CheckingImport.Parse("""
            Date,Details,Amount,Balance
            11/02/2026,DEBIT BUY ON 11-1 CORNER MART OAKHAVEN TRACE#123,-8.00,491.00
            11/02/2026,CARD PURCHASE 11/01 CORNER MART REF 123456789,-9.00,499.00
            """);
        Assert.Equal([CheckingKind.Spending, CheckingKind.Other], rows.Select(row => row.Kind));
        Assert.Equal("CORNER MART OAKHAVEN", CheckingImport.PurchaseTitle(rows[0].Description));

        const string export = """
            Swiped On,Description,Amount,Category
            10/01/2026,EASY SETTLE THANKS,-800.00,Payments
            10/03/2026,CAFE,20.00,Restaurants
            """;
        Assert.True(CsvImport.IsCardExport(export));
        Assert.Equal(80000, CsvImport.ParsePayments(export).Single().AmountCents);
        Assert.Equal((new DateOnly(2026, 10, 3), 2000L), CsvImport.Parse(export).Select(row => (row.Date, row.AmountCents)).Single());
    }

    [Fact]
    public void The_rewards_card_export_is_known_by_the_profiles_type_column()
    {
        const string export = "Date,Description,Amount,Type\n2026-10-04,BOOKSTORE,-30.00,DEBIT\n";
        Assert.True(CsvImport.IsTypeColumnExport(export));
        Assert.Equal(3000, CsvImport.Parse(export).Single().AmountCents);

        // Without that column the file is the other card's, whose minus amounts are money back. One on its own doesn't
        // show that, so it's asked about, where it was once kept as a refund.
        using var _ = BankProfiles.Use(Own);
        Assert.False(CsvImport.IsTypeColumnExport(export));
        Assert.Throws<MinusUnclear>(() => CsvImport.Parse(export));
        Assert.Equal(-3000, CsvImport.Read(export, minus: MinusIs.Refunds).Purchases.Single().AmountCents);
        Assert.True(CsvImport.IsTypeColumnExport("\"Date\",\"Description\",\"Amount\",\"KIND\"\n"));
    }

    [Fact]
    public void Statement_wording_that_isnt_a_regular_expression_stops_the_start()
    {
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "checking": { "purchasePrefix": "(unclosed" } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "checking": { "referenceSuffix": "[unclosed" } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "rewardsCard": { "typeColumn": " " } }"""));
    }

    [Fact]
    public void A_profile_keeps_built_in_values_for_what_it_leaves_out()
    {
        var profiles = BankProfiles.Parse("""
            {
              // Only the card's name is changed here.
              "card": { "name": "Litware", },
            }
            """);

        Assert.Equal("Litware", profiles.Card.Name);
        Assert.Equal(["CONTOSO CARD"], profiles.Card.PaymentDescriptors);
        Assert.Equal("ID", profiles.PaymentApp.CsvColumns.Id);
        Assert.Equal(["Complete"], profiles.PaymentApp.CsvDoneStatuses);
        Assert.Equal("Northwind Bank checking", profiles.Checking.Name);
        Assert.Equal("Lucerne Card", profiles.RewardsCard.Name);
    }

    [Fact]
    public void A_profile_that_cant_be_used_is_turned_down()
    {
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "card": null }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("{ not json"));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "card": { "name": "" } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "card": { "name": "Same" }, "rewardsCard": { "name": "same" } }"""));
    }

    [Theory]
    [InlineData("{\n  \"checking\": { \"name\": \"Northwind\" }\n  \"card\": { \"name\": \"Contoso\" }\n}", "line 3")]
    [InlineData("{ \"checking\": { \"purchasePrefix\": \"(\" } }", "PurchasePrefix")]
    [InlineData("{ \"card\": { \"name\": \"Same\" }, \"rewardsCard\": { \"name\": \"same\" } }", "must each be different")]
    public void A_slip_in_the_file_starts_without_it_says_where_and_leaves_it_as_it_was(string broken, string says)
    {
        var folder = Directory.CreateTempSubdirectory("waypoint-profiles-").FullName;
        try
        {
            var path = Path.Combine(folder, BankProfiles.FileName);
            File.WriteAllText(path, broken);

            var profiles = BankProfiles.Read(folder);

            Assert.NotNull(profiles.Problem);
            Assert.Contains(says, profiles.Problem);
            Assert.Contains(path, profiles.Problem);
            Assert.DoesNotContain("\u2014", profiles.Problem);
            Assert.Equal(broken, File.ReadAllText(path));
        }
        finally
        {
            TempFolders.Delete(folder);
        }
    }

    [Fact]
    public void The_file_cant_say_it_has_a_problem() =>
        Assert.Null(BankProfiles.Parse("""{ "problem": "made up" }""").Problem);

    [Fact]
    public void Without_a_file_the_built_in_profiles_are_used()
    {
        var folder = Directory.CreateTempSubdirectory("waypoint-profiles-").FullName;
        try
        {
            var profiles = BankProfiles.Load(folder);
            Assert.Equal("Northwind Bank checking", profiles.Checking.Name);
            Assert.Equal("Tailspin Pay", profiles.PaymentApp.Name);
            // The phones show the same with no profiles sent (BankProfiles.NONE in BankProfilesTest.kt).
            Assert.Equal("Checking", profiles.ShortNameOf("Northwind Bank checking"));
        }
        finally
        {
            TempFolders.Delete(folder);
        }
    }

    [Fact]
    public void Merchant_names_from_the_profile_come_before_the_built_in_ones()
    {
        using var _ = BankProfiles.Use(BankProfiles.Parse("""
            { "merchantNames": [ ["QUICKRIDE", "Quickride"], ["KROGER", "Corner Mart"], ["MEGAMART", "Megamart"] ] }
            """));

        Assert.Equal("Quickride", MerchantName.Clean("QUICKRIDE *TRIP 8005550100"));
        Assert.Equal("Megamart", MerchantName.Clean("MEGAMART #12 OAKHAVEN ZZ"));
        Assert.Equal("Corner Mart", MerchantName.Clean("KROGER #123"));
        Assert.Equal("Blue Plate", MerchantName.Clean("TST*BLUE PLATE Oakhaven ZZ"));
    }

    [Fact]
    public void Merchant_names_without_a_pair_stop_the_start()
    {
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "merchantNames": [ ["QUICKRIDE"] ] }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "merchantNames": [ ["QUICKRIDE", " "] ] }"""));
        Assert.Equal("Kroger", MerchantName.Clean("KROGER #123"));
    }

    [Fact]
    public void The_example_file_reads_and_uses_only_example_domains()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Waypoint.slnx")))
        {
            folder = folder.Parent;
        }

        Assert.NotNull(folder);
        var text = File.ReadAllText(Path.Combine(folder.FullName, "bank-profiles.example.json"));
        var profiles = BankProfiles.Parse(text);
        var domains = System.Text.RegularExpressions.Regex.Matches(text, @"\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|net|org)\b", System.Text.RegularExpressions.RegexOptions.IgnoreCase)
            .Select(match => match.Value).ToList();
        Assert.All(domains, domain => Assert.EndsWith(".example.com", domain));

        // The example shows the built-in values, so copying it changes nothing.
        var builtIn = new PaymentAppProfile();
        Assert.Equal(builtIn.CheckingDescriptors, profiles.PaymentApp.CheckingDescriptors);
        Assert.Equal(
            (builtIn.CsvColumns.Id, builtIn.CsvColumns.Date, builtIn.CsvColumns.From, builtIn.CsvColumns.Amount),
            (profiles.PaymentApp.CsvColumns.Id, profiles.PaymentApp.CsvColumns.Date, profiles.PaymentApp.CsvColumns.From, profiles.PaymentApp.CsvColumns.Amount));
        Assert.Equal(new RewardsCardProfile().TypeColumn, profiles.RewardsCard.TypeColumn);
        Assert.All(profiles.MerchantNames, pair => Assert.Equal(2, pair.Count));
    }

    [Fact]
    public void A_file_with_the_old_email_settings_still_reads()
    {
        // Made the way an older copy's file was, when alert emails were read. Those settings are passed over.
        var profiles = BankProfiles.Parse("""
            {
              "checking": {
                "name": "Woodgrove Bank checking",
                "senderDomains": ["woodgrove.example.com"],
                "balanceWording": "available balance",
                "availableBalancePattern": "balance: (?<amount>.+)"
              },
              "card": { "name": "Litware", "senderDomains": ["litware.example.com"], "alertSubject": "Purchase alert" },
              "rewardsCard": { "name": "Proseware Visa", "senderDomains": ["proseware.example.com"] },
              "brokerage": { "name": "Adatum", "senderDomains": ["adatum.example.com"] },
              "paymentApp": {
                "name": "Wingtip",
                "senderDomains": ["wingtip.example.com"],
                "checkingDescriptors": ["WINGTIP"],
                "receivedPattern": "^(?<payer>.+?) sent you \\$(?<amount>[\\d,]+\\.\\d{2})$",
                "outgoingPattern": "^you sent\\b",
                "noteAfter": "sent you",
                "noteLabels": ["Note"],
                "notNoteWords": ["view payment"]
              }
            }
            """);

        Assert.Equal("Woodgrove Bank checking", profiles.Checking.Name);
        Assert.Equal("Litware", profiles.Card.Name);
        Assert.Equal("Proseware Visa", profiles.RewardsCard.Name);
        Assert.Equal("Adatum", profiles.Brokerage.Name);
        Assert.Equal("Wingtip", profiles.PaymentApp.Name);
        Assert.Equal(["WINGTIP"], profiles.PaymentApp.CheckingDescriptors);
        Assert.Equal("Amount", profiles.PaymentApp.CsvColumns.Amount);
    }

    [Fact]
    public void The_payment_apps_export_columns_follow_the_profile_and_need_the_main_ones()
    {
        var profiles = BankProfiles.Parse("""
            { "paymentApp": { "csvColumns": { "id": "Ref", "date": "When", "from": "Sender", "amount": "Total", "note": "", "status": "" }, "csvDoneStatuses": [] } }
            """);

        Assert.Equal(("Ref", "When", "Sender", "Total"), (profiles.PaymentApp.CsvColumns.Id, profiles.PaymentApp.CsvColumns.Date, profiles.PaymentApp.CsvColumns.From, profiles.PaymentApp.CsvColumns.Amount));
        Assert.Empty(profiles.PaymentApp.CsvDoneStatuses);
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "paymentApp": { "csvColumns": { "id": " " } } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "paymentApp": { "csvColumns": { "date": "" } } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "paymentApp": { "csvColumns": { "from": "" } } }"""));
        Assert.Throws<InvalidDataException>(() => BankProfiles.Parse("""{ "paymentApp": { "csvColumns": { "amount": "" } } }"""));
    }

    [Fact]
    public void An_older_repayments_table_is_carried_over()
    {
        using (var connection = new SqliteConnection($"Data Source={_path}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = """
                CREATE TABLE app_repayments (message_id TEXT PRIMARY KEY, payer TEXT NOT NULL, cents INTEGER NOT NULL, note TEXT,
                    received_on TEXT NOT NULL, status TEXT NOT NULL, item_id INTEGER);
                INSERT INTO app_repayments VALUES ('m1', 'Sam Lee', 1200, 'tacos', '2026-10-02', 'pending', NULL);
                """;
            command.ExecuteNonQuery();
        }

        SqliteConnection.ClearAllPools();
        var database = new WaypointDatabase(_path);

        var waiting = Assert.Single(database.GetWaitingRepayments());
        Assert.Equal(("m1", "Sam Lee", 1200L), (waiting.MessageId, waiting.Payer, waiting.Cents));
    }
}
