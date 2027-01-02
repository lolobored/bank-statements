# Great Eastern fund purchases and policy fees

Approved on 2 January 2027. Follows [Great Eastern dividends](2027-01-02-great-eastern-dividends-design.md), which has to be released first.

## Why

Every month, Great Eastern invests the premium of each policy in its funds and sells a few units to pay its fee. Both are entered in Banktivity by hand: with two policies and four funds, eight entries a month. The policy page lists them under *Fund Transaction Records*, with the date, units, price and amount.

## Goal

A run creates these purchases and fees in the policy's `banktivityAccount`, stored like the entries made by hand, and never a second time.

Not included:

- **Welcome bonuses.** They stop after the first year, and the user enters them by hand.
- **The premium** leaving the bank account. It stays a transfer, as today.
- **Royal London.** Its page with units and prices hasn't been seen.
- **Comparing the units held** with Great Eastern's *Balance Units*.

## Approaches

1. **Extend `InvestmentPlanner` (chosen).** It already turns OCBC wealth's sales and transfers into entries of the import plan. Great Eastern becomes a second source, and a purchase and a fee two more kinds of `InvestmentEntry`.
2. **A separate service for policies.** It would repeat the plan, category and import steps.
3. **Treat the table as a bank statement.** Duplicate detection compares amounts of cash, and a fee moves no cash in the account. It would need special cases all the way through.

## Configuration

No new field. A policy with a `banktivityAccount` gets its purchases and fees as well as its dividends, and its `funds` give the symbols. Without one, nothing changes. `--only=prices` doesn't read them.

## Reading the table

The page is already open for the prices and dividends. A row has five cells:

| Cell | Example (invented) |
|---|---|
| Transaction type, fund name | `10001-Policy Fee--` `Example Income Fund` |
| Price effective date | `14 Dec 2026` |
| Unit price, transaction units | `1.250 SGD` `40.00` |
| Transaction amount | `50.00 SGD` |
| Balance units | `1,234.56`, not used |

The number before the type varies and is ignored. `--` separates the type from the fund. Only a screenshot was seen, for one policy, so titles are compared without spaces or case, and texts may touch (`1.250 SGD40.00`).

| Type | Becomes |
|---|---|
| Net Investment Premium | a purchase |
| Policy Fee | a fee |
| Welcome Bonus | nothing, only logged |
| anything else | nothing, listed to check by hand |

Units times price has to agree with the amount, within 0.01 plus half a hundredth of a unit at that price. Otherwise the row is a problem, which also catches a table read wrongly. So are a row that can't be understood and a fund without exactly one symbol. A missing table is a problem too, and the prices and dividends are kept.

Rows older than 60 days, or before the run's starting date, are left out without a message. The older history was entered by hand.

## Recognising what is already there

Banktivity's trades of the account are compared, not its cash. Each of them settles one row.

- **Already there:** same symbol and direction, same units and same amount, within the policy's `dateTolerance` (5 days by default). Nearest date first.
- **Not clear:** same symbol, direction and dates, but only the units or only the amount agree. A figure may have been typed wrong, so nothing is created and the row is listed to check by hand.
- **Otherwise** it is created.

A bonus bought on the same day as a premium has other units and another amount, so neither hides the other.

If Banktivity's trades can't be read, none is created for that account.

## Creating them

As read in the live vault, in entries made by hand:

| | Purchase | Fee |
|---|---|---|
| Type | Buy | Sell |
| Line of the policy's account | 0 | minus the amount |
| Its units | positive | negative |
| Its security amount | minus the amount | the amount |
| Distribution type | 1 | 2 |
| Other line | 0, without an account | the amount, category `Fees` |
| The account's cash | goes down | doesn't change |

Titles are `Buy <symbol>` and `Policy fee <symbol>`, and the date is the price effective date. The line's import record has Great Eastern's name of the type.

`banktivity-cli` already imports the purchase. It refuses a sale with a second line, so it needs a change: a `sell` may have category lines. The security line's amount is then minus what they add up to, which is also how `transactions get` shows it, so `--undo-import` recognises the entry as it is.

A run that could create a fee stops before any login when the installed `banktivity-cli` can't.

## What the user sees

- The import plan lists them under *Investment entries*, and what isn't clear under *Not created, to check by hand*.
- They count as created transactions in the summary, and `--undo-import` removes them.
- They don't depend on a bank: they are created even when OCBC couldn't be read.

## Order of work

`banktivity-cli` first, released before `banktivity-sync`. Before the release: a dry run on the real site, which also shows whether the second policy uses the same names, then an import and undo on a copy of the vault.
