# Royal London Reinvested Dividends Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A run creates the monthly reinvested dividends of Royal London policies in Banktivity, once, and reports fund names it doesn't know.

**Architecture:** `banktivity-cli transactions import` learns a dividend with shares. In `banktivity-sync`, the page's *Transactions* tab gives `PolicyTrade`s of a new kind, which follow the path of Great Eastern's purchases and fees: `SiteResult`, `TradeComparison`, `InvestmentPlanner`, `DirectImporter`.

**Tech Stack:** Swift and Core Data (CLI), Java 25, Spring Boot, Selenium, JUnit 5, AssertJ, Mockito.

**Spec:** `docs/superpowers/specs/2027-01-02-royal-london-dividends-design.md`

## Global Constraints

- Task 1 is in `~/projects/banktivity-swift-mcp`, the others in `~/projects/banktivity-sync`. Branch `feature/royal-london-dividends` in both. Start once the Great Eastern trades and the Royal London login fix (PR #55) are released, with `main` merged into the branch.
- Both repositories are public: every account, policy number, fund and amount in code, tests, docs and commits is invented.
- No log, problem, note or exception message added here shows a policy number.
- Tests never touch the real vault or a real site. Never run a write command of `banktivity-cli` against the real vault.
- Java: `source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn` before any Gradle command.
- A change that the user sees updates `README.md` in the same commit.
- Types, whatever their case: `Regular AMC`, `Transfer AMC`, `Regular PSA`, `Transfer PSA` are reinvested dividends. `Regular Switch`, `Transfer Switch` are only logged. Any other is listed to check by hand.
- Title `Dividend <symbol>`, category `Investment Income`. Rows older than 60 days are left out.
- Prices on the site are in pence, dates are `dd/MM/yyyy`.
- Nothing is pushed, merged or released before Task 6.

## Review Focus

1. `Regular` and `Transfer` rows of the same day and fund, one of them already in Banktivity: only the other is created (Task 4).
2. A fund left after a switch, whose name is no longer on the *Investments* tab: its rows are still understood, and it causes no price problem (Tasks 2 and 3).
3. The tab still shows the rows of the previous dates when it is read after *Refresh*: reading them is harmless, as older rows are ignored, but a tab that is still empty isn't taken for one without rows (Task 3).
4. A bank credit whose text has a Royal London policy number: it isn't held as a Great Eastern dividend credit is (Task 5).
5. `--undo-import` of an import made by an earlier version, whose `created.jsonl` lacks the new field (Task 4).

---

### Task 1: a reinvested dividend in `banktivity-cli transactions import`

**Files** (in `~/projects/banktivity-swift-mcp`):
- Modify: `Sources/BanktivityLib/Repositories/TransactionImport.swift` (`insert`, `investmentBaseType`, `insertSecurityLine`), `Sources/BanktivityCLI/Commands/TransactionCommands.swift` (help of `Import`), `README.md`, `CHANGELOG.md`
- Test: `Tests/BanktivityLibTests/TransactionImportInvestmentTests.swift`

**Interfaces:**
- Produces: a `dividend` may have `shares` and `price_per_share`. The output of `transactions import --help` contains `reinvested`, which Task 4 looks for.

```json
{"date": "2026-12-31", "title": "Dividend FUND", "transaction_type": "dividend",
 "line_items": [{"account_name": "Funds", "amount": 30.00, "cleared": true, "details": "Regular AMC", "match": "new",
                 "security": {"symbol": "FUND", "shares": 25, "price_per_share": 1.2}},
                {"account_name": "Dividends", "amount": -30.00}]}
```

- [ ] **Step 1: Write the failing tests**, with the file's `fixture()` and `importJSON`

`A reinvested dividend is stored as Banktivity does`, with the JSON above:
```swift
#expect(transaction.transactionType == "Dividend")
#expect(transaction.lineItems.count == 2)
#expect(funds.amount == 30)
#expect(funds.runningBalance == 0)                 // the account's cash doesn't move
#expect(dividends.amount == -30)
// stored: pShares 25, pAmount -30, pIncome 30, pPricePerShare 1.2, pCommission 0,
//         pPriceMultiplier 1, pDistributionType 3
// pIncomeCategoryLineItemID is the pUniqueID of the Dividends line
// the holding of FUND is 25 higher, and getTrades gives shares 25, amount -30
```
`A reinvested dividend whose figures disagree is refused`: nothing is created for each of
- `shares` without `price_per_share`, and the other way round
- shares of 0 or less
- an amount of 31.00, which isn't 25 x 1.2
- a category line of -29.00
- no category line, or a second line in a bank account
- a `fee`, or an `income` beside the shares

The existing tests of dividends, sales and purchases stay unchanged.

- [ ] **Step 2: Run them.** `swift test --filter TransactionImportInvestmentTests`. Expected: the first fails with "has no shares, price or fee".
- [ ] **Step 3: Implement.** Only type `dividend` can have shares. All other lines have to be categories and add up to minus the amount. Use the rounding that trades already have.
- [ ] **Step 4: Update the help** (the example above, introduced by "reinvested"), README and changelog. Run `make test`: all pass.
- [ ] **Step 5: Commit.** `Import a reinvested dividend`

### Task 2: the config and the rows

**Files** (in `~/projects/banktivity-sync`, package `org.lolobored.banktivitysync`):
- Create: `service/investment/policy/RoyalLondonTransactionRow.java`, `RoyalLondonTransactionTable.java`
- Modify: `model/config/Account.java` (`transactionFunds`), `service/config/impl/ConfigValidationServiceImpl.java`, `model/config/KnownSite.java`, `service/investment/policy/PolicyTrade.java` (`Kind.REINVESTED_DIVIDEND`), `PolicyRows.java`, `FundTransactionTable.java` (its `Result` becomes a shared `PolicyTransactions`), `README.md`, `banktivity-sync.json.sample`
- Test: `service/investment/policy/RoyalLondonTransactionTableTest.java`, `ConfigValidationServiceImplTest`

**Interfaces:**
- Produces:
```java
public record RoyalLondonTransactionRow(
    String date, String fund, String type, String amount, String price, String units) {}

/** What a policy's table gives. */
public record PolicyTransactions(
    List<PolicyTrade> trades, List<String> toCheck, List<String> problems) {}

public final class RoyalLondonTransactionTable {
  public static PolicyTransactions read(
      Account policy, List<RoyalLondonTransactionRow> rows, LocalDate today);
}
Map<String, String> Account.getTransactionFunds();   // never null
/** Whether its investment accounts are policies, which get no bank transactions. */
boolean KnownSite.hasPolicies();                     // GREAT_EASTERN and ROYAL_LONDON
```
`paysDividendsElsewhere()` stays true for Great Eastern only. `PolicyTrade.price` is in pounds.

- [ ] **Step 1: Write the failing table tests**, with today = 2027-01-02, `transactionFunds` `Example Growth` → `EXGR`, account `Example Pension`

| Row (date, fund, type, amount, price, units) | Expected |
|---|---|
| `31/12/2026`, `Example Growth`, `Regular AMC`, `30.00`, `120.00`, `25.000` | dividend, 2026-12-31, 25.000 units at 1.2000, 30.00 |
| the same with `Transfer AMC`, `Regular PSA`, `Transfer PSA`, `regular amc` | a dividend each |
| `1,234.56`, `120.00`, `1,028.800` | read: thousands |
| `30.00`, `93.60`, `32.051` | read: 29.9997 is within the rounding |
| `Regular Switch`, known fund, positive or negative figures | nothing, in no list |
| `Regular Contribution`, known fund | one `toCheck` with the type, fund, date and amount |
| two rows of `Example New Fund`, one of them a switch | one problem, with the fund's name and `transactionFunds` |
| amount `31.00` for 25 x 1.20, or `-30.00` | one problem |
| date `31/02/2026`, an empty cell | one problem each |
| 60 days old, then 61 days old | read, then nothing in any list |
| an unknown fund or type, 61 days old | nothing in any list |
| a policy number in any cell | in no problem and no `toCheck` |

- [ ] **Step 2: Write the failing config tests**
  - Royal London with `banktivityAccount` and `transactionFunds` is accepted.
  - With `banktivityAccount` but no `transactionFunds`: one problem naming `transactionFunds`, without the policy's number.
  - `transactionFunds` without `banktivityAccount`, or at another site: a problem.
  - An empty name or symbol, and a symbol Banktivity doesn't have: the same problems as for `funds`.
  - `importFrom` or `loanAccount` at Royal London: a problem, as at Great Eastern.
- [ ] **Step 3: Run them.** `./gradlew test --tests '*RoyalLondonTransactionTableTest' --tests '*ConfigValidation*'`. Expected: compilation fails.
- [ ] **Step 4: Implement.** The rounding allowed is `0.01 + 0.00005 * units + 0.0005 * price in pounds`. The unknown fund is checked before the type. `PolicyRows.symbols` takes the map to look in.
- [ ] **Step 5: Document** `transactionFunds`, `banktivityAccount` at Royal London and the checks in the README and the sample config. Run the tests of Step 3 and `*FundTransactionTableTest`. Expected: PASS.
- [ ] **Step 6: Commit.** `Understand the transactions of a Royal London policy`

### Task 3: read the tab

**Files:**
- Modify: `service/sites/prices/pages/RoyalLondonFundPage.java`, `service/sites/prices/PolicyPrices.java`, `RoyalLondonService.java`, `GreatEasternService.java`
- Test: `FundPagesTest`, `PolicyPricesTest`

**Interfaces:**
- Consumes: Task 2.
- Produces: `RoyalLondonFundPage.readTransactions(LocalDate from): List<RoyalLondonTransactionRow>`. The `transactions` argument of `PolicyPrices.read` becomes `Function<Account, PolicyTransactions>`, null at a site without any, so that each site brings its own table.

- [ ] **Step 1: Write the failing tests**
  - Page: a row's six texts are returned. Titles without rows give an empty list after the wait, with a warning. No table throws, with `Transactions` in the message. The start date is typed as `dd/MM/yyyy` before *Refresh* is clicked.
  - A date field or *Refresh* button that can't be found: the rows shown are still read, with a warning.
  - `PolicyPrices`: a Royal London policy with a `banktivityAccount` returns trades. Without one, or with `--only=prices`, the tab isn't opened. When the tab fails, the prices are kept with one problem. The next policy is read from the list again.
- [ ] **Step 2: Run them.** `./gradlew test --tests '*sites*'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Only screenshots were seen, so nothing relies on an id. Stay in `frameBody`. The tab is the element whose own text is `Transactions`, whatever its case, among those whose id starts with `MemDetsTabHeader`, otherwise among all. The table is the one with a header row that has `date`, `fund`, `type`, `amount`, `price` and `units` in cells of their own, compared without spaces and case. Columns are found by title, as the info icon has a cell without one. `Date from` is the first text input after that label, and *Refresh* the button, input or link with that text or value. Wait for a row or the end of the wait, as the Great Eastern page does, and leave the frame at the end as `extractFunds` does.
- [ ] **Step 4: Check the scripts in a real Chrome** on invented pages in the scratchpad: headers in `th` or `td`, the icon column with and without a cell, rows in another table than the titles, a layout table around, no row, no table.
- [ ] **Step 5: Run** `./gradlew test --tests '*sites*'`. Expected: PASS.
- [ ] **Step 6: Commit.** `Read the transactions of Royal London policies`

### Task 4: plan and write them

**Files:**
- Modify: `service/investment/InvestmentEntry.java`, `InvestmentPlanner.java`, `TradeComparison.java`, `model/banktivity/NewTransaction.java`, `service/banktivity/BanktivityWriter.java`, `impl/BanktivityCliServiceImpl.java`
- Test: `InvestmentPlannerTest`, `BanktivityCliServiceImplTest`, `ImportPlanTest`, `DirectImporterTest`

**Interfaces:**
- Produces:
```java
// InvestmentEntry: ReinvestedDividend(reference, type, date, amount > 0, symbol, units, price)
// NewTransaction.Security gets a last component: boolean reinvested
static Security Security.reinvested(String symbol, BigDecimal units, BigDecimal price);
boolean BanktivityWriter.canImportReinvested();      // the import help contains "reinvested"
```

- [ ] **Step 1: Write the failing tests**
  - Nothing in Banktivity: one `Ready`, `Dividend EXGR`, line amount 30.00, `reinvested`, category `Investment Income`.
  - Banktivity has 25 units for -30.00 of `exgr`, 5 days away: nothing is created. 6 days away: created.
  - Two rows of the same day, 30.00 and 15.00, and only the first in Banktivity: one created, for 15.00.
  - Same units, amount one cent away: not created, and counted as left out in the summary.
  - `importAll` writes the JSON of Task 1, with `"account_id"` for the category.
  - A dividend whose category isn't found fails alone with a clear message, as a fee does.
  - Undoing one whose `transactions get` shows 30.00 and -30.00 deletes it. `created.jsonl` lines without `reinvested` can still be read and undone.
  - The plan's table shows its units, price and category.
- [ ] **Step 2: Run them.** `./gradlew test --tests '*investment*' --tests '*banktivity.impl*' --tests '*DirectImporterTest' --tests '*ImportPlanTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** In `TradeComparison`, a reinvested dividend adds units, as a purchase does. `typeOf` returns `dividend` for a `reinvested` security before looking at the units.
- [ ] **Step 4: Run the tests of Step 2.** Expected: PASS.
- [ ] **Step 5: Commit.** `Plan the reinvested dividends of a policy`

### Task 5: put them in a run

**Files:**
- Modify: `BanktivitySyncApplication.java`, `service/directimport/DirectImporter.java` (`whyNotReady`), `SyncRun.java` (summary text), `README.md`
- Test: `BanktivitySyncApplicationTest`, `DirectImporterTest`

**Interfaces:**
- Produces: `DirectImporter.whyNotReady(Set<KnownSite> sitesWithPolicies)`, in place of the boolean: Great Eastern needs `canImportIncome` and `canImportFees`, Royal London `canImportReinvested`.

- [ ] **Step 1: Write the failing tests**
  - A run with only Royal London creates its dividends, and a second run finds them and creates nothing.
  - A dry run lists them and writes nothing.
  - An unknown fund is a problem in the summary, and the other funds' dividends are created.
  - A Royal London policy's account isn't one to pair transfers with, and a bank credit with its number goes through the import rules.
  - Each site's missing CLI support is refused only when that site has a policy with a `banktivityAccount`.
  - The summary says `Policy transactions: N not created, to check by hand`.
- [ ] **Step 2: Run them.** `./gradlew test --tests '*BanktivitySyncApplicationTest' --tests '*DirectImporterTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** `banktivityAccounts` leaves out the sites with `hasPolicies()`. `policies`, which is about dividend credits, keeps `paysDividendsElsewhere()`.
- [ ] **Step 4: Update the README**: the site table, `--only`, *Investment accounts* (types, switches by hand, changed fund names, 60 days), the startup checks and the package table.
- [ ] **Step 5: Run** `./gradlew clean build`. Expected: PASS.
- [ ] **Step 6: Commit.** `Import the reinvested dividends of Royal London policies`

### Task 6: try it and release it

- [ ] **Step 1:** Final review of both branches, one round of fixes.
- [ ] **Step 2:** On a copy of the vault, import an invented dividend with the new CLI. Compare every column with one made by hand, check the account's cash and units, then undo with the real jar: the row counts are back. Delete the copy.
- [ ] **Step 3:** With the user's agreement: merge and push `banktivity-cli`. Wait until its latest release has `reinvested` in the import help.
- [ ] **Step 4:** The user does a dry run from a trial folder whose config has the new fields. Expected: every dividend of the last 60 days is recognised, and no type or fund is unknown. Otherwise fix and repeat.
- [ ] **Step 5:** With the user's agreement: add the fields to the live config, PR, merge when CI's conclusion is `SUCCESS`, release.
- [ ] **Step 6:** After the next month end, compare the created entries with last month's.
