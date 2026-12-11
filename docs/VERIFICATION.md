# Verification and reproducible evidence

## Java and real PostgreSQL

49 JUnit cases passed locally: 31 SQL-contract cases and 18 integration cases against a separately marked PostgreSQL 19 workspace. These cover actual backup/restore, supported object/row fingerprints, bad forward/reverse SQL, role restrictions, source/pack/archive drift, cancellation, deadlines, concurrent admission, snapshot consistency and stamp reconciliation. Real integration tests are opt-in locally and mandatory in CI. A skipped integration class is not a database pass.

## Native process failure

`scripts/verify_native.py` records 27 native assertions using HTTP and actual PostgreSQL, with no mock database. It launches and tracks only its own JVM children. The test-only marker barriers are disabled in normal startup.

- Before COMMIT: kill the child while the target transaction is still open. PostgreSQL rolls it back. Startup records uncertainty, then reconciliation finds no stamp and the original counter/fingerprint. No change is repeated.
- After COMMIT: confirm a visible stamp and changed counter, then kill before the control acknowledgement. Startup records uncertainty; reconciliation finds the committed stamp and matching state. The counter remains one and the stamp remains single.

The final proof is in `NATIVE_VERIFICATION.json`. `showcase/` contains only six curated synthetic runs from that verification, including healthy reversal, broken backfill, incomplete reverse, drift and both native crash cases. The exported SQL, receipts and recorded timings are actual observations of this local run. They are not performance benchmarks, customer work or production telemetry.

## Interface

The `PostgreSQL and browser checks` workflow runs 17 Playwright scenarios against the actual built Java service and real PostgreSQL plus the separate static viewer. It exercises local review/apply/reverse, failure/drift/edit/import/cancellation flows, actual HTTP downloads and hashes, boundary rejection, history/schema views and three views at four screen widths. Chromium's sandbox is enabled. GitHub Actions is the source of truth for the current automated result; local native UI review is recorded separately. Native review also passed 24 view/width checks: twelve with an applied receipt and twelve with a real rehearsal and an 80-character target label. The recorded results are in `RESPONSIVE_VERIFICATION.json` and `LONG_NAME_VERIFICATION.json`.

## Public/private boundary

Public exports contain original synthetic data and bounded evidence. Connection strings, passwords, physical workspace paths, private logical archives, database files, environments and toolchains are excluded. Backup metadata records its hash/size without hosting the backup. Public mutation buttons are disabled and no backend is deployed there.

Release preparation checks each source archive entry against Git bytes, each static viewer file against the published HTTP response, all three downloaded release assets against their hashes and the release tag against the reviewed commit. Source and Git history are scanned for secrets before publication. This is evidence for the documented local boundary, not a production security audit or compliance certificate.
