# Switchback

**Rehearse a PostgreSQL change. Prove its return path. Resolve an uncertain commit.**

An original local workbench for reviewing trusted transactional SQL against owned synthetic PostgreSQL targets. It makes the evidence inspectable: the exact SQL revision, exported snapshot, backup hash, explicit assertions, schema/data fingerprints and durable transaction stamp.

[Recorded walkthrough](https://semmalexx.github.io/switchback/) · [Release](https://github.com/SemmAlexx/switchback/releases/tag/v1.0.0) · [Scope](docs/SCOPE.md) · [Run locally](docs/LOCAL_SETUP.md)

![Switchback SQL workbook](docs/images/workbook.jpg)

## A concrete change

The included five-file pack migrates 240 synthetic orders from decimal amounts to integer minor units, adds a lookup index and replaces a reporting view. Switchback restores an actual snapshot into a scratch database, executes the pack, checks amount parity and reverses it. A second independent restore must match the same baseline. The owned target remains unchanged during rehearsal.

A deliberately broken backfill fails its amount assertion. A deliberately incomplete reverse passes its selected baseline checks but fails the full declared schema/data fingerprint. Those are actual PostgreSQL outcomes, not animated success states.

Before an approved change reaches the local target, the pack revision, source fingerprint and backup hash are checked again. Changes and an operation stamp commit together. If the JVM dies after COMMIT but before acknowledging it, explicit reconciliation reads the stamp and records the committed outcome **without repeating the SQL**.

## What is complete

- Java 25 / Spring Boot 4.2 backend, PostgreSQL 19, Svelte 5 / TypeScript interface.
- SQL workbook with forward/reverse scripts, explicit checks, import and versioned editing.
- Snapshot-consistent `pg_dump`, actual `pg_restore`, scratch execution, cancellation and deadlines.
- Schema/data evidence, review note, typed target confirmation, drift and archive-tamper gates.
- Separate control store, restricted execution role, atomic admission and durable uncertain-outcome recovery.
- Local metadata, runbook and backup downloads; filtered public receipts contain no backup contents or credentials.

The public site is a **read-only viewer of six actual native runs**. It runs no Java service or database. The full workbench runs locally without paid APIs or hosting.

## Verification

The source includes 49 JUnit cases: 31 SQL-contract cases and 18 actual PostgreSQL integration cases. The native verification records 27 checks, including two real JVM SIGKILL cases on opposite sides of COMMIT. See [native results](docs/NATIVE_VERIFICATION.json), [verification method](docs/VERIFICATION.md) and the repository's **PostgreSQL and browser checks** workflow for the current browser result.

No customer deployment, paid engagement, production availability, regulated-system certification or performance benchmark is claimed. This is an original, AI-assisted portfolio product with a finished, bounded local workflow.

## Boundaries that matter

This is for one trusted OS-local operator and **trusted SQL**, not an untrusted SQL sandbox. It creates its own local synthetic databases; external target registration and production credentials are not supported. Fingerprints cover the declared application-schema objects and rows, not all PostgreSQL semantics. There is no physical backup, PITR, HA or zero-downtime guarantee. Read [the SQL contract](docs/SQL_CONTRACT.md) and [release scope](docs/SCOPE.md) before use.

Original code, UI and synthetic inputs: MIT. Dependencies retain their upstream terms in [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt) and the [exact runtime inventory](docs/DEPENDENCY_INVENTORY.json). Toolchains, environments, databases, credentials, backup binaries and build caches are excluded from source releases.
