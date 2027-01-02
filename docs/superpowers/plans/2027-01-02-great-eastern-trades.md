# Great Eastern Purchases and Fees Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Create a Great Eastern policy's monthly fund purchases and policy fees in Banktivity.

**Architecture:** `banktivity-cli` learns to import a sale paid out to a category. In `banktivity-sync`, the Great Eastern service also returns the rows of *Fund Transaction Records*, and the existing `InvestmentPlanner` compares them with Banktivity's trades and adds the missing ones to the import plan.

**Tech Stack:** Swift 6 / Core Data / Swift Testing (`banktivity-swift-mcp`); Java 25, Spring Boot, Selenium, JUnit 5, AssertJ, Mockito (`banktivity-sync`).

**Spec:** `docs/superpowers/specs/2027-01-02-great-eastern-trades-design.md`

## Global Constraints

- Task 1 is in `~/projects/banktivity-swift-mcp`, the others in `~/projects/banktivity-sync`. Branch `feature/great-eastern-trades` in both. Start once the dividends are released, with `main` merged into the branch.
- Both repositories are public: every account, policy number, fund and amount in code, tests, docs and commits is invented.
- No log, problem, note or exception message shows a policy number.
- Tests never touch the real vault or a real site. Never run a write command of `banktivity-cli` against the real vault.
- Java: `source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn` before any Gradle command.
- A change that the user sees updates `README.md` in the same commit.
- Types: `Net Investment Premium` is a purchase, `Policy Fee` a fee, `Welcome Bonus` is skipped, any other is listed to check by hand.
- Titles `Buy <symbol>` and `Policy fee <symbol>`, category `Fees`. Rows older than 60 days are left out.
- Nothing is pushed, merged or released before Task 6.

## Review Focus

1. A premium and a bonus of the same fund on the same day, the bonus already entered by hand: the premium is still created (Task 4).
2. Cells whose texts touch (`1.250 SGD40.00`) or hold thousands (`2,000.00`): read right, or reported (Task 2).
3. The table is on the page twice: one entry per row, while two policies with equal rows keep both (Tasks 2 and 3).
4. OCBC fails, or has nothing new: purchases and fees are still created (Task 5).
5. `--undo-import` of an import made by an earlier version, whose `created.jsonl` lacks the new field (Task 4).

---

### Task 1: a sale paid out to a category in `banktivity-cli transactions import`

**Files** (in `~/projects/banktivity-swift-mcp`):
- Modify: `Sources/BanktivityLib/Repositories/TransactionImport.swift` (`insert`, `investmentBaseType`, `insertSecurityLine`), `Sources/BanktivityCLI/Commands/TransactionCommands.swift` (help of `Import`), `README.md`, `CHANGELOG.md`
- Test: `Tests/BanktivityLibTests/TransactionImportInvestmentTests.swift`

**Interfaces:**
- Produces: a `sell` may have category lines. The output of `transactions import --help` contains the text `"Fees"`, in an example, which Task 5 looks for.

```json
{"date": "2026-12-14", "title": "Policy fee FUND", "transaction_type": "sell",
 "line_items": [{"account_name": "Funds", "amount": -50.00, "cleared": true, "details": "Policy Fee", "match": "new",
                 "security": {"symbol": "FUND", "shares": 40, "price_per_share": 1.25, "fee": 0}},
                {"account_name": "Fees", "amount": 50.00}]}
```

- [ ] **Step 1: Write the failing tests**, with the file's `fixture()` and `importJSON`

`A sale paid out to a category is stored as Banktivity does`, with the JSON above:
```swift
#expect(transaction.transactionType == "Sell")
#expect(transaction.lineItems.count == 2)          // no balancing line
#expect(funds.amount == -50)
#expect(fees.amount == 50)
#expect(try stored("pShares", f) == "-40")
#expect(try stored("pAmount", f) == "50")
#expect(try stored("pDistributionType", f) == "2")
// the cash balance of Funds is the same before and after; its holding of FUND is 40 lower
```
`A sale paid out to a category is refused when its figures disagree`: nothing is created for each of
- a category line of 49.00
- a `Funds` amount of 0
- both amounts 60.00 and -60.00, which isn't 40 x 1.25
- a `fee` of 1
- a second line in a bank account instead of the category
- the same lines with type `buy`

