# Budget

The Budget page on the PC, and the same page on both phones. Every bank and app name here is a made-up example; map them to your own with [bank profiles](settings.md#bank-profiles).

- [Getting started](#getting-started)
- [Budgets](#budgets)
- [Pay and "can I afford this?"](#pay-and-can-i-afford-this)
- [Wait list](#wait-list)
- [Worth a look](#worth-a-look)
- [Importing](#importing)
- [Bank sync with Teller](#bank-sync-with-teller)
- [Payment app money](#payment-app-money)
- [Transfers, the cushion, and savings](#transfers-the-cushion-and-savings)
- [Savings goal](#savings-goal)
- [Net worth, history, and credit score](#net-worth-history-and-credit-score)

## Getting started

On Budget, press **+** and choose **Set a balance** for your checking account, then **Set a budget** for what you want to limit. **Import card or bank CSV...** adds purchases you've already made.

The phrases in quotes on this page are for Ask. Most need [AI](settings.md#ai) on. Without it, **+** has forms for balances, budgets, pay, bills, and the rest.

## Budgets

Each category is weekly or monthly; new ones are monthly. A weekly budget is the monthly amount spread over the weeks. Type "make groceries monthly", "make wants weekly", "rename wants to fun", or "my budget is $400 a month" to see what's safe to spend today.

**+** then **Set a balance** can also **Remove an account**: one typed by mistake, a closed card, or the one bank sync made before **Change** pointed that bank account at another. Only the balance goes. Its purchases and bills stay, a bill that was charged to a removed card counts against checking, and a savings goal's progress stays as it was. **Undo** on the message puts it back. An account a linked bank still counts as can't be removed on the PC or the phones, since the next bank sync would add it again; use **Change** or **Remove** under bank sync on the PC first. The PC sends the phones the names of those accounts for this, and nothing else about the bank. Accounts can't be renamed yet.

## Pay and "can I afford this?"

Say how you're paid ("I get paid on the 1st and 15th, about $850") and Budget shows what's expected, what's due before payday, and how low checking gets. If you're paid hourly, enter your hourly pay under Work hours in Settings and paychecks are estimated from your shifts. Until you do, each paycheck is the amount you gave. The estimate takes 86% of gross pay as take-home, a rough guess at withholding, and counts hours up to 7 days before payday, since that's about when a pay period ends. Both can be changed under Work hours: a pay stub gives your own share (take-home pay divided by gross pay). Type "I got paid" when a paycheck lands and checking goes up by it until the bank's own deposit takes its place. Typed on the day checking's balance was set, it counts when it was typed after the balance; set the balance again and the balance is taken to have it.

Shifts from a calendar count toward estimated pay too, once you say it's your work calendar: under **Calendar links** in Settings, open its **Options** and set **Usually** to **Work shift**. No calendar counts until you do, and shifts in any other calendar never do. It takes hourly pay and a pay schedule, as typed shifts do. Under the next paycheck, Budget says how many of the hours came from which calendar. Each shift counts once:

- Hours typed for a date, or a day off, are used for that date whatever the calendar says.
- Otherwise the calendar's shifts that day take the place of your regular work hours. On a day it has none, your regular hours count, unless the calendar has them on that weekday in the weeks before and after, which means it canceled or moved that one.
- Time that two shifts share, in one calendar or two, counts once.
- A night shift counts on the day it starts. Canceled and hidden shifts, all-day events, and ones with no end time don't count. One you checked off does.

A paycheck that has come in keeps its real amount. A deposit in a checking CSV or bank sync is that paycheck when it lands within 3 days of payday and within 20% of what was expected. One further off in amount, from half of what was expected to double it, is still taken as the paycheck when no closer one came, so a paycheck that lands a day early and $200 short isn't counted and then expected again. This can pick the wrong deposit: a refund of about that size just before payday stands in for the paycheck, and the forecast leaves the paycheck out until the real one arrives and takes its place. That's a few days of looking lower than it is, and never higher. Smaller deposits, money moved between your own accounts and payment app money are never pay. A paycheck you typed gives way to a real deposit from a quarter of its amount to double it.

Ask **"can I spend $65?"** to see what a purchase does to checking, and whether checking stays above the **checking minimum**. That's $150 until you change it in Settings, under **Checking minimum and cushion**, and it can be $0. Worth a look says when checking is under it, or will be.

The answer looks at the whole forecast, the next 35 days, and not only the days before payday:

- When a purchase fits before payday and a bill after it would then take checking under the minimum, the answer is No, with the day and the amount.
- When checking is already heading under the minimum without the purchase, it says so, with the day, and doesn't blame the purchase.
- Payday is the next paycheck that repeats. A one-off deposit, such as a refund, counts as money in on its day and isn't payday. With only one-off income there's no payday to count down to, so Budget has no **Until payday** figures and the answer says it has no paycheck in the next 35 days.
- Money that was due to come in and hasn't shown up isn't counted until it does.

**Due today.** A bill due today is counted as still to come out, even when checking's balance was set today, until a bank shows it paid. So is one that fell due after the day the balance was set, up to 3 days back. One due on an earlier day the balance was set is taken to be in that balance. A card's autopay counts the same way, unless the card's balance was set since. Budget shows these as **due today** (or **due Dec 27**), with checking **After what's due today**, and "can I spend $65?" lists them as counted.

A bill is seen as paid when a row of about its amount (within $1, or 1%) left checking from 3 days before its date to today, in a checking CSV or bank sync, including one bank sync shows as still pending. Each row shows one bill paid, so two bills of the same amount need two rows. An autopay is seen as paid by a payment to that card from its day on, or by payments in the 3 days before that come to at least half of what the card owes, so a small payment of your own doesn't hide it. A bill charged to a card is seen by its purchase on the card. Until then it's added to the autopay that will take it, once. An open repeating to-do with an amount that's due or overdue always counts until you check it off, unless a row shows it paid. A bill paid more than 3 days early, or for a different amount, isn't recognized and is counted for those few days.

A repeating to-do with an amount is a bill each time it repeats: "pay the sitter $60 every Friday" is counted every Friday in the forecast, and one moved to another day goes back to its usual day after that. One that's overdue counts for the day it was due and for each repeat from today on. The ones missed in between don't pile up, as they don't on To do. Only to-dos count: a shopping item or a note with an amount isn't a bill.

**+** then **Set a card limit** also takes a card's closing day and autopay day. With an autopay day, the card's balance and the bills charged to it leave checking that day in the forecast (nothing leaves, and nothing comes in, for a card the bank owes you money on). Bills charged after that statement closes leave with the autopay after it. "Can I afford this?" on that card works out checking through the autopay that will really take the purchase, even when that's more than 35 days off, and judges checking from that day on. Until a card has an autopay day, a bill charged to it counts against checking on the day it's due, and a purchase on it is counted as coming out of checking now, which the answer says. Leave a field empty to keep what's there; 0 clears a day.

A bill stays on the card it's charged to when you change it without naming one: after "phone plan is $45 on the 12th on Contoso Card", "phone plan is $50 on the 12th" keeps it on Contoso Card. Say "from checking" or "debit" to move it off, or pick **Checking** under **Paid from** in the form, which starts on **No change** once you have a bill.

## Wait list

"I want headphones for $80" parks a purchase for 48 hours. It works with AI off too when it's written just like that ("I want", the thing, "for" and a price with a $ at the end), and the reply has **Undo**. A line that may be about something else, such as "I want to save $500", is left alone. With AI on, "make the wait list 24 hours" changes the wait, which can be up to a year. When the wait is over, its card has **Bought it** and **Let it go**.

## Worth a look

The Overview's **Worth a look** says what's going on and what would help: a category over its budget, or "Contoso Card is at 35%. Paying $125.00 brings it down to 30%." for a card over 30% of its limit. Cards with a closing day say when they close, and one with no limit set shows only what's owed.

## Importing

**Import card or bank CSV...**, in the tray or on Budget, adds purchases from an export and opens Purchases, which says how many still need a category. Grocery store purchases go in Groceries. Which bank an export belongs to comes from the [bank profiles](settings.md#bank-profiles). When a card is linked through [bank sync](#bank-sync-with-teller) under another name, a card file could be for either, so the PC asks which card it's for, and files that share purchases with that card go there from then on. The phones and Discord can't ask, so they say so and add nothing. Money is never read from email.

A file needs a line of column names with a date, a description, and either an **Amount** column or one column each for money out and in (**Debit** and **Credit**, **Withdrawals** and **Deposits**, **Money out** and **Money in**, or **Paid out** and **Paid in**). Lines about the account can come first, the cells can be split by commas, semicolons or tabs, and amounts can have a dollar sign, thousands commas, a minus before or after, or parentheses. When amounts have no sign, a column that says which way each row goes gives the direction: **Debit**, **Withdrawal**, **Check**, **Purchase**, **Sale**, **Charge** or **Fee** for money out, and **Credit**, **Deposit** or **Refund** for money in. A checking file is read by its column names, and one without names for them is read as date, description and amount in that order.

A file saved as Windows-1252 text, as some banks' are, is read that way when it isn't UTF-8, the same on every device, so "CAFÉ LUNA" keeps its É. Lines can end the Windows, Unix or old Mac way. Rows that only give a balance, such as "Opening balance", aren't transactions. A row with a name and an amount and no date, such as one still pending, is left out and counted in "couldn't be read". Dots between thousands (1.234 beside 2.500.000) are read as thousands.

A card file doesn't always show which way its amounts go. When more of its amounts are plus than minus, the minus ones are money back, as they are beside a payment to the card or a row that says refund or return. Otherwise Waypoint looks at what it already holds for that card: a file that shares purchases with it is read the same way. If that doesn't settle it either, the PC and the phones ask about one row, "Is this a purchase or a refund?", and read the rest of the file to match. So a file of minus purchases is never stored as refunds, and a file holding one real refund can still be imported. Discord can't ask, so it says so and adds nothing. A **Type** column that says Sale or Return on each row settles it without a question.

A file imported before any of this is recognised by how it was read then, so its rows aren't added again. Rows that were stored wrongly before stay as they are, and importing the file again doesn't change them, even after you delete them. To fix one, delete it and add the purchase yourself.

Dates can put the month or the day first. A file usually shows which: a day past 12, "DD/MM/YYYY" on or above its column names, or a date that would still be to come the other way. When every date in it reads both ways, such as 01/03/2026, Waypoint goes by what earlier files for that account showed. If it doesn't know yet, it reads the month first where your device's region writes dates that way, as in the US. Anywhere else the PC and the phones ask once, "Which comes first in this file's dates, the day or the month?", and remember the answer for that account on every device. A later file that shows its order corrects it. Discord can't ask, so it says so and adds nothing.

A file read wrongly would be worse than one refused, so these add nothing and say why:

- dates that can't be told: some with the day first and some with the month, a year of two digits in front (26-03-01), or, where nothing is asked, dates between semicolons that read both ways or dates in order only the other way round
- a comma for the cents (12,34)
- a card file whose amounts don't show which are purchases, where nobody can be asked. A file with the rewards card's [type column](settings.md#bank-profiles) is read with purchases as minus amounts.
- a file with a running balance column, which is a bank account's, unless it's your checking account's export by its column names (`csvHeaders` in the [bank profiles](settings.md#bank-profiles)). A card's export with a balance column is still read when it shows it's a card's: the card's date column name (`csvDateHeaders`), a Type column that says Sale or Return, or a payment or statement credit row in the card's wording. A savings export with only Date, Description and Amount columns can't be told from a card's, so check which file you pick.
- a Debit or Credit column with both plus and minus amounts, a type column that says which way some unsigned amounts go and not others, a type column that disagrees with itself about what a minus means, or a checking export whose amount column can't be told
- amounts whose dots could mark thousands or cents (1.234 on every row)
- a file that isn't text, such as a spreadsheet or one saved as UTF-16 with no byte order mark

On a purchase's menu, **Change category** moves that one purchase and nothing else. **Change category for every Corner Market** moves all of that merchant's purchases, says how many moved (deleted ones move too but aren't counted), and places later ones too, with **Undo** to put each purchase and the merchant back as they were. It's the same as typing "Corner Market was groceries", which has its **Undo** under the reply in Ask. A taught name only matches where a word starts, so teaching "Art" leaves "Smart Mart" alone.

A card payment in a card's own export lowers checking straight away as well as paying down the card (rewards and statement credits don't). When a checking export later brings the same payment, its row takes the stand-in's place, so the money only leaves checking once. A transfer to savings in a checking export raises the first savings account.

## Bank sync with Teller

Waypoint can read your bank and card accounts through [Teller](https://teller.io), using a free Teller developer account of your own. CSV import keeps working beside it. Set it up under **Settings**, **Bank sync with Teller**:

1. **Make a free Teller account** and use its development environment: it's free, reads real banks, and allows 100 bank logins.
2. **Copy your application ID** (it starts with `app_`) from the Teller dashboard into the box, and **Save**.
3. **Pick the teller.zip you downloaded** after making a certificate in the dashboard. It holds `certificate.pem` and `private_key.pem`.
4. **Link a bank.** Teller Connect opens in your browser, on a page Waypoint serves only on this PC (`http://127.0.0.1` at a random port, under a one-time address). Your bank password goes to Teller and your bank, never to Waypoint.

Each linked bank shows its accounts and what each counts as (**Change** picks another account of the same kind), **Link again** for when the bank wants you to log in again, and **Remove**. It syncs when Waypoint opens, every few hours, and on **Sync now**.

- Card and checking purchases land like imported ones, pending ones straight away, and refunds come off spending. A pending charge that posts, even under a new ID or with a tip added, stays one purchase. If you typed the purchase first, the tip goes on the one you typed, which keeps its category and anything paid back; one whose amount you changed since is left as you have it. One you deleted stays deleted when it posts.
- Other money leaving checking confirms [scheduled transfers](#transfers-the-cushion-and-savings) and moves savings and the cushion.
- A deposit confirms the paycheck it matches, the way a checking export does.
- A card's balance and checking's available balance are set from the bank.
- A card balance you type holds that day's purchases, so one bank sync brings for the same day isn't added on top.
- A purchase that also came by CSV or typing counts once.
- Problems are said in plain words on the same page and under Connections: a bank that wants a new login, a certificate Teller turned down, being offline, or running out of the 100 free logins.

**Privacy.** Your bank data goes only between your PC and Teller, using your own certificate. There's no Waypoint server and no shared key. The certificate, private key, and each bank's access token are kept in `teller.token` in the data folder, encrypted to your Windows user, never in `settings.json` or the database. Teller's terms say never to share your private key, and its developer terms are for your own use, so each person uses their own Teller account.

The phones never talk to a bank. What bank sync saw reaches them through [sync](phones.md#sync-with-the-pc).

## Payment app money

Money that comes in through your payment app (Tailspin Pay in the built-in profiles) is never assumed to be a repayment. It's seen as a transfer from the app into checking (through bank sync or a checking CSV) or in the app's own CSV export, which **Import card or bank CSV...** also reads, with who sent each payment and their note. Each one asks on Budget's Overview, and in Discord's capture channel when it's set up: "$18.50 came in from Alex Rivera for tacos on Dec 1. What was it?"

- **Paid me back for what I bought**: pick one or more recent purchases. The money fills each in the order picked, and each share can be changed. Each share comes off that purchase's spending, never past what it cost. Anything left over is asked about.
- **Money I earned or was given** counts as income.
- **Moved my own money** isn't counted anywhere.

A repayment you recorded on a purchase yourself (its menu's **Record repayment**, or "Sam paid me back $20 for pizza") has **Undo** on the message, and the purchase's menu has **Take back repayment** afterwards.

Answers from the last 30 days stay under **Answered lately** with **Change**, which asks again and takes back the old answer. Questions and answers sync with the phones, which ask the same way. On Discord you can also reply to the card with a purchase's name ("Oakhaven" finds "OAKHAVEN COF #123"), several names ("lunch and groceries"), "income", "a gift", or "my own money", or type "that was Blue Plate" in Ask. The same money seen twice, by bank sync and a CSV a day or two apart, asks once.

## Transfers, the cushion, and savings

Scheduled transfers are added like bills: "Fabrikam transfer is $100 on the 3rd" or "invest $50 on the 10th". **Until payday** shows each from the last five weeks as **Confirmed** or **Not seen yet**, checked against imported checking CSVs and bank sync. A transfer is confirmed by a row of about the same amount, from 3 days before its date to 7 after, that reads like a transfer or has a word from its name (so rent of the same amount doesn't count). A transfer gets 4 days to show up, and only a checking CSV that covers the days after it can show it as missed. The same transfer seen in a CSV and bank sync, same cents within 2 days, counts once. One that leaves checking a few days early, ahead of a weekend say, is left out of **Until payday** and "can I afford" for that date, since the balance is already down by it; the next one is still expected.

The **cushion** is your separate savings, with its own target: $500 until you change it in Settings, under **Checking minimum and cushion**. Money more than a fifth past the target ($600 for $500) shows as ready to invest. A target of $0 means there's none. After you set its balance, money that leaves checking for the brokerage raises it (how those rows read is the brokerage's `checkingDescriptors` in the bank profiles). A transfer to savings raises the first savings account, and money back from savings lowers it. A savings account linked through bank sync keeps the bank's own balance instead. When bank sync confirms a transfer that raised the cushion in the last week, Waypoint says so once ("$100.00 deposit, Added to your cushion"). For investing, Waypoint sees the money move, not what's bought with it.

## Savings goal

Set one goal: "I want to save $500 by March", or **+** then **Savings goal**. A date is optional. Progress counts money added to savings, cushion, and invested balances since you set it (an account you add later starts from what it already held), and "can I spend $65?" also says whether a purchase would push the goal back. With a date, the pace is so much a paycheck, counting the paychecks that repeat and not a one-off deposit, or so much a month when no paycheck repeats. "How's my savings goal?" checks it, and "drop my savings goal" removes it.

## Net worth, history, and credit score

- **Net worth** is recorded once a day, on whichever of the PC and the phones has Budget opened that day. Balances shows the last 90 days and each month's change.
- **Monthly summary** compares a month's spending by category with the month before, plus paychecks, income, and net worth. Or ask "how did I do last month?"
- **"Show spending patterns"** looks at your habits, only when you ask. Spending review ends with **What's helping**: parked purchases you let go, and categories that came down after going over.
- **Credit score**: "credit score 720 on ScoreCheck", or **+** then **Credit score**. "What's my credit score been?" lists them. Waypoint only keeps what you type and never looks a score up.
