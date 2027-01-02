# Match uncleared entries: implementation plan

**Goal:** mark an uncleared Banktivity entry as cleared and *MATCHED* when the bank's download confirms it.

**Architecture:** two new `banktivity-cli` commands change one line item's state. `banktivity-sync` finds the lines during duplicate detection, lists them in the import plan, and marks them in `DirectImporter`, which can also undo it.

**Tech stack:** Swift and Core Data (CLI); Java 25, Spring Boot, JUnit (app).

**Spec:** `docs/superpowers/specs/2027-01-02-match-uncleared-design.md`

## Global constraints

- Payee, category, date, amount, note and memo of the entry never change.
- Invented data only in code, tests, docs and commits.
- The live vault is only read. Writes are tried on a copy.
- Nothing is released without the user's approval.

## Review focus

- A cross-currency transfer: the amount to compare is the one in the line's account.
- Two equal amounts a few days apart, on either side: nothing is marked.
- A cleared entry nearby that no download matched: it could be the right one, so nothing is marked.
- A write that times out: the undo must still know about it.
- A second `--undo-import` after an interrupted one.

## Decisions beyond the spec

- The commands take `--file`, as `transactions import` does, not `--input`.
- The app marks lines one call at a time: there are few, and one refusal then doesn't stop the others.
- The app records a line before marking it. Undoing a line that wasn't marked in the end does nothing.

## Task 1: `transactions match` and `unmatch` (banktivity-cli)

**Files:** create `Sources/BanktivityLib/Repositories/LineMatching.swift`, `Tests/BanktivityLibTests/LineMatchingTests.swift`; modify `TransactionCommands.swift`, `README.md`, `CHANGELOG.md`.

**Produces:**

- `TransactionRepository.match(_ lines: [LineToMatch]) throws -> [LineItemDTO]`, from `[{"line_item_id": 1, "amount": -12.5, "date": "2026-11-24", "details": "BANK TEXT"}]`
- `TransactionRepository.unmatch(_ lines: [LineToUnmatch]) throws -> [LineItemDTO]`, from `[{"line_item_id": 1, "details": "BANK TEXT"}]`
- Errors start with `Nothing was matched` and `Nothing was unmatched`. Unmatching a line without an import record says `has no import record`.

- [ ] Tests: marks the line as cleared with a *matched* record; keeps title, date, amount and the other line; refuses a missing, cleared, already imported, investment or statement line and another amount; one bad line changes nothing; compares a cross-currency line in its account's currency; `unmatch` restores the line; refuses another text and a line in a statement; marks the transaction as modified.
- [ ] Implement, run the whole suite, commit.
- [ ] On a copy of a real vault: match an uncleared line, compare its record with Banktivity's own matched ones, unmatch, compare with the original.

## Task 2: find the lines (banktivity-sync)

**Files:** `BanktivityEntry`, `BanktivityCliServiceImpl.findEntries`, `TransactionDeduplicationServiceImpl`, `DedupReport`.

**Produces:** `BanktivityEntry(date, amount, title, rawDetails, long lineId, boolean cleared)`, with the 4-argument constructor for a cleared line; `DedupReport.confirmed()`, a list of `Confirmed(String account, BanktivityEntry entry, Transaction transaction)`; `DedupReport.unsure()`, the matched uncleared entries with a second candidate.

- [ ] Tests: each rule of the spec's *When a match is sure enough*, and the third review focus.
- [ ] Implement, commit.

## Task 3: plan and write

**Files:** `ImportPlan`, `BanktivityWriter`, `BanktivityCliServiceImpl`, `DirectImporter`, `ImportFolder`, `BanktivitySyncApplication`, `README.md`.

**Produces:** `BanktivityWriter.canMatch()`, `match(long lineId, BigDecimal amount, LocalDate date, String details)`, `unmatch(long lineId, String details)`.

- [ ] Tests: the plan's section; the command and its input; a run that only marks lines copies the vault and can be undone; a refusal is reported and the others go on; an older CLI; undo after a timeout; undo run twice.
- [ ] Implement, update the README, run everything, commit.
- [ ] Independent review of both branches, then a trial dry run.