The existing tests for a sale and a purchase with a single line stay unchanged.

- [ ] **Step 2: Run them.** `make test`. Expected: the new tests fail with "has a single line".
- [ ] **Step 3: Implement.** For a `sell` with more than one line, all the others have to be income or expense accounts. Let `paid` be their sum: `paid > 0`, the security line's amount is `-paid`, the fee is 0, and `paid` agrees with shares x price within the existing rounding. Store `pAmount` = `paid` and `pDistributionType` = 2, and add no balancing line. Everything else keeps its current path and messages.
- [ ] **Step 4: Update the help, README and changelog**, with the example above in the help. Run `make test`: all pass. Check `swift run banktivity-cli transactions import --help | grep -c '"Fees"'` prints at least 1.
- [ ] **Step 5: Commit.** `Import a sale paid out to a category`

### Task 2: understand the rows

**Files** (in `~/projects/banktivity-sync`, package `org.lolobored.banktivitysync`):
- Create: `service/investment/policy/FundTransactionRow.java`, `PolicyTrade.java`, `FundTransactionTable.java`
- Modify: `service/dividends/DividendTable.java`, to share its `symbols`, `shown` and space handling rather than copy them
- Test: `service/investment/policy/FundTransactionTableTest.java`

**Interfaces:**
- Produces:
```java
public record FundTransactionRow(String typeAndFund, String date, String priceAndUnits, String amount) {}

public record PolicyTrade(String banktivityAccount, Kind kind, String type, String symbol,
    LocalDate date, BigDecimal units, BigDecimal price, BigDecimal amount, int dateTolerance) {
  public enum Kind { PURCHASE, FEE }
}

public final class FundTransactionTable {
  public static final int MAX_AGE_DAYS = 60;
  /** @param toCheck rows of an unknown type, one text each */
  public record Result(List<PolicyTrade> trades, List<String> toCheck, List<String> problems) {}
  public static Result read(Account policy, List<FundTransactionRow> rows, LocalDate today);
}
```
Units, price and amount are positive for both kinds. `dateTolerance` is `TransactionDeduplicationService.dateTolerance(policy)`.

- [ ] **Step 1: Write the failing tests**, with today = 2027-01-02, policy `Example Income Fund` → `EXIN`, account `Example Policy`

| Row | Expected |
|---|---|
| `10001-Policy Fee--Example Income Fund`, `14 Dec 2026`, `1.250 SGD40.00`, `50.00 SGD` | FEE, 2026-12-14, 40.00, 1.250, 50.00 |
| `10001-Net Investment Premium--\n  Example Income Fund`, `16 Dec 2026`, `1.250 SGD 1,600.00`, `2,000.00 SGD` | PURCHASE, 1600.00, 2000.00 |
| units `2,409.64`, price `0.830`, amount `2,000.00` | read: 2000.0012 is within the rounding |
| `10001-Welcome Bonus--…` | nothing, in no list |
| `10001-Fund Switch--…` | one `toCheck` with the type, fund, date and amount |
| amount `60.00 SGD` for 40.00 x 1.250 | one problem |
| date `31 Feb 2026`, an empty cell, no `--` | one problem each |
| a fund that isn't configured, or has two symbols | one problem |
| 60 days old, then 61 days old | read, then nothing in any list |
| an unconfigured fund or unknown type, 61 days old | nothing in any list |
| the whole list of rows twice | each trade once |

One more test: a policy number inside a cell appears in no problem and no `toCheck`.

- [ ] **Step 2: Run them.** `./gradlew test --tests '*FundTransactionTableTest'`. Expected: compilation fails.
- [ ] **Step 3: Implement.** The rounding allowed is `0.01 + 0.005 * price`. To tell a repeated table from two equal rows, drop a repetition only when the second half of the rows equals the first half.
- [ ] **Step 4: Run the tests of both packages**: `./gradlew test --tests '*FundTransactionTableTest' --tests '*DividendTableTest'`. Expected: PASS.
- [ ] **Step 5: Commit.** `Understand the fund transactions of a Great Eastern policy`

