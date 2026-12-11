# Switchback 1.0 scope

An original, AI-assisted local PostgreSQL change-rehearsal workbench. Java/Spring Boot backend, Svelte/TypeScript UI and actual PostgreSQL databases. The workflow prepares an internally consistent logical backup, restores it into an isolated database, executes trusted transactional SQL changes, checks explicit assertions, verifies reverse scripts and independently restores the baseline again. A reasoned operator approval binds the pack revision, source fingerprint and backup evidence. Applying to the owned local target records a transaction stamp alongside the changes; a lost commit acknowledgement is reconciled from that stamp before a retry.

## Completed release boundary

- Own isolated loopback PostgreSQL workspace only. No production database connections, credentials upload, cloud deployment, Kubernetes, arbitrary external target registration or regulated-system compliance claims.
- Original synthetic data and trusted local SQL packs. This is not an untrusted SQL sandbox. The execution role is restricted; parser/statement boundaries additionally reject transaction-control commands, nontransactional concurrent index operations and psql metacommands. Supported SQL and assertion contracts are explicit.
- Logical pg_dump/pg_restore and transactional migration rehearsal. No physical backup, WAL archiving, point-in-time recovery, continuous replication or cross-major upgrade guarantee.
- Captured before/after fingerprints and explicit data assertions are bounded evidence, not proof of every application invariant. A successful restore is verified against the recorded baseline snapshot, not concurrent writes occurring later.
- Reversal is tested only under the declared pack assumptions. Pack approval does not certify production safety, zero downtime, backward compatibility with arbitrary application versions or regulatory compliance.
- One local operator with CSRF/session protections on a loopback HTTP interface. OS-local trust boundary, not internet authentication or multi-user RBAC.
- Public walkthrough shows actual curated synthetic local receipts and SQL. It is read-only. The full backend and PostgreSQL run locally without paid services.

Release requires real PostgreSQL transaction/restore and failure tests, browser workflows, a native crash/restart reconciliation, exact dependency licenses, filtered source and release archives, secret scans and verified public bytes. Previous projects and their private data remain untouched.
