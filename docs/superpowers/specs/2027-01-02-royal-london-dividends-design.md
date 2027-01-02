# Reinvested dividends of Royal London policies

Every name and figure here is invented. Follows [the trades of Great Eastern policies](2027-01-02-great-eastern-trades-design.md), which it extends.

## Why

Every month, Royal London adds units to each policy. The user enters them in Banktivity by hand, as dividends reinvested in the same fund. The policy's *Transactions* tab lists them with their date, fund, type, amount, price and units.

## Goal

A run creates these dividends in the policy's `banktivityAccount`, stored like those made by hand, and never a second time. It reports a fund name it doesn't know.

Not included:

- **Switches** from one fund to another. They are exceptional, and the user enters them by hand.
- **Contributions and transfers into the policy.** The site has a type `Transfer SP`, which wasn't seen in the last 60 days. It's listed to check by hand, like any unknown type.

## Approaches

1. **Extend `InvestmentPlanner` (chosen).** A reinvested dividend becomes one more kind of trade, beside purchases and fees. The comparison, plan, import and undo are shared.
2. **Put it in `DividendService`.** That service matches a dividend with its credit at a bank, and there is no credit here.

## Configuration

```json
{
  "id": "0123456789", "type": "investment",
  "banktivityAccount": "example pension",
  "funds": { "Example Workplace Growth": "exgr" },
  "transactionFunds": { "Example Growth": "exgr", "Example Old Fund": "exold" }
}
```

- `banktivityAccount` becomes allowed at Royal London. Without it, only prices are read, as today.
- `transactionFunds` is new, and only for Royal London. The *Transactions* tab names funds differently from the *Investments* tab, whose names stay in `funds`. It is required with a `banktivityAccount`, and can keep the name of a fund that was left, whose rows are still listed for a while.

## Reading the tab

After the prices, in the same login, the *Transactions* tab is opened. *Date from* is set to 60 days ago, as the site proposes 1 April, which hides the last dividends at the beginning of April. `--only=prices` doesn't open it, and `--only=transactions` opens the site for policies with a `banktivityAccount`.

| Column | Example |
|---|---|
| Date | `31/12/2026`, day first |
| Fund | `Example Growth` |
| Type | `Regular AMC` |
| Amount (£) | `30.00` |
| Price (p) | `120.00`, in pence |
| Units | `25.000` |

| Type | Becomes |
|---|---|
| `Regular AMC`, `Transfer AMC` | a reinvested dividend |
| `Regular PSA`, `Transfer PSA` (ProfitShare) | a reinvested dividend |
| `Regular Switch`, `Transfer Switch` | nothing, only logged |
| anything else | nothing, listed to check by hand |

- **Unknown fund name:** a problem in the summary that names the fund and `transactionFunds`, once per name. This includes the rows of a switch, so a change of fund is reported as soon as it is listed. None of that fund's rows is created until the config has its name.
- **Figures that disagree:** units times price has to agree with the amount within rounding. Otherwise the row is a problem, as are a row that can't be understood and a negative dividend.
- **Missing table:** a problem. The prices are kept.
- Rows older than 60 days, or before the run's starting date, are left out.

## Recognising what is already there

As for purchases: same symbol and direction, same units and amount, at most `dateTolerance` days apart. `banktivity-cli securities trades` already lists reinvested dividends with their units and minus their amount. When only the units or only the amount agree, nothing is created and the row is listed to check.

The `Regular` and `Transfer` rows of a day stay two entries, as by hand.

## Creating them

As read in entries made by hand:

| | |
|---|---|
| Type | Dividend |
| Policy's line | the amount |
| Units | positive |
| Security amount, income | minus the amount, the amount |
| Distribution type | 3 (reinvested) |
| Other line | minus the amount, category `Investment Income`, linked from the security line |
| The account's cash | doesn't change |

The title is `Dividend <symbol>`, and the import record has Royal London's name of the type.

`banktivity-cli` refuses a dividend with shares today. Its import will accept one that has `shares` and `price_per_share`, as a reinvested dividend with category lines, and refuse it when the figures disagree. It is released first, and a run that could create one stops before any login when the installed version can't.

## Checks before the release

- Import and undo on a copy of the vault, compared with an entry made by hand.
- A dry run on the real site. Every dividend of the last 60 days should be recognised as already there.

## The tab's HTML

Seen on the real site in January 2027, in `frameBody`, where the *Investments* tab is read already:

| What | Where |
|---|---|
| Tab | `td#MemDetsTabHeader4`, whose text is `Transactions` |
| Its content | `#MemDetsTabPage4` |
| Date from, to | `input[name=txtFrmDate]`, `input[name=txtToDate]`, as `dd/MM/yyyy`. Setting the value is enough |
| Refresh | `button#refbtn2` |
| Titles | `th` cells of a table of their own: Date, Fund, Type, Amount (£), Price (p), Units |
| Rows | `#DIVTRN tr` with 7 `td` cells: date, fund, info icon, type, amount, price, units |
| While loading | `#DIVTRN` has no row, and the tab shows "Please wait" |
| No row | "No transaction information found for the selected criteria" |

Opening the tab and each refresh took under a second. All rows are on one page.
