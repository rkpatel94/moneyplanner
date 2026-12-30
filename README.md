# Personal Money Planner

An offline-first Android app for Indian household finances. It does not only record what
was spent — it projects what the user will actually have left in each of the coming months,
built entirely from figures they have entered themselves.

## Building

```bash
./gradlew assembleDebug
```

```bash
./gradlew testDebugUnitTest
```

Requires JDK 17+ and Android SDK platform 35. `local.properties` must point at your SDK.

There is one build, with the application id `com.moneyplanner`. Debug builds add a `.debug`
suffix so they install beside a release build rather than over it. A release build is signed
with the key named in `keystore.properties` when that git-ignored file exists, and with the
local Android debug key otherwise, which is enough to install and test a minified APK and not
enough for Play.

The Android Studio bundled JBR is fine in the IDE, but some installations ship an
incomplete `lib/` that aborts a command-line Gradle run before it starts. If
`./gradlew` exits immediately with a JVM error, point `JAVA_HOME` at a full JDK:

```bash
export JAVA_HOME="/c/Program Files/Java/jdk-20"
```

| Item | Value |
| --- | --- |
| Language | Kotlin 2.1.20 |
| UI | Jetpack Compose, Material 3 |
| Min / target SDK | 26 / 35 |
| Database | Room 2.7.1 |
| DI | Hilt 2.56.2 |
| Background work | WorkManager 2.10.1 |
| Release APK | ~3.3 MB (minified, resources shrunk, Inter bundled) |

## Privacy posture

The app declares **no `INTERNET` permission**, so it cannot phone home even by accident.
There is no account, no sync, no analytics. Records live only on the device: `allowBackup`
is off and cloud/device-transfer backup rules exclude every domain, so financial records are
not swept into a Google backup. Nothing leaves the phone except an export or backup file the
user chooses to make.

The promise is checkable in the merged manifest rather than taken on trust, and it holds only
as long as the dependency list does. Every library's manifest is merged into the app's, so a
library that declared `INTERNET` would add it without a word; nothing that needs a network
goes into that list.

The app declares `READ_SMS`, so it can import bank alerts straight from the inbox. It asks
for the permission only when you tap **Scan messages** on the import screen — never at
start-up, never in the background — and saying no leaves pasting a message, which needs no
permission, working exactly as before. A scan looks only at messages from bank-like
senders, the registered DLT headers such as `VM-HDFCBK` and short numeric codes, and skips
anything from a phone number before reading its text. Messages are parsed on the device and
held only in memory while you review them; nothing is saved but the entries you tick, the
ids of the messages they came from (so the same alert is not offered twice) and the time of
the last scan. With no `INTERNET` permission, nothing read from a message can be sent
anywhere.

`READ_SMS` is a restricted permission on Google Play: distributing the app through Play needs
a Permissions Declaration explaining the SMS use, and Play may still refuse it. A sideloaded
build is unaffected. The manifest also marks telephony as optional, so declaring the
permission does not hide the app from devices without a SIM, where pasting still works.

The merged manifest declares exactly these permissions:

| Permission | Declared by | Why |
| --- | --- | --- |
| `POST_NOTIFICATIONS` | this app | Payment reminders. Requested only once reminders are switched on. |
| `RECEIVE_BOOT_COMPLETED` | this app | Re-register the daily reminder after a restart. |
| `READ_SMS` | this app | Importing bank alerts from the inbox. Requested only when Scan is tapped; reads bank-like senders only, on the device, and sends nothing anywhere. Declining leaves paste working. Needs a Play permissions declaration. |
| `USE_BIOMETRIC` | this app | Optional biometric unlock. |
| `USE_FINGERPRINT` | androidx.biometric | Legacy fallback for the above. |
| `WAKE_LOCK`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE` | WorkManager | Pulled in transitively by the scheduler. `ACCESS_NETWORK_STATE` only reads connectivity status; it does not grant network access. |
| `com.moneyplanner.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | androidx.core | Defined by the library in the app's own name at signature level, so a receiver registered at runtime before Android 13 can be reached only by this app. It gives the app no new access. |

Verify for yourself at any time:

```bash
./gradlew processReleaseMainManifest
```

```bash
grep -o 'uses-permission[^/]*' app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml
```

## Design system

The UI follows the **Personal Money Planner Android design system**, whose tokens, named
components and eight screen specifications live in
`stitch_personal_money_planner_design_system/`. Its governing rule is the same one the
forecast obeys: never pretend to know what the app does not know.

Three things follow from that and are worth naming, because they are the parts a redesign
would otherwise quietly undo:

- **Confidence is stated, never implied.** Every figure that is not a recorded fact carries
  a pill: `RECORDED`, `UPCOMING`, `OVERDUE`, `ESTIMATED`, `FORECAST` or `ACCOUNT UNKNOWN`.
  Each has an icon and a word as well as a colour, so the state survives colourblindness and
  direct sunlight. One vocabulary across every screen, so it is learned once.
