# Why this product exists

Database change work is hard to review when “backup exists” and “rollback script attached” are accepted without trying them. An uncertain commit introduces a second problem: repeating a migration can double a data change even though the application never received success.

Switchback makes that narrow workflow concrete. Its five-file synthetic amount migration is tested on a restored snapshot, reversed and compared with the baseline. A separate restore checks that the backup itself is usable. Approval names the exact evidence. The transaction stamp bridges the target transaction and the control store's acknowledgement.

The incomplete reverse is an intentional demonstration of why selected assertions alone are insufficient: those assertions pass, while the settings counter makes the full supported fingerprint differ. The crash-after-commit case demonstrates why a durable stamp is useful: the change has committed once and explicit reconciliation must not repeat it.

Java/Spring Boot was chosen for a conventional backend transaction boundary, PostgreSQL for actual transactional DDL and exported snapshots, and Svelte/TypeScript for a compact operator workbook. The design separates SQL, phase journal and evidence rather than presenting another metric dashboard.

This is an original AI-assisted portfolio implementation, not a client case study. Its value is reviewable code and reproducible behavior. Commercial production work would require project-specific target integration, application compatibility checks, operational ownership, authentication/deployment design and a broader database-object contract.
