# banktivity-sync Merge Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn `bank-statements` into `banktivity-sync`, which downloads transactions and fund prices with one login per site and writes both into Banktivity.

**Architecture:** Every site implements `SiteService` and returns a `SiteResult` (statements, prices, problems). `SiteRunner` runs the sites in parallel. The existing transaction pipeline and the price sync from `quote-downloader` then write independently, transactions first. OCBC prices come from the Holdings tab that is already being read.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Selenium 4.55.0, Jackson 2.23.1, Lombok, JUnit 5 with AssertJ, Gradle wrapper, bash.

**Spec:** `docs/superpowers/specs/2027-01-02-banktivity-sync-merge-design.md`

Paths: `P` = `src/main/java/org/lolobored/banktivitysync`, `T` = `src/test/java/org/lolobored/banktivitysync`, `Q` = `../quote-downloader/src/main/java/org/lolobored/quotedownloader`, `QT` = its `src/test` counterpart. `Q` and `QT` are copied from, never changed.

## Global Constraints

- Branch `feature/banktivity-sync`. No push, GitHub rename, merge, release, archive or deletion of the user's files without asking the user first (all in Task 9).
- Before any Gradle command: `source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn`.
- The pre-commit hook runs Spotless and `git add -u`, so every tracked change goes into the commit. Add new files by name.
- The repository is public: tests, samples and docs only use invented accounts, references, funds and amounts.
- `README.md` is updated in the same task as any user-visible change.
- The only new dependency is `org.xerial:sqlite-jdbc:3.55.0.0`. WebDriverManager is not brought over.
- Package `org.lolobored.banktivitysync`; Gradle project, jar, script and repository `banktivity-sync`; config file `banktivity-sync.json`.
- `pending-prices.json` and `banktivity-imports/` keep their format and their place next to the config.
- Tests never open a browser, a real vault or the network.
- Baseline: 236 tests pass here and 89 in `quote-downloader`. A test may only disappear with the code it covers.

## Review Focus

1. A site shows `-`, `N/A` or `0.00` as a fund's price: that fund is reported and nothing is written for it, as a price of 0 would value the holding at 0. (Task 5)
2. An OCBC `id` typed with other spaces, hyphens or case than the dashboard still opens the account. (Task 3)
3. `--only prices`, `--only=` or `--only=price`: an error before any login, never a full run. (Task 7)
4. Ctrl-C while the sites are being read: neither transactions nor prices are written. (Task 7)
5. The update can't be downloaded (no network, or a release without the expected file): the script runs the installed version instead of stopping. (Task 1)

## File Structure

| File | Responsibility |
|---|---|
| `P/BanktivitySyncApplication.java` | Options, startup checks, wiring. Renamed from `BankStatementsApplication` |
| `P/model/config/Site.java`, `Account.java` | The config of one site (was `Bank`) and one account |
| `P/model/config/KnownSite.java` | The supported sites, with their default URL, wait and browser profile |
| `P/service/config/ConfigReader.java`, `ConfigException.java` | JSON text to `Site` list |
| `P/service/browser/BrowserFactory.java`, `BrowserProfile.java`, `OpenBrowsers.java` | Starting and closing browsers |
| `P/service/sites/SiteService.java`, `SiteResult.java`, `Wanted.java`, `Only.java`, `SiteRunner.java` | What a site is asked for, what it returns, running them |
| `P/service/prices/FundPrice.java`, `FundRow.java`, `FundMatcher.java`, `PriceSyncService.java`, `PendingPrices.java`, `PriceChange.java` | From prices read on a page to Banktivity |
| `P/service/otp/*` | Moved from `quote-downloader` |
| `P/service/sites/prices/*` | Yahoo, Great Eastern and Royal London, with their pages |
| `P/SyncRun.java` | Order and independence of the two writes |

Existing packages `service/scrapers`, `service/conversion`, `service/dedup`, `service/rules`, `service/directimport` and `service/investment` stay where they are.

---

### Task 1: Rename the project

**Files:**
- Rename: `src/{main,test}/java/org/lolobored/bankstatements` → `.../banktivitysync`, `BankStatementsApplication(Test).java` → `BanktivitySyncApplication(Test).java`, `download-ofx` → `banktivity-sync`
- Modify: `settings.gradle`, `.github/workflows/release.yml`, `.github/workflows/build.yml`, `README.md`

**Interfaces:**
- Produces: package `org.lolobored.banktivitysync`, class `BanktivitySyncApplication`, script `banktivity-sync`.