- **Two balances, both true.** The dashboard leads with what is free to spend, and shows the
  bank total and the amount earmarked for goals beneath it. Showing only the total invites
  somebody to spend their savings; showing only the remainder makes it look like money went
  missing.
- **Comparisons run to the same point.** A month in progress is compared with the same
  days of the previous month, never with its total. Where the earlier month was shorter,
  both months are cut at the last day they share, the month to date is shown apart from the
  comparison, and the screen says so.

The design system folder also holds mockups of a sign-in screen and an account and sync
setup screen. Neither is built: the app has no account, and nothing syncs. Both advertise
AES-256 encryption, which this app does not have — the database is not encrypted (see Known
gaps) and a backup is plain JSON — so no screen makes that claim.

The earlier **Bharat Wealth Framework** brief set the palette and the grid, which the design
system keeps. The brief itself is not part of this repository; the tokens it specified live
in `ui/theme/`:

| Token | Value | Where |
| --- | --- | --- |
| Primary | Deep Navy `#000666` | `Theme.kt` |
| Page surface | `#F8F9FA`, cards pure white | `Theme.kt` |
| Card border | Soft Blue `#E8EAF6`, 1px hairline | `MoneyColors.cardBorder` |
| Elevation | `0 2px 8px rgba(26,35,126,.05)` / `0 8px 24px …` | `Elevation.level1/2` |
| Card radius | 24dp; controls 8dp; FAB pill | `MoneyShapes` |
| Page margin | 20dp; card padding 16dp; section gap 24dp | screen `contentPadding` |
| Semantic | Emerald `#065F46`, Amber `#B45309`, Rose `#BE123C` | `MoneyColors` |
| Type | Inter 400/500/600/700 | `Type.kt` |

**Inter is bundled**, not fetched — the app has no internet permission, so a downloadable
font would never arrive. It ships as the variable font and each weight is derived from the
`wght` axis, which adds ~400 KB to the release APK (2.8 MB → 3.2 MB). The SIL Open Font
License is included at `assets/inter_OFL.txt` as redistribution requires.

Every money style sets the `tnum` font feature, so a column of rupee figures aligns digit
for digit instead of shuffling as values change. The rupee symbol is rendered a weight
lighter than the digits, per the framework's currency rule.

Semantic colours are held outside the Material scheme in `MoneyColors` and dynamic colour
is deliberately not offered: a wallpaper-derived palette would repaint "money in" and
"money out" in arbitrary hues, and those two colours carry meaning here, not decoration.

### Bottom navigation

Home · Forecast · Calendar · Reports · More, matching the design. That ordering is the
product's argument: an app that opens on a list of what was spent is a ledger, and this one
opens on what will be left. History (All transactions), the loans, bills, cards and yearly
expenses that make up Plans, savings goals, and people with their shared expenses all sit
inside More rather than on the bar — the bar holds what a person opens most days, and a bar
that holds everything stops being navigable at a glance.

### Screens built to the reference designs

- **home_dashboard** → greeting with avatar, Available Now hero with quick-action chips,
  income card, spent/saved pair, forecast card with plain-language verdict
  (Comfortable / Careful / Tight) and commitment bar, and a Coming Up card for the next
  seven days whose total counts every payment due in them, not only the rows shown.
- **money_ahead_forecast** → month chip row, Expected Remaining hero, money-in/out split
  bar with paired tiles, Expected Breakdown with semantic icon washes.
- **add_expense** → hero amount card focused on open at display size, form card, person
  chips, save button anchored in the thumb zone.
- **emi_plans** → Your Plans header, Monthly EMI summary, active commitments with progress
  and "N left", plus links through to bills, cards and yearly expenses.

The **Add with Voice** button shown in the add_expense design is now built — see Phase 5.

## Phase 5

**Voice expense entry.** Speech goes through the system recogniser via
`ACTION_RECOGNIZE_SPEECH`, so the app needs neither `RECORD_AUDIO` nor network access of
its own. `SpokenExpenseParser` is a rule-based parser, not a model: it reads the amount
(including "2 thousand" and "1 lakh"), matches a category against the user's *own*
category list before falling back to everyday synonyms, picks up a payment method, and
understands "yesterday".

It never saves. It fills the form and shows back both what was heard and what it made of
it — speech mishears numbers, and a wrong amount written straight to the ledger is a
corrupted record. The user confirms.

**Money assistant.** `MoneyAssistant` answers questions from the same calculators the rest
of the app uses. It is a deterministic intent matcher, **not a language model**, and the
UI says so. That is a deliberate trade: it cannot hold a conversation, but it also cannot
invent a number that is not in your data, and it works offline and instantly. When nothing
matches it says so and lists what it can answer rather than guessing.

