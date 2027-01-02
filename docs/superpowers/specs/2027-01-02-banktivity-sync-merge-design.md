# banktivity-sync: one project for transactions and prices

Status: approved 2027-01-02.

## Why

`bank-statements` (`download-ofx`) and `quote-downloader` (`download-quotes`) are nearly always run
one after the other. Both log in to OCBC, so each round needs two push approvals, and the second
login reads a Holdings page the first one already had open. Great Eastern and Royal London are
logged in to for prices only, although their sessions could also give transactions.

## Goals

- One command, `banktivity-sync`, with one login per site and per run.
- A site's session can deliver transactions, prices, or both.
- One config file, organised by site, where each fund and account is written once.
- Nothing that works today is lost: duplicate detection, dry run, undo, holdings comparison,
  pending prices, OTP codes read from Messages.

## Non-goals

- Transactions from Great Eastern and Royal London. They are steps 2 and 3, each with its own
  design once their transaction pages have been looked at. This step only makes room for them.
- Changes to `banktivity-cli`.
- Undoing prices. `--undo-import` keeps deleting transactions only.

## Anti-goals

- Creating a transaction twice, or importing into the wrong account, because of the config change.
- Losing a site's prices because its transactions failed, or the reverse.

## Approaches

1. **Rename `bank-statements` and move the quotes code in (picked).** It has the harder half:
   duplicate detection, import plan, undo, investment accounts. History, releases and issues stay,
   and GitHub redirects the old URL.
2. A new repository. Everything has to move, and history and releases are left behind, for the same
   result.
3. Two programs with a shared library. Still two processes and two browsers, so still two logins,
   unless a browser session is handed over between them, which is fragile.

## Config: `banktivity-sync.json`

It replaces `banks.json` and `quotes.json`, in the same folder. A new name lets the old files stay
untouched until the switch is verified.

```jsonc
{
  "ocbc": {
    "bitwarden": "OCBC",
    "accounts": [
      { "id": "360 Account",        "type": "debit",  "banktivityAccount": "ocbc savings" },
      { "id": "OCBC Cashback Card", "type": "credit", "banktivityAccount": "ocbc cashback" },
      {
        "id": "Wealth Portfolio - 1234567890-1",
        "type": "investment",
        "banktivityAccount": "ocbc funds",
        "loanAccount": "ocbc loan",
        "importFrom": "2027-01-01",
        "funds": { "Example Income Fund": "exmpl" }
      }
    ]
  },

  "uob": {
    "bitwarden": "UOB",
    "accounts": [ { "id": "123-456-789-0", "banktivityAccount": "uob current" } ]
  },

  // prices only: no banktivityAccount
  "great eastern": {
    "bitwarden": "Great Eastern",
    "otp": { "sender": "GE-LIFE", "keyword": "One-Time Password" },
    "accounts": [
      { "id": "0123456789", "type": "investment",
        "funds": { "GreatLink Example Fund": "glex" } }
    ]
  },

  // no login and no accounts: ticker -> Banktivity symbol
  "yahoo": { "funds": { "D05.SI": "d05.si" } }
}
```

### The rules to remember

- The file is organised by site, and a site is logged in to once.
- `id` is what the site itself calls the account: its number, or for OCBC its name on the dashboard.
- **`banktivityAccount` means: import this account's transactions.**
- **`funds` means: write these funds' prices.** It gives Banktivity's symbol for each fund name.

An account can have both. Step 2 will then only need a `banktivityAccount` and an `importFrom` added
to the Great Eastern accounts.

### Fields

| Site | | |
|---|---|---|
| `bitwarden` | yes, for a site with a login | Bitwarden item. `username`/`password` still work instead |
| `accounts` | yes, except `yahoo` | |
| `funds` | `yahoo` only | Symbol by ticker |
| `otp` | no | `sender` and `keyword` of the SMS, as today's `otpSender` and `otpKeyword` |
| `enabled` | no | Default `true` |
| `url`, `waitTime` | no | Override the site's defaults, which are now in the code |
| `statementsDirectory` | `revolut` only | As today |
| `securityCode`, `securityPin` | no | As today, normally from Bitwarden |