- [ ] **Step 1: Rename with `git mv`, then replace `org.lolobored.bankstatements` and `BankStatementsApplication` in every Java file.** `rootProject.name = 'banktivity-sync'`.
- [ ] **Step 2: Update the workflows.** `release.yml` publishes `build/libs/banktivity-sync-*.jar` and `banktivity-sync`. `build.yml` uses Java `25`, distribution `corretto`.
- [ ] **Step 3: Update the script.** `REPO="lolobored/banktivity-sync"`; jar names `banktivity-sync-*`; Java from `~/.sdkman/candidates/java/25-amzn` when that folder exists, otherwise `current`, otherwise the `PATH`. It still reads `banks.json` until Task 3.
- [ ] **Step 4: Make a failed update harmless.** When `gh release download` of the jar fails, print `Could not update to <tag>, keeping the installed version.` and go on. The old jar is only removed after a successful download.
- [ ] **Step 5: Check the script without network access to releases**

Run, with `S` a new folder in the scratchpad holding the script, an empty `banktivity-sync-2027.1.9.jar`, and a `bin/` with fake `gh` (prints `2099.1.1` for `release view`, exits 1 for `release download`), `bw` (prints `{"status":"unlocked"}`) and `java` (prints its arguments):
`PATH="$S/bin:$PATH" HOME="$S" bash "$S/banktivity-sync"`
Expected: the message of Step 4, then the fake `java` line naming `banktivity-sync-2027.1.9.jar`, exit code 0.

- [ ] **Step 6: Replace the names in `README.md`**, leaving the "Origin" section's history intact.
- [ ] **Step 7: Run `./gradlew clean test bootJar`.** Expected: BUILD SUCCESSFUL, 236 tests, `build/libs/banktivity-sync-2027.1.10-SNAPSHOT.jar` exists. `git grep -n bankstatements` finds nothing outside `docs/`.
- [ ] **Step 8: Commit** `refactor: rename bank-statements to banktivity-sync`

---

### Task 2: Price commands in the Banktivity service

**Files:**
- Modify: `P/service/banktivity/BanktivityService.java`, `BanktivityWriter.java`, `impl/BanktivityCliServiceImpl.java`
- Create: `P/model/banktivity/Security.java`, `StoredPrice.java`, `ImportResult.java` (copied from `Q/model/banktivity`)
- Test: `T/service/banktivity/impl/BanktivityCliServiceImplTest.java`

**Interfaces:**
- Produces, in `BanktivityService`: `List<Security> securities()`, `Optional<StoredPrice> latestPrice(String symbol, LocalDate date)`
- Produces, in `BanktivityWriter`: `ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices)`, `static boolean isVaultOpen(BanktivityException e)` (message contains `currently open`)
- Records: `Security(String symbol, String name, String currency)`, `StoredPrice(LocalDate date, BigDecimal price)`, `ImportResult(int imported, int updated, int skipped)`

- [ ] **Step 1: Carry over the tests of `QT/service/banktivity/BanktivityCliTest.java`** that cover these three commands and `isVaultOpen`, using this test class's `configured(runner)`. Its vault lookup tests are dropped: this class already has its own. Add:

```java
@Test
void onlyThePriceImportIsAWrite() {
  assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "import-prices"))).isTrue();
  assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "list"))).isFalse();
  assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "prices"))).isFalse();
}
```

- [ ] **Step 2: Run `./gradlew test --tests '*BanktivityCliServiceImplTest'`.** Expected: compilation fails on the missing methods.
- [ ] **Step 3: Implement.** Same CLI arguments as `Q/service/banktivity/BanktivityCli.java`, `--update-existing` included, through the existing `call(...)`. Add `securities import-prices` to `WRITES`. Delete the temporary CSV whatever happens.
- [ ] **Step 4: Run the same command.** Expected: PASS. Fakes of the two interfaces in other tests get the new methods, throwing `UnsupportedOperationException`.
- [ ] **Step 5: Commit** `feat: read and import security prices through the Banktivity service`

---

### Task 3: The new config

**Files:**
- Rename: `P/model/config/Bank.java` → `Site.java`
- Create: `P/model/config/KnownSite.java`, `P/service/config/ConfigReader.java`, `P/service/config/ConfigException.java`, `T/service/config/ConfigReaderTest.java`
- Modify: `P/model/config/Account.java`, `ConfigValidationService(Impl).java`, `StatementsFilterService(Impl).java`, `BitwardenService(Impl).java`, every scraper using `Bank`, `BanktivitySyncApplication.java`, `banktivity-sync`, `README.md`
- Replace: `banktivity.json.sample` → `banktivity-sync.json.sample`. Delete the unused `src/main/resources/sample.json`
- Test: `ConfigValidationServiceImplTest`, `BitwardenServiceImplTest`, `BanktivitySyncApplicationTest`, `TransactionDeduplicationServiceImplTest`, `OCBCInvestmentServiceImplTest`

