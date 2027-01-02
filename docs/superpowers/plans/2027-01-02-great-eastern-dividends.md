# Great Eastern Dividends Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When a Great Eastern dividend is credited to a bank account, create it in Banktivity as one Dividend transaction with the right fund.

**Architecture:** `banktivity-cli` learns to import income paid into another account. In `banktivity-sync`, the Great Eastern service also returns the policy page's dividends, a Spring `DividendService` links them to the downloaded credits and adds them to the import plan, which creates the matched ones through the existing *Investment entries* path.

**Tech Stack:** Swift 6 / Core Data / Swift Testing (`banktivity-swift-mcp`); Java 25, Spring Boot, Selenium, JUnit 5, AssertJ, Mockito (`banktivity-sync`).

**Spec:** `docs/superpowers/specs/2027-01-02-great-eastern-dividends-design.md`

## Global Constraints

- Two repositories: Task 1 is in `~/projects/banktivity-swift-mcp`, Tasks 2 to 6 in `~/projects/banktivity-sync`. Branch `feature/great-eastern-dividends` in both.
- Both repositories are public: every account, policy number, fund and amount in code, tests, docs and commits is invented.
- No log, problem, note or exception message of this feature shows a policy number. Name the Banktivity account, date and amount.
- Tests never touch the real vault or a real site. Never run a write command of `banktivity-cli` against it.
- Java: `source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn` before any Gradle command.
- A change that the user sees updates `README.md` in the same commit.
- A credit matches a dividend of the same policy, amount and currency, credited 0 to 21 days after the payment date.
- Title `Dividend <symbol>`, category `Investment Income`.
- Nothing is pushed, merged or released before Task 7.

## Review Focus

1. Credit text where the policy number is inside a longer number: not that policy's credit (Task 4).
2. The page shows the same table twice (desktop and mobile layouts): one dividend, not an ambiguous pair (Task 3).
3. The collapsed section's cells have no space between the amount and the date (`50.25 SGD21 Dec 2026`): still read (Task 3).
4. A credit left out comes from a CSV downloaded by hand: the file must not be deleted (Task 5).
5. OCBC couldn't be read: no dividend is listed as expected, as it may be credited already (Task 5).

---

### Task 1: `income` in `banktivity-cli transactions import`

**Files** (in `~/projects/banktivity-swift-mcp`):
- Modify: `Sources/BanktivityLib/Repositories/TransactionImport.swift`, `Sources/BanktivityCLI/Commands/TransactionCommands.swift` (help of `Import`), `README.md` (near line 116)
- Test: `Tests/BanktivityLibTests/TransactionImportInvestmentTests.swift`

**Interfaces:**
- Produces: JSON field `security.income` (`ImportedSecurity.income: Decimal?`). The output of `transactions import --help` contains the text `"income"`, which Task 5 looks for.

- [ ] **Step 1: Write the failing tests**, with the file's `fixture()` and `importJSON`:

```swift
@Test("A dividend paid into another account is stored as Banktivity does")
// input: type dividend, 2026-12-31, lines:
//   {"account_name":"Checking","amount":50.25,"cleared":true,"details":"GIRO","match":"new"}
//   {"account_name":"Funds","amount":0,"cleared":true,"security":{"symbol":"FUND","income":50.25}}
//   {"account_id":<dividends>,"amount":-50.25}
#expect(transaction.transactionType == "Dividend")
#expect(transaction.lineItems.count == 3)
#expect(checking.runningBalance == 50.25)
#expect(funds.amount == 0)
#expect(funds.runningBalance == 0)
#expect(funds.cleared)
#expect(try stored("pIncome", f) == "50.25")
// on the security line: pDistributionType == 2; pShares, pAmount, pPricePerShare and pCommission are nil;
// pIncomeCategoryLineItemID == pUniqueID of the category's line
// the Checking line has an import record, the Funds line has none

@Test("Income paid into another account that doesn't add up is refused", arguments: [...])
// each throws and leaves no transaction:
//   Funds amount 50.25 instead of 0; income 0; income -50.25; Checking amount 50.24;
//   no Checking line; "shares":1 with income; transaction_type sell with income

@Test("Without a category line, the income points to the balancing line")
```