**Receipt scanning is not built.** It needs ML Kit, which pulls `INTERNET` into the merged
manifest through its Play Services dependencies — even though the OCR model itself runs
on-device. Rather than quietly weaken the offline guarantee, the choice was put to the
user, who chose to keep the app fully offline. Verified: the release manifest still has no
`INTERNET` permission.

40 unit tests cover the parser and the assistant, including that every suggestion the
assistant offers is one it can actually answer.

## Budgets, runway and automatic backup

**Automatic backup.** The most dangerous property of an offline-only app is that the
records exist in exactly one place, with the device cloud backup switched off precisely
because this is financial data. Pick a folder once through the system document picker and
a copy is written there every week, keeping the newest five. The folder grant is
persistable, so no storage permission is requested and the app can see nothing else on the
device. A folder that has gone away is reported rather than retried forever.

**Budgets.** The forecast says what will happen; a budget is how you change it. Limits are
monthly, either per category or one overall.

Budgets count differently from the forecast, deliberately:

| | Forecast | Budget |
| --- | --- | --- |
| Question | Will I have the cash? | Am I overspending? |
| Card purchase | Ignored until the bill is paid | Counts on the day it is made |
| Rent paid from a scheduled bill | Counted once, as the bill | Counts against the rent category |

`BudgetCalculator` also projects where the month lands at the current pace, so a warning
arrives *before* the limit is breached rather than after the money is gone.

**Runway.** `RunwayCalculator` walks the balance forward a day at a time instead of only
reporting month ends, because a month can close comfortably while rent, an EMI and a card
bill land together in the week before payday. It reports the date money runs out, the date
it dips below a comfort floor, and the lowest point reached. Everyday spending is spread
evenly across the days rather than dropped on any one, since nothing in the data says when
it happens.

### Schema migrations

The database is at **version 7**, with six migrations. Every table a migration creates is
copied from the schema Room itself exported, so it matches a fresh install; Room validates
the result on open and refuses to start if a migration produces anything different. All seven
schema versions are exported to `app/schemas`.

| Version | Change | Notes |
| --- | --- | --- |
| 1 → 2 | Budgets | Purely additive. No existing table is touched. |
| 2 → 3 | `linkPeriodKey` on expenses; foreign key on shared shares | Existing rows are backfilled by matching each linked expense to the payment recorded on the same day, so history written earlier can still be undone one period at a time. The shares table is rebuilt rather than altered, because SQLite cannot add a foreign key in place. |
| 3 → 4 | Transfers between the user's own accounts | Purely additive. A database with no transfers describes exactly the position it did before. |
| 4 → 5 | Expense tags and receipt attachment metadata | Tags are reusable labels; receipts retain only the document-picker URI, not a copied image. |
| 5 → 6 | Budget rollover and a per-budget alert threshold | Purely additive. SQLite adds a `NOT NULL` column only with a default, and the defaults reproduce the old behaviour exactly — no rollover, and the 80 percent warning every budget had before — so an existing budget behaves on upgrade precisely as it did. |
| 6 → 7 | How each card payment was made; the date of the statement a card's figure came from | Purely additive. Earlier card payments become bank payments, which is all the app ever knew of them, and a card with no statement date keeps working from the date its figure was last changed. |

Room is deliberately **not** given a destructive fallback: a missing migration must fail
loudly rather than quietly delete a financial history that cannot be recreated.

## SMS capture, onboarding, prepayment and insights

**SMS import.** The single biggest reduction in manual entry. `BankSmsParser` reads bank
alerts into draft transactions — amount, debit or credit, date, merchant, account and card
tail, and how the money moved: UPI, debit card, credit card, ATM or card bill — across the
formats the major Indian banks actually send. It is rule-based and therefore predictable,
and 81 tests across three suites hold it to two properties that matter more than coverage:
an amount is never wrong, and a message that is not a transaction is never treated as one.
The suites replay current alert formats from HDFC, ICICI, SBI, Axis, Kotak and Paytm, which
is how the parser was caught rejecting genuine SBI debits, reading ICICI credit card spends
as money received, and taking a card's available limit for the amount of a spend made in
dollars. OTPs, due-date reminders, promotional offers, balance replies, mandate set-ups and
refunds onto a credit card are all recognised and discarded.

**Scanning the inbox.** Tapping **Scan messages** reads the inbox for bank alerts — since
the last scan by default, or over the last 7, 30 or 90 days; a first scan reads 30.
`READ_SMS` is requested at that moment and never earlier, and turning it down leaves pasting,
just below, working as before. Only bank-like senders are read: registered DLT headers such
as `VM-HDFCBK` or `AD-SBIUPI-S`, bare sender IDs, and short codes of six digits or fewer.
Anything from a phone number is passed over before its text is looked at, and so is anything
from a promotional `-P` header. All of it happens on the device and nothing is sent
anywhere; the app has no network permission to send it with. Distributing through Play needs
a permissions declaration for `READ_SMS`.

Pasting stays for anyone who prefers it or declines the permission. Several messages can go
in at once, separated by blank lines, which is how a batch arrives when someone catches up
on a week.