**Interfaces:**
- Consumes: `BanktivityService.securities()`
- Produces:
  - `ConfigReader.read(String json) throws ConfigException` → `List<Site>`, in file order, **without the disabled sites**, whose content isn't read at all
  - `ConfigException.problems()` → `List<String>`
  - `Site`: `getName()`, `getBitwarden()`, `getUrl()`, `getWaitTime()` (both already resolved to the defaults), `getUsername()`, `getPassword()`, `getSecurityCode()`, `getSecurityPin()`, `getStatementsDirectory()`, `getOtp()` → `Otp(String sender, String keyword)` or null, `getAccounts()` and `getFunds()`, never null
  - `Account`: `getId()`, `getType()` (upper case), `getBanktivityAccount()`, `getLoanAccount()`, `getImportFrom()`, `getFunds()` (`Map<String,String>`, never null), `getCurrency()`, `getDateTolerance()`, `getDescriptionSimilarity()`, `importsTransactions()` (has a `banktivityAccount`)
  - `KnownSite.find(String name)` → `Optional<KnownSite>`, with `key()`, `url()`, `waitTime()`, `hasLogin()`
  - `ConfigValidationService.validate(List<Site> sites)` → `List<String>`
  - `StatementsFilterService.filterStatements(List<Statement>, LocalDate)`

`KnownSite` values (wait in seconds):

| Key | Default URL | Wait | Login |
|---|---|---:|---|
| `metro`, `amex`, `credit mutuel`, `comm bank`, `westpac`, `uob`, `ocbc` | the `connectionUrl` in today's `banktivity.json.sample` | 60 | yes |
| `great eastern` | `https://uip.greateasternlife.com/econnect-new/#/login` | 120 | yes |
| `royal london` | `https://loading.royallondon.com/` | 45 | yes |
| `revolut`, `yahoo` | none | 60 | no |

- [ ] **Step 1: Write `ConfigReaderTest`.** `read(json)` calls the reader; `problems(json)` returns the exception's problems.

```java
@Test
void readsSitesInOrderWithTheirDefaults() throws Exception {
  List<Site> sites = read("""
      { // comment
        "uob": {"bitwarden": "UOB", "accounts": [{"id": "1", "banktivityAccount": "uob current"},]},
        "yahoo": {"funds": {"D05.SI": "d05.si"}},
      }""");
  assertThat(sites).extracting(Site::getName).containsExactly("uob", "yahoo");
  assertThat(sites.get(0).getUrl()).startsWith("https://pib.uob.com.sg/");
  assertThat(sites.get(0).getWaitTime()).isEqualTo(60);
  assertThat(sites.get(1).getFunds()).containsExactly(entry("D05.SI", "d05.si"));
}

@Test
void urlAndWaitTimeCanBeSet() throws Exception {
  Site site = read("{\"uob\": {\"url\": \"https://example.com\", \"waitTime\": 5}}").get(0);
  assertThat(site.getUrl()).isEqualTo("https://example.com");
  assertThat(site.getWaitTime()).isEqualTo(5);
}

@Test
void typeIsAcceptedInAnyCase() throws Exception {
  assertThat(read("{\"ocbc\": {\"accounts\": [{\"id\": \"a\", \"type\": \"Debit\"}]}}")
      .get(0).getAccounts().get(0).getType()).isEqualTo(Account.DEBIT);
}

@Test
void disabledSitesAreLeftOutWhateverTheyContain() throws Exception {
  assertThat(read("{\"uob\": {\"enabled\": false, \"nonsense\": 1}}")).isEmpty();
}

@Test
void unknownFieldsAreAllReportedWithTheirSite() {
  assertThat(problems("""
      {"uob": {"bitwardenItemName": "x"}, "ocbc": {"accounts": [{"id": "1", "banktivitySuffix": "y"}]}}"""))
      .hasSize(2)
      .anyMatch(p -> p.contains("[uob]") && p.contains("\"bitwardenItemName\""))
      .anyMatch(p -> p.contains("[ocbc]") && p.contains("\"banktivitySuffix\""));
}

@Test
void aRepeatedKeyIsAnError() {
  assertThat(problems("{\"uob\": {}, \"uob\": {}}")).singleElement().asString().contains("uob");
}

@Test
void anOldFileIsRecognised() {
  assertThat(problems("[{\"name\": \"uob\", \"accounts\": []}]"))
      .singleElement().asString().contains("old format").contains("README");
}
```

- [ ] **Step 2: Adapt `ConfigValidationServiceImplTest`** to sites and to these rules, one test each. The fake Banktivity gets a `symbols` set.

| Config | Problem contains |
|---|---|
| unknown site name | `unknown site`, and the supported names |
| site with a login, neither `bitwarden` nor `username` and `password` | `"bitwarden" is required` |
| no account and no fund | `nothing to do` |
| site-level `funds` outside `yahoo` | `"funds" belongs in an account` |
| `accounts` in `yahoo` | `"accounts" isn't used` |
| account without `id` | `no "id"` |
| OCBC account without `type` | `"type" (debit, credit or investment) is required` |
| `funds` on an account that isn't `investment` | `"funds" needs "type": "investment"` |
| `investment` without `funds` | `"funds" is required` |
| other account without `banktivityAccount` | `"banktivityAccount" is required` |
| `investment` with a `banktivityAccount`, without `importFrom` | `"importFrom" is required` |
| the same at OCBC without `loanAccount` | `"loanAccount" is required` |
| `investment` with a `banktivityAccount` outside OCBC | `transactions are only supported for OCBC` |
| symbol not in Banktivity, in an account or in `yahoo` | the symbol, its fund, and Banktivity's symbols |
| two OCBC ids equal once spaces, hyphens and case are ignored | `listed twice` |

