# Switchback recorded local rehearsal

Target: Commit boundary — after
Run: run_7a458e407105428caa79a188bdeb8f9b
Pack: Decimal amounts → minor units / revision 1
Pack SHA-256: acce9d8ada4cfbb466976f9a357012f89ed5e0c6dd5136cbc73e231deca53b4d
Backup SHA-256: 86415622dfc53aa6d5f8e3cdb667bd51a45a9d33f9f18573adad6d899418e326
Recorded state: applied

## Actual observations

- baseline: Observe the exact source snapshot — observed, 13.03 ms.
- backup: Create application-schema logical backup — passed, 32.98 ms.
- restore: Restore an isolated candidate — passed, 64.86 ms.
- forward: 001_expand.sql · Expand without removing the old amount — executed, 1.04 ms.
- forward: 002_backfill.sql · Backfill exact minor units — executed, 1.52 ms.
- forward: 003_validate.sql · Validate parity and require a value — executed, 1.07 ms.
- forward: 004_index.sql · Create a transactional lookup index — executed, 1.02 ms.
- forward: 005_contract.sql · Expose the v2 read contract — executed, 0.73 ms.
- forward: Observe forward assertions — observed, 59.42 ms.
- forward: Commit the forward rehearsal — passed, 68.03 ms.
- reverse: 005_contract.sql · Expose the v2 read contract — executed, 0.46 ms.
- reverse: 004_index.sql · Create a transactional lookup index — executed, 0.20 ms.
- reverse: 003_validate.sql · Validate parity and require a value — executed, 0.45 ms.
- reverse: 002_backfill.sql · Backfill exact minor units — executed, 1.22 ms.
- reverse: 001_expand.sql · Expand without removing the old amount — executed, 0.65 ms.
- reverse: Observe reverse assertions — observed, 50.89 ms.
- reverse: Commit the reverse rehearsal — passed, 59.45 ms.
- recovery: Independently verify the original backup again — passed, 64.26 ms.
- target-apply: 001_expand.sql · Expand without removing the old amount — executed, 0.43 ms.
- target-apply: 002_backfill.sql · Backfill exact minor units — executed, 1.22 ms.
- target-apply: 003_validate.sql · Validate parity and require a value — executed, 0.94 ms.
- target-apply: 004_index.sql · Create a transactional lookup index — executed, 1.08 ms.
- target-apply: 005_contract.sql · Expose the v2 read contract — executed, 0.71 ms.
- target-transaction: Observe target changes before commit — observed, 56.97 ms.
- reconciliation: Inspect the durable target transaction stamp — passed, 28.20 ms.

## Review

Inspected the native SQL, explicit assertions, exact reversal and independent restore.

## Outcome

Reconciled from the matching durable transaction stamp. No SQL was repeated. Current target matches that committed observation.

## Scope

This record authorizes no production operation. The public viewer runs no database, accepts no credentials and hosts no private backup archive. Run the full owned local workbench to create new rehearsals.