**Each row says what it will become.** A credit card spend goes on the card it names,
matched by its last four digits, and touches no account, because cash leaves only when the
bill is paid. A UPI or debit card payment leaves the first bank account. An ATM withdrawal is
a transfer from the bank to the cash account rather than spending. A card bill paid from the
bank is recorded as a payment on that card. A credit that matches a regular income — within
a tenth of its amount and five days of its due date — is recorded as that income received,
stamped with the month it settles, so the forecast stops expecting it. The row says which
before anything is saved: "Card ••1234", "Cash withdrawal → Cash", "Salary for November".

**Every entry can be filled in.** **Edit details** on a row opens it with everything the
app's own forms ask for, already filled in from the message. An expense has its amount,
description, date, category, payment method, account or card, the person involved, who it was
spent on, vehicle, notes and tags. Income has its amount, name, date, type, the regular income
it is part of, the account it was paid into and notes. The form also changes what the message
is recorded as — expense, income, transfer or card bill — which is how a bill for a card the
app could not match is put on the right one. The fields are the same components Add expense
and Record money received use, so the two cannot drift apart. **Done** puts the entry back in
the list, which then shows what was added; it is saved with the others, by Import.

Nothing imports automatically. Every candidate is reviewed, the raw message sits one tap
away under each row, and anything that looks like something already recorded — an expense,
income, a transfer or a card payment — arrives flagged and unticked: a duplicate is worse
than a miss, because a miss is visibly absent while a duplicate quietly makes the balance
wrong. Matching allows a day either side, since an alert can arrive after midnight for a
purchase made before it. The review list is one batch however it was filled, so a message
pasted and then scanned, or scanned twice, appears once; and the ids of imported messages,
the most recent 2,000 of them, are remembered so a later scan marks them "Already imported".

**Onboarding.** Four steps — name, balance, income, fixed outgoings — every one skippable.
It exists because a new user previously landed on an empty dashboard showing zero and had
to find Settings unaided, which is the moment most people decide an app does not work.
Anything entered goes through the ordinary repositories, so a setup salary is an editable
income source like any other, and the opening balance is recorded as a visible
reconciliation rather than a hidden special case.

**Prepayment planner.** On the loan screen, because that is where the decision is made.
Type an extra monthly amount and it shows the months and interest saved. The baseline is
derived analytically rather than simulated: carrying on unchanged means paying exactly the
installments that remain, so the months are known by definition. Replaying it instead
produced a rounding residue that added a phantom final month and understated every saving
by one.

**Insights.** The app held months of history and never once remarked on it. It now notices
a category well above its own recent average, a loan nearly finished, a card near its
limit, and whether more went out than came in — each with a stated threshold, and each
staying quiet until there is enough history to justify it. It reports good news too, since
an app that only ever flags problems stops being read.

**Nudge.** A pending balance can be turned into a polite message handed to the system share
sheet. The app never sends anything, has no contacts access, and needs no permission.

Settle-up simplification was considered and dropped. In a two-party ledger it does not
work: your friend owing you cannot cancel what you owe someone else without a three-way
agreement the app has no way to represent.

## Accounts, and where the money actually sits

The dashboard answers "how much do I have". Accounts answer "and where is it", which is the
question that decides whether a payment will actually go through on Tuesday. Every figure is
derived from the same records as the overall balance, so the two can never disagree, and the
per-account rows plus anything unassigned always come back to the same total.

**Cash is an account of its own.** A fresh install is seeded with two: a bank account and
cash. They were one combined account in earlier versions, which could not express what an
ATM withdrawal actually is. The withdrawal either had to be ignored, losing track of the
cash, or recorded as an expense, which understates the balance until the cash is spent and
then counts it twice when it is. An install made before the split is given a cash account
once, at next launch; archiving it does not bring it back.

**Withdraw and deposit are named actions**, on the accounts screen alongside the general
"move money". All three write the same `AccountTransfer`, and a transfer is neither income
nor an expense: it changes both account balances and changes the total by nothing at all.
They are offered separately because nobody thinks of an ATM as transferring to their cash
account, and naming an action the way the user names it is the difference between a feature
being found and not.

**Settling with a person asks the same questions as any other payment.** Paying someone back
₹1,000 against a ₹10,000 debt moves real cash, so the sheet asks how much, by what method,
from which account and on what date, and shows what would still be owed afterwards. Only
methods that actually move cash are offered: settling on a credit card would drop the
balance with no account behind it, because card spending does not reduce cash until the
card bill is paid. Paying more than is owed is allowed rather than blocked — an overpayment
is a real event, and the allocator already reports it instead of absorbing it — but the
sheet says so before the payment is recorded.

**Every record says which account it belongs to.** Income is recorded against the account it
was paid into, and a recurring income remembers its account so each receipt defaults to the
right one. An expense defaults to the account its payment method implies — cash comes out of
cash, everything else out of the bank, and a card purchase out of neither, because it touches
no account until the bill is paid. The moment the user picks an account by hand the app stops
guessing.