- [ ] **Step 2:** Run `make test-filter FILTER=TransactionImportInvestmentTests`. Expected: the new tests fail.
- [ ] **Step 3: Implement.** In `investmentBaseType`, `income != nil` takes its own branch: income type required, line amount 0, income > 0, no shares, price or fee, and the other lines in asset or liability accounts add up to the income. In `insertSecurityLine`, set only `pIncome`, `pDistributionType = 2`, `pPriceMultiplier = 1`, the security and the line. After every line is inserted, set `pIncomeCategoryLineItemID` to the `pUniqueID` of the category's line, or of the balancing line. An import without `income` stores exactly what it did.
- [ ] **Step 4:** Document the field in the command's help and the README, with the spec's JSON example (symbol `ABC`).
- [ ] **Step 5:** Run `make test`. Expected: all pass.
- [ ] **Step 6:** Commit: `Import a dividend paid into another account`.

### Task 2: Config and what a run wants

**Files:**
- Modify: `service/config/impl/ConfigValidationServiceImpl.java`, `model/config/KnownSite.java`, `BanktivitySyncApplication.java`, `README.md`, `banktivity-sync.json.sample`
- Test: `ConfigValidationServiceImplTest`, `WantedTest`, `BanktivitySyncApplicationTest`

**Interfaces:**
- Produces: `KnownSite.paysDividendsElsewhere()`: boolean, true only for `GREAT_EASTERN`.
- `Wanted.of` needs no change: a policy with a `banktivityAccount` already makes `transactions` true.

- [ ] **Step 1: Write the failing tests**
  - `aGreatEasternPolicyWithABanktivityAccount`: no problems, without `importFrom` or `loanAccount`.
  - `twoPoliciesMayShareABanktivityAccount`: no problems.
  - `aPolicyHasNoImportFromNorLoanAccount`: one problem for each, containing `only applies to an OCBC investment account`.
  - `investmentTransactionsAreOnlyForOcbc` becomes `royalLondonTransactionsAreNotSupported`.
  - `WantedTest`: a policy with both fields gives `Wanted(true, true)`; `--only=prices` gives `(false, true)`; `--only=transactions` gives `(true, false)`.
  - `BanktivitySyncApplicationTest.aPolicysAccountIsNotOneToPairWith`: `banktivityAccounts(sites)` leaves out `life insurance`, so a transfer to it made today is created in the same run.
- [ ] **Step 2:** Run `./gradlew test --tests '*ConfigValidation*' --tests '*WantedTest' --tests '*BanktivitySyncApplicationTest'`. Expected: the new tests fail.
- [ ] **Step 3:** Implement. `banktivityAccounts(List<Site>)` skips the sites where `paysDividendsElsewhere()` is true.
- [ ] **Step 4:** Update the README (account fields, *Investment accounts*, `--only`) and the sample, whose policy gets `"banktivityAccount": "life insurance"`.
- [ ] **Step 5:** Run the tests again, all pass. Commit: `Accept a Banktivity account for Great Eastern policies`.

### Task 3: Read the dividends

**Files:**
- Create: `service/dividends/DividendRow.java`, `service/dividends/PolicyDividend.java`, `service/dividends/DividendTable.java`
- Modify: `GreatEasternFundPage.java`, `GreatEasternService.java`, `RoyalLondonService.java`, `PolicyPrices.java`, `SiteResult.java`, `SiteRunner.java`
- Test: `service/dividends/DividendTableTest.java`, `PolicyPricesTest`, `FundPagesTest`, `SiteRunnerTest`

**Interfaces:**
- Produces:

