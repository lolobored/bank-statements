# Bank Statements

## Origin

This Java application automatically scrapes account statements from bank websites, converts them to OFX format, and merges them into a single file ready to import into [Banktivity](https://www.banktivity.com).

This became a necessity when Banktivity and its provider (Yodlee) decided to **not** implement PSD2 and Open Banking standards, leaving users with no automated import option.

## Supported banks

| Bank | Region | Format |
|------|--------|--------|
| [Credit Mutuel](https://www.creditmutuel.fr) | FR | CSV (scraped) |
| [AMEX](https://www.americanexpress.com/uk) | UK | CSV (scraped) |
| [Metrobank](https://www.metrobankonline.co.uk) | UK | CSV (scraped) |
| [Comm Bank](https://www.commbank.com.au) | AU | CSV (scraped) |
| [Westpac](https://www.westpac.com.au) | AU | CSV (scraped) |
| [UOB](https://www.uob.com.sg) | SG | XLS (scraped) |
| [OCBC](https://www.ocbc.com) | SG | CSV (scraped) |
| [Revolut](https://www.revolut.com) | Multi | CSV (manual download) |

## Requirements

- **Java 17+** — any distribution works. [SDKMAN](https://sdkman.io) is recommended (a `.sdkmanrc` is provided); if installed, `download-ofx` automatically picks the latest Java version in SDKMAN. Otherwise it uses whatever `java` is on your `PATH`.
- **Google Chrome** — default browser for scraping (Firefox and Safari also supported)
- **[Bitwarden CLI](https://bitwarden.com/help/cli/)** (`bw`) — optional, required only if managing credentials via Bitwarden
- **[GitHub CLI](https://cli.github.com)** (`gh`) — optional, required only for `download-ofx --update`
- **[banktivity-cli](https://github.com/david00769/banktivity-swift-mcp)** — optional, required only for accounts that set `banktivityAccount` (see [Duplicate detection against Banktivity](#duplicate-detection-against-banktivity))

## Configuration

The application is driven by a JSON file defining the banks and accounts to process. A complete `banktivity.json.sample` is provided at the root of the repository — copy it to your desired location and fill in your credentials.

### Bank-level parameters

| Name | Required | Description |
|------|----------|-------------|
| `name` | yes | Bank identifier. One of: `metro`, `amex`, `credit mutuel`, `comm bank`, `westpac`, `uob`, `ocbc`, `revolut` |
| `connectionUrl` | yes | Login page URL |
| `username` | no | Login username (omit if using Bitwarden) |
| `password` | no | Login password (omit if using Bitwarden) |
| `securityCode` | no | AMEX only — card security code required at login |
| `securityPin` | no | Metro only — 8-digit security PIN |
| `bitwardenItemName` | no | If set, credentials are fetched from this Bitwarden item instead of the fields above |
| `enabled` | no | Set to `false` to skip this bank without removing it from the config. Defaults to `true` |
| `statementsDirectory` | no | Revolut only — directory where manually downloaded Revolut CSVs are stored (files are deleted after processing) |
| `accounts` | yes | List of accounts. See below |

### Account-level parameters

| Name | Required | Description |
|------|----------|-------------|
| `accountId` | yes | Account number as it appears on the bank website |
| `accountName` | no | OCBC only — account name used to identify the account on the website |
| `type` | no | OCBC only — `DEBIT` or `CREDIT` |
| `banktivitySuffix` | no | 4-character suffix appended to the account number in the OFX. Banktivity shows only the last 4 characters of an account number, so this makes it easy to identify accounts at a glance |
| `currency` | no | ISO 4217 currency code (e.g. `EUR`, `CHF`, `SGD`). Overrides the bank's default currency. Set this when a bank holds accounts in multiple currencies |
| `dedup` | no | Set to `true` to enable fuzzy duplicate detection for this account. Disabled by default |
| `banktivityAccount` | no | Name of the matching account in Banktivity. With `dedup: true`, duplicates are checked against the transactions already in Banktivity instead of the `tx-history` file. See [Duplicate detection against Banktivity](#duplicate-detection-against-banktivity) |

### Sample configuration

```json
[
  {
    "name": "credit mutuel",
    "connectionUrl": "https://www.creditmutuel.fr/fr/authentification.html",
    "bitwardenItemName": "Credit Mutuel",
    "accounts": [
      { "accountId": "4352432423", "banktivitySuffix": "cmeu" },
      { "accountId": "3534643234", "currency": "CHF", "banktivitySuffix": "cmch" },
      { "accountId": "325346573",  "currency": "GBP", "banktivitySuffix": "cmgb" }
    ]
  },
  {
    "name": "ocbc",
    "connectionUrl": "https://internet.ocbc.com/internet-banking/digital/web/sg/cfo/login/login",
    "bitwardenItemName": "OCBC",
    "accounts": [
      { "accountId": "501-234567-001", "accountName": "360 Account",             "type": "DEBIT",  "banktivitySuffix": "ocbc" },
      { "accountId": "5500-0000-0000-1234", "accountName": "OCBC Cashback Card", "type": "CREDIT", "banktivitySuffix": "cash" }
    ]
  },
  {
    "name": "revolut",
    "statementsDirectory": "/Users/username/Downloads/revolut-statements",
    "accounts": [
      { "accountId": "revolut-gbp", "banktivitySuffix": "rgbp" },
      { "accountId": "revolut-eur", "banktivitySuffix": "reur" }
    ]
  }
]
```

### Currency defaults

Each bank has a hardcoded default currency. Override it per account with the `currency` field.

| Bank | Default | Notes |
|------|---------|-------|
| Metro | GBP | |
| AMEX | GBP | |
| Credit Mutuel | EUR | Override per account for CHF or GBP sub-accounts |
| Comm Bank | AUD | |
| Westpac | AUD | |
| UOB | SGD | |
| OCBC | SGD | Applies to both debit and credit accounts |
| Revolut | auto | Read from the CSV column header — no override needed |

### Comments

`banks.json` accepts `//` and `/* … */` comments and trailing commas, so an account or bank can be switched off by commenting it out:

```json
"accounts": [
  { "accountId": "501-234567-001", "accountName": "360 Account", "type": "DEBIT" },
  // Not used yet:
  // { "accountId": "4000-0000-0000-5678", "accountName": "OCBC PREMIER VISA INFINITE CREDIT CARD", "type": "CREDIT" },
]
```

For OCBC this also stops the account being scraped, since only listed accounts are opened.

### Configuration check

Before any browser opens or any MFA prompt is sent, the configuration of every **enabled** bank is checked. If anything is wrong, the run stops and lists every problem it found, for example:

- an unknown bank `name`, a bank without `accounts`, or an account without `accountId`
- OCBC accounts without `accountName` or `type`, or Revolut without `statementsDirectory`
- a `type` other than `DEBIT`/`CREDIT`, a `currency` that isn't an ISO 4217 code, a negative `dateTolerance`, or a `descriptionSimilarity` outside (0, 1]
- the same account listed twice
- `banktivityAccount` set without `"dedup": true`
- a `banktivityAccount` that doesn't exist in Banktivity (the error lists the Banktivity account names), or Banktivity that can't be read when an account needs it

Disabled banks (`"enabled": false`) aren't checked, so a half-configured bank can stay in the file.

## Bitwarden integration

Credentials can optionally be stored in Bitwarden instead of the JSON config file. Set `bitwardenItemName` on a bank entry to the name of the corresponding item in your Bitwarden vault. The following fields are mapped:

| Bitwarden field | Bank config field |
|-----------------|-------------------|
| Login → Username | `username` |
| Login → Password | `password` |
| Custom field `securityPin` | `securityPin` (Metro) |
| Custom field `securityCode` | `securityCode` (AMEX) |

Banks without `bitwardenItemName` continue to use plain credentials from the JSON file — the two approaches can be mixed freely.

### Self-hosted Bitwarden / Vaultwarden

If you run your own Bitwarden-compatible server (e.g. [Vaultwarden](https://github.com/dani-garcia/vaultwarden)), point the CLI at it before logging in:

```bash
bw config server https://your-vaultwarden-url.com
```

### First-time login

Run this once in your terminal. It requires an interactive session so it must be run directly in your terminal app, not through a script:

```bash
bw login
```

## `download-ofx` — setup and automation

`download-ofx` is a wrapper script that handles everything in one command: it unlocks Bitwarden if needed, picks the right Java, and runs the jar. It is the recommended way to run the application.

Each run writes `downloaded.ofx` to `~/Downloads`. Add `--reports` to also write two reports to the same folder (off by default):

- `dedup-report.md`: per account, what goes into the OFX and what was skipped as a duplicate (see [Dedup report](#dedup-report)).
- `import-plan.md`: what a direct import would create in Banktivity, with the payee and category chosen for each transaction. It's a dry run, and nothing is written to Banktivity (see [Import plan](#import-plan-dry-run)).

### First-time setup

Download the latest `bank-statements-<version>.jar` and `download-ofx` from the [Releases page](https://github.com/lolobored/bank-statements/releases) into the same directory, then:

```bash
# Make the script executable
chmod +x download-ofx

# Place your banks.json in the same directory
cp /path/to/your/banks.json ~/banktivity/banks.json
```

The script expects `banks.json` and the jar to live alongside it.

### Daily usage

```bash
# Current month — headless Chrome (default)
./download-ofx --monthly

# From a specific date
./download-ofx --date=2024-01-01

# Last 30 days
./download-ofx --month

# Also write dedup-report.md and import-plan.md
./download-ofx --monthly --reports
```

### Browser selection

Chrome and Firefox run headless (no visible window). Safari runs in a visible window and is useful as a fallback when a bank's login flow doesn't behave correctly in headless mode. Pass `--headed` to show the Chrome/Firefox windows (useful for debugging).

**OCBC** is bot-protected (Akamai) and answers the `HeadlessChrome` user-agent and automated browsers with an "Access Denied" page. With Chrome, OCBC still runs headless but with the automation markers hidden (`navigator.webdriver`, the "controlled by automated test software" switch) and a regular Chrome user-agent built from the installed Chrome's major version (read via `Google Chrome --version`). If that version can't be read, or with Firefox, OCBC falls back to a visible window. If OCBC starts blocking the headless browser again, `--headed` brings back the visible-window behaviour.

The matching driver (chromedriver / geckodriver) is resolved automatically by Selenium Manager on every run, based on the browser version currently installed, and cached under `~/.cache/selenium`. No manual driver install is needed, and browser auto-updates are picked up immediately (a driver/browser version mismatch can make bank logins fail, e.g. UOB rejecting an approved push notification).

```bash
# Headless Chrome (default)
./download-ofx --monthly

# Headless Firefox
./download-ofx --monthly --browser=firefox

# Visible Safari window — fallback
./download-ofx --monthly --browser=safari

# Visible Chrome windows (debugging, or if OCBC blocks headless again)
./download-ofx --monthly --headed
```

### Keeping up to date

The script updates itself automatically on every run. If the [GitHub CLI](https://cli.github.com) (`gh`) is installed and authenticated, it checks for a newer jar on GitHub Releases, downloads it, removes the old one, and then proceeds with the run as normal. If `gh` is not available or there is no network, it silently skips the check and runs with whatever jar is already present.

**Development builds:** to try a version that isn't released yet, copy its `bank-statements-<version>-SNAPSHOT.jar` (from `./gradlew bootJar`) next to the script. It is used instead of the newest release as long as its version is later. Once a release with that version or later is downloaded, the script uses the release and deletes the development build.

### Automation

Because MFA approval is required (OCBC and UOB send push notifications to your phone), the script cannot run fully unattended. However, you can streamline the process by scheduling a reminder that pre-unlocks the vault and launches the script ready for you to approve.

**macOS — run manually on a schedule**

The simplest approach on macOS is a shell alias or a calendar reminder. When you want to run:

```bash
# Unlock vault once, then run
export BW_SESSION=$(bw unlock --raw)
./download-ofx --monthly
```

**macOS — launchd (runs at login or on a schedule)**

Create `~/Library/LaunchAgents/com.banktivity.download.plist`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>com.banktivity.download</string>
  <key>ProgramArguments</key>
  <array>
    <string>/Users/username/banktivity/download-ofx</string>
    <string>--monthly</string>
  </array>
  <!-- Run on the 1st of every month at 09:00 -->
  <key>StartCalendarInterval</key>
  <dict>
    <key>Day</key>
    <integer>1</integer>
    <key>Hour</key>
    <integer>9</integer>
    <key>Minute</key>
    <integer>0</integer>
  </dict>
  <key>StandardOutPath</key>
  <string>/tmp/banktivity.log</string>
  <key>StandardErrorPath</key>
  <string>/tmp/banktivity.log</string>
</dict>
</plist>
```

Load it with:

```bash
launchctl load ~/Library/LaunchAgents/com.banktivity.download.plist
```

> **Note:** The launchd job will prompt for your Bitwarden master password when it runs. Make sure your vault is unlocked beforehand, or run the script manually when you are at your machine to approve the MFA notifications on your phone.

## Running directly

For advanced use or scripting without the wrapper:

```bash
java -jar bank-statements-<VERSION>.jar --json=<path/to/config.json> --output=<output/dir> [options]
```

### Options

| Option | Description |
|--------|-------------|
| `--json=<path>` | Path to the JSON configuration file **(required)** |
| `--output=<dir>` | Directory where `downloaded.ofx` will be written **(required)** |
| `--monthly` | Only include transactions from the 1st of the current month |
| `--month` | Only include transactions from the last 30 days |
| `--days=<n>` | Only include transactions from the last `n` days |
| `--date=<yyyy-MM-dd>` | Only include transactions on or after this date |
| `--browser=<name>` | Browser to use: `chrome` (default, headless), `firefox` (headless), `safari` (visible window — useful as fallback) |
| `--headed` | Show the Chrome/Firefox browser windows instead of running headless |
| `--screenshots=<dir>` | Directory where error screenshots are saved on scraping failure. Defaults to `~/Downloads` |
| `--history=<dir>` | Directory for the fuzzy-dedup history files. Defaults to `<output>/tx-history` |
| `--banktivity-cli=<path>` | Path to `banktivity-cli`. Defaults to `~/.local/bin/banktivity-cli` if it exists, otherwise `banktivity-cli` on the `PATH` |
| `--rules-report=<file>` | Don't scrape: write a read-only report on Banktivity's import rules instead. See [Import rules report](#import-rules-report) |
| `--rules-since=<yyyy-MM-dd>` | With `--rules-report` or `--import-plan`: learn from transactions since this date. Defaults to 6 months ago |
| `--import-plan=<file>` | Dry run of a direct import: write what would be created in Banktivity, with payee and category, to this file. Nothing is written to Banktivity. See [Import plan](#import-plan-dry-run) |
| `--direct-import` | **Writes to Banktivity**: create the new transactions there instead of putting them in the OFX. See [Direct import](#direct-import) |
| `--undo-import` | **Writes to Banktivity**: delete what the last direct import created. Nothing is downloaded |
| `--import-backups=<dir>` | Where a direct import copies the vault first. Defaults to `banktivity-imports` next to the JSON file |
| `--dedup-report=<file>` | Write a Markdown report of every duplicate-detection decision to this file. See [Dedup report](#dedup-report) |
| `--banktivity-vault=<path>` | Banktivity `.bank8` vault to read. Defaults to the CLI's own choice (`BANKTIVITY_FILE_PATH`, or the single Banktivity 10 vault) |

If none of the date options are provided, all available transactions are downloaded.

### Fuzzy duplicate detection

Duplicate detection is **opt-in per account** — set `"dedup": true` on any account entry to enable it. Accounts without this flag have their transactions imported as-is, with no history written or read.

When enabled, each run checks new transactions against a persisted history (one JSON file per account under `tx-history/`). Matching runs in two passes:

1. **Pass 1 — exact date:** every transaction in the download is first matched against history on exact date + fuzzy description: substring, or Jaro-Winkler ≥ 0.85 on the labels as they are or with their words sorted (banks sometimes reorder the parts of a description). All exact-date matches are claimed before any fuzzy-date matching starts, so a re-downloaded transaction can never steal the history entry that belongs to a same-day neighbour.

2. **Pass 2 — fuzzy date:** transactions that found no exact match are then matched against remaining history entries within ±5 days (configurable per account with `dateTolerance`), using the same description check.

In each pass, pairs are assigned globally, best first: closest date, then most similar label (identical, then substring, then highest similarity), then oldest transaction. So two same-amount, same-day lines with similar labels (OCBC's "360 SALARY BONUS" and "360 INSURE BONUS") each keep their own match. A line without any description (e.g. an OCBC card cash rebate) matches on amount and date alone, and only when nothing better is available.

**Choosing `dateTolerance`:** a wide tolerance catches a bank that moves a transaction's date between downloads, but it can also pair a new purchase with an older identical one (the same coffee every other day). If an account's dates never move, as with OCBC card statements, set `"dateTolerance": 0`.

A matched transaction is suppressed from the output and replaced by its original (first-seen) version, preserving the stable date and label. This prevents Banktivity duplicates when a bank initially posts a transaction with a pending description or an approximate date that later settles to a slightly different value.

Per-account tuning in your JSON config:

```json
{
  "accountId": "32432432",
  "banktivitySuffix": "metr",
  "dedup": true,
  "dateTolerance": 7,
  "descriptionSimilarity": 0.80
}
```

To reset the history for an account (e.g. after a fresh Banktivity import), delete the corresponding `<accountNumber>.json` file inside the `tx-history/` directory.

### Duplicate detection against Banktivity

Instead of a history file, an account can be checked against what is already in Banktivity. Add `banktivityAccount` (the account's name in Banktivity) next to `"dedup": true`:

```json
{
  "accountId": "501-234567-001",
  "banktivitySuffix": "ocbc",
  "dedup": true,
  "banktivityAccount": "ocbc-savings"
}
```

For that account, each run:

1. Reads the Banktivity account's transactions from the earliest to the latest downloaded date, widened by `dateTolerance`, with [banktivity-cli](https://github.com/david00769/banktivity-swift-mcp).
2. For each line whose amount equals a downloaded amount, reads the bank's original description from its import record (`line-items source`). The description is compared with that text, not with the payee Banktivity renamed it to. Manual entries have no import record, so their title is used, unless the account's line has a memo: that's where a transaction created by this app keeps the bank's description. The transaction's note is never read, since it holds your own notes.
3. Runs the same two-pass matching as above, and **drops** every downloaded transaction already in Banktivity. Only new transactions go into `downloaded.ofx`, so Banktivity's import rules still assign payees and categories.

Notes:

- **Read-only.** Every CLI call runs with `BANKTIVITY_STORE_READ_ONLY=1`, and Banktivity may stay open.
- **No history file** is read or written for these accounts.
- **If Banktivity can't be read** (CLI missing, account name wrong, no access to the vault), the error is logged and every transaction of that account is kept.
- **macOS asks for permission** the first time a process reads Banktivity's vault folder. If the run comes from launchd, grant access when prompted (see banktivity-cli's *Granting access on macOS*).
- **Check before trusting it:** do a dry run with `--dedup-report` (see below) and review the decisions before importing.
- **Install banktivity-cli** from its [releases](https://github.com/david00769/banktivity-swift-mcp/releases) into `~/.local/bin`. That's where this app looks first, since launchd jobs don't have it on their `PATH`.

### Dedup report

`--dedup-report=<file>` writes a Markdown file showing what duplicate detection decided for every account, so you can review it before importing `downloaded.ofx`:

- **Summary table:** for each account, the mode (Banktivity, tx-history or off), with how many transactions were downloaded, how many go into the OFX, and how many matched.
- **Would be created:** the transactions that go into the OFX. In Banktivity mode, a transaction gets a ⚠ warning when Banktivity has a line with the same amount within 10 days that the matching didn't accept. That's the place to look for an **extra** (duplicate) transaction.
- **Skipped: already in Banktivity** (or *Matched in history*): each downloaded transaction next to the entry it matched. A pair that isn't really the same transaction means a **missed** one.
- **In Banktivity but not in this download:** Banktivity lines in the matching window that matched nothing. Usually transfers entered from the other account, manual entries, or lines outside the download. One that's the same as a *Would be created* line means a missed match.

For a dry run that leaves your real files alone, point `--output` (and `--history`, if you use tx-history) at a scratch folder and don't import the resulting OFX:

```bash
java -jar bank-statements-<VERSION>.jar --json=~/banks-test.json --output=/tmp/dry-run \
  --history=/tmp/dry-run/tx-history --monthly --dedup-report=/tmp/dry-run/dedup-report.md
```

Banktivity is only ever read, so a dry run never changes the vault.

### Import rules report

Banktivity's import rules (a pattern on the bank's description that applies a payee and category) are what make imports land with the right payee and category. `--rules-report=<file>` checks how well they work on your recent imports, and what to change so you edit fewer transactions by hand. It reads the accounts that set `banktivityAccount` in your config. Nothing is scraped and **nothing is changed in Banktivity**.

```bash
java -jar bank-statements-<VERSION>.jar --json=~/banks.json --rules-report=/tmp/rules-report.md
```

For each imported line since `--rules-since` (default: 6 months ago), it compares the rules that match the bank's description with the payee and category the transaction has now. The report has:

- **A summary per account:** how often a rule set the final payee and category, set the payee but the category was changed, set a payee that was changed, or matched nothing.
- **1. Rules whose default category is out of date:** the payee is right, but at least 60% of 3+ transactions were given another category. Changing the template's category would have saved those edits.
- **2. Lines with no rule that could get one:** lines no rule matches that were always given the same payee and category, with a proposed pattern (the start their descriptions share, cut before the first digit). There's a warning if the pattern would also match lines with another payee.
- **3. Rules whose payee is always renamed** (3+ times).
- **4. Payees whose category varies:** no category reaches 60%, so a rule can't fix it (e.g. a taxi app used for work and personal trips).
- **5. Other lines with no rule.**

Reading the bank's description costs one banktivity-cli call per line. They run 8 at a time, so six months of three accounts take about 15 seconds.

### Import plan (dry run)

The next step is for this app to create the new transactions in Banktivity itself, with payee and category, instead of writing an OFX to import. Until that exists, `--import-plan=<file>` shows what it **would** create. The OFX is still written as usual, and **nothing is written to Banktivity**.

```bash
./download-ofx --monthly --reports  # writes import-plan.md and dedup-report.md to ~/Downloads
java -jar bank-statements-<VERSION>.jar --json=~/banks.json --output=~/Downloads --monthly \
  --import-plan=~/Downloads/import-plan.md
```

It covers accounts with `banktivityAccount` and `"dedup": true`, and lists the transactions left after duplicate detection. For each one, payee and category are chosen this way:

1. **Your import rules**, the way Banktivity applies them: the rule's template gives payee and category. If several rules with different payees match, the template used most often is chosen. If none matches, the rules are tried on a past line made of the same words in another order, since OCBC changes the order between downloads.
2. **Corrected by what you did since `--rules-since`** (default: 6 months), the same analysis as the [Import rules report](#import-rules-report): a category you usually change the rule's to, a payee you always rename it to, the account a transfer rule's lines went to.
3. **With no rule:** a pattern learned from lines that were always given the same payee and category. Otherwise the bank's text becomes the payee, with no category ("Unknown").

A transaction is marked ⚠ to review, with the reason, when the choice is uncertain:

- the learned category was kept less than 80% of the time, or the category varies
- the rule's last 10 uses mostly went another way (a change of habit)
- several rules match, or the template is a split
- no rule matches, or the pattern was learned from fewer than 3 lines
- it's a transfer whose other side wasn't found (see below)

**Transfers between your accounts** would be created once, as one transaction with a line in each account. The plan lists them in their own section:

- **Both sides downloaded:** two transactions are paired when they're in different accounts with the same currency, have opposite amounts, are at most 3 days apart, and the rules recognise both as transfers (or one as a transfer to the other's account). The nearest dates are paired first.
- **Other side already in Banktivity:** when a transfer was entered from the other account, the late side is listed under *Transfers already in Banktivity* and would not be created again.
- **Not sure:** nothing is guessed. The transaction stays in its account's list with a ⚠ when several matches are equally near, when only the amounts suggest a transfer, when the other side isn't there yet or its account isn't downloaded, or when creating it would count a transfer twice.

Transfers between accounts in different currencies aren't paired.

**Scheduled transactions** are recognised when a download has the same amount and payee as a schedule's latest revision in Banktivity (for transfers, the same amount is enough). The schedule's payee and category are used, without review. A scheduled transfer still goes through the pairing above. Matches are listed under *Scheduled transactions*. The date and account aren't checked, because banktivity-cli doesn't report when a schedule is next due or which account it belongs to by name, so an ended schedule can match too. The schedule itself isn't changed: its occurrence stays due in Banktivity.

A [direct import](#direct-import) tags every transaction it creates `to-review`, and logs the ones marked ⚠ with the reason. A back-test on real data (learning from July–October, predicting November–December, 430 lines) gave the final payee and category for 88% of transactions. About 78% weren't flagged, and 96% of those were right. Most remaining misses were a habit change that no history can predict.

### Direct import

With `--direct-import`, new transactions are created in Banktivity, so there's no OFX to import:

```bash
./download-ofx --direct-import
./download-ofx --undo-import     # changed your mind: delete what the last import created
```

**Close Banktivity first.** banktivity-cli refuses to change a vault that's open.

It covers accounts with `banktivityAccount` and `"dedup": true`, and creates what the [import plan](#import-plan-dry-run) describes:

1. The vault is copied to `banktivity-imports/<date and time>/`, next to `banks.json`. The last 10 imports are kept. Without a copy, nothing is written.
2. Each new transaction is created with its payee and category and tagged `to-review`. The bank's description goes in the memo of the account's line, where duplicate detection finds it on the next run.
3. A transfer between two downloaded accounts becomes one transaction. One from the last 3 days whose other side isn't there yet is left for a later run. After that it's created on its own, without a category.

**`downloaded.ofx` gets whatever wasn't created:** other accounts, accounts whose duplicates couldn't be checked, and the rest of the import if it stops on an error, such as Banktivity being open. If nothing is left, no OFX is written and the previous one is deleted.

Good to know:

- Each transaction takes about 1.5 seconds to create, so a month can take a few minutes.
- When a rule's template is a split, such as a salary with several categories, the transaction gets no category: split it in Banktivity.
- Created lines aren't marked as cleared, unlike those Banktivity imports.
- Two categories with the same name are told apart by income or expense. If that isn't enough, the transaction gets no category.
- Scheduled transactions aren't changed: skip the occurrence in Banktivity.
- An undo keeps a transaction whose amount, account or memo you changed since. What it deletes is downloaded again next time.
- The copy holds your financial data. Prefer `--undo-import` to putting a copy back: if you sync with iCloud, restoring an old vault can conflict with it.

### Examples

```bash
# All available transactions, headless Chrome
java -jar bank-statements-<VERSION>.jar --json=~/banks.json --output=~/Downloads

# Current month, headless Firefox
java -jar bank-statements-<VERSION>.jar --json=~/banks.json --output=~/Downloads --monthly --browser=firefox

# From a specific date, visible Safari window
java -jar bank-statements-<VERSION>.jar --json=~/banks.json --output=~/Downloads --date=2024-01-01 --browser=safari
```

## Building from source

```bash
./gradlew bootJar
```

This produces a self-contained jar in `build/libs/`.

## Code architecture

All bank scrapers use the **Page Object Model (POM)** pattern. Each logical page or workflow on a bank website has its own class under `service/scrapers/pages/<bank>/`. These classes:

- Declare all CSS selectors and XPaths as named `private static final By` constants
- Expose only high-level actions (`login()`, `downloadCsv()`, etc.)
- Contain no business logic — just DOM interaction

The service impls (`service/scrapers/impl/`) are thin orchestrators (~30-55 lines each) that wire page objects together and pass results to the conversion layer. When a bank changes its UI, only the relevant page object needs updating — the service impl stays untouched.

| Bank | Page objects |
|------|-------------|
| OCBC | `OCBCLoginPage`, `OCBCAccountsOverviewPage`, `OCBCDebitTransactionsPage`, `OCBCCreditTransactionsPage` |
| AMEX | `AmexLoginPage`, `AmexActivityPage` |
| CommBank | `CommBankLoginPage`, `CommBankAccountsPage`, `CommBankTransactionsPage` |
| Westpac | `WestpacLoginPage`, `WestpacExportPage` |
| CreditMut | `CreditMutLoginPage`, `CreditMutDownloadPage` |
| Metro | `MetroLoginPage`, `MetroSecurityPage`, `MetroAccountsPage` |
| UOB | `UOBLoginPage`, `UOBAccountsPage`, `UOBTransactionsPage` |

## Account detection

Account numbers and types are detected automatically during scraping. The `accounts` section in the JSON is only needed for `banktivitySuffix` (and for OCBC where the account name and type are needed to navigate the website).

| Bank | Account ID source | Account type |
|------|-------------------|--------------|
| Metrobank | Sort code + account number from the webpage | Detected from account icon (card = credit) |
| AMEX | From the download statement CSV page | Always `CREDIT CARD` |
| Revolut | From the CSV filename (e.g. `Revolut-GBP-Statement*.csv` → `revolut-gbp`) | Always `DEBIT` |
| Comm Bank | Account number from the webpage | Always `DEBIT` |
| Westpac | Account number from the webpage | Always `DEBIT` |
| Credit Mutuel | From the CSV filename | Always `DEBIT` |
| UOB | Matched against the account number (spaces and dashes ignored) or account name shown on the dashboard | Always `DEBIT` |
| OCBC | Matched against `accountName` in JSON config | Set by `type` in JSON config |

**UOB:** downloads the *Download as Excel* statement from the account's Transactions section once per account (clicking the Transactions tab first when UOB shows the narrow tabbed layout), using UOB's default period (last 60 days, so it always covers the current and previous month). Approve the push notification on your phone when prompted; the optional "Money lock" promotion is dismissed automatically and a "logged out" page (login detected elsewhere) is handled by logging in again. UOB's login form sometimes fails to load and leaves a blank page; the page is then reloaded automatically (up to 3 attempts).