| Account | | |
|---|---|---|
| `id` | yes | See above |
| `type` | OCBC and investment accounts | `debit`, `credit` or `investment`, in any case |
| `banktivityAccount` | yes, except for a prices-only investment account | |
| `funds` | `investment` | Symbol by fund name |
| `importFrom` | `investment` with a `banktivityAccount` | As today |
| `loanAccount` | the same, for OCBC | As today |
| `currency`, `dateTolerance`, `descriptionSimilarity` | no | As today |

### What goes away

| Old field | Why |
|---|---|
| `connectionUrl` | One value per site, now a default |
| `banktivitySuffix` | From the OFX file names. Banktivity accounts are named directly now |
| `dedup` | Already ignored |
| `accountName` | It becomes OCBC's `id`. OCBC's `accountId` was only an internal label |
| `fundName`, a fund's `currency` | Only used in logs and a warning |
| `portfolioName` | It is the account's `id` |
| `multiplier` | Never read |
| OCBC in `quotes.json` | Its funds are already listed in the investment account |

Comments and trailing commas stay allowed. Duplicate keys become an error: JSON would otherwise
silently keep the last of two sites or funds with the same name. One login per site is a deliberate
limit of this layout; a second login at the same bank would need a new field.

### Startup check

Every problem is listed before any browser opens, as today. On top of the current checks:

- an unknown field, named with its site
- every symbol, OCBC's included, must exist in Banktivity. The message lists Banktivity's symbols
- an account with neither `banktivityAccount` nor `funds`, or a site with nothing to do
- `funds` at the wrong level
- an old-format file (a JSON array): the message points to the README's conversion table

## Running

```
banktivity-sync                       everything
banktivity-sync --only=prices         no transactions
banktivity-sync --only=transactions   no prices
banktivity-sync --dry-run             reports only, nothing written to Banktivity
```

- All other options of both programs stay, with the same names. `--sequential` and `--otp-file` now
  apply to every site. The script always passes `--otp-messages`.
- `--only` also decides which sites are opened: `--only=prices` doesn't log in to UOB, and at OCBC
  it goes straight to the Wealth Portfolio. Any value other than these two is an error.
- Credentials are only read for the sites that will be opened. Today a disabled bank with a wrong
  Bitwarden item stops the run.
- Date options (`--date`, `--days`, `--monthly`, `--month`) apply to transactions only.
- Banktivity open: a run with transactions stops before any login, as now. `--only=prices` runs,
  then asks to quit Banktivity or keeps the prices as pending, as now.
- The dry run adds a "Prices" section to `import-plan.md`: symbol, old price, new price, and
  unchanged ones. It leaves the pending file alone.

## How it works

```
check config -> read credentials -> open the sites in parallel, one browser each
   -> each site returns { statements, prices, problems }
   -> transactions: filter, duplicates, plan, import, compare holdings   (existing code)
   -> prices: pending + new, drop unchanged, write                       (existing code)
   -> one summary
```

**Site interface.** One method: given the browser, the site's config, a download folder and what is
wanted, it returns a `SiteResult` with statements, prices and problems. `BankGenericService` and
`QuoteProviderService` extend it with a default method that wraps what they return today, so the 7
other banks and the 3 price sites need no rewrite. Only OCBC implements it directly.

**OCBC.** One login, then debit and credit accounts, then each investment account:

1. Open the Holdings tab and read it. `readHoldings()` already returns every figure, so the price is
   the one labelled `Last price (SGD)`, beside the `Quantity` that is already used.
2. Keep the prices at once, before opening the Transactions tab. A failure there loses no price.
3. Read the transactions, if the account has a `banktivityAccount`.

A failure in the debit or credit accounts is recorded as a problem and the investment accounts are
still tried. `quote-downloader`'s OCBC login and fund pages are deleted, not moved. Its explicit wait
for the dashboard is kept, with a 300 second budget for the push approval. It is separate from
`waitTime`, so a broken page doesn't take 5 minutes to fail.

**Fund names.** A configured name is the full name the site shows, compared without regard to case
and spacing, at every site: there are no partial matches, as a sold fund's name could match a similar
one. A configured fund missing from the page is a problem for that fund only, listing the names on
the page: today it fails the whole site, which would happen at OCBC as soon as a fund is sold. A fund
held in two accounts is written once; two different prices for a symbol on a day are a problem, and
neither is written.