Records written before accounts were tracked carry none, and are reported as **unassigned**
rather than quietly attributed to whichever account happens to be first. It is the difference
between what the user has and what they have told the app where to find, and showing it is
more honest than inventing a home for it.

**Home lists what is not linked yet.** Any expense, receipt, settlement or card payment with no
account sits on a "Not linked yet" card, with Link account (or Choose card, for a card
purchase with no card) and Delete. So does an everyday expense that looks like the payment of a
bill, an EMI, a yearly expense or a card bill the app still expects, which would otherwise be
counted twice: "Yes, it's this payment" links it, and "Not a payment" stops it being offered.
Bill, EMI and yearly payments now take the account their payment method implies.

**Closing an account keeps its money in the total.** A closed account's opening balance is
part of the history its transfers were written against, so it stays in the balance, and the
account stays listed for as long as it still holds money.

### Recent activity

Most lists in the app are filtered to one kind of record — receipts on the income screen,
settlements under a person — and All transactions is ordered by the date the money moved.
Those are the right ways to answer "what did I spend on food" or "where did this month go"
and the wrong way to answer "what did I just enter", which is what someone needs after
typing a figure wrong.

**More → Recent activity** shows the last ten money movements of every kind together —
expenses, receipts, payments to and from people, transfers between accounts, and money set
aside into goals. Tapping a row opens its editor and anything can be deleted. Every record
is also editable where it already lives: receipts on the income screen, settlements on the
person's screen, transfers on the accounts screen, and goal entries on the goal's screen.

A goal entry asks for a direction and a positive amount rather than a signed figure. A
withdrawal is stored as a negative contribution, which is what keeps the history complete
instead of quietly erasing the deposit it reversed, but that is a storage detail and nobody
should have to type a minus sign to correct one.

A transfer keeps the wording it was created with. Correcting a bank-to-cash movement still
reads as a withdrawal rather than reverting to the generic "move money", because that is
what the person making it calls it. Editing is guarded exactly as recording is: an edit can
introduce the same two slips a new entry can, naming one account twice or a non-positive
amount, and both are refused.

Editing a settlement shows the balance **without** that settlement, not the balance as it
stands. The live balance already has the payment taken off it, so offering that figure
while the user edits the very payment that produced it would describe a debt reduced twice
and make every "what would still be owed" line beneath it wrong.

Editing a receipt keeps the month it already settles. A salary due on the 1st and credited
on the last day of the month before is stamped with the month it was *for*, not the month
it landed in, and recomputing that stamp from the date whenever the record was touched
would hand it back to the wrong month and leave the forecast expecting a salary already in
the bank. An existing receipt therefore keeps its stamp until the user actually re-dates it
or points it at a different income. `IncomeReceiptPeriod` holds that rule, and seven tests
hold it in place.

Deleting is where the care goes. Each row is removed through whichever repository owns the
*event*, not whichever table happens to hold the row:

| Row | What deleting it actually does |
| --- | --- |
| Plain expense | Deletes the expense. |
| Bill, EMI or yearly payment | Undoes that one period through the obligation, so the payment record goes too and the occurrence returns to the forecast. |
| Shared bill | Deletes the shared expense, taking the split and every share it created with it. |
| Settlement | Removes the payment; the balance with that person goes back up. |
| Transfer | Returns the money to the account it came from. |
| Goal contribution | Drops the goal's progress by that amount. |

Deleting a linked expense on its own would leave the payment record behind: the forecast
would still believe the bill was settled while the money returned to the balance, which is
precisely the double count the rest of the app is built to prevent. The confirmation says
what else goes with the record before anything is removed.

A transfer and a goal contribution are shown without a sign, because neither changes the
total — one moves money between the user's own accounts, the other earmarks it. A card
purchase is marked "On card", since it is recorded on the day it happens but takes no cash
until the bill is paid.

### All transactions

**More → All transactions** is the app's passbook. It used to list expenses alone, so a
salary never appeared there and nothing said which account paid. It now shows every
movement in and out — opening balances, corrections, income, expenses, card purchases,
payments to and from people, transfers between accounts, card bill payments and money set
aside for goals — and each row says:

- **which account it went through**: the account's name, "HDFC → Cash" for a transfer, the
  card for a card purchase, or "No account";
- **what was left afterwards**: that account's balance and the overall total once the row
  is counted ("After: HDFC ₹1,75,460 · Total ₹2,09,860"). A transfer shows both accounts.

Filters: one month or every month; an account (each account, closed ones with history
included, **Cards**, and **No account**); money in or out; and a spending category.

The summary reads like a passbook: opening balance + money in − money out = balance. Two
things are kept out of the sum so it stays true. An account's starting balance counts with
the opening figure, not as money in. And in a period that includes today, a record dated
later is shown on its own as **upcoming**, with the balance after it, so "Balance now" never
counts next week's rent. Balances are hidden while a category or in/out filter is set,
because a filtered list no longer adds up to one.