```java
/** The raw texts of a row's cells. */
public record DividendRow(String fund, String method, String payment) {}

/** toString() leaves the policy number out. */
public record PolicyDividend(
    String policy, String banktivityAccount, String symbol, BigDecimal amount, String currency, LocalDate paid) {}

public final class DividendTable {
  public record Result(List<PolicyDividend> dividends, List<String> problems) {}
  public static Result read(Account policy, List<DividendRow> rows, LocalDate today);
}

// GreatEasternFundPage, on the page readFunds left open; throws when there is no such table
public List<DividendRow> readDividends();

// SiteResult and SiteRunner.Outcome get a last-but-one component: List<PolicyDividend> dividends.
// SiteResult keeps its 3-argument constructor, with no dividends.
```

- [ ] **Step 1: Write the failing tests**
  - `DividendTableTest`, with a policy whose funds are `{"GreatLink Sample Income Fund": "glsif"}`:
    - `("GreatLink  sample Income Fund", "0.50%DIRECT CREDIT", "1,050.25 SGD21 Dec 2026")` gives `glsif`, `1050.25`, `SGD`, `2026-12-21`. The same with spaces or line breaks between the parts.
    - `REINVESTMENT` rows are left out without a problem.
    - Two identical rows give one dividend.
    - An unknown fund paid 21 days ago is a problem naming the fund; paid 22 days ago, nothing.
    - A `DIRECT CREDIT` row with payment text `pending` is a problem, and the other rows are kept.
    - Neither a problem nor `PolicyDividend.toString()` contains the policy number.
  - `PolicyPricesTest`: dividends are read only for policies with a `banktivityAccount` and when transactions are wanted; when reading them fails, the prices are kept and there is one problem; with `Wanted(true, false)`, policies without a `banktivityAccount` aren't opened, and there are no prices or price problems.
  - `FundPagesTest.greatEasternDividends`: the script's maps (`fund`, `method`, `payment`) become rows; a page without the table throws a `RuntimeException` containing `Dividend/Coupon Information`.
  - `SiteRunnerTest`: the outcome has the dividends of all sites.
- [ ] **Step 2:** Run `./gradlew test --tests '*DividendTable*' --tests '*PolicyPrices*' --tests '*FundPages*' --tests '*SiteRunner*'`. Expected: fail.
- [ ] **Step 3: Implement.** The script finds each table whose header row (`th` or `td`) has cells containing `Fund Name`, `Disbursement Method` and `Payment Amount`, takes the columns from those positions, and reads `textContent`, because the section may be collapsed. Spaces and case are ignored in titles. It waits at most 10 seconds for the table; a table without rows is an empty list. Dates are parsed with `Locale.ENGLISH`. `PolicyPrices.read` gets the `Wanted` and an optional dividend reader, which is null for Royal London.
- [ ] **Step 4:** Run the tests again, all pass. Commit: `Read the dividends of Great Eastern policies`.

### Task 4: Match credits and dividends

**Files:**
- Create: `service/dividends/DividendService.java` (interface), `service/dividends/impl/DividendServiceImpl.java` (`@Service`), `service/dividends/DividendMatches.java`
- Test: `service/dividends/impl/DividendServiceImplTest.java`

The interface and its implementation follow `CategorizationService`. The implementation has no state, and its tests need no Spring context.

**Interfaces:**
- Consumes: `PolicyDividend` (Task 3).
- Produces:

```java
/**
 * What the downloaded credits are. MAX_DAYS is DividendTable's.
 *
 * @param matched the dividend of each credit that has exactly one. By identity
 * @param unclear why each other credit of a policy has none. By identity
 * @param expected paid at most MAX_DAYS ago or later, without any possible credit
 */
public record DividendMatches(
    Map<Transaction, PolicyDividend> matched,
    Map<Transaction, String> unclear,
    List<PolicyDividend> expected) {}

public interface DividendService {
  /**
   * @param policies the policies that have a Banktivity account
   * @param statements everything downloaded, before duplicate detection
   */
  DividendMatches match(
      List<Account> policies, List<PolicyDividend> dividends, List<Statement> statements, LocalDate today);
}
```