Valid, with no problem: an OCBC investment account with transactions; a prices-only investment account at `great eastern` and at `ocbc`; `yahoo` with funds; a symbol in another case than Banktivity's. Existing tests on currency, tolerance, similarity, Revolut's directory and unreadable Banktivity stay. Those on `accountName`, suffix, `dedup` and disabled banks go, as does `SUPPORTED_BANKS`' own test.

- [ ] **Step 3: Run `./gradlew test --tests '*Config*'`.** Expected: compilation fails.
- [ ] **Step 4: Implement the reader and the models.** Parse to a tree with comments, trailing commas and `STRICT_DUPLICATE_DETECTION`, then bind site by site, collecting problems. `great eastern`, `royal london` and `yahoo` are in `KnownSite` from now on; until Task 5 the application logs that they aren't available yet and skips them.
- [ ] **Step 5: Implement the validation.** `securities()` is read once, and only if a fund is configured.
- [ ] **Step 6: Adapt the users of the config.** Statements and settings are keyed by `id` alone, without a suffix. The OCBC pages get `AccountUtils.getCleanedAccount(account.getId())`. Add to `BanktivitySyncApplicationTest` a check that the ids `360 Account`, `360-account` and `360ACCOUNT` give the same cleaned name. Bitwarden is only asked for the sites returned by the reader.
- [ ] **Step 7: Write the sample and switch the script to `banktivity-sync.json`.** The sample is the spec's example plus one entry for each other bank. Add a test that reads the sample from the project folder with `ConfigReader` and finds all 11 sites.
- [ ] **Step 8: Rewrite the README's Configuration sections** from the spec: the rules to remember, both field tables, comments, startup check, and "Converting `banks.json` and `quotes.json`" with the old and new name of each field.
- [ ] **Step 9: Run `./gradlew test`.** Expected: PASS.
- [ ] **Step 10: Commit** `feat!: replace banks.json with banktivity-sync.json, organised by site`

---

### Task 4: Site interface, browsers and runner

**Files:**
- Create: `P/service/sites/{SiteService,SiteResult,Wanted,Only,SiteRunner}.java`, `P/service/browser/{BrowserFactory,BrowserProfile,OpenBrowsers}.java`, `P/service/prices/FundPrice.java`
- Modify: `BankGenericService.java`, `KnownSite.java`, `BanktivitySyncApplication.java`
- Test: `T/service/sites/{WantedTest,SiteRunnerTest}.java`, `T/service/browser/{BrowserFactoryTest,OpenBrowsersTest}.java`

**Interfaces:**
- Produces:

```java
public record FundPrice(String symbol, String fund, BigDecimal price, LocalDate date) {}

/** @param problems what couldn't be read, when something else could */
public record SiteResult(List<Statement> statements, List<FundPrice> prices, List<String> problems) {}

public enum Only { EVERYTHING, PRICES, TRANSACTIONS }

public record Wanted(boolean transactions, boolean prices) {
  public static Wanted of(Site site, Only only);
  public boolean nothing();
}

public interface SiteService {
  SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted) throws Exception;
}

public final class SiteRunner {
  public record Task(String site, Callable<SiteResult> download) {}
  /** problems are prefixed with "<site>: " */
  public record Outcome(List<Statement> statements, List<FundPrice> prices, List<String> problems,
                        boolean allFailed) {}
  public static Outcome run(List<Task> tasks, boolean sequential) throws InterruptedException;
}

public enum BrowserProfile { BANK, BOT_PROTECTED, PRICES, FAST_PRICES }

public class BrowserFactory {
  public BrowserFactory(Browser browser, boolean headed, String regularUserAgent);
  public WebDriver create(BrowserProfile profile, Path downloads);
  static ChromeOptions chromeOptions(BrowserProfile profile, Path downloads, boolean headed, String regularUserAgent);
  public enum Browser { CHROME, FIREFOX, SAFARI }
}
```

- `BankGenericService` extends `SiteService`. Its default `download` calls `downloadStatements` and returns its statements only. The 8 banks' classes don't change.
- `KnownSite.profile()`: `BOT_PROTECTED` for `ocbc`, `PRICES` for `great eastern` and `royal london`, `FAST_PRICES` for `yahoo`, otherwise `BANK`.