### Task 3: read them on the policy page

**Files:**
- Modify: `service/sites/prices/pages/GreatEasternFundPage.java`, `service/sites/prices/PolicyPrices.java`, `GreatEasternService.java`, the Royal London caller, `service/sites/SiteResult.java`, `service/sites/SiteRunner.java` (`Outcome`)
- Test: the existing tests of these classes

**Interfaces:**
- Consumes: `FundTransactionTable.read`, Task 2.
- Produces: `GreatEasternFundPage.readFundTransactions(): List<FundTransactionRow>`; `SiteResult.trades()` and `SiteRunner.Outcome.trades(): List<PolicyTrade>`; `SiteResult.toCheck()` and `Outcome.toCheck(): Map<String, List<String>>`, by Banktivity account. The existing `SiteResult` constructors stay, with empty values.

- [ ] **Step 1: Write the failing tests**
  - Page, in the style of the dividend table's tests: header in `th` or `td` cells, a collapsed section, `<br>` and block elements between the two texts of a cell, both tables on the page, a table with only a message row (empty list), no table (throws, `"Fund Transaction Records"` in the message).
  - `PolicyPrices`: a policy with a `banktivityAccount` returns trades. Without one, with `--only=prices` or at Royal London, the table isn't read. When reading the trades fails, the prices and dividends are kept with one problem, and when the dividends fail, the trades are still read. Two policies with equal rows return both.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** The dividend script becomes one script that takes the titles as an argument: `fundname, disbursementmethod, paymentamount` for dividends, `transactiontype, priceeffectivedate, transactionunits, transactionamount` here. Its rules on spans, messages and missing tables apply to both, and the dividend tests stay unchanged. Log `Found N fund transaction rows`, and each trade like the dividends.
- [ ] **Step 4: Run** `./gradlew test --tests '*sites*'`. Expected: PASS.
- [ ] **Step 5: Commit.** `Read the fund transactions of Great Eastern policies`

### Task 4: plan and write them

**Files:**
- Create: `model/banktivity/BanktivityTrade.java`
- Modify: `service/investment/InvestmentEntry.java`, `InvestmentPlanner.java`, `model/banktivity/NewTransaction.java`, `service/banktivity/BanktivityService.java`, `BanktivityWriter.java`, `impl/BanktivityCliServiceImpl.java`, `service/rules/ImportPlan.java` (the *Investment entries* table)
- Test: `InvestmentPlannerTest`, `BanktivityCliServiceImplTest`, `ImportPlanTest`, `DirectImporterTest`

**Interfaces:**
- Consumes: `PolicyTrade`, Task 2.
- Produces:
```java
public record BanktivityTrade(LocalDate date, String symbol, BigDecimal units, BigDecimal amount) {}  // units < 0: a sale
List<BanktivityTrade> BanktivityService.trades(String accountName, LocalDate from);
boolean BanktivityWriter.canImportFees();             // the import help contains "Fees" in quotes
// NewTransaction.Security gets a last component: boolean paidOut, true for a sale paid to the category
// InvestmentEntry gets: Buy(reference, type, date, amount < 0, symbol, units, price)
//                  and: Fee(reference, type, date, amount < 0, symbol, units, price)
void InvestmentPlanner.addTrades(ImportPlan plan, List<PolicyTrade> trades,
    Map<String, List<BanktivityTrade>> existing);     // by Banktivity account
```

- [ ] **Step 1: Write the failing planner tests**, with account `Example Policy`, symbol `EXIN` and tolerance 5