**Transactions before prices.** Creating a trade may write its own price for that day, so the scraped
price has to come last.

**Independent writes.** Prices are written even if the import fails or every bank failed, and the
reverse. Pending prices go in on any run that includes prices. Ctrl-C during the scraping writes
nothing.

**Exit code.** Non-zero when the import fails, as today, or when every opened site failed. Pending
prices alone are a warning.

**Banktivity access.** One wrapper. The price commands (`securities list`, `securities prices`,
`securities import-prices`) move into the existing Banktivity service, which marks `import-prices` as
a write. The second `BanktivityCli` class goes. So do the duplicate Bitwarden service and
`ChromeUserAgent`.

**Browsers.** Starting a browser moves out of the application class into a factory holding each kind
of site's options: the banks' with a download folder, the price sites' as they are in
`quote-downloader`, and the hidden automation markers for OCBC. `OpenBrowsers` handles closing them
on Ctrl-C for every site. Chrome's driver comes from Selenium Manager. WebDriverManager isn't moved:
`bank-statements` dropped it because it kept a stale version after Chrome updates.

**Dependencies.** Only `sqlite-jdbc` is added, to read Messages.

## Names

| | |
|---|---|
| Repository, Gradle project, jar | `banktivity-sync` |
| Script | `banktivity-sync`, from `download-ofx`. Runs Java `25-amzn` from SDKMAN, as `download-quotes` does |
| Package | `org.lolobored.banktivitysync` |
| Versions | The current sequence goes on |

The release workflow publishes the new jar and script. The build workflow moves from Java 17 to 25,
like the release one. `bank-statements`' import copies (`banktivity-imports/`) and
`pending-prices.json` keep their place and format, so undo and pending prices survive the switch.

## Order of work

Each step builds and passes its tests.

1. Rename the package, project, jar and script. Nothing else in that commit.
2. New config format and startup check, for the banks only.
3. Extract the browser factory and add the site interface. No change in behaviour.
4. Move in the price code and its tests, and merge the Banktivity wrapper.
5. OCBC prices from the Holdings tab. Delete the old OCBC price pages.
6. `--only`, prices in the dry run, and the single summary.
7. README, sample config and the conversion table.

Work happens on a branch. GitHub's rename comes just before the first release, not earlier.

## Switching over

The installed `download-ofx` updates itself by looking for `bank-statements-*.jar`. Once a release
without that file exists, it stops with an error, so it must not be run between steps 3 and 6.

1. Write `banktivity-sync.json` from the two old files, by hand, and check it with the user.
2. With the branch's build, do a dry run on the same day as a normal run of the old tools. Compare
   the prices with those just written, and check that no known transaction shows up as new.
3. Rename the GitHub repository, merge and release.
4. Install the new script and jar in the same folder.
5. Do one real run, and check transactions, prices and holdings in Banktivity.
6. Remove the two old scripts, jars and configs, and archive `quote-downloader` on GitHub.

**Going back:** until step 6 the old jars and configs are still there. Run
`java -jar bank-statements-<version>.jar --json=banks.json` directly, which skips the script's
update. `download-quotes` keeps working throughout.

Renaming the repository, releasing, archiving and deleting files are each confirmed with the user
first.

## Tests

Existing tests of both projects move along and keep passing. New ones:

- config: each rule above, an old-format file, duplicate keys, a prices-only account
- OCBC: prices taken from holdings rows; transactions failing with prices kept; cash accounts
  failing with the wealth account still read; a configured fund no longer held
- `--only`: which sites are opened, and which credentials are read
- order and independence: transactions before prices, and either one failing
- dry run: no write command reaches the CLI, and the pending file is unchanged
- the fake CLI runner sees `import-prices` as a write and everything else as read-only

Not testable without the live sites: that one OCBC session serves cash accounts, holdings and
transactions in turn. It already does so today, minus reading the price. Step 2 of the switch covers
it.

## Left to the builder

Class names, how the application class is split, log wording, and the summary's layout.

## Calls made while writing, to check

- The config is renamed to `banktivity-sync.json`, with `bitwarden` and `id` as shorter names.
- One login per site.
- A fund missing from a page no longer fails the whole site.
- Login addresses move into the code.
- The old config isn't converted automatically. There are only two files, converted once.