- [ ] **Step 1: Write `WantedTest`.** `Wanted.of` is true for transactions when an account `importsTransactions()`, and for prices when the site or an account has funds, each limited by `only`:

| Site | `EVERYTHING` | `PRICES` | `TRANSACTIONS` |
|---|---|---|---|
| `uob` with an account | (true, false) | nothing | (true, false) |
| `ocbc` with cash and wealth accounts | (true, true) | (false, true) | (true, false) |
| `great eastern`, prices only | (false, true) | (false, true) | nothing |
| `yahoo` | (false, true) | (false, true) | nothing |

- [ ] **Step 2: Move the tests.** `QT/service/scrapers/ProviderRunnerTest` → `SiteRunnerTest` and `OpenBrowsersTest`, adapted to the types above. The Chrome option tests of `BanktivitySyncApplicationTest` → `BrowserFactoryTest`, where `BANK` and `BOT_PROTECTED` replace the boolean. Add:

```java
@Test
void aPartialResultKeepsItsProblems() throws Exception {
  var outcome = SiteRunner.run(List.of(
      task("ocbc", new SiteResult(List.of(), List.of(PRICE), List.of("no transactions")))), false);
  assertThat(outcome.prices()).containsExactly(PRICE);
  assertThat(outcome.problems()).containsExactly("ocbc: no transactions");
  assertThat(outcome.allFailed()).isFalse();
}
// allFailed: true when every task threw; false when one of two did; false for no task
// PRICES: "--incognito", "--window-size=1280,900", no download prefs
// FAST_PRICES: the same, and PageLoadStrategy.NONE
```

- [ ] **Step 3: Run `./gradlew test --tests '*sites*' --tests '*browser*'`.** Expected: compilation fails.
- [ ] **Step 4: Implement.** `OpenBrowsers` is copied from `Q` and replaces `activeDrivers` and the shutdown hook. Options for `PRICES` come from `Q`'s `chromeOptions`, for `FAST_PRICES` from `YahooFinanceServiceImpl.createDriver`. Each task's thread carries its site's name, as in `ProviderRunner`.
- [ ] **Step 5: Use them in the application.** One `Map<KnownSite, SiteService>`. Sites where `Wanted.of(site, EVERYTHING).nothing()` aren't opened. `--sequential` runs one site at a time, always the case with Safari. Error screenshots stay, except when the run is being interrupted.
- [ ] **Step 6: Run `./gradlew test`.** Expected: PASS. Document `--sequential` in the README.
- [ ] **Step 7: Commit** `refactor: run every site through one interface`

---

### Task 5: Yahoo, Great Eastern, Royal London and the price sync

**Files:**
- Create from `Q`: `P/service/otp/{OtpGate,MessagesOtpReader}.java`, `P/service/prices/{PriceSyncService,PendingPrices}.java`, `P/model/banktivity/{PendingPrice,SyncSummary}.java`, `P/service/sites/prices/{YahooService,GreatEasternService,RoyalLondonService}.java`, `P/service/sites/prices/pages/` (`GreatEasternLoginPage`, `GreatEasternFundPage`, `RoyalLondonLoginPage`, `RoyalLondonFundPage`; `YahooQuotePage` is unused there and stays behind)
- Create: `P/service/prices/{FundRow,FundMatcher}.java`
- Modify: `build.gradle`, `BanktivitySyncApplication.java`, `banktivity-sync`, `README.md`
- Test: the `QT` counterparts, and `T/service/prices/FundMatcherTest.java`

**Interfaces:**
- Consumes: Task 2's price methods, `SiteService`, `FundPrice`, `Site.getOtp()`
- Produces:

```java
/** @param price null when the site shows none */
public record FundRow(String name, BigDecimal price) {}

public final class FundMatcher {
  public record Result(List<FundPrice> prices, List<String> problems) {}
  /** A configured name is the site's full name, case and spacing aside. */
  public static Result match(Map<String, String> funds, List<FundRow> rows, LocalDate date);
  /** "1,234.50" as a number; null for anything that isn't one. */
  public static BigDecimal price(String text);
}

public class PriceSyncService {
  public PriceSyncService(BanktivityService reader, BanktivityWriter writer, PendingPrices pending, BufferedReader stdin);
  public SyncSummary sync(List<FundPrice> prices);
}
public record SyncSummary(int imported, int updated, int unchanged, int pending) {}
```

- `GreatEasternFundPage.readFunds(String policyNumber)` and `RoyalLondonFundPage.readFunds(String policyNumber)` return `List<FundRow>`. Royal London's are in pounds: pence / 100, 6 decimals, `HALF_UP`. Navigation and page scripts stay as they are, except that a row whose price isn't a number is returned with a null price instead of being dropped.

- [ ] **Step 1: Write `FundMatcherTest`**, with funds `{"Example Growth": "exgr"}` unless stated:

| Rows | Expected |
|---|---|
| `EXAMPLE  growth` 1.5 | `exgr` 1.5 |
| `RLP Example Growth` 1.5 | a problem naming the fund and the names on the page, those containing it first |
| `Example Growth Plus` 2, with `Example Growth Plus` also configured | its price; `Example Growth` is a problem |
| `Example Growth` 1.5 twice | 1.5, once |
| `Example Growth` 1.5 and 2 | a problem, no price |
| `Example Growth` null, or 0 | a problem, no price |
| one of two funds missing | the other's price, and one problem |
| two configured names equal once normalized, with different symbols | a problem, no price |

and `price("1,234.50")` is `1234.50`; `price("-")`, `price("N/A")`, `price("")` and `price(null)` are null.

- [ ] **Step 2: Move the `QT` tests** `PriceSyncServiceTest`, `PendingPricesTest`, `OtpGateTest`, `MessagesOtpReaderTest` and `YahooFinanceServiceImplTest`. Symbol validation tests go, as Task 3 covers them, and so do those for funds without a symbol, which can't exist any more. Add to `PriceSyncServiceTest`: the same symbol from two accounts on the same day is imported once.
- [ ] **Step 3: Run `./gradlew test --tests '*prices*' --tests '*otp*'`.** Expected: compilation fails.
- [ ] **Step 4: Implement.** Yahoo receives its browser from the factory rather than creating one; a ticker that fails is a problem and the others go on, and the site only fails when every ticker did. Great Eastern and Royal London loop over accounts, `id` being the policy number, and match full names. Add the `sqlite-jdbc` dependency.
- [ ] **Step 5: Wire it.** Register the three services, remove Task 3's "not available yet" skip, and add `--otp-messages` and `--otp-file` with the 180 s timeout and 2 s polling they have today. The script always passes `--otp-messages`. Call `sync` after the import. In a dry run it isn't called; Task 7 adds the preview.
- [ ] **Step 6: Move the README parts** on OTP codes, price sync and the three sites from `../quote-downloader/README.md`, with the new field names.
- [ ] **Step 7: Run `./gradlew test`.** Expected: PASS.
- [ ] **Step 8: Commit** `feat: download fund prices from Yahoo, Great Eastern and Royal London`

---

### Task 6: OCBC prices from the Holdings tab

**Files:**
- Modify: `P/service/investment/InvestmentService.java`, `P/service/investment/ocbc/OCBCInvestmentServiceImpl.java`, `P/service/scrapers/impl/OCBCServiceImpl.java`, `P/service/scrapers/OCBCService.java`, `P/service/scrapers/pages/ocbc/{OCBCLoginPage,OCBCWealthPage}.java`, `README.md`
- Create: `P/service/investment/InvestmentReading.java`, `P/service/investment/ocbc/WealthSource.java`
- Test: `OCBCInvestmentServiceImplTest`, `T/service/scrapers/impl/OCBCServiceImplTest.java`

**Interfaces:**
- Consumes: `FundMatcher`, `Wanted`, `SiteResult`
- Produces:

```java
/** @param download null when the transactions weren't wanted or couldn't be read */
public record InvestmentReading(List<FundPrice> prices, InvestmentDownload download, List<String> problems) {}

public interface InvestmentService {
  InvestmentReading read(WebDriver driver, WebDriverWait wait, Account account, Wanted wanted) throws Exception;
}

/** Implemented by OCBCWealthPage, and by a fake in tests. */
interface WealthSource {
  List<List<String>> readHoldings() throws Exception;
  List<List<String>> readTransactions(LocalDate since) throws Exception;
}

// OCBCInvestmentServiceImpl
static InvestmentReading read(WealthSource page, Account account, Wanted wanted, LocalDate today) throws Exception;

// OCBCServiceImpl
interface Parts {
  List<Statement> cash() throws Exception;
  InvestmentReading investment(Account account) throws Exception;
}
static SiteResult collect(Site site, Wanted wanted, Parts parts) throws Exception;
```

- [ ] **Step 1: Write the failing tests.** In `OCBCInvestmentServiceImplTest`, add to `HOLDINGS` the row `("EXAMPLE Inc SGD-H-DIS", "Last price (SGD)", "10.1234")`:
  - `pricesComeFromTheHoldings`: symbol `EXMPL`, price `10.1234`, dated `today`
  - `aFailureInTheTransactionsKeepsThePrices`: `readTransactions` throws `IOException("x")` → the price is there, `download` is null, one problem contains `x`
  - `withoutABanktivityAccountTheTransactionsAreNotOpened`, and the same for `wanted = (false, true)`: `readTransactions` is never called and there is no problem
  - `aFundNoLongerHeldIsAProblemForThatFundOnly`
  - `pricesAreLeftOutWhenNotWanted`: `wanted = (true, false)` → no price, no problem about prices, and the download is there

  In `OCBCServiceImplTest`, with a fake `Parts`:
  - `cashFailingStillReadsTheInvestments`: one problem, prices kept
  - `pricesOnlySkipsTheCashAccounts`: `cash()` is never called
  - `aFailedInvestmentKeepsTheCashStatements`
  - `nothingReadAtAllIsAFailure`: everything throws → `collect` throws, so the site counts as failed
  - `anInterruptionIsNotAProblem`: `InterruptedException` from a part is rethrown
