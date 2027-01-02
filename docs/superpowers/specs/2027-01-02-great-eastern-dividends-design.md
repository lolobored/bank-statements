# Great Eastern dividends

Status: approved 2027-01-02. All accounts, policies and amounts below are invented.

## Why

Great Eastern pays the dividends of a policy's funds into a bank account, usually 9 to 13 days after the
payment date it shows. The bank's text has the policy number but not the fund, so each credit is
completed by hand in Banktivity today. Great Eastern's policy page has the missing part: its
*Dividend/Coupon Information* table gives the fund, the amount and the payment date.

## Goal

When the credit arrives at the bank, create the dividend in Banktivity as it is entered by hand today:
one Dividend transaction, dated the day of the credit.

| Line | Amount | |
|---|---:|---|
| `ocbc savings` | 50.25 | the credit, with the bank's text |
| `life insurance` | 0 | the fund, with an income of 50.25 |
| Investment Income | -50.25 | the category |

Not in this change: reinvested dividends, the units bought with premiums, fees, Royal London.

## Approaches

- **A. One transaction, created when the credit arrives (chosen).** The same as the existing entries.
  Needs a small change in `banktivity-cli`.
- **B. A dividend in the policy's account, then a transfer to the bank account.** No change in
  `banktivity-cli`, but two entries per dividend, unlike the existing ones.
- **C. Created on Great Eastern's payment date.** The bank account's balance would be wrong until the
  credit arrives.

## Configuration

A policy gets a `banktivityAccount`, as OCBC's investment account has. Without it, only prices are read,
as today.

```jsonc
"great eastern": {
  "accounts": [
    {
      "id": "0123456789",
      "type": "investment",
      "banktivityAccount": "life insurance",
      "funds": { "GreatLink Sample Income Fund": "glsif" }
    }
  ]
}
```

- Several policies may have the same `banktivityAccount`.
- `loanAccount` and `importFrom` stay refused for Great Eastern. Nothing is created without a credit that
  Banktivity doesn't have yet, so no start date is needed.
- `--only=prices` doesn't read dividends. `--only=transactions` opens Great Eastern for them.

## Reading the dividends

- They are read on the policy page already opened for the prices: no other login or page.
- The table is found by its column titles, not its position. Each row gives the fund, the disbursement
  method, the amount with its currency, and the payment date.
- Only `DIRECT CREDIT` rows are used.
- Fund names are matched in full with the policy's `funds`, as for prices. A dividend of a fund that isn't
  in the config is reported.
- Only the rows shown first are read. They are the most recent, and a credit only needs the last 3 weeks.
- A table that is missing or can't be understood is a problem of that policy. Its prices are still kept.

## Matching a credit

A credit is **a policy's** when it is positive and its bank text has the `id` of a policy with a
`banktivityAccount`. It matches a dividend when all of these are true:

- same policy
- same amount and currency
- credited 0 to 21 days after the payment date

Matching uses every credit the bank delivered, before duplicate detection, so that a dividend whose credit
Banktivity already has isn't used for another one. Only the credits that duplicate detection leaves are
then created.

| Result | What happens |
|---|---|
| One credit, one dividend | Created |
| Several possible dividends or credits | Not created, reported |
| No dividend, or the policy couldn't be read | Not created, reported |
| Dividend without a credit yet, up to 21 days old | Nothing, listed as expected |

- A credit that isn't created is found again on the next run. One that isn't a dividend is reported until
  it is entered by hand, after which duplicate detection knows it.
- These credits never go through the payee rules, schedules or transfer pairing.
- Reports name the Banktivity account, date and amount, never the policy number.

## Creating it

**banktivity-cli.** `transactions import` accepts an `income` in a line's `security`, for a dividend paid
into another account:

```json
{"account_name": "life insurance", "amount": 0, "cleared": true,
 "security": {"symbol": "GLSIF", "income": 50.25}}
```

- The line's amount must be 0, `income` must be positive, and the other bank lines must add up to it.
- It is stored as Banktivity stores its own: distribution type 2, no shares, price or fee, and a link to the
  category's line.
- Without `income`, an import works exactly as before.

**banktivity-sync.**

- The title is `Dividend <symbol>`, as for OCBC's investment account.
- The credit's line is *NEW* and keeps the bank's text, which duplicate detection needs.
- The policy's line is cleared, as in the existing entries.
- `--undo-import` deletes the transaction as a whole.
- A run that may create dividends stops before any login if the installed `banktivity-cli` doesn't support
  `income`.

**Existing behaviour to protect.** Once a policy has a `banktivityAccount`, that account must not count as
one whose transactions are downloaded. Otherwise a transfer paying the premiums would wait 3 days for
another side that never comes.

## What you see

- The import plan lists the dividends under *Investment entries*, with the account the cash goes to.
- Reported credits are under *Not created, to check by hand*.
- Dividends not credited yet are under *Dividends expected*.

## Order of work

1. `banktivity-cli`: the `income` field, with tests, then a release from the fork.
2. `banktivity-sync`: config, reading, matching, creating, README.
3. A dry run on the real site. It is the first time the table is read live: the column titles are known from
   a screenshot, not from the page's source.
4. A real run once a new credit arrives, checked in Banktivity against an entry made by hand.