| In Banktivity | Row | Expected |
|---|---|---|
| nothing | purchase 1600 at 1.25 | one `Ready`, `Buy EXIN`, line amount -2000.00, no category |
| nothing | fee 40 at 1.25 | one `Ready`, `Policy fee EXIN`, line amount -50.00, `paidOut`, category `Fees` |
| same units and amount, 5 days away, symbol `exin`, units 1600.0000001 | purchase | nothing |
| the same, 6 days away | purchase | created |
| same units, amount -2001.00 | purchase | not created, one note under `Not created, to check by hand: Example Policy` |
| same amount, units 1599 | purchase | the same |
| purchase of 480 units for 600.00 on the same day (the bonus) | purchase | created |
| one equal trade | two equal rows | one created |
| a purchase of 40 units for 50.00 | fee 40 at 1.25 | created: the direction differs |
| an exact trade 3 days away and one with only its units equal on the day | purchase | nothing created, no note |

- [ ] **Step 2: Write the failing tests of the other classes**
  - `importAll` writes the JSON of Task 1 for the fee, with `"account_id"` for the category, and a single line with type `buy` for the purchase.
  - `trades` reads the output of `securities trades`, keeps only the given account, and asks with `--start-date`.
  - `created.jsonl` lines without `paidOut` can still be read and undone.
  - Undoing a fee whose `transactions get` shows -50.00 and 50.00 deletes it.
  - The plan's table shows units, price and `Fees` for a fee.
- [ ] **Step 3: Run them.** Expected: FAIL.
- [ ] **Step 4: Implement.** Exact matches are settled for every row first, nearest date first, each trade once. Only then are the remaining rows compared with the remaining trades for a note. Units are equal within 0.005, amounts when equal at 2 decimals. `typeOf` returns `sell` for a `paidOut` security before looking at the sign. Entries are added in date order.
- [ ] **Step 5: Run** `./gradlew test`. Expected: PASS.
- [ ] **Step 6: Commit.** `Plan the purchases and fees of a policy`

### Task 5: put them in a run

**Files:**
- Modify: `BanktivitySyncApplication.java` (`importTransactions`), `service/directimport/DirectImporter.java` (`whyNotReady`), `README.md`, the sample config's comments if they describe dividends
- Test: `BanktivitySyncApplicationTest`, `DirectImporterTest`

**Interfaces:**
- Consumes: `Outcome.trades()`, `Outcome.toCheck()`, `InvestmentPlanner.addTrades`, `BanktivityService.trades`, `BanktivityWriter.canImportFees`.

- [ ] **Step 1: Write the failing tests**
  - A purchase and a fee are created in the same run as a bank's transactions.
  - They are created when no bank has a new transaction, and when OCBC failed.
  - A dry run lists them and writes nothing.
  - A row before the run's starting date (`--days`, `--date`) is left out.
  - Banktivity's trades can't be read: none is created, one problem names the account, and the bank's transactions are still imported.
  - Each `toCheck` text is noted under `Not created, to check by hand: <account>`.
  - `whyNotReady` refuses a CLI without `canImportFees` only when a policy has a `banktivityAccount`.
  - Without such a policy, `trades` is never called and the run is the same as before.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement.** `trades` is asked once per account, from the oldest row's date minus the largest tolerance. Planning them doesn't depend on `fill` having anything to import.
- [ ] **Step 4: Update the README**: the site table, `banktivityAccount`, the *Investment accounts* section (types, what is recognised, what isn't clear, bonuses by hand, 60 days), the startup checks and the package table.
- [ ] **Step 5: Run** `./gradlew clean build`. Expected: PASS.
- [ ] **Step 6: Commit.** `Import the purchases and fees of Great Eastern policies`

### Task 6: try it and release it

- [ ] **Step 1:** Final review of both branches, one round of fixes, recheck.
- [ ] **Step 2:** On a copy of the vault, import an invented purchase and fee with the new CLI. Compare every column with entries made by hand, check the account's cash and units, then undo with the real jar: the row counts are back. Delete the copy.
- [ ] **Step 3:** Merge and push `banktivity-cli`. Wait until its latest release has `"Fees"` in the import help.
- [ ] **Step 4:** The user does a dry run from a trial folder. Expected: both policies' rows are read, the last 60 days are recognised as already there, bonuses aren't listed, and no type is unknown. Otherwise fix and repeat.
- [ ] **Step 5:** With the user's agreement: PR, merge when CI's conclusion is `SUCCESS`, release.
- [ ] **Step 6:** After the next monthly purchase, compare the created entries with last month's.