`LedgerCalculator` produces the rows and is the same derivation as `BalanceCalculator`,
applied one record at a time: the total after a day's last row is that day's balance, and
an account's figure after its last row is what the accounts screen shows. Nothing records
the time of day, so within a day the order is fixed by kind — opening balances and
corrections, money in, transfers, money out, then records that move no cash. A day's
closing figures do not depend on that order.

### Deleting history

**Settings → Delete history** removes what was recorded in a span of days: the last 7 days,
the last 15 days or the last month (each ending today and counting today as one of its
days), or two custom dates. Before anything goes it lists what the span holds — "4
expenses, 1 income receipt, 1 transfer between accounts…" — with the money in and out, offers
a backup, and asks for DELETE to be typed.

Each record goes through the repository that owns its event, as in Recent activity: a
bill, EMI or yearly payment made in the span is undone, so it shows as unpaid again; a
shared bill takes its split and the balances it created; a card bill payment puts what it
took off the card back on. The whole span is one transaction, so a failure leaves every
record as it was.

What the user set up stays: accounts, bills, loans, cards, people and goals. So do balance
corrections, because one of them usually holds the opening balance everything else is
measured from, and deleting it would make every later balance wrong.

### Credit cards

A purchase paid by card asks which card, and the card screen shows what has been charged to
it since its statement figure was last entered.

The outstanding on a card is deliberately **not** derived, unlike every other balance in
this app. It is the figure the user copies from their statement, because only the bank knows
what interest and fees it has added. That makes it the one place where recorded purchases
cannot simply be added to a balance: a statement of ₹20,000 already contains everything
charged before it was issued, so summing every card expense on top would charge those
purchases twice.

`CreditCardCalculator` therefore keeps the two apart and reports both — the statement figure
the bank gave you, and what has gone on the card since — rather than merging them into a
single number that would be wrong. Utilisation and the available limit use the total of the
two, because that is what the card really has on it today.

**Each bill is due on its own date.** The statement on file is due on the due date that
follows it, and spending since then is due after the statement that will contain it. Both
used to be booked on the due date of the cycle still open, a month late for the statement,
so the forecast showed the bill a month after it was due and the reminder never came within
reach. A bill past its due date is carried to today and marked overdue.

**Paying a card asks how and from where.** The payment sheet offers the bill, the minimum or
everything owed, the payment method and the account the money left, and the date. Paying no
longer moves the card's statement date, which used to make every purchase between the
statement and the payment drop out of what the card owed. Paying more than the statement
leaves the card in credit against the next bill instead of losing the difference.

**Each card has a page:** the bill and what is left of it, spending since the statement
grouped by the bill it will be on, every payment (tap to correct or remove it), and a
"New statement" sheet that takes the bank's figure and statement date. When a statement has
been cut since the one on file, the card says so and shows what the app's own records add up to.

### Exporting to Excel

**Settings → Export transactions to Excel** writes a real `.xlsx` workbook for a date range,
with presets for this month, last month, this year and everything. One sheet per kind:
expenses, income, settlements, transfers, savings and card bills. A kind with nothing in the
range is left out rather than written as an empty tab.

Amounts are written as numbers and dates as date serials, which is the whole reason for
preferring a workbook to a CSV: a column of amounts can be summed and a column of dates can
be sorted and filtered. `₹1,500` as text does neither.

`XlsxWriter` emits the format directly rather than pulling in a library. An `.xlsx` is a zip
of XML parts, and the subset needed for tabular data is small. Apache POI would have taken
the release APK from 3.3 MB to roughly 15 MB; writing it costs about 10 KB. There are no
charts, formulas or images, which is where the format gets genuinely hard.

Verified end to end: the file the app produces on a device opens in a spreadsheet reader
with amounts as numbers and dates as dates.

## What changed after the first release

**Today refreshes itself.** Everything dated in this app is relative to today, and the
snapshot used to capture that date only when a record changed. A phone left on the
dashboard overnight kept yesterday's answer, quietly showing a payment as upcoming on the
morning it became overdue. `TodayProvider` now emits at midnight and on the system clock
and time zone broadcasts, and the snapshot takes it as an input like any other. Verified on
a device: advancing the clock past midnight with the app untouched moves the header on and
recomputes the forecast, because everyday spending is projected over the remaining days.

**Budgets carry forward.** Rollover and a per-budget alert threshold. Only unspent money
carries; an overspend is not carried as a debt, because that turns one bad month into a
limit the next month cannot meet either, and a budget nobody can hit stops being read. The
carry compounds across quiet months, is wiped by an overspend, reaches back no further than
a year, and never before the budget existed.