- [ ] **Step 2: Run `./gradlew test --tests '*OCBC*'`.** Expected: compilation fails.
- [ ] **Step 3: Implement.** A price is the figure whose label starts with `Last price`, read with `FundMatcher.price` and matched with `FundMatcher.match`. Prices are complete before `readTransactions` is called. `OCBCService` extends `SiteService` directly. An investment account without `banktivityAccount` gives no statement.
- [ ] **Step 4: Wait for the dashboard.** `OCBCLoginPage.login` logs `OCBC: approve the login on your phone`, then waits up to 300 s for the URL to contain `/cfo/dashboard`, whatever `waitTime` is.
- [ ] **Step 5: Run `./gradlew test`.** Expected: PASS. Update the README's "Investment accounts".
- [ ] **Step 6: Commit** `feat: take OCBC fund prices from the Holdings tab, in the same login`

---

### Task 7: `--only`, independent writes, dry run and summary

**Files:**
- Create: `P/SyncRun.java`, `P/service/prices/PriceChange.java`, `T/SyncRunTest.java`, `T/service/sites/OnlyTest.java`
- Modify: `Only.java`, `PriceSyncService.java`, `PendingPrices.java`, `ImportPlan.java`, `BanktivitySyncApplication.java`, `banktivity-sync`, `README.md`
- Test: `PriceSyncServiceTest`, `ImportPlanTest`, `BanktivitySyncApplicationTest`

**Interfaces:**
- Consumes: `Wanted`, `SiteRunner.Outcome`, `PriceSyncService.sync`
- Produces:

```java
// Only
public static Only of(ApplicationArguments args); // IllegalArgumentException with the message to show

/** @param before the latest price in Banktivity, null when there is none or it can't be read */
public record PriceChange(String symbol, LocalDate date, BigDecimal before, BigDecimal price, boolean unchanged) {}

// PriceSyncService: reads only, and leaves the pending file as it is
public List<PriceChange> preview(List<FundPrice> prices);

// ImportPlan
public void prices(List<PriceChange> changes);

final class SyncRun {
  @FunctionalInterface interface Step { boolean run() throws Exception; }
  /** Transactions, then prices, whatever happened to the transactions. True when both went well. */
  static boolean write(BooleanSupplier interrupted, Step transactions, Step prices);
}

// BanktivitySyncApplication
static List<Site> sitesToOpen(List<Site> sites, Only only);
```

- [ ] **Step 1: Write the failing tests.**
  - `OnlyTest`: no option → `EVERYTHING`; `--only=prices` and `--only=transactions`; an error containing `--only=prices or --only=transactions` for `--only=price`, `--only=`, `--only prices`, and both values together
  - `SyncRunTest`: the order is transactions, prices; a throwing transaction step still runs prices and gives `false`; a throwing price step gives `false`; `interrupted` true → neither runs, and `false`; becoming interrupted during the first step → the second doesn't run
  - `BanktivitySyncApplicationTest.onlyPricesOpensNoBankWithoutFunds`: from `uob`, `ocbc` with funds, `great eastern` and `yahoo`, `PRICES` gives the last three and `TRANSACTIONS` the first two
  - `PriceSyncServiceTest`: `preview` gives a new, a changed and an unchanged price, pending ones included; the fake writer fails the test on any call; an unreadable pending file is still there afterwards, under its own name
  - `ImportPlanTest`: a `## Prices` section with the columns `Security | Date | In Banktivity | New price`, `unchanged` in the last column where it applies, and no section without prices
- [ ] **Step 2: Run `./gradlew test`.** Expected: compilation fails.
- [ ] **Step 3: Implement.** `sync` and `preview` share the comparison with Banktivity's latest price.
- [ ] **Step 4: Rearrange the run**, in this order:
  1. `Only.of`, then the config and its check, before anything else. A problem ends the run with exit code 1
  2. if transactions are wanted and it isn't a dry run, `directImporter.whyNotReady()` stops the run
  3. credentials, for `sitesToOpen` only
  4. `SiteRunner.run`
  5. `SyncRun.write`. The transaction step is today's code from the currency override to `compareHoldings`, and is skipped when no site was asked for transactions. The price step is `sync`, or in a dry run `plan.prices(preview(...))`, and is skipped with `TRANSACTIONS`
  6. a dry run writes `import-plan.md` after both steps, and `dedup-report.md` only if transactions were wanted
  7. one summary: transactions created and failed; prices imported, updated, unchanged and pending; each problem on its own line
  8. exit code 1 when `write` gives false or `allFailed()`. Pending prices and partial problems don't change it

  `notDownloaded` only covers the accounts of the sites that were opened for transactions. "All banks failed" no longer throws, so pending prices still go in. `--rules-report` and `--undo-import` keep returning before all this.
