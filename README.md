# banktivity-sync

## Origin

This Java application automatically downloads account statements from bank websites and creates the new transactions in [Banktivity](https://www.banktivity.com), with payee and category. It also writes fund and share prices into Banktivity's price history (see [Fund prices](#fund-prices)).

It merges two tools: `bank-statements` (`download-ofx`) for transactions and `quote-downloader` (`download-quotes`) for prices. Each site is logged in to once for both.

This became a necessity when Banktivity and its provider (Yodlee) decided to **not** implement PSD2 and Open Banking standards, leaving users with no automated import option.

## Supported sites

| Site | Name in the config | Region | Transactions | Prices |
|------|--------------------|--------|--------------|--------|
| [Credit Mutuel](https://www.creditmutuel.fr) | `credit mutuel` | FR | CSV (scraped) | |
| [AMEX](https://www.americanexpress.com/uk) | `amex` | UK | CSV (scraped) | |
| [Metrobank](https://www.metrobankonline.co.uk) | `metro` | UK | CSV (scraped) | |
| [Comm Bank](https://www.commbank.com.au) | `comm bank` | AU | CSV (scraped) | |
| [Westpac](https://www.westpac.com.au) | `westpac` | AU | CSV (scraped) | |
| [UOB](https://www.uob.com.sg) | `uob` | SG | XLS (scraped) | |
| [OCBC](https://www.ocbc.com) | `ocbc` | SG | CSV (scraped), and the Wealth Portfolio | Funds of the Wealth Portfolio |
| [Revolut](https://www.revolut.com) | `revolut` | Multi | CSV (manual download) | |
| [Great Eastern](https://www.greateasternlife.com) | `great eastern` | SG | Dividends, fund purchases and fees of your policies | Funds of your policies |
| [Royal London](https://www.royallondon.com) | `royal london` | UK | Reinvested dividends of your policies | Funds of your policies |
| [Yahoo Finance](https://finance.yahoo.com) | `yahoo` | Multi | | One price per ticker. No login |

## Requirements

- **Java 25+** — any distribution works. [SDKMAN](https://sdkman.io) is recommended (a `.sdkmanrc` is provided); if installed, `banktivity-sync` uses its `25-amzn` Java, or else its current one. Otherwise it uses whatever `java` is on your `PATH`.
- **Google Chrome** — default browser for scraping (Firefox and Safari also supported)
- **Full Disk Access** — optional, to read SMS codes from Messages (see [One-time passwords by SMS](#one-time-passwords-by-sms))
- **[Bitwarden CLI](https://bitwarden.com/help/cli/)** (`bw`) — optional, required only if managing credentials via Bitwarden
- **[GitHub CLI](https://cli.github.com)** (`gh`) — needed by `banktivity-sync` to install and update the app and `banktivity-cli`
- **[banktivity-cli](https://github.com/lolobored/banktivity-swift-mcp)** — reads and writes Banktivity's vault. It has to be this fork, as the original can't import transactions. `banktivity-sync` installs the latest build into `~/.local/bin` on every run. Without the script, take it from the fork's [releases](https://github.com/lolobored/banktivity-swift-mcp/releases)

## Configuration

The application is driven by one JSON file, `banktivity-sync.json`, with one entry per site. A complete [`banktivity-sync.json.sample`](banktivity-sync.json.sample) is provided at the root of the repository: copy it, and keep the sites and accounts you have.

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

  // prices, and the dividends of the policy
  "great eastern": {
    "bitwarden": "Great Eastern",
    "otp": { "sender": "GE-LIFE", "keyword": "One-Time Password" },
    "accounts": [
      { "id": "0123456789", "type": "investment",
        "banktivityAccount": "life insurance",
        "funds": { "GreatLink Example Fund": "glex" } }
    ]
  },

  // no login and no accounts: ticker -> Banktivity symbol
  "yahoo": { "funds": { "D05.SI": "d05.si" } }
}
```

The names of the sites are in [Supported sites](#supported-sites).

### The rules to remember

- The file is organised by site, and a site is logged in to once.
- `id` is what the site itself calls the account. See [Account ids](#account-ids).
- **`banktivityAccount` means: import this account's transactions.** For a Great Eastern policy, its dividends, fund purchases and fees. For a Royal London one, its reinvested dividends.
- **`funds` means: write these funds' prices.** It gives Banktivity's symbol for each fund name.

An account can have both.

### Site fields

| Name | Required | Description |
|------|----------|-------------|
| `bitwarden` | for a site with a login | Bitwarden item with its credentials. `username` and `password` work instead |
| `accounts` | yes, except `yahoo` | List of accounts. See below |
| `funds` | `yahoo` only | Banktivity's symbol by ticker |
| `otp` | no | `sender` and `keyword` of the SMS with the one-time password |
| `enabled` | no | `false` skips the site: nothing in it is read or checked. Defaults to `true`. One exception: with `great eastern` disabled, its policies with a `banktivityAccount` are still used to recognise the credits of their dividends, which are reported and not created (see [Investment accounts](#investment-accounts)) |
| `url`, `waitTime` | no | Override the site's login page, and how long in seconds to wait for its pages. The default wait is 120 for `great eastern` and `royal london`, and 60 elsewhere. `yahoo` uses neither |
| `statementsDirectory` | `revolut` only | Folder with the Revolut CSVs downloaded by hand. A file is deleted once a run has imported it: see [Import](#import) |
| `securityCode`, `securityPin` | no | AMEX card security code, Metro 8-digit PIN. Normally from Bitwarden |

### Account fields

| Name | Required | Description |
|------|----------|-------------|
| `id` | yes | See [Account ids](#account-ids) |
| `type` | OCBC and investment accounts | `debit`, `credit` or `investment`, in any case. `investment` only at `ocbc`, `great eastern` and `royal london` |
| `banktivityAccount` | yes, except for a prices-only investment account | The account's name in Banktivity, where its transactions are created. For a Great Eastern or Royal London policy, the account of its funds, which has to be an investment account in Banktivity: several policies can have the same one |
| `funds` | `investment` | Banktivity's symbol for each fund, by its full name on the website |
| `transactionFunds` | Royal London policies with a `banktivityAccount` | The same, by the names of the *Transactions* tab, which differ from those of the *Investments* tab. Keep the name of a fund you left for 60 days, as its transactions are still read |
| `importFrom` | OCBC `investment` with a `banktivityAccount` | `yyyy-MM-dd`. Nothing older is imported |
| `loanAccount` | the same | The name in Banktivity of the loan that finances the funds |
| `currency` | no | ISO 4217 currency code (e.g. `EUR`, `CHF`, `SGD`). Overrides the bank's default currency for the whole account. Set this when a bank holds accounts in multiple currencies. On an OCBC investment account it covers the cash, the transactions and the prices of all its funds: set it only for an account entirely in that currency. An account mixing currencies isn't supported: funds in the other currency are reported and not priced |
| `dateTolerance` | no | Days a transaction's date may differ and still be the same one. Defaults to 5. See [Duplicate detection](#duplicate-detection) |
| `descriptionSimilarity` | no | How similar two descriptions must be, above 0 and at most 1. Defaults to 0.85 |

### Account ids

Write the `id` exactly as the site shows it. OCBC ignores spaces, hyphens and case when it looks for an account. UOB ignores spaces and hyphens. No two accounts can have the same `id`, even at two sites. Within one site, they can't differ only by spaces, hyphens or case.

Account numbers and types are read from the sites, except at Westpac. The `accounts` list says which Banktivity account each one goes to. At OCBC and UOB, only the listed accounts are opened.

| Site | `id` | Account type |
|------|------|--------------|
| Metrobank | Sort code and account number on the webpage | Detected from the account icon (card = credit) |
| AMEX | The account in the downloaded CSV | Always `CREDIT CARD` |
| Revolut | The start of the CSV file name (`Revolut-GBP-Statement*.csv` gives `revolut-gbp`) | Always `DEBIT` |
| Comm Bank | Account number on the webpage | Always `DEBIT` |
| Westpac | Yours to choose: it isn't compared with the site. See below | Always `CREDIT CARD` |
| Credit Mutuel | The CSV file name: the last 11 digits of the number on the download page, without spaces | Always `DEBIT` |
| UOB | Account number or account name on the dashboard | Always `DEBIT` |
| OCBC | Account name on the dashboard | Set by `type` |
| Great Eastern, Royal London | Policy number | `investment` |

**Westpac:** one CSV is downloaded, with the last month of every account the export page selects. All of it goes into the first listed account. List one account only.

**Credit Mutuel:** downloads one CSV per account of the site's download page, and keeps the last 60 days: the site sends years of transactions. Approve the login in the mobile app when prompted. Transfers between accounts in different currencies aren't paired (see [Payees, categories and transfers](#payees-categories-and-transfers)): enter those by hand.

**UOB:** downloads the *Download as Excel* statement from the account's Transactions section once per account (clicking the Transactions tab first when UOB shows the narrow tabbed layout), using UOB's default period (last 60 days, so it always covers the current and previous month). Approve the push notification on your phone when prompted; the optional "Money lock" promotion is dismissed automatically and a "logged out" page (login detected elsewhere) is handled by logging in again. UOB's login form sometimes fails to load and leaves a blank page; the page is then reloaded automatically (up to 3 attempts).

### Investment accounts

Transactions of investment accounts are imported for OCBC's Wealth Portfolio, dividends, fund purchases and fees for Great Eastern policies, and reinvested dividends for Royal London ones (see the end of this section).

OCBC shows about 180 days of a Wealth Portfolio's transactions.

One OCBC login gives everything: the debit and credit accounts, then each Wealth Portfolio, whose fund prices are read from its Holdings tab before its transactions. A part that fails doesn't stop the others: what was read is kept, and the failure is listed in the summary at the end of the run. A debit or credit account that can't be read is named there as in Banktivity. OCBC fails as a whole only when nothing could be read. Without a `banktivityAccount`, only the prices are read.

```json
{
  "id": "Wealth Portfolio - 1234567890-1", "type": "investment",
  "banktivityAccount": "ocbc funds", "loanAccount": "ocbc loan", "importFrom": "2027-01-01",
  "funds": { "Example Income Fund": "exmpl" }
}
```

Set `importFrom` after the last operation already in Banktivity: dividends entered there as paid straight to another account would otherwise be created twice.

| OCBC row | In Banktivity |
|----------|---------------|
| Dividends | Dividend of the fund, category "Investment Income" |
| SELL + Securities Sale, same reference and date | One sale. Its fee is units x price minus the cash received |
| Transfer | Transfer, paired with the other account's download |
| Loan Drawdown, Loan Principal Repayment | Transfer with `loanAccount` |
| A drawdown and a repayment of the same amount on the same day | Nothing: the loan was renewed |
| `- Loan Drawdown`, `- Reimbursement of Capital` beside the row above with the opposite amount | Nothing: it's the loan's side of the same operation |
| Int-Pmt on Loan | Category "Investment loan interest" |
| Redemption Fee | Category "Fees" |
| Interest Paid or Received | Category "Interest Paid", whatever its sign |
| Anything else, such as a conversion, a purchase, an unknown fund or a sale that doesn't add up | Reported, never created |

Each entry keeps OCBC's reference and row type as its bank description. It counts as already in Banktivity when these, the date and the amount are all the same. An entry made by hand has no reference, so the amount is enough if the dates are at most `dateTolerance` days apart. One entry made by hand for several OCBC rows, such as two repayments added up, isn't recognised. A Transfer is expected to be with the only `debit` account of the same bank.

After each run, the cash and the units of each fund are compared with OCBC's Holdings tab. Differences are logged, and a dry run also lists them in the import plan.

A Great Eastern policy with a `banktivityAccount` has its dividends, fund purchases and fees imported into it. Without one, only its prices are read. It takes no `importFrom` or `loanAccount`.

```json
{
  "id": "0123456789", "type": "investment",
  "banktivityAccount": "life insurance",
  "funds": { "GreatLink Example Fund": "glex" }
}
```

Dividends are read from the policy's *Dividend/Coupon Information* table. Only `DIRECT CREDIT` ones count: reinvested ones are left out. The summary at the end of the run lists:

- a dividend paid in the last 21 days, or to be paid, by a fund that isn't in the policy's `funds`
- a row or a payment that can't be understood
- a table that is missing or can't be understood. The policy's prices are still written

Great Eastern pays into a bank account, usually 9 to 13 days later. The dividend is created once that credit is in a bank's download, as one transaction dated the day of the credit:

| Line | Amount | |
|------|-------:|---|
| The bank account | 50.25 | The credit, with the bank's text |
| The policy's `banktivityAccount` | 0 | The fund, with an income of 50.25 |
| Investment Income | -50.25 | The category |

A credit is a policy's when the bank's text has the policy number, whatever its spaces and hyphens. It is matched with the dividend of the same policy, amount and currency that was paid 0 to 21 days before it. Nothing is guessed:

- **No dividend, or several possible dividends or credits:** the credit isn't created. It's logged as a warning, and listed in the import plan under *Not created, to check by hand*. That also happens when Great Eastern can't be read or is disabled. The summary at the end of the run has the number of credits not created. The run doesn't fail, and the next one finds the credit again, until it is in Banktivity.
- **Maybe already in Banktivity:** a dividend isn't created either when duplicate detection warns about an entry with the same amount (see [Dedup report](#dedup-report)). It's listed in the same place, with the date of that entry.
- **Entered by hand:** the credit is left alone once its bank account has an entry with the same amount, without a bank's text and with a line in the policy's `banktivityAccount`. The entry can have any date from Great Eastern's payment date to the day of the credit, give or take `dateTolerance` days. When the dividend isn't known, that is from 21 days before the credit. Its title doesn't matter. Each entry counts for one credit. If the credit isn't a dividend, and so has no such line, give the entry a title like the bank's text.
- **No credit yet:** nothing is created. A dividend at most 21 days old is logged, and listed under *Dividends expected*, unless an account of a bank wasn't downloaded in this run.

These credits never go through the import rules, schedules or transfer pairing, even with `"enabled": false` on `great eastern`: they're then all reported, and none is created. To import them like any other transaction, remove the `banktivityAccount` of the policies.

Purchases and fees are read from the policy's *Fund Transaction Records* table. They don't depend on a bank: they are created even when none could be read.

| Type on the page | In Banktivity |
|------------------|---------------|
| Net Investment Premium | `Buy <symbol>`, paid with the cash of the policy's account |
| Policy Fee | `Policy fee <symbol>`: a sale whose proceeds go to the category "Fees", so the account's cash doesn't change |
| Welcome Bonus | Nothing, it's only logged: enter it by hand |
| Anything else | Nothing. It's listed under *Not created, to check by hand* |

Each is dated the day its price took effect. The page shows the latest 10 rows: older ones are loaded with its *Load More* button, as far back as 60 days. Rows more than 60 days old, or before the date asked with the date options, are left out. A row whose units and price don't agree with its amount, or whose fund isn't in the policy's `funds`, isn't created and is listed in the summary at the end of the run.

They're compared with the purchases and sales of the same fund in the policy's account, at most `dateTolerance` days apart (5 by default). Each of those counts for one row:

- **Same units and amount:** already there.
- **Only the units or only the amount are the same:** one of them may be a typing mistake, so the row isn't created. It's listed under *Not created, to check by hand*.
- **Otherwise:** the row is created.

The summary at the end of the run has the number of rows to check.

If Banktivity's purchases and sales can't be read, none is created, and the run ends with an error once the rest is imported. Without exactly one expense category named "Fees", fees aren't created either.

A Royal London policy with a `banktivityAccount` has its reinvested dividends imported into it: units the insurer adds to your funds, without any cash. They're read from the policy's *Transactions* tab, where funds have shorter names than on the *Investments* tab. `transactionFunds` gives their symbols:

```json
{
  "id": "9876543210", "type": "investment", "banktivityAccount": "pension",
  "funds": { "Example Pension Fund": "rlex" },
  "transactionFunds": { "Example Pension": "rlex" }
}
```

| Type on the page | In Banktivity |
|------------------|---------------|
| Regular AMC, Transfer AMC, Regular PSA, Transfer PSA | `Dividend <symbol>`, category "Investment Income", reinvested in the same fund: the units are added, and the account's cash doesn't change |
| Regular Switch, Transfer Switch | Nothing, it's only logged: enter it by hand |
| Anything else | Nothing. It's listed under *Not created, to check by hand* |

They're compared with what Banktivity has in the same way as Great Eastern's purchases and fees, and the same rules apply to old rows, rows that don't add up and rows to check. Without exactly one income category named "Investment Income", they aren't created.

**When a fund changes:** a name that isn't in `transactionFunds` is listed once in the summary at the end of the run, even if only a switch has it, and its rows aren't created. Add the new name with its symbol to both `funds` and `transactionFunds`. The next run creates what was left out, if it's at most 60 days old. Once the old fund has left the *Investments* tab, remove it from `funds`, but keep its name in `transactionFunds` for 60 days.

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
| OCBC | SGD | Debit, credit and investment accounts |
| Revolut | auto | Read from the CSV column header — no override needed |

### Comments

`banktivity-sync.json` accepts `//` and `/* … */` comments and trailing commas, so an account or site can be switched off by commenting it out:

```jsonc
"accounts": [
  { "id": "360 Account", "type": "debit", "banktivityAccount": "ocbc savings" },
  // Not used yet:
  // { "id": "OCBC Premier Visa Infinite Credit Card", "type": "credit" },
]
```

A name used twice, such as two `uob` entries or the same fund twice, is an error.

### Startup check

The configuration of every enabled site is checked before any browser opens or any MFA prompt is sent. If anything is wrong, the run stops and lists every problem it found. A file that can't be read is reported first:

- an old-format file (a list of banks): see [the conversion](#converting-banksjson-and-quotesjson)
- a syntax error, or a name used twice
- an unknown field, or a value of the wrong kind, named with its site

Then:

- an unknown site, a site with a login but no `bitwarden` (or `username` and `password`), or a site with nothing to do
- `funds` at the wrong level, an empty fund name or symbol, `accounts` in `yahoo`, or `revolut` without `statementsDirectory`
- an account without `id`, an OCBC account without `type`, or an account listed twice (see [Account ids](#account-ids))
- a `type` other than `debit`/`credit`/`investment`, a `currency` that isn't an ISO 4217 code, a negative `dateTolerance`, or a `descriptionSimilarity` outside (0, 1]
- an account with neither `banktivityAccount` nor `funds`, `funds` on an account that isn't `investment`, or an `investment` account without `funds`
- an `investment` account at a site other than `ocbc`, `great eastern` and `royal london`
- a Great Eastern or Royal London policy with a `banktivityAccount` that isn't an `investment` account
- `importFrom` or `loanAccount` on a Great Eastern or Royal London policy, or on an account that isn't an `investment` account with a `banktivityAccount`
- an OCBC `investment` account with a `banktivityAccount` but without `loanAccount` or a valid `importFrom`
- a Royal London policy with a `banktivityAccount` but without `transactionFunds`, or `transactionFunds` anywhere else
- a `banktivityAccount` or `loanAccount` that doesn't exist in Banktivity (the error lists the Banktivity account names)
- a symbol that doesn't exist in Banktivity, whatever its case (the error lists Banktivity's symbols)
- Banktivity that can't be read

### Converting `banks.json` and `quotes.json`

`banktivity-sync.json` replaces both files. They aren't read any more, so keep them until the new file is verified. Put the new file next to them. If `banktivity-imports/` or `pending-prices.json` are in another folder, move them next to the new file.

The new file is an object with one entry per site, instead of a list. The key of an entry is the old `name`, in lower case. A site found in both files gets one entry. A field that the tables below don't keep, such as `_comment`, is an error.

**`banks.json`, each bank**

| Old field | New |
|-----------|-----|
| `name` | The site's key |
| `bitwardenItemName` | `bitwarden` |
| `connectionUrl` | Dropped: each site's address is built in. `url` overrides it |
| `username`, `password`, `securityCode`, `securityPin`, `statementsDirectory`, `waitTime`, `enabled`, `accounts` | Unchanged |
| `multiplier` | Dropped |

**`banks.json`, each account**

| Old field | New |
|-----------|-----|
| `accountId` | `id`. Dropped for OCBC |
| `accountName` | For OCBC, this name is the `id`. Dropped elsewhere |
| `type` | Unchanged. Any case is accepted |
| `banktivityAccount`, `funds`, `loanAccount`, `importFrom`, `currency`, `dateTolerance`, `descriptionSimilarity` | Unchanged |
| `banktivitySuffix`, `dedup` | Dropped. Entries with the same `accountId`, told apart by `banktivitySuffix`, become one account, as a repeated `id` is an error. Keep the `banktivityAccount` and `currency` to import into |

An account with no `banktivityAccount`, which `bank-statements` refused too, needs one now: only a prices-only investment account goes without.

**`quotes.json`, each provider**

| Old field | New |
|-----------|-----|
| `name` | The site's key |
| `bitwardenItemName` | `bitwarden` |
| `connectionUrl` | Dropped, as above |
| `username`, `password`, `waitTime`, `enabled` | Unchanged. Without `waitTime`, it was 120 seconds for every site. For `ocbc` it's now 60 |
| `otpSender`, `otpKeyword` | `otp`: `sender` and `keyword` |
| `funds` | See the next table. It is no longer a list |

**`quotes.json`, each fund**

| Old field | New |
|-----------|-----|
| `portfolioName` | The `id` of an account with `"type": "investment"`: the policy number, or for OCBC the whole name on the dashboard. Funds with the same one go in the same account. If a fund had none, take the number or name from the site |
| `fundId` | The name in that account's `funds`. Give the full name the site shows: a part of it was enough before. For `yahoo`, the ticker in the site's `funds` |
| `banktivitySymbol` | The symbol in `funds`. Leave out a fund that has none. Leave out an account left without a fund, and a site left with nothing |
| `fundName`, `currency` | Dropped |

So a provider of `quotes.json` becomes:

```json
"great eastern": {
  "bitwarden": "Great Eastern",
  "otp": { "sender": "GE-LIFE", "keyword": "One-Time Password" },
  "accounts": [
    { "id": "0123456789", "type": "investment", "funds": { "GreatLink Example Fund": "glex" } }
  ]
}
```

**OCBC**, when it is in both files:

- Keep one set of credentials and one `waitTime`.
- Add the funds of `quotes.json` to the investment account of `banks.json`, each by its full name. Add only those it doesn't list yet: a repeated fund is an error.
- If `banks.json` has no investment account, add one with `id`, `type` and `funds` only. It writes prices and imports nothing.
- `enabled` is for the whole site. If only one file had `false`, leave the site enabled:
  - for a disabled `banks.json` entry, leave out its debit and credit accounts. Keep its investment accounts with `id`, `type` and `funds` only, so that nothing is imported
  - for a disabled `quotes.json` entry, add none of its funds. An investment account of `banks.json` has its own `funds`, and their prices are written too
- Prices are read in SGD. Set `currency` only for an account entirely in another currency (see [Account fields](#account-fields)).

## Fund prices

Prices go into the price history of a Banktivity security, dated the day of the run.

- **`yahoo`** needs no login. `funds` gives Banktivity's symbol by ticker. Each ticker's public page is read, always in headless Chrome.
- **`ocbc`**: the funds of an `investment` account, at the *Last price (SGD)* of its Holdings tab, or in the account's `currency` when it has one (see [Account fields](#account-fields)). A fund whose last price is shown in another currency only is reported and not priced. A fund you have sold is reported as not on the page: remove it from `funds`.
- **`great eastern`** and **`royal london`**: each account is a policy, with `"type": "investment"`, the policy number as `id`, and `funds`. Royal London shows prices in pence: they are written in pounds.

A price is written in the currency of the Banktivity security: choose the symbol of a security in the currency the site shows.

**A name in `funds` is the full name the site shows**, case and spacing aside: a part of it isn't enough, as it could match a similar fund once yours is sold. A fund that isn't found is reported with the names the page does show, those containing yours first: copy the full name from there into the config. A fund shown without a price is reported too, and the others are still read. If two accounts or tickers give the same symbol two different prices, the summary and the dry run say so and neither is written. A price still pending for that day isn't written either, and stays pending. A ticker that can't be read doesn't stop the other tickers, nor does a policy that can't be opened stop the other policies. A fund held in two policies is written once.

### One-time passwords by SMS

Great Eastern and Royal London send a code by SMS. `banktivity-sync` reads it from the Messages app's database (`~/Library/Messages/chat.db`), with the option `--otp-messages`, which the script always passes. It needs:

- **Text Message Forwarding** enabled on the iPhone for this Mac (Settings → Apps → Messages → Text Message Forwarding)
- **Full Disk Access** for the app that launches `banktivity-sync` (System Settings → Privacy & Security → Full Disk Access → Terminal, iTerm, …). From launchd, grant it to the `java` binary instead
- `otp.sender` on the site: the sender exactly as shown in Messages
- `otp.keyword`, optionally: a text the SMS contains (case-insensitive). Needed when other messages share the sender: in Singapore, SMS from unregistered overseas senders such as Royal London all arrive as `Likely-SCAM`

The newest unused message from the sender, received since the run started, is searched for a 6-digit code. Messages is polled every 2 seconds for up to 3 minutes. The database is opened read-only, only that sender's messages are queried, and message text is never logged.

Without `otp.sender`, without access to the database, or when no code arrives, the code is asked on the terminal, one site at a time. With `--otp-file` it is read from a file instead: `/tmp/ge-otp.txt` for Great Eastern, `/tmp/rl-otp.txt` for Royal London.

### Price sync

Prices are written once every site has been read, after the transactions, as creating a trade may write its own price for that day. They are written even if the import fails. A dry run writes no price: it lists them under *Prices* in `import-plan.md`, with the latest price in Banktivity, and says which are unchanged. Pending prices are included, and stay pending.

- **Unchanged prices are not written.** A price equal to the security's latest one in Banktivity, on or before its date, is left out, so a day without an entry means the price was the same, or there was no run. If the latest price can't be read, the price is written anyway.
- **The last run of the day wins.** A different price Banktivity has for the date is replaced, including one typed by hand. Other days aren't touched, except those of prices still pending from an earlier run.
- **Banktivity must be closed**, which the script does. Without the script and with `--only=prices`, or if you open Banktivity during the run, it asks before writing: `Banktivity is open — quit it and press Enter to sync prices, or type s to skip:`.
- **Pending prices.** Prices that couldn't be written (skipped, Banktivity open with no terminal to answer, a `banktivity-cli` error, or Ctrl-C once the sites have been read) are kept in `pending-prices.json` next to `banktivity-sync.json`, and written on the next run that isn't a dry run or `--only=transactions`, even if no site can be read then. The file is deleted once empty; an unreadable one is moved to `pending-prices.json.corrupt`. They don't make the run fail.

The summary gives the number of prices imported, updated, unchanged and left pending. Check that Banktivity's sync carries the prices to your other devices.

## Bitwarden integration

Credentials can optionally be stored in Bitwarden instead of the JSON config file. Set `bitwarden` on a site to the name of the corresponding item in your Bitwarden vault. The following fields are mapped:

| Bitwarden field | Site field |
|-----------------|-------------------|
| Login → Username | `username` |
| Login → Password | `password` |
| Custom field `securityPin` | `securityPin` (Metro) |
| Custom field `securityCode` | `securityCode` (AMEX) |

Sites without `bitwarden` continue to use plain credentials from the JSON file — the two approaches can be mixed freely.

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

## `banktivity-sync` — setup and automation

`banktivity-sync` is a wrapper script that handles everything in one command: it unlocks Bitwarden if needed, closes Banktivity, picks the right Java, runs the jar, and opens Banktivity again. It is the recommended way to run the application.

**Banktivity is closed before each run, and opened at the end.** New transactions are created directly in it, which needs it closed: there's no file to import.

- The script asks Banktivity to quit, as Cmd+Q does, and waits up to 3 minutes until it's gone. It never forces it: if Banktivity is still open then, the run ends before anything is done.
- The first time, macOS asks whether your terminal may control Banktivity. Without it, quit Banktivity yourself. You can change it in System Settings > Privacy & Security > Automation.
- At the end, Banktivity is opened even if it was closed before, so that it syncs. That includes a run that failed or that you stopped with Ctrl-C.
- A dry run and a rules report only read, and leave Banktivity as it is.
- If you run the jar without the script, close Banktivity first: a run that wants transactions stops at the start if it's open.

### First-time setup

Download the latest `banktivity-sync-<version>.jar` and `banktivity-sync` from the [Releases page](https://github.com/lolobored/banktivity-sync/releases) into the same directory, then:

```bash
# Make the script executable
chmod +x banktivity-sync

# Place your banktivity-sync.json in the same directory
cp /path/to/your/banktivity-sync.json ~/banktivity/banktivity-sync.json
```

The script expects `banktivity-sync.json` and the jar to live alongside it. To use another configuration, give it with `--json=<path>`.

### Daily usage

```bash
# Everything the banks offer (usually 30 to 60 days). What Banktivity already has is skipped
./banktivity-sync

# No transactions: only opens the sites with fund prices
./banktivity-sync --only=prices

# No prices: only opens the sites with transactions
./banktivity-sync --only=transactions

# Changed your mind: delete the transactions the last import created
./banktivity-sync --undo-import

# See what would be written, without writing to Banktivity. Can be combined with --only
./banktivity-sync --dry-run

# Only from a specific date
./banktivity-sync --date=2024-01-01
```

The dry run writes two reports to `~/Downloads`: `import-plan.md` (see [Payees, categories and transfers](#payees-categories-and-transfers)) and `dedup-report.md` (see [Dedup report](#dedup-report)). With `--only=prices`, only the first one.

### One half only

`--only=prices` and `--only=transactions` limit a run to one half. Any other value is an error. A site that has nothing for that half isn't opened, and its credentials aren't read. At OCBC, `--only=prices` goes straight to the Wealth Portfolio. At Great Eastern and Royal London, `--only=prices` doesn't read dividends or transactions, and `--only=transactions` opens the site for the policies with a `banktivityAccount`. The date options only apply to transactions, and the holdings are only compared when transactions are wanted.

### Summary and exit code

Transactions and prices are written independently: when one fails, the other still goes in. A site that fails doesn't stop the others either, and a page that hasn't loaded after 1 minute makes its site fail. The run ends with one summary:

```
Summary
  Transactions: 12 created, 2 matched, 1 failed
  Prices: 5 imported, 0 updated, 3 unchanged, 1 pending
  Dividends: 1 credit not created, to check by hand
  Problem: uob: the login was not approved
```

*matched* counts your own entries that the bank now confirms, and is left out when there is none. The *Dividends* line is only there when there is such a credit, and a *Policy transactions* line when purchases, fees or reinvested dividends are left to check (see [Investment accounts](#investment-accounts)). Neither changes the exit code.

The exit code is 1 when:

- an option or the configuration is wrong, or Bitwarden can't give the credentials
- transactions are wanted and Banktivity is open, its vault can't be read, or `banktivity-cli` can't import. With a `banktivityAccount` on a Great Eastern policy, it also has to support dividends paid into another account, and fees paid by selling units. With one on a Royal London policy, reinvested dividends
- writing the transactions failed, such as a transaction Banktivity refused, or an account that can't be read in Banktivity. In a dry run, the plan couldn't be prepared or written
- the list of pending prices couldn't be updated
- an undo stopped before its end, or the last import ended unclear (see [Import](#import)). Having nothing to undo is fine
- none of the opened sites could be read. Pending prices are still written

The exit code stays 0 when a price is refused or left pending, or when only some of the websites, or some accounts or funds on them, couldn't be read: see the summary's problems. An interrupted run never ends with 0. If its sites had all been read, its prices are kept for the next run.

### Browser selection

Chrome and Firefox run headless (no visible window). Safari runs in a visible window and is useful as a fallback when a bank's login flow doesn't behave correctly in headless mode. Pass `--headed` to show the Chrome/Firefox windows (useful for debugging).

After sending the login, OCBC waits up to 5 minutes for you to approve it on your phone, whatever `waitTime` is.

**OCBC** is bot-protected (Akamai) and answers the `HeadlessChrome` user-agent and automated browsers with an "Access Denied" page. With Chrome, OCBC still runs headless but with the automation markers hidden (`navigator.webdriver`, the "controlled by automated test software" switch) and a regular Chrome user-agent built from the installed Chrome's major version (read via `Google Chrome --version`). If that version can't be read, or with Firefox, OCBC falls back to a visible window. If OCBC starts blocking the headless browser again, `--headed` brings back the visible-window behaviour.

All the sites are read at the same time, each in its own browser. Pass `--sequential` to read them one at a time, for instance to follow one login after the other; Safari always does. Ctrl-C closes the browsers. While the sites are being read or the import is being prepared, nothing is imported; once the import has started, see [Import](#import).

The matching driver (chromedriver / geckodriver) is resolved automatically by Selenium Manager on every run, based on the browser version currently installed, and cached under `~/.cache/selenium`. No manual driver install is needed, and browser auto-updates are picked up immediately (a driver/browser version mismatch can make bank logins fail, e.g. UOB rejecting an approved push notification).

### Keeping up to date

The script updates itself automatically on every run. If the [GitHub CLI](https://cli.github.com) (`gh`) is installed and authenticated, it checks for a newer release on GitHub, installs its jar and its script, removes the older jars, and then proceeds with the run as normal. If `gh` is not available or there is no network, it silently skips the check and runs with whatever jar is already present. The jar and the script are downloaded to a temporary folder first and installed together: if anything fails or the run is stopped meanwhile, the installed version stays as it is and the next run tries again.

It updates `banktivity-cli` the same way, from the fork's releases, which follow the original project once its tests pass. A build that fails its checksum or doesn't run isn't installed, and the current one is kept.

**Development builds:** to try a version that isn't released yet, copy its `banktivity-sync-<version>-SNAPSHOT.jar` (from `./gradlew bootJar`) next to the script. It is used instead of the newest release as long as its version is later. Once a release with that version or later is downloaded, the script uses the release and deletes the development build.

### Automation

Because MFA approval is required (OCBC and UOB send push notifications to your phone), the script cannot run fully unattended. However, you can streamline the process by scheduling a reminder that pre-unlocks the vault and launches the script ready for you to approve.

**macOS — run manually on a schedule**

The simplest approach on macOS is a shell alias or a calendar reminder. When you want to run:

```bash
# Unlock vault once, then run
export BW_SESSION=$(bw unlock --raw)
./banktivity-sync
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
    <string>/Users/username/banktivity/banktivity-sync</string>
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

> **Note:** A launchd job has no terminal, so it can't ask for the Bitwarden master password. It uses the session saved in `~/.bw_session` by the last run that unlocked the vault. Close Banktivity and stay near your phone for the approvals, or run the script by hand.

## Running directly

For advanced use or scripting without the wrapper:

```bash
java -jar banktivity-sync-<VERSION>.jar --json=<path/to/config.json> [options]
```

### Options

| Option | Description |
|--------|-------------|
| `--json=<path>` | Path to the JSON configuration file. **Required**, except for `--undo-import` with `--import-backups` |
| `--monthly` | Only include transactions from the 1st of the current month |
| `--month` | Only include transactions from the last 30 days |
| `--days=<n>` | Only include transactions from the last `n` days |
| `--date=<yyyy-MM-dd>` | Only include transactions on or after this date |
| `--only=prices`, `--only=transactions` | Only one half: no transactions, or no prices. See [One half only](#one-half-only) |
| `--browser=<name>` | Browser to use: `chrome` (default, headless), `firefox` (headless), `safari` (visible window — useful as fallback) |
| `--otp-messages` | Read SMS one-time passwords from the Messages app. The script always passes it. See [One-time passwords by SMS](#one-time-passwords-by-sms) |
| `--otp-file` | When a code has to be given by hand, read it from `/tmp/ge-otp.txt` or `/tmp/rl-otp.txt` instead of the terminal |
| `--headed` | Show the Chrome/Firefox browser windows instead of running headless |
| `--sequential` | Read the sites one at a time instead of all at once. Always the case with Safari, which allows only one automated window |
| `--screenshots=<dir>` | Directory where error screenshots are saved on scraping failure. Defaults to `~/Downloads` |
| `--banktivity-cli=<path>` | Path to `banktivity-cli`. Defaults to `~/.local/bin/banktivity-cli` if it exists, otherwise `banktivity-cli` on the `PATH` |
| `--rules-report=<file>` | Don't scrape: write a read-only report on Banktivity's import rules instead. Can't be combined with `--only`. See [Import rules report](#import-rules-report) |
| `--rules-since=<yyyy-MM-dd>` | Learn payees and categories from transactions since this date. Defaults to 6 months ago |
| `--import-plan=<file>` | **Dry run**: write what would be created, with payee and category, and the prices, to this file, and nothing to Banktivity. The jar refuses `--dry-run`, which is an option of the script |
| `--undo-import` | Delete the transactions the last import created, and give the entries it marked as *MATCHED* their former state. Nothing is downloaded. See [Import](#import) |
| `--import-backups=<dir>` | Where an import copies the vault first. Defaults to `banktivity-imports` next to the JSON file |
| `--dedup-report=<file>` | Write a Markdown report of every duplicate-detection decision to this file. See [Dedup report](#dedup-report) |
| `--banktivity-vault=<path>` | Banktivity `.bank8` vault to use. Defaults to `BANKTIVITY_FILE_PATH`, or else the single Banktivity 10 vault. With several vaults, it has to be set |

Any other option or argument, such as a mistyped one, ends the run before anything is done. A value always follows an `=`, without a space. An option shown here without a value is refused with one, such as `--undo-import=false`, and one that needs a value is refused without it. So are an option given twice, and a `--browser`, `--days` or `--date` that isn't a browser, a number of days or a date. The script's `--dry-run` sets `--import-plan` and `--dedup-report`, so neither can be added to it.

If none of the date options are provided, all available transactions are downloaded.

See [Summary and exit code](#summary-and-exit-code) for how a run ends.

### Import

Each run that isn't a dry run:

1. Copies the vault to `banktivity-imports/<date and time>/`, next to `banktivity-sync.json`. The last 3 imports are kept. Without a copy, nothing is written.
2. Creates each new transaction with its payee and category, marked as cleared, and with the import record Banktivity keeps for its own imports. That record holds the bank's description, where duplicate detection finds it on the next run, and gives the line Banktivity's *NEW* badge.
3. Creates a transfer between two downloaded accounts as one transaction, *NEW* on the first account and *MATCHED* on the second. One from the last 3 days whose other side isn't there yet, or whose other bank failed in this run, is left for a later run. After that it's created on its own, without a category.
4. Creates a Great Eastern dividend with a line in the bank account, *NEW*, and a cleared one in the policy's account (see [Investment accounts](#investment-accounts)). `--undo-import` deletes it as a whole. The same goes for a policy fee and a reinvested dividend, which are one transaction with their category.
5. Marks the entries the bank now confirms: see [Entries made before the bank shows them](#entries-made-before-the-bank-shows-them).

**Ctrl-C during an import** lets the write in progress finish and be recorded, so that `--undo-import` can delete it, then stops without writing anything else. It waits 2 minutes at most, and says so if it has to give up: check Banktivity then. An interrupted `--undo-import` can be run again.

**An import that ended unclear**, such as one that timed out or was killed while writing, can't be undone: what it created isn't known. `--undo-import` then refuses, with exit code 1, rather than undo the import before it. It names the folder with the copy of the vault: check Banktivity by hand, then move that folder elsewhere to be able to undo the earlier import.

**Nothing is lost when something fails.** What wasn't created is still missing in Banktivity, so the next run finds it again, as long as the bank still shows it. A transaction Banktivity refuses doesn't stop the others. An account whose existing transactions can't be read isn't imported, as that could double them.

**Revolut CSVs downloaded by hand** are only read while the run goes on. At its end, a file is deleted if the import succeeded and Banktivity has all of its transactions. It stays after a dry run, a failed or interrupted import, when it can't be read, when its account isn't in the config, when a date option left some of its transactions out, while a recent transfer of its account waits for its other side, and while a policy's credit in it wasn't created. The next run reads it again and skips what is already in Banktivity. Two files of the same account may cover the same days: what they share is imported once.

Good to know:

- All transactions are created together. If Banktivity refuses one, they're created one by one instead, which is slower.
- When a rule's template is a split, such as a salary with several categories, the transaction gets no category: split it in Banktivity.
- Two categories with the same name are told apart by income or expense. If that isn't enough, the transaction gets no category.
- Scheduled transactions aren't changed: skip the occurrence in Banktivity.
- An undo deletes transactions and unmarks matched entries: the prices the run wrote stay. It always deletes, so it refuses to run with `--dry-run` (`--import-plan`), `--only` or `--rules-report`.
- An undo keeps a transaction whose amount, account or memo you changed since. What it deletes is downloaded again next time.
- The copy holds your financial data. Prefer `--undo-import` to putting a copy back: if you sync with iCloud, restoring an old vault can conflict with it.
- macOS asks for permission the first time a process reads Banktivity's vault folder. If the run comes from launchd, grant access when prompted (see banktivity-cli's *Granting access on macOS*).

### Duplicate detection

Every downloaded transaction is compared with the ones already in its Banktivity account, and dropped when it's there. Each Banktivity line can match only one transaction.

The bank's original description is compared, not the payee Banktivity shows: it's read from the line's import record, or from its memo for a transaction created by version 2027.1.4. An entry you made by hand has neither, so its title is used. The transaction's note is never read, since it holds your own notes.

Matching runs in two passes, always on the exact amount:

1. **Exact date** and similar description: one contains the other, or Jaro-Winkler ≥ 0.85 on the descriptions as they are or with their words sorted (banks sometimes reorder the parts).
2. **Date within `dateTolerance`** (default: ±5 days) and similar description, for what is left.

In each pass, pairs are assigned best first: closest date, then most similar description, then oldest transaction. So two same-amount, same-day lines with similar descriptions each keep their own match. A line without any description (e.g. an OCBC card cash rebate) matches on amount and date alone, and only when nothing better is available.

**Choosing `dateTolerance`:** a wide tolerance catches a bank that moves a transaction's date between downloads, but it can also pair a new purchase with an older identical one (the same coffee every other day). If an account's dates never move, as with OCBC card statements, set `"dateTolerance": 0`.

**Accounts you used to fill in by hand:** your titles ("taxes") rarely look like the bank's text, so the first import would create those transactions again. Set `"descriptionSimilarity": 0.01` on the account: the amount and a date within `dateTolerance` are then enough. Check the first run with `--dry-run`.

### Entries made before the bank shows them

An entry you make ahead of time, such as a loan payment, is **uncleared**. Once a download matches it, the run clears its line in that account and shows it as *MATCHED*, as Banktivity's own import does. The bank's description goes into the line's import record. Your payee, category, date, amount and notes stay as they are, and so does the other side of a transfer: it's marked when its own bank shows it.

- **Only when there's no doubt.** If another download, another uncleared entry, or a cleared one that no download matched has the same amount within `dateTolerance`, nothing is marked. The same goes for an entry that already has a memo or an import record, and for a download without a description. The entry is logged with the reason, and listed in the import plan under *Left uncleared, to check by hand*.
- **Not for investment entries**, such as purchases, sales and dividends, nor for a transfer recognised only from its other side (*Transfers already in Banktivity* in the import plan).
- The dry run lists them under *Existing entries to mark as matched*.
- It needs a `banktivity-cli` with `transactions match`. With an older one, the entries stay uncleared and the log of the import says so, but not the dry run.

### Dedup report

`--dedup-report=<file>` writes a Markdown file showing what duplicate detection decided for every account:

- **Summary table:** for each account, how many transactions were downloaded, are new, and matched.
- **New:** a transaction gets a ⚠ warning when Banktivity has a line with the same amount within 10 days that the matching didn't accept. That's the place to look for a **duplicate**.
- **Skipped: already in Banktivity:** each downloaded transaction next to the line it matched. A pair that isn't really the same transaction means a **missed** one.
- **In Banktivity but not in this download:** lines in the matching window that matched nothing. Usually transfers entered from the other account, manual entries, or lines outside the download. One that's the same as a *New* line means a missed match.

### Import rules report

Banktivity's import rules (a pattern on the bank's description that applies a payee and category) are what make imports land with the right payee and category. `--rules-report=<file>` checks how well they work on your recent imports, and what to change so you edit fewer transactions by hand. It reads the accounts that set `banktivityAccount` in your config, except Great Eastern and Royal London policies. Nothing is scraped and **nothing is changed in Banktivity**.

```bash
java -jar banktivity-sync-<VERSION>.jar --json=~/banktivity-sync.json --rules-report=/tmp/rules-report.md
```

For each imported line since `--rules-since` (default: 6 months ago), it compares the rules that match the bank's description with the payee and category the transaction has now. The report has:

- **A summary per account:** how often a rule set the final payee and category, set the payee but the category was changed, set a payee that was changed, or matched nothing.
- **1. Rules whose default category is out of date:** the payee is right, but at least 60% of 3+ transactions were given another category. Changing the template's category would have saved those edits.
- **2. Lines with no rule that could get one:** lines no rule matches that were always given the same payee and category, with a proposed pattern (the start their descriptions share, cut before the first digit). There's a warning if the pattern would also match lines with another payee.
- **3. Rules whose payee is always renamed** (3+ times).
- **4. Payees whose category varies:** no category reaches 60%, so a rule can't fix it (e.g. a taxi app used for work and personal trips).
- **5. Other lines with no rule.**

Reading the bank's description costs one banktivity-cli call per line. They run 8 at a time, so six months of three accounts take about 15 seconds.

### Payees, categories and transfers

`import-plan.md`, from a dry run, lists every transaction that would be created. For each one, payee and category are chosen this way:

1. **Your import rules**, the way Banktivity applies them: the rule's template gives payee and category. If several rules with different payees match, the template used most often is chosen. If none matches, the rules are tried on a past line made of the same words in another order, since OCBC changes the order between downloads.
2. **Corrected by what you did since `--rules-since`** (default: 6 months), the same analysis as the [Import rules report](#import-rules-report): a category you usually change the rule's to, a payee you always rename it to, the account a transfer rule's lines went to.
3. **With no rule:** a pattern learned from lines that were always given the same payee and category. Otherwise the bank's text becomes the payee, with no category ("Unknown").

A transaction is marked ⚠ to review, with the reason, when the choice is uncertain:

- the learned category was kept less than 80% of the time, or the category varies
- the rule's last 10 uses mostly went another way (a change of habit)
- several rules match, or the template is a split
- no rule matches, or the pattern was learned from fewer than 3 lines
- it's a transfer whose other side wasn't found (see below)

**Transfers between your accounts** are created once, as one transaction with a line in each account. The plan lists them in their own section:

- **Both sides downloaded:** two transactions are paired when they're in different accounts with the same currency, have opposite amounts, are at most 3 days apart, and the rules recognise both as transfers (or one as a transfer to the other's account). The nearest dates are paired first.
- **Other side already in Banktivity:** when a transfer was entered from the other account, the late side is listed under *Transfers already in Banktivity* and is not created again.
- **Not sure:** nothing is guessed. The transaction stays in its account's list with a ⚠ when several matches are equally near, when only the amounts suggest a transfer, when the other side isn't there yet or its account isn't downloaded, or when creating it would count a transfer twice.

Transfers between accounts in different currencies aren't paired.

**Scheduled transactions** are recognised when a download has the same amount and payee as a schedule's latest revision in Banktivity (for transfers, the same amount is enough). The schedule's payee and category are used, without review. A scheduled transfer still goes through the pairing above. Matches are listed under *Scheduled transactions*. The date and account aren't checked, because banktivity-cli doesn't report when a schedule is next due or which account it belongs to by name, so an ended schedule can match too. The schedule itself isn't changed: its occurrence stays due in Banktivity.

An import logs the transactions marked ⚠ as `To check`, with the reason. A back-test on real data (learning from July–October, predicting November–December, 430 lines) gave the final payee and category for 88% of transactions. About 78% weren't flagged, and 96% of those were right. Most remaining misses were a habit change that no history can predict.

## Building from source

```bash
./gradlew bootJar
```

This produces a self-contained jar in `build/libs/`.

## Code architecture

A run goes through the packages below, under `org.lolobored.banktivitysync`. `BanktivitySyncApplication` checks the options and the config, reads the sites, then lets `SyncRun` write the transactions and then the prices.

| Package | What it does |
|---------|--------------|
| `service/config` | Reads and checks `banktivity-sync.json` |
| `service/sites` | `SiteService` is what every site implements. `SiteRunner` reads the sites. `Only` and `Wanted` say what a run wants from each |
| `service/browser` | Opens each kind of browser, and closes them all on Ctrl-C |
| `service/scrapers` | The banks |
| `service/sites/prices` | Yahoo, Great Eastern and Royal London |
| `service/conversion` | Turns a bank's file into transactions |
| `service/investment` | OCBC's Wealth Portfolio, the purchases and fees of Great Eastern policies, the reinvested dividends of Royal London ones, their import plan (dividends go through `service/dividends`) and the holdings comparison |
| `service/filter`, `service/dedup` | Date filter and duplicate detection |
| `service/rules` | Payees, categories, transfers, schedules and the rules report |
| `service/directimport` | Creates transactions, and undoes an import |
| `service/prices` | Matches fund names, keeps pending prices and writes prices |
| `service/dividends` | `DividendService` makes the dividends of every site. Also reads those of Great Eastern policies and finds their bank credits |
| `service/banktivity` | All access to Banktivity, through `banktivity-cli` |
| `service/bitwarden`, `service/otp` | Credentials and one-time passwords |

Websites are handled with the **Page Object Model**. Page objects hold the selectors and the actions on a page, and no business logic. When a website changes, its page objects are what to update. They are in `service/scrapers/pages/<bank>/` and `service/sites/prices/pages/`.

| Bank | Page objects |
|------|-------------|
| OCBC | `OCBCLoginPage`, `OCBCAccountsOverviewPage`, `OCBCDebitTransactionsPage`, `OCBCCreditTransactionsPage`, `OCBCWealthPage` |
| AMEX | `AmexLoginPage`, `AmexActivityPage` |
| CommBank | `CommBankLoginPage`, `CommBankAccountsPage`, `CommBankTransactionsPage` |
| Westpac | `WestpacLoginPage`, `WestpacExportPage` |
| CreditMut | `CreditMutLoginPage`, `CreditMutDownloadPage` |
| Metro | `MetroLoginPage`, `MetroSecurityPage`, `MetroAccountsPage` |
| UOB | `UOBLoginPage`, `UOBAccountsPage`, `UOBTransactionsPage` |
| Great Eastern | `GreatEasternLoginPage`, `GreatEasternFundPage` |
| Royal London | `RoyalLondonLoginPage`, `RoyalLondonFundPage` |