**Reports compare.** A single month says what happened, not whether that is normal. There
are now three comparisons: income against spending month by month, each category against
its own recent average, and what flowed through each account. A category with no history
reports no comparison rather than being measured against a zero, the current month is kept
out of its own baseline, and a month still running is flagged, since on the 3rd it always
looks like spending stopped.

**Credit cards know their cycle.** When the open cycle started, when the statement is cut,
and when that bill falls due — worked out from the statement and due days rather than
assumed. The projected bill is now the statement figure plus anything charged since, both
already recorded, which also fixes reminders staying silent on a card paid off and then
spent on again.

**Backups say how exposed you are.** The status sits above the buttons, since this app is
the only copy of these records. It stays quiet on an install with almost nothing in it,
because warning somebody with four expenses teaches them to ignore the warning by the time
it matters. Restoring now reads the file first and shows when it was taken and what is in
it, while the current records are still there to compare against.

Backups are now at format 5, which carries budgets, rollover and threshold included. No
earlier format wrote them, and a restore clears every table before refilling it, so restoring
used to delete every budget without a word. A file from an older version still restores
everything else, and the preview warns that the budgets in the app now will be removed. The
preview also counts bills, which it used to look for under a name the writer never used, and
reports a file holding only what a fresh install creates as empty.

Format 6 adds how each card payment was made and the date of the statement a card's figure
came from; older files restore card payments as bank payments. After any restore, a payment
an older version recorded without taking it off the balance gets its missing expense, the
same one-time repair an upgrade runs.

The wipe before a restore now clears tags as well. Nothing cascades into the tags table, so
it used to survive every restore and every reset, and a tag already on the phone could shadow
the file's own: the same name made the restore fail outright, the same id relabelled the
restored expenses. The export also reads every table inside one transaction, so a backup
taken while something is being saved is a single moment of the ledger rather than one that
can hold a tag link for an expense it does not contain.

**SMS import went paste-only for a while.** `READ_SMS` was dropped because Play restricts
it, and pasting worked without it. It has since come back for the inbox scan, asked for
only when Scan is tapped, with pasting kept beside it for anyone who declines (see SMS
import above). Several messages can be pasted at once. The parser covers more of what the
major Indian banks actually send, and duplicate detection now allows a day either side,
because an alert can arrive after midnight for a purchase made before it.

**The assistant knows more and asks better.** Six new intents, and suggested questions now
come from the snapshot rather than a fixed list. Offering "who owes me money" to somebody
with no people recorded gets the honest answer "nobody", which teaches them the assistant is
not worth asking.

**The calendar shows the past too.** It was built from the forecast alone, which projects
forward from the current month, so any earlier month came back empty and the screen said
"nothing is scheduled" about a month that plainly had spending in it. A day now carries
what happened, taken from the records, alongside what is expected, taken from the forecast,
and keeps the two apart. An unpaid item whose day has passed is marked overdue, because
rent due on the 5th looked identical on the 9th to one due next week.

**Setup ends with a forecast.** Onboarding used to drop the user on a dashboard having asked
for a balance, a salary and their commitments without ever showing what those imply. The
last question now leads to a review, with the answers saved first so the figures come from
the same calculators the dashboard will use a moment later.

## Architecture

```
Compose screen → ViewModel → Repository → Room
                     ↓
              Calculators (pure Kotlin)
```

One Gradle module, strictly layered by package. `domain/calc` has no Android dependency at
all, which is what lets the entire financial engine be unit tested on the JVM without an
emulator.

- **`core/`** — `Money` and Indian formatting, date helpers.
- **`domain/model`** — domain types and `FinancialSnapshot`.
- **`domain/calc`** — the calculators. Pure functions, no I/O, no clock access.
- **`data/`** — Room entities, DAOs, repositories, mappers, backup.
- **`ui/`** — design tokens, shared components, 42 screens across 48 routes.

`SnapshotRepository` combines every table into a single `FinancialSnapshot`. Calculators
are pure functions of that snapshot, so the same data always produces the same numbers and
a screen never shows a half-updated position.

### Money is never a floating point number

Every amount is an exact `Long` count of paise inside a `Money` value class. `splitEvenly`
distributes the remainder one paisa at a time, so splitting ₹1,000 three ways yields
33,334 + 33,333 + 33,333 paise and never loses a paisa.

### Dates

All schedule logic goes through `RecurrenceCalculator` and `DateUtil.dayInMonth`. A payment
set for the 31st resolves to the 28th or 29th in February and **returns to the 31st**
afterwards, rather than being permanently clamped. Leap years come from `java.time`.

## The three rules that keep the forecast honest

These are the load-bearing decisions. Each is implemented in exactly one place and pinned
by tests.

**1. An obligation is counted once.**
A paid bill is already inside the balance, so only unpaid occurrences are projected. The
expense created when it was paid carries a link back to the bill, and linked expenses are
excluded from everyday-spending averages — so rent can never appear both as a scheduled
bill and as projected discretionary spending.