- [ ] **Step 1: Write the failing tests**, for policy `0123456789` and the text `GIRO 012345678OTHR 0123456789    GREAT EASTERN LIFE`:
  - A credit 0, 10 and 21 days after the payment matches; 22 days after or 1 day before doesn't.
  - Another amount, currency or policy doesn't match; `50.250` equals `50.25`.
  - A debit, a credit without the policy number, one with `90123456789`, and any transaction with `getInvestment() != null` are in neither map.
  - Two dividends for one credit, and two credits for one dividend: nothing matched, each credit unclear with `several possible`.
  - No dividend: unclear, with `no dividend of this amount`.
  - Two equal `Transaction` objects are kept apart.
  - A text with two policies' numbers is unclear.
  - Expected: paid 21 days ago or next week is listed; 22 days ago isn't; one with a possible credit isn't.
  - With no `DEBIT` statement among `statements`, `expected` is empty.
- [ ] **Step 2:** Run `./gradlew test --tests '*DividendService*'`. Expected: fail.
- [ ] **Step 3:** Implement, with `IdentityHashMap`. A policy number may not touch another digit.
- [ ] **Step 4:** Run again, all pass. Commit: `Match bank credits with Great Eastern dividends`.

### Task 5: Create them

**Files:**
- Modify: `model/banktivity/NewTransaction.java`, `BanktivityCliServiceImpl.java`, `BanktivityWriter.java`, `DirectImporter.java`, `DividendService.java`, `DividendServiceImpl.java`, `InvestmentPlanner.java`, `ImportPlan.java`, `BanktivitySyncApplication.java`, `README.md`
- Test: `BanktivityCliServiceImplTest`, `DirectImporterTest`, `DividendServiceImplTest`, `InvestmentPlannerTest`, `ImportPlanTest`, `BanktivitySyncApplicationTest`

**Interfaces:**
- Consumes: `DividendService.match` and `DividendMatches`, `SiteRunner.Outcome.dividends()`, the CLI's `security.income`.
- Produces:

```java
// NewTransaction.Security: a fifth component, BigDecimal income, null unless the cash goes to another
// account. The 4-argument constructor stays.
boolean BanktivityWriter.canImportIncome();           // the import help contains "\"income\""
Optional<String> DirectImporter.whyNotReady(boolean dividends);
/** Adds the credit to the plan, or holds it with a note. False when it isn't a policy's credit. */
boolean DividendService.plan(
    ImportPlan plan, String cashAccount, Transaction credit, DividendMatches matches);
/** Notes the dividends that aren't credited yet. */
void DividendService.noteExpected(ImportPlan plan, DividendMatches matches);
/** Adds a dividend whose cash stays in the investment account, such as OCBC's. */
void DividendService.planReceived(
    ImportPlan plan, String account, Transaction tx, InvestmentEntry.Dividend dividend);
// InvestmentPlanner becomes a @Service with DividendService injected. add(...) keeps its parameters, is
// no longer static, and hands InvestmentEntry.Dividend to planReceived.
void ImportPlan.hold(String banktivityAccount);       // a credit was left out of this account
Set<String> ImportPlan.getHeldAccounts();
```

