package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Runner implements AutoCloseable {
  public final Store store;
  public final Database db;
  private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
  private final ConcurrentHashMap<String, AtomicBoolean> cancellations = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Statement> statements = new ConcurrentHashMap<>();

  public Runner(Store store) {
    this.store = store;
    this.db = store.db;
  }

  private static double elapsed(long start) {
    return (System.nanoTime() - start) / 1_000_000.0;
  }

  private void event(
      Run r,
      String phase,
      String label,
      String state,
      long start,
      List<Observation> checks,
      String detail)
      throws Exception {
    r.phase = phase;
    r.events.add(new Event(phase, label, state, elapsed(start), now(), checks, detail));
    store.save(r);
  }

  private Path folder(Run run) {
    require(run.id.matches("run_[a-f0-9]{32}"), 500, "run_identity", "Invalid run identifier.");
    return db.directory.resolve("runs").resolve(run.id);
  }

  public Path backup(Run run) throws Exception {
    Path p = folder(run).resolve("baseline.dump");
    require(
        Files.isRegularFile(p)
            && !run.dumpSha256.isBlank()
            && hash(Files.readAllBytes(p)).equals(run.dumpSha256),
        409,
        "backup_changed",
        "The recorded backup is missing or its checksum changed. Start a fresh rehearsal.");
    return p;
  }

  private void checkpoint(Run run, AtomicBoolean cancel) throws Exception {
    if (cancel.get()
        || Thread.currentThread().isInterrupted()
        || store.run(run.id).cancellationRequested)
      throw new InterruptedException("Rehearsal cancelled.");
  }

  private void passed(List<Observation> checks) {
    require(
        checks.stream().allMatch(Observation::passed),
        422,
        "assertion_failed",
        "An explicit data assertion failed. Inspect the expected and observed values.");
  }

  public Run rehearse(String sourceId, String packId) throws Exception {
    Source source = store.source(sourceId);
    Pack pack = SqlContract.validate(store.pack(packId));
    Connection claim = db.claim(sourceId);
    Run run = new Run();
    run.id = id("run_");
    run.sourceId = sourceId;
    run.sourceName = source.name();
    run.pack = pack;
    run.packHash = pack.fingerprint();
    run.state = "running";
    run.phase = "backup";
    run.createdAt = now();
    try {
      store.insert(run);
    } catch (Exception e) {
      claim.close();
      throw e;
    }
    AtomicBoolean cancel = new AtomicBoolean();
    cancellations.put(run.id, cancel);
    workers.submit(() -> {
      try (claim) {
        rehearseWorker(run, source, cancel, claim);
      } catch (Exception e) {
        fail(run, e, cancel.get());
      } finally {
        cancellations.remove(run.id);
        statements.remove(run.id);
      }
    });
    return store.run(run.id);
  }

  private void rehearseWorker(Run r, Source source, AtomicBoolean cancel, Connection claim)
      throws Exception {
    List<String> scratch = new ArrayList<>();
    try {
      Files.createDirectories(folder(r));
      Path dump = folder(r).resolve("baseline.dump");
      long start = System.nanoTime();
      try (Connection c = db.owner(source.database())) {
        c.setReadOnly(true);
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        c.setAutoCommit(false);
        r.baseline = db.fingerprint(c);
        var checks = db.checks(c, r.pack.baselineChecks());
        event(
            r,
            "baseline",
            "Observe the exact source snapshot",
            "observed",
            start,
            checks,
            "Source rows and catalog definitions observed in one repeatable-read snapshot.");
        passed(checks);
        checkpoint(r, cancel);
        start = System.nanoTime();
        db.dump(c, source.database(), dump, cancel);
        c.commit();
      }
      r.dumpSha256 = hash(Files.readAllBytes(dump));
      event(
          r,
          "backup",
          "Create application-schema logical backup",
          "passed",
          start,
          List.of(),
          Files.size(dump)
              + " bytes; SHA-256 recorded. Exported snapshot ties the dump to the baseline"
              + " fingerprint.");
      checkpoint(r, cancel);
      start = System.nanoTime();
      String candidate = db.createDatabase("probe");
      scratch.add(candidate);
      db.restore(candidate, dump, cancel);
      Fingerprint clone = db.fingerprint(candidate);
      require(
          clone.combined().equals(r.baseline.combined()),
          422,
          "clone_mismatch",
          "The restored candidate does not match the baseline snapshot.");
      event(
          r,
          "restore",
          "Restore an isolated candidate",
          "passed",
          start,
          List.of(),
          "Independent pg_restore completed; schema and data match the baseline.");
      checkpoint(r, cancel);
      executeCandidate(r, candidate, false, cancel);
      checkpoint(r, cancel);
      executeCandidate(r, candidate, true, cancel);
      checkpoint(r, cancel);
      start = System.nanoTime();
      String restored = db.createDatabase("probe");
      scratch.add(restored);
      db.restore(restored, dump, cancel);
      r.restored = db.fingerprint(restored);
      require(
          r.restored.combined().equals(r.baseline.combined()),
          422,
          "restore_mismatch",
          "The independent recovery restore does not match the baseline.");
      event(
          r,
          "recovery",
          "Independently verify the original backup again",
          "passed",
          start,
          List.of(),
          "A second fresh database matches the recorded baseline schema and rows.");
      checkpoint(r, cancel);
    } finally {
      for (String name : scratch)
        try {
          dropProbe(name);
        } catch (Exception ignored) {
          /* Only generated scratch databases may remain; target and backup are preserved. */
        }
    }
    r.state = "ready";
    r.phase = "review";
    r.endedAt = now();
    r.reason =
        "Forward checks, exact reversal and independent backup restore passed. Review the"
            + " evidence before approving the owned local target.";
    store.complete(r, claim);
  }

  private void dropProbe(String name) throws Exception {
    require(
        name.matches("swb_probe_[a-f0-9]{24}"),
        500,
        "scratch_boundary",
        "Only an owned scratch database can be removed.");
    try (Connection c = db.owner("swb_control");
        Statement s = c.createStatement()) {
      s.execute("DROP DATABASE " + Database.quote(name));
    }
  }

  private void executeCandidate(Run r, String database, boolean reverse, AtomicBoolean cancel)
      throws Exception {
    String phase = reverse ? "reverse" : "forward";
    long all = System.nanoTime();
    try (Connection c = db.writer(database)) {
      c.setAutoCommit(false);
      try {
        scripts(c, r, reverse, phase, cancel);
        List<Observation> checks =
            db.checks(c, reverse ? r.pack.baselineChecks() : r.pack.forwardChecks());
        Fingerprint observed = db.fingerprint(c);
        if (reverse) r.reversed = observed;
        else r.forward = observed;
        event(
            r,
            phase,
            "Observe " + phase + " assertions",
            "observed",
            all,
            checks,
            "Assertions and fingerprints were observed inside the still-open transaction.");
        passed(checks);
        if (reverse)
          require(
              observed.combined().equals(r.baseline.combined()),
              422,
              "reversal_mismatch",
              "Reverse SQL did not reproduce the exact baseline schema and data, even if selected"
                  + " assertions passed.");
        checkpoint(r, cancel);
        c.commit();
        event(
            r,
            phase,
            "Commit the " + phase + " rehearsal",
            "passed",
            all,
            List.of(),
            "All scripts and explicit assertions completed in one PostgreSQL transaction.");
      } catch (Exception e) {
        c.rollback();
        event(
            r,
            phase,
            "Roll back the failed rehearsal transaction",
            "rolled_back",
            all,
            List.of(),
            "The candidate transaction was rolled back; the owned target was never used for"
                + " rehearsal SQL.");
        throw e;
      }
    }
  }

  private void scripts(Connection c, Run r, boolean reverse, String phase, AtomicBoolean cancel)
      throws Exception {
    List<Step> steps = new ArrayList<>(r.pack.steps());
    if (reverse) Collections.reverse(steps);
    for (Step step : steps) {
      checkpoint(r, cancel);
      long start = System.nanoTime();
      String sql = reverse ? step.down() : step.up();
      SqlContract.migration(sql);
      try {
        for (var part : SqlContract.statements(sql))
          try (Statement statement = c.createStatement()) {
            statements.put(r.id, statement);
            statement.execute(part.sql());
            statements.remove(r.id, statement);
          }
      } catch (Exception e) {
        statements.remove(r.id);
        event(r, phase, step.file() + " · " + step.label(), "failed", start, List.of(), message(e));
        throw e;
      }
      event(
          r,
          phase,
          step.file() + " · " + step.label(),
          "executed",
          start,
          List.of(),
          "Executed inside the open transaction; the transaction outcome is recorded separately.");
    }
  }

  private void gates(Run r, Source source) throws Exception {
    require(
        store.pack(r.pack.id()).fingerprint().equals(r.packHash),
        409,
        "pack_changed",
        "The current pack revision differs from this run. Rehearse the new revision.");
    require(
        r.baseline != null
            && r.forward != null
            && r.reversed != null
            && r.restored != null
            && r.baseline.combined().equals(r.reversed.combined())
            && r.baseline.combined().equals(r.restored.combined()),
        409,
        "proof_incomplete",
        "A complete forward, exact reversal and restore proof is required.");
    backup(r);
    require(
        db.fingerprint(source.database()).combined().equals(r.baseline.combined()),
        409,
        "source_changed",
        "The owned target changed after the recorded snapshot. Start a fresh rehearsal.");
  }

  private void admissionGates(Run run, Source source, Connection claim) throws Exception {
    long start = System.nanoTime();
    try {
      gates(run, source);
    } catch (Fault failure) {
      if (failure.status == 409) {
        run.state = "blocked";
        run.phase = "review";
        run.reason = "Admission blocked: " + failure.getMessage();
        run.events.add(
            new Event(
                "review",
                "Block admission against changed evidence",
                "blocked",
                elapsed(start),
                now(),
                List.of(),
                failure.code + ": " + failure.getMessage()));
        store.complete(run, claim);
        store.audit(run.sourceId, "admission_blocked", run.id + " " + failure.code);
      }
      throw failure;
    }
  }

  public Run approve(String id, int version, String note) throws Exception {
    Run r = store.run(id);
    try (Connection claim = db.claim(r.sourceId)) {
      r = store.run(id);
      require(
          r.version == version && r.state.equals("ready"),
          409,
          "review_state",
          "Reload a ready run before approving it.");
      Source source = store.source(r.sourceId);
      admissionGates(r, source, claim);
      r.reviewNote = note(note);
      r.reviewedAt = now();
      r.state = "approved";
      r.reason = "Review approved for this exact pack, snapshot and backup checksum.";
      store.save(r);
      store.audit(r.sourceId, "approved", r.id + ": " + r.reviewNote);
      return r;
    }
  }

  public Run apply(String id, int version, String confirmation) throws Exception {
    return targetTransaction(id, version, confirmation, null, false);
  }

  public Run reverse(String id, int version, String confirmation, String note) throws Exception {
    return targetTransaction(id, version, confirmation, note, true);
  }

  private Run targetTransaction(
      String id, int version, String confirmation, String review, boolean reverse)
      throws Exception {
    Run r = store.run(id);
    Connection claim = db.claim(r.sourceId);
    try {
      r = store.run(id);
      Source source = store.source(r.sourceId);
      require(
          r.version == version && r.state.equals(reverse ? "applied" : "approved"),
          409,
          "execution_state",
          "Reload the eligible run before changing the owned target.");
      require(
          source.name().equals(confirmation),
          422,
          "target_confirmation",
          "Type the exact owned target label to confirm this operation.");
      if (reverse) {
        note(review);
        require(
            r.applied != null
                && db.fingerprint(source.database()).combined().equals(r.applied.combined()),
            409,
            "target_changed",
            "The target changed after apply. Automatic reversal is blocked; preserve the current"
                + " data and inspect it.");
      } else admissionGates(r, source, claim);
      r.operationId = id("op_");
      r.operationKind = reverse ? "reverse" : "apply";
      r.state = reverse ? "reverting" : "applying";
      r.phase = "target-transaction";
      r.reason =
          "Target transaction started; inspect the durable stamp if its acknowledgement is lost.";
      store.save(r);
      store.audit(
          r.sourceId,
          reverse ? "reversal_requested" : "apply_requested",
          r.id + " " + r.operationId + (reverse ? ": " + note(review) : ""));
      Run job = r;
      workers.submit(() -> {
        try (claim) {
          targetWorker(job, source, reverse, claim);
        } catch (Exception e) {
          uncertain(job, e);
        } finally {
          statements.remove(job.id);
        }
      });
      return store.run(r.id);
    } catch (Exception e) {
      claim.close();
      throw e;
    }
  }

  private void targetWorker(Run r, Source source, boolean reverse, Connection claim)
      throws Exception {
    long start = System.nanoTime();
    boolean committed = false;
    try (Connection c = db.writer(source.database())) {
      c.setAutoCommit(false);
      try {
        try (PreparedStatement s =
            c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,7002))")) {
          s.setString(1, r.sourceId);
          s.execute();
        }
        lockRelations(c);
        Fingerprint before = db.fingerprint(c);
        require(
            before.combined().equals((reverse ? r.applied : r.baseline).combined()),
            409,
            "target_changed",
            "The target changed before the transaction obtained its locks.");
        scripts(c, r, reverse, reverse ? "target-reverse" : "target-apply", new AtomicBoolean());
        var checks = db.checks(c, reverse ? r.pack.baselineChecks() : r.pack.forwardChecks());
        passed(checks);
        Fingerprint after = db.fingerprint(c);
        if (reverse)
          require(
              after.combined().equals(r.baseline.combined()),
              422,
              "reversal_mismatch",
              "Target reversal does not match the original snapshot.");
        else r.applied = after;
        event(
            r,
            "target-transaction",
            "Observe target changes before commit",
            "observed",
            start,
            checks,
            "Transaction stamp and schema changes are still uncommitted at this observation.");
        try (PreparedStatement s =
            c.prepareStatement(
                "INSERT INTO"
                    + " switchback.operations(operation_id,run_id,kind,pack_hash,before_hash,after_hash)"
                    + " VALUES(?,?,?,?,?,?)")) {
          s.setString(1, r.operationId);
          s.setString(2, r.id);
          s.setString(3, r.operationKind);
          s.setString(4, r.packHash);
          s.setString(5, before.combined());
          s.setString(6, after.combined());
          s.executeUpdate();
        }
        barrier(
            r,
            "switchback.test-before-commit-barrier",
            "before actual PostgreSQL COMMIT; stamp and changes are uncommitted");
        c.commit();
        committed = true;
        barrier(
            r,
            "switchback.test-barrier",
            "after actual PostgreSQL COMMIT, before control receipt acknowledgement");
        if (Boolean.getBoolean("switchback.test-lost-ack"))
          throw new SQLException("Explicit lost acknowledgement drill", "08006");
        r.state = reverse ? "reverted" : "applied";
        r.phase = "evidence";
        r.endedAt = now();
        r.reason =
            reverse
                ? "The owned target now matches the original baseline; the reversal stamp was"
                    + " committed."
                : "The owned target changes and their transaction stamp committed together.";
        r.events.add(
            new Event(
                "target-transaction",
                "Acknowledge the committed target transaction",
                "passed",
                elapsed(start),
                now(),
                List.of(),
                "Durable operation " + r.operationId + "; acknowledgement received."));
        store.complete(r, claim);
        store.audit(r.sourceId, r.state, r.id + " " + r.operationId);
      } catch (Exception e) {
        if (!committed) {
          try {
            c.rollback();
          } catch (Exception ignored) {
          }
        }
        throw e;
      }
    }
  }

  private void barrier(Run run, String property, String point) throws Exception {
    String value = System.getProperty(property, "");
    if (value.isEmpty()) return;
    Path marker = Path.of(value).toAbsolutePath();
    Files.writeString(
        marker,
        json(Map.of("runId", run.id, "operationId", run.operationId, "point", point)),
        StandardOpenOption.CREATE_NEW);
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (Files.exists(marker) && System.nanoTime() < end) Thread.sleep(30);
  }

  private void lockRelations(Connection c) throws Exception {
    List<String> tables = new ArrayList<>();
    try (Statement s = c.createStatement();
        var r =
            s.executeQuery(
                "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE"
                    + " n.nspname='app' AND c.relkind IN ('r','p') ORDER BY c.relname")) {
      while (r.next()) tables.add("app." + Database.quote(r.getString(1)));
    }
    if (!tables.isEmpty())
      try (Statement s = c.createStatement()) {
        s.execute("LOCK TABLE " + String.join(",", tables) + " IN ACCESS EXCLUSIVE MODE");
      }
  }

  public Run reconcile(String id, int version) throws Exception {
    long reconciliationStarted = System.nanoTime();
    Run r = store.run(id);
    try (Connection claim = db.claim(r.sourceId)) {
      r = store.run(id);
      require(
          r.version == version && r.state.equals("uncertain") && !r.operationId.isBlank(),
          409,
          "reconcile_state",
          "Reload an uncertain operation before reconciliation.");
      Source source = store.source(r.sourceId);
      try (Connection c = db.owner(source.database())) {
        c.setAutoCommit(false);
        try (PreparedStatement s =
            c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,7002))")) {
          s.setString(1, r.sourceId);
          s.execute();
        }
        boolean found;
        String after = "";
        try (PreparedStatement s =
            c.prepareStatement(
                "SELECT run_id,kind,pack_hash,after_hash FROM switchback.operations WHERE"
                    + " operation_id=?")) {
          s.setString(1, r.operationId);
          try (var row = s.executeQuery()) {
            found = row.next();
            if (found) {
              require(
                  row.getString(1).equals(r.id)
                      && row.getString(2).equals(r.operationKind)
                      && row.getString(3).equals(r.packHash),
                  409,
                  "stamp_mismatch",
                  "The transaction stamp does not match the recorded operation. Inspect manually.");
              after = row.getString(4);
            }
          }
        }
        Fingerprint current = db.fingerprint(c);
        c.commit();
        if (found) {
          require(
              after.equals((r.operationKind.equals("reverse") ? r.baseline : r.applied).combined()),
              409,
              "stamp_observation_mismatch",
              "The stamp and pre-commit observation disagree. Preserve evidence for manual"
                  + " review.");
          r.state = r.operationKind.equals("reverse") ? "reverted" : "applied";
          r.reason =
              "Reconciled from the matching durable transaction stamp. No SQL was repeated."
                  + (current.combined().equals(after)
                      ? " Current target matches that committed observation."
                      : " The target has changed since that commit; preserve its later data.");
        } else {
          String expected =
              r.operationKind.equals("reverse") ? r.applied.combined() : r.baseline.combined();
          require(
              current.combined().equals(expected),
              409,
              "unexplained_target",
              "No stamp was found, but the target differs from the expected pre-operation state."
                  + " Automatic retry remains blocked.");
          r.state = r.operationKind.equals("reverse") ? "applied" : "not_applied";
          r.reason =
              "No transaction stamp exists and the target matches its pre-operation state. No SQL"
                  + " was repeated. A new reviewed operation is required for any retry.";
        }
        r.phase = "evidence";
        r.endedAt = now();
        event(
            r,
            "reconciliation",
            "Inspect the durable target transaction stamp",
            "passed",
            reconciliationStarted,
            List.of(),
            r.reason);
        store.audit(r.sourceId, "reconciled", r.id + " " + r.operationId + ": " + r.state);
        return r;
      }
    }
  }

  public void cancel(String id) throws Exception {
    store.cancel(id);
    AtomicBoolean signal = cancellations.get(id);
    if (signal != null) signal.set(true);
    Statement statement = statements.get(id);
    if (statement != null) statement.cancel();
  }

  public Source drift(String id, String review) throws Exception {
    Source source = store.source(id);
    try (Connection claim = db.claim(id);
        Connection c = db.writer(source.database());
        Statement s = c.createStatement()) {
      note(review);
      boolean expanded;
      try (ResultSet columns =
          s.executeQuery(
              "SELECT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema='app' AND"
                  + " table_name='orders' AND column_name='amount_minor')")) {
        columns.next();
        expanded = columns.getBoolean(1);
      }
      s.executeUpdate(
          "UPDATE app.orders SET amount=amount+0.01"
              + (expanded ? ",amount_minor=amount_minor+1" : "")
              + " WHERE id=1");
      store.audit(id, "synthetic_data_change", note(review));
      return source;
    }
  }

  private void fail(Run r, Exception e, boolean cancelled) {
    try {
      r.state = cancelled || e instanceof InterruptedException ? "cancelled" : "failed";
      r.reason = message(e);
      r.phase = "evidence";
      r.endedAt = now();
      store.save(r);
    } catch (Exception ignored) {
      /* Durable running state will be recovered, never replayed. */
    }
  }

  private void uncertain(Run r, Exception e) {
    try {
      r.state = "uncertain";
      r.phase = "inspection";
      r.reason = "Target outcome needs reconciliation before retry. " + message(e);
      r.endedAt = now();
      store.save(r);
    } catch (Exception ignored) {
    }
  }

  public static String message(Exception e) {
    if (e instanceof Fault) return e.getMessage();
    if (e instanceof InterruptedException)
      return "The operator cancelled the rehearsal. The owned target was not changed.";
    if (e instanceof SQLException s)
      return "PostgreSQL stopped the transaction (SQLSTATE "
          + s.getSQLState()
          + "). Inspect the last executed file and assertions; the local target outcome is never"
          + " guessed.";
    return "The operation stopped before its evidence could be finalized. Inspect the private"
        + " workspace and retained receipts.";
  }

  @Override
  public void close() {
    cancellations.values().forEach(x -> x.set(true));
    workers.shutdownNow();
  }
}
