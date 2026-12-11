# Trusted SQL and evidence contract

Switchback accepts a bounded JSON pack with a name, notes, ordered change files (name/up/down) and phase-specific scalar SELECT assertions. The original packs are executable examples. SQL is trusted local operator input, not hostile content. The lexer and restricted database role are additional boundaries, not a general SQL security proof.

Changes execute inside one transaction with local statement/lock deadlines. Forward files run in order; down files run in reverse order. Supported demonstrations use ordinary application-schema tables/views, INSERT/UPDATE/DELETE and transactional ALTER/CREATE/DROP/INDEX statements. Assertions are scalar SELECT results compared with their declared expected value. Check queries must be read-only; they are not an application test suite.

The lexer respects quoted identifiers, dollar strings, escaped strings and nested comments. It rejects transaction control, psql metacommands, COPY, DO/CALL, function/procedure creation, role/database/extension changes, concurrent indexes and advanced features outside the fingerprint contract, including sequences/serial/identity, partitions/inheritance, generated columns, triggers/rules and row-security changes. An unsupported operation must be implemented and its evidence contract extended before admission; bypassing this boundary invalidates the documented scope.

## What the fingerprint covers

The `app` schema's supported ordinary tables and views: column names/types/defaults/nullability, constraints, indexes, view definitions and canonical JSONB row contents. Stable key ordering is explicit. It excludes control and operation-stamp metadata. Row ordering, object OIDs, physical layout, planner statistics, grants/ACLs and every possible PostgreSQL object type are not certified. The trusted seed/pack contract avoids unsupported objects.

A repeatable-read transaction exports a PostgreSQL snapshot. Baseline inspection and `pg_dump --snapshot` refer to that snapshot. A restore is compared with the recorded baseline; subsequent source writes are a separate drift condition. Comparing a backup with a later live state would be an invalid snapshot assertion.

The target is rechecked on approval, apply and reversal. Pack hash, exact evidence hashes, artifact bytes and state/version gates must agree. A source change blocks the old run; create a new rehearsal. Ordinary indexes are transactional here; no online or zero-lock migration guarantee is implied.

## Ambiguous outcomes

An operation UUID, direction and fingerprints are stamped in the **same target transaction** as the change. The control store may lose the acknowledgement after that transaction commits. Startup does not infer success from a pending state and does not execute SQL again. It records uncertainty; explicit reconciliation reads the target stamp and fingerprint to distinguish committed, rolled-back and inconsistent outcomes. A present stamp with an unexpected fingerprint is a block, not permission to repeat work.

Only one operation per target is admitted. A transaction-level advisory claim is held through cleanup and the terminal control-state commit. Recovery respects claims held by another running instance.