- [ ] **Step 1: Write the failing tests**
  - `BanktivityCliServiceImplTest.importsADividendPaidIntoAnotherAccount`: the written file has type `dividend` and 3 lines: the credit (`cleared`, `details`, `match: new`), the policy's account (amount 0, `cleared: true`, no `details` or `match`, `security` with only `symbol` and `income`), and the category (-50.25). `importsInvestments` and the transfer tests still pass unchanged.
  - `BanktivityCliServiceImplTest.knowsWhetherTheCliCanImportIncome`.
  - `DirectImporterTest`: `whyNotReady(true)` names the missing support when `canImportIncome()` is false, and `whyNotReady(false)` ignores it; a dividend is created, then deleted by `undoLast`.
  - `DividendServiceImplTest.aMatchedCreditIsPlanned`: `Ready` on `ocbc savings`, dated the credit's day, title `Dividend glsif`, category `Investment Income`, lines `(ocbc savings, 50.25, bank text)` and `(life insurance, 0, null, Security("glsif", null, null, null, 50.25))`.
  - `InvestmentPlannerTest`: its assertions stay as they are; only how the planner is built changes. An OCBC dividend gives the same `Ready` as before: one line with the cash and the symbol, title `Dividend <symbol>`, category `Investment Income`, no income.
  - `ImportPlanTest`: the last columns show `Investment Income, fund in life insurance` for it, and never `transfer to`.
  - `BanktivitySyncApplicationTest`, with OCBC and Great Eastern mocked:
    - A matched credit is created once, and never reaches `categorizer.suggest`.
    - An unclear credit isn't created, is noted under `Not created, to check by hand: ocbc savings` with its date and amount, and its statement's source file isn't deleted.
    - A credit that duplicate detection dropped is neither created nor noted, and its dividend isn't expected.
    - Great Eastern failing leaves its credits unclear, and the other transactions are imported.
    - A dividend without a credit is noted under `Dividends expected`; with OCBC failing, it isn't.
    - Without a policy that has a `banktivityAccount`, such a credit goes through the rules as before.
    - No output contains the policy number.
- [ ] **Step 2:** Run `./gradlew test`. Expected: the new tests fail.
- [ ] **Step 3: Implement.** `importTransactions` gets `outcome.dividends()` and calls `match` on the downloaded statements once their currency is set, before the filter. The application only calls the injected `DividendService`: `fill` offers it each transaction before the categorizer. In `plan`, a matched credit becomes a `Ready`, and an unclear one a note, a warning and a `hold`. The title and the category of a dividend are written in `DividendServiceImpl` only, for both kinds. The held accounts are added to `waiting`. Notes are also logged, as the investment notes are.
- [ ] **Step 4:** Update the README: *Investment accounts* (how a dividend is matched, what is reported), *Import*, *Code architecture*.
- [ ] **Step 5:** Run `./gradlew clean build`. Expected: all pass. Commit: `Create Great Eastern dividends when they are credited`.

### Task 6: Check both halves together

**Files:** none kept; work in the scratchpad.

- [ ] **Step 1:** Build Task 1's CLI with `swift build -c release --product banktivity-cli`. Use a **copy** of a vault in the scratchpad, never the live one.
- [ ] **Step 2:** Import into the copy the JSON that Task 5's `importAll` writes, with an invented amount.
- [ ] **Step 3:** Compare its `ZSECURITYLINEITEM` and `ZLINEITEM` rows with a dividend entered by hand. Expected: the same columns are filled, distribution type 2, balance of the policy's account unchanged, bank account up by the amount.
- [ ] **Step 4:** Delete it with `transactions delete`. Expected: no row of it is left. Delete the copy.

### Task 7: Switch over (with the user)

- [ ] **Step 1:** With the user's go-ahead: push and merge Task 1's branch. Wait for the fork's new release, and check that its `transactions import --help` shows `income`.
- [ ] **Step 2:** Add `"banktivityAccount"` to the two policies in the user's config, after making a copy of it.
- [ ] **Step 3:** The user does a dry run with the branch's jar. Expected: no problem about the dividend table; recent dividends are either known or listed as expected. If the table can't be read, get the page's real structure and fix Task 3's script with a test.
- [ ] **Step 4:** Open the PR, merge only when its CI conclusion is `SUCCESS`, and release.
- [ ] **Step 5:** After the next credit, compare the created entry in Banktivity with one made by hand, and check its `--undo-import` only if the user wants to.
