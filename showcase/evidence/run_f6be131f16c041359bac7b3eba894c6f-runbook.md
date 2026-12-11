# Switchback recorded local rehearsal

Target: Native change review
Run: run_f6be131f16c041359bac7b3eba894c6f
Pack: Decimal amounts → minor units / revision 1
Pack SHA-256: acce9d8ada4cfbb466976f9a357012f89ed5e0c6dd5136cbc73e231deca53b4d
Backup SHA-256: d5aa04675b2da3d1d96958566d6e703cad1b3999c1da10932e2f92fa47f40f80
Recorded state: blocked

## Actual observations

- baseline: Observe the exact source snapshot — observed, 7.82 ms.
- backup: Create application-schema logical backup — passed, 35.28 ms.
- restore: Restore an isolated candidate — passed, 70.70 ms.
- forward: 001_expand.sql · Expand without removing the old amount — executed, 0.77 ms.
- forward: 002_backfill.sql · Backfill exact minor units — executed, 1.26 ms.
- forward: 003_validate.sql · Validate parity and require a value — executed, 0.93 ms.
- forward: 004_index.sql · Create a transactional lookup index — executed, 0.97 ms.
- forward: 005_contract.sql · Expose the v2 read contract — executed, 0.67 ms.
- forward: Observe forward assertions — observed, 48.41 ms.
- forward: Commit the forward rehearsal — passed, 56.29 ms.
- reverse: 005_contract.sql · Expose the v2 read contract — executed, 0.47 ms.
- reverse: 004_index.sql · Create a transactional lookup index — executed, 0.27 ms.
- reverse: 003_validate.sql · Validate parity and require a value — executed, 0.34 ms.
- reverse: 002_backfill.sql · Backfill exact minor units — executed, 1.11 ms.
- reverse: 001_expand.sql · Expand without removing the old amount — executed, 0.53 ms.
- reverse: Observe reverse assertions — observed, 46.61 ms.
- reverse: Commit the reverse rehearsal — passed, 53.93 ms.
- recovery: Independently verify the original backup again — passed, 70.71 ms.
- review: Block admission against changed evidence — blocked, 9.42 ms.

## Review

No approval recorded.

## Outcome

Admission blocked: The owned target changed after the recorded snapshot. Start a fresh rehearsal.

## Scope

This record authorizes no production operation. The public viewer runs no database, accepts no credentials and hosts no private backup archive. Run the full owned local workbench to create new rehearsals.
