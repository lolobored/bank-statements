# Mark existing uncleared entries as matched

## Why

Some transactions are entered in Banktivity before the bank shows them, such as a loan payment. When the bank's download arrives, duplicate detection recognises the entry and skips the download. Nothing is created twice, but the entry stays uncleared and has to be cleared by hand. Banktivity's own import clears it and shows it as *MATCHED*. This does the same.

## Goals

- A downloaded transaction that matches an **uncleared** line marks that line as cleared and *MATCHED*, with the bank's text in its import record.
- The dry run lists what would be marked. `--undo-import` reverses it.

## Not changed

- The entry's payee, category, date, amount, note and memo.
- Lines that are already cleared, or belong to a reconciled statement, or already have an import record.
- The other side of a transfer: only the line of the downloaded account is marked. The loan's side of a loan payment stays as it is.
- Investment lines (purchases, sales, dividends, fees). They can come later if needed.

## When a match is sure enough

Marking changes an entry made by the user, so it asks for more than skipping does:

1. Duplicate detection matched the download to this line, as today: same amount, date within `dateTolerance`, similar description.
2. **Only one candidate:** no other downloaded transaction of the run and no other uncleared line of the account has the same amount within `dateTolerance`. Otherwise nothing is marked, and the run says so.

The second rule matters most for accounts with a low `descriptionSimilarity`, where the amount and date decide alone. Skipping the download isn't affected by it.

## Parts

### banktivity-cli (first, as its release is slow)

`transactions match --input <file>` takes a list of line id, expected amount, and the bank's text, date and amount. For each line it:

- refuses a line that is missing, cleared, in a statement, already has an import record, or whose amount isn't the expected one
- sets the line to cleared
- adds the import record, with the same fields as `transactions import` writes for `"match": "matched"`
- marks the transaction as modified, as clearing it through a statement does today. Whether another device then shows it too is checked before the release

All lines of a call are written, or none. It refuses while Banktivity is open, like the other writes.

`transactions unmatch --input <file>` reverses it: removes that import record and sets the line to uncleared. It refuses a line whose import record isn't the one `match` wrote, or that has joined a statement since.

`transactions list` and `get` already give the line's id and cleared state.

### banktivity-sync

| Part | Change |
|---|---|
| `BanktivityEntry` | Also holds the line's id and whether it's cleared |
| `TransactionDeduplicationService` | Returns the matched uncleared lines that are sure enough, and reports the others |
| `ImportPlan` | New section *Existing entries to mark as matched* |
| `BanktivityWriter` | `match`, `unmatch` and `canMatch` |
| `DirectImporter` | Marks the lines after creating the new transactions, under the same copy of the vault and the same Ctrl-C protection |
| `ImportFolder` | Records the marked lines in a file of their own, so that an undo reverses them |
| Summary | `Transactions: 2 created, 1 matched, 0 failed` |

With a `banktivity-cli` that can't match, the run goes on as today and logs that an update is needed.

A run that only marks lines also copies the vault first, and can be undone.

## Approaches considered

1. **Cleared, matched and the bank's text (chosen).** Same result as Banktivity's own import. The stored text also makes the next run recognise the entry by its description.
2. **Cleared only.** Smaller, but without the *MATCHED* badge, which is what shows that the bank confirmed the entry.
3. **Delete the entry and create the bank's one.** No new CLI command, but it loses the user's category, note and any link to a schedule or transfer. Rejected.

## Tests

- **CLI:** each refusal, the stored fields, all or none, `unmatch`, and the modification date. Then on a copy of a real vault: compare a marked line with one Banktivity matched itself, and check that `unmatch` restores the original state.
- **App:** a single match is marked; two equal amounts nearby aren't; a cleared line is left alone; the dry run writes nothing; an undo after an interrupted run; an older CLI.

## Order

1. CLI command, tested on a copy, released.
2. App change, dry run on the real accounts, release.