**2. A credit card purchase is not a cash outflow.**
`PaymentMethod.CREDIT_CARD` is the one method with `reducesCashImmediately = false`.
Card spending raises the card outstanding; cash leaves when the card bill is paid. Only
the card due is projected, so the same rupee is never subtracted twice.

**3. The current month is partial.**
Money already spent and received this month is inside the opening balance, so only what
remains is projected on top of it — including everyday spending, which is projected for the
remaining days only.

Two further consistency rules: money moved into a savings goal is **earmarked, not spent**
(it stays in the balance and is reported separately), and a balance owed by a person with no
expected date is a real balance but is **not guessed into a month**.

### Derived, never stored

Balances, goal totals, person balances and EMI paid-counts are all recomputed from history
rather than kept as running totals. Deleting or editing an old record corrects everything
downstream automatically, with no repair step, and no figure can drift away from the
records that are supposed to explain it. `BalanceCalculator.breakdown()` returns the
components so the dashboard number can always be explained.

Correcting a balance does not overwrite history: the difference is written as an explicit
reconciliation adjustment.

## Tests

698 JVM unit tests, all passing, covering every calculator plus the voice parser,
the bank SMS parser, the inbox import rules and the details an SMS entry can be given, the
assistant, budgets, runway, prepayment, insights, card bill timing, unlinked records, the
transactions passbook and its summary, the delete-history spans, the CSV reader and the
reminder schedule:

```bash
./gradlew testDebugUnitTest
```

They pin the edge cases that break naive implementations: partial payments, overpayments
that push a balance past zero, missed installments, deleted and edited records,
future-dated transactions, early EMI payments, loan completion, negative balances, month
boundaries, leap years, 31st-of-the-month schedules, quarterly cycles that do not start in
January, and money moved between accounts rather than spent.

Two worked examples from the product brief are encoded as tests and reproduce exactly:
the September cash flow (₹19,000 remaining) and the emergency fund shortfall
(₹1,80,000 target, ₹70,000 saved, ₹1,10,000 to go).

`app/src/androidTest` holds 37 instrumentation tests: database integrity (cascade deletes,
restrict constraints, restore ordering), per-period payment undo, payments that always come
off the balance and cannot be recorded twice, settling an existing expense as a bill payment,
backups written and restored through the real writer, reader and database (budgets, bills,
ledger entries, tags already on the device, older files), deleting a span of history (each
record with its other half, nothing outside the span, setup and corrections kept), entries
made from bank messages saved with every field they were given, and replaying real databases
through every migration up to version 7. All 37 pass on an API 37 emulator:

```bash
./gradlew connectedDebugAndroidTest
```

That task uninstalls the debug app when it finishes, and anything recorded in that install
goes with it. To keep a device's records, install the two APKs with `adb install -r` and run
`adb shell am instrument -w com.moneyplanner.debug.test/androidx.test.runner.AndroidJUnitRunner`
instead.

The exported schemas are registered as `androidTest` assets, because
`MigrationTestHelper` reads them from the test APK rather than from disk. Without that every
migration test fails on a missing file before it can test anything, which is how they sat
unrun for so long. `connectedDebugAndroidTest` also needs network on its first run to fetch
the test platform, so it cannot be run `--offline` from cold.

> `JAVA_HOME` must point at a complete JDK 17+. If it points at an Android Studio bundled
> runtime whose `lib` directory is incomplete, Gradle exits immediately with
> `could not open .../lib/jvm.cfg` and no other explanation.

## Feature coverage

All five phases from the brief are implemented: dashboard, income, expenses, categories,
people, shared expenses with four split types and a settlement engine, EMIs, recurring
bills, credit cards, annual expenses, savings goals, emergency fund, vehicles, family
tracking, monthly forecast, calendar, reports, search, "Can I afford it?", reminders,
multiple accounts with transfers between them, JSON backup and restore, CSV export, and a
PIN/biometric app lock.

Phase 5 adds voice entry and an on-device assistant; expenses can now carry tags and a
photo or PDF receipt attachment selected through the system picker. Settings exports a
printable monthly PDF statement, imports the app's expense CSV format, and the launcher
offers a privacy-aware available-balance widget. Receipt scanning is deliberately omitted
(see below).

## Known gaps

- **80C tracker** remains on the list.
- **Receipt scanning** is not built, to keep the app free of any network permission.
- **The assistant only understands what it was taught.** It is a rules engine over a fixed
  set of intents, so a question phrased unusually may not match. It says so when that
  happens rather than guessing.
- **Future credit card spending is not projected.** Only the outstanding the user has
  recorded is. Guessing next month's card spending would be inventing a number.
- **Database is not encrypted at rest.** The PIN is stored only as a PBKDF2 hash with a
  per-install salt, and app data is private to the app sandbox, but adding SQLCipher would
  be the next step for a device that might be rooted.
- **Hindi and Gujarati** are not translated. All user-facing strings are English; the
  architecture is ready for extraction to `strings.xml` resources.