- [ ] **Step 5: Run `./gradlew test`.** Expected: PASS.
- [ ] **Step 6: Document** `--only`, the dry run's prices, independence, exit codes, and that `--undo-import` leaves prices alone.
- [ ] **Step 7: Commit** `feat: add --only, and write transactions and prices independently`

---

### Task 8: Final check of the branch

**Files:**
- Modify: `README.md`, and whatever the checks find

- [ ] **Step 1: Read `README.md` from top to bottom as a new user.** One description of the tool, one list of sites with what each gives (transactions, prices), one option list, and the architecture section matching the new packages.
- [ ] **Step 2: Look for leftovers.** `git grep -nE 'banks\.json|quotes\.json|download-ofx|download-quotes|bank-statements|quote-downloader|banktivitySuffix|bitwardenItemName|connectionUrl'` only finds `docs/`, the README's origin and conversion sections, and the tests on old files.
- [ ] **Step 3: Compare the tests.** List the test methods of `quote-downloader` and of `main` that have no counterpart here. Each must be one this plan drops: vault lookup, symbol validation in `PriceSyncService`, funds without a symbol, suffix, `dedup`, `accountName`, disabled banks, supported names.
- [ ] **Step 4: Run `./gradlew clean build`.** Expected: BUILD SUCCESSFUL.
- [ ] **Step 5: Commit** `docs: describe banktivity-sync as one tool`

---

### Task 9: Switch over, with the user

Needs the user for push approvals and SMS codes. **Ask before each step marked ⚠.** Folder: `~/.perso/banktivity`.

- [ ] **Step 1: ⚠ Write `~/.perso/banktivity/banktivity-sync.json`** from `banks.json` and `quotes.json`, keeping the commented-out accounts as comments. Compare each old `connectionUrl` with the site's address in `KnownSite`, Royal London's above all, and set `url` on the site where they differ. The user checks the file. Never show its contents in a commit or a log.
- [ ] **Step 2: Dry run with the branch's jar**, on a day when the old tools ran. Build the jar first, and run with the Java of `.sdkmanrc` and a Bitwarden session:

```bash
source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn
./gradlew bootJar
export BW_SESSION=$(bw unlock --raw)
java -jar build/libs/banktivity-sync-*-SNAPSHOT.jar --json="$HOME/.perso/banktivity/banktivity-sync.json" \
  --otp-messages --dedup-report="$HOME/Downloads/dedup-report.md" --import-plan="$HOME/Downloads/import-plan.md"
```

Expected: exactly one OCBC push; every price `unchanged` or explained by a price that moved since; no transaction already in Banktivity listed as new.

- [ ] **Step 3: Dry run with `--only=prices`**, in the same terminal and at least 2 minutes after the last SMS code, as an older one could be read again. Keep `--import-plan`, to another file: `--only=prices` alone is a real run.

```bash
java -jar build/libs/banktivity-sync-*-SNAPSHOT.jar --json="$HOME/.perso/banktivity/banktivity-sync.json" \
  --otp-messages --only=prices --import-plan="$HOME/Downloads/import-plan-prices.md"
```

Expected: no UOB login, and the OCBC prices are there.
- [ ] **Step 4: ⚠ Push the branch and open the pull request.** The user merges it.
- [ ] **Step 5: ⚠ Rename the GitHub repository** to `banktivity-sync`, then `git remote set-url origin git@github.com:lolobored/banktivity-sync.git`. From here on `download-ofx` can't be used any more: it looks for a release that no longer has its jar. To go back, see Step 8.
- [ ] **Step 6: ⚠ Release** from `main`: `./gradlew release -Prelease.useAutomaticVersion=true`. Expected: the GitHub release holds `banktivity-sync-<version>.jar` and `banktivity-sync`.
- [ ] **Step 7: ⚠ Install.** Wait until the release workflow has ended well (`gh run watch`), as the release only exists then. Put both files in `~/.perso/banktivity` and make the script executable.
- [ ] **Step 8: The user does one real run** of `banktivity-sync` with Banktivity closed, then checks transactions, prices and holdings in Banktivity. To go back, run the old jar directly, from its folder:

```bash
source "$HOME/.sdkman/bin/sdkman-init.sh" && sdk use java 25-amzn
export BW_SESSION=$(bw unlock --raw)
cd "$HOME/.perso/banktivity" && java -jar bank-statements-2027.1.9.jar --json=banks.json
```

- [ ] **Step 9: ⚠ Clean up once the user is satisfied.** Remove `download-ofx`, `download-quotes`, their jars, `banks.json` and `quotes.json` from the folder, leaving the `.bak` files to the user, and archive `quote-downloader` on GitHub.
