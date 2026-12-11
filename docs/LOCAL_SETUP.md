# Run Switchback locally

Use a fresh checkout with Java 25, Maven 3.9+, Node 26/npm 11+, Python 3.13 and PostgreSQL 19 command-line binaries (`initdb`, `pg_ctl`, `pg_dump`, `pg_restore`). The setup is for macOS/Linux, one trusted local operator. These toolchains are not redistributed. Install them from their official distributions.

From the repository root:

```sh
python3 -m venv .venv
.venv/bin/python -m pip install --require-hashes -r requirements-dev.lock
.venv/bin/python scripts/local_postgres.py start --bin /absolute/path/to/postgresql/19/bin
mvn -B test package
cd frontend
npm ci --ignore-scripts
npm run check
npm run build
cd ..
java -jar target/switchback-1.0.0.jar
```

Open http://127.0.0.1:8880 . The default interface and database bind only to loopback. Port 55470 must be free. The setup generates private random credentials under ignored `.switchback/` with a workspace nonce and validates that nonce on every database connection. It does not connect to an existing user database. Never add this folder to Git.

JUnit's SQL-contract cases run with the command above. Integration cases deliberately skip unless an **explicit separate test workspace** is supplied:

```sh
.venv/bin/python scripts/local_postgres.py start --bin /absolute/path/to/postgresql/19/bin --directory .artifacts/integration-db --port 55471 --test-workspace
SWITCHBACK_TEST_CONFIG="$PWD/.artifacts/integration-db/config.json" mvn -B test package
```

Never point test configuration at the interactive workspace. The integration suite verifies the test marker, creates only its own registered synthetic fixtures and cleans those fixtures afterward.

## First complete workflow

1. Select an owned target and the “Decimal to minor units” pack. Inspect all five forward/reverse files and explicit checks.
2. Rehearse. The journal records backup, restore, each SQL/check phase, exact reversal and a second baseline restore. Compare the schema and evidence tabs.
3. Write a review note and approve the exact evidence. Type the owned target label to apply. The target changes for real.
4. Reverse the applied change. The recorded baseline must match again.
5. Choose either broken pack to inspect failure handling. Make a synthetic target change to see a stale approval blocked.

Import accepts the JSON contract illustrated by `packs/01-minor-units.json`; it does not upload database credentials. Editing creates a new pack revision and invalidates prior approval. Do not import untrusted SQL.

## Stop and resume

Stop the foreground Java process normally, then stop only this workspace:

```sh
.venv/bin/python scripts/local_postgres.py stop --bin /absolute/path/to/postgresql/19/bin
```

Use the same start command to resume; private configuration is preserved. In-flight operations become uncertain after a process restart. Use the explicit reconcile action before considering any retry. Do not manually rerun SQL to guess an uncertain outcome.

## Automated browser and native verification

CI creates a separate digest-pinned official PostgreSQL container, runs the real database suite and the actual browser workflows. Locally, browser checks require the built JAR, frontend, public viewer, explicit isolated test workspace and a Playwright Chromium installation. `frontend/playwright.config.ts` uses ports 8882/8883 and enables the Chromium sandbox.

`scripts/verify_native.py` is an explicit destructive failure test **only for this product's owned synthetic workspace**. It launches its own JVM children on port 8884 and kills those exact children at test-only commit barriers. Read the script and verification documentation before running; it is not part of ordinary startup.

## Static evidence viewer

```sh
node scripts/build-showcase.mjs
python3 -m http.server 8883 --bind 127.0.0.1 --directory .artifacts/showcase-site
```

This build uses the checked-in curated synthetic receipts and disables mutations. Serve it over HTTP; opening the HTML as a file URL does not load its data. It hosts no private database archive.
