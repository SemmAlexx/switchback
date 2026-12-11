package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

class PostgresWorkflowTest {
  static Database db;
  static Store store;
  static Runner runner;
  static final List<Source> CREATED_SOURCES = new ArrayList<>();
  static final List<String> CREATED_PACKS = new ArrayList<>();
  static final String REVIEW =
      "Reviewed the real database observations and exact recovery evidence.";

  @BeforeAll
  static void setup() throws Exception {
    String location = System.getenv("SWITCHBACK_TEST_CONFIG");
    assertNotNull(
        location,
        "Use a separate owned test workspace and SWITCHBACK_TEST_CONFIG; interactive data must"
            + " never be used for integration tests.");
    Path config = Path.of(location);
    assertTrue(Files.isRegularFile(config), "Create the owned PostgreSQL test workspace first.");
    Config values = read(Files.readString(config), Config.class);
    Path marker = Path.of(values.directory(), "test-workspace");
    assertTrue(
        Files.isRegularFile(marker)
            && Files.readString(marker).strip().equals(values.workspaceId()),
        "The integration-test workspace marker must match its own cluster identity.");
    db = new Database(read(Files.readString(config), Config.class));
    store = new Store(db);
    runner = new Runner(store);
  }

  @AfterAll
  static void close() throws Exception {
    if (runner != null) runner.close();
    if (store == null) return;
    // Remove only synthetic databases and records created by this test class.
    for (Source source : CREATED_SOURCES) {
      assertTrue(source.database().matches("swb_target_[a-f0-9]{24}"));
      try (Connection c = db.owner("swb_control");
          Statement s = c.createStatement()) {
        s.execute("DROP DATABASE IF EXISTS " + Database.quote(source.database()) + " WITH (FORCE)");
      }
      try (Connection c = db.owner("swb_control")) {
        for (String statement :
            List.of(
                "DELETE FROM public.swb_runs WHERE body->>'sourceId'=?",
                "DELETE FROM public.swb_audit WHERE source_id=?",
                "DELETE FROM public.swb_sources WHERE id=?"))
          try (PreparedStatement s = c.prepareStatement(statement)) {
            s.setString(1, source.id());
            s.executeUpdate();
          }
      }
    }
    for (String id : CREATED_PACKS)
      try (Connection c = db.owner("swb_control");
          PreparedStatement s = c.prepareStatement("DELETE FROM public.swb_packs WHERE id=?")) {
        s.setString(1, id);
        s.executeUpdate();
      }
  }

  Source source() throws Exception {
    Source source = store.createSource("Integration " + id("").substring(0, 10));
    CREATED_SOURCES.add(source);
    return source;
  }

  Pack register(Pack pack) {
    CREATED_PACKS.add(pack.id());
    return pack;
  }

  Pack pack(String filename) throws Exception {
    return register(
        store.createPack(read(Files.readString(Path.of("packs", filename)), Pack.class)));
  }

  Pack normal() throws Exception {
    return pack("01-minor-units.json");
  }

  Run waitFor(Run run, String... active) throws Exception {
    Set<String> states = Set.of(active);
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (System.nanoTime() < end) {
      run = store.run(run.id);
      if (!states.contains(run.state)) return run;
      Thread.sleep(20);
    }
    fail("Operation did not finish: " + run.state);
    return run;
  }

  Run ready(Source source, Pack pack) throws Exception {
    Run r = waitFor(runner.rehearse(source.id(), pack.id()), "running");
    assertEquals("ready", r.state, r.reason);
    return r;
  }

  Run approved(Source source, Pack pack) throws Exception {
    Run r = ready(source, pack);
    return runner.approve(r.id, r.version, REVIEW);
  }

  String scalar(Source source, String sql) throws Exception {
    try (Connection c = db.owner(source.database());
        Statement s = c.createStatement();
        ResultSet r = s.executeQuery(sql)) {
      r.next();
      return r.getString(1);
    }
  }

  @Test
  void actualLogicalBackupForwardReverseAndIndependentRestoreAgree() throws Exception {
    Source s = source();
    Fingerprint before = db.fingerprint(s.database());
    Run r = ready(s, normal());
    assertEquals(241, r.baseline.rows());
    assertEquals(before.combined(), r.reversed.combined());
    assertEquals(before.combined(), r.restored.combined());
    assertNotEquals(before.schemaHash(), r.forward.schemaHash());
    assertEquals(before.combined(), db.fingerprint(s.database()).combined());
    assertTrue(Files.size(runner.backup(r)) > 1000);
    assertTrue(
        r.events.stream()
            .filter(e -> e.phase().equals("recovery"))
            .allMatch(e -> e.state().equals("passed")));
  }

  @Test
  void applyAndReversalPreserveTheOriginalRowsAndStampBothTransactions() throws Exception {
    Source s = source();
    Run r = approved(s, normal());
    r = waitFor(runner.apply(r.id, r.version, s.name()), "applying");
    assertEquals("applied", r.state, r.reason);
    assertEquals("1", scalar(s, "SELECT execution_count FROM app.settings"));
    assertEquals(
        "0",
        scalar(
            s,
            "SELECT count(*) FROM app.orders WHERE amount_minor<>amount*100 OR amount_minor IS"
                + " NULL"));
    assertEquals("1", scalar(s, "SELECT count(*) FROM switchback.operations WHERE kind='apply'"));
    r = waitFor(runner.reverse(r.id, r.version, s.name(), REVIEW), "reverting");
    assertEquals("reverted", r.state, r.reason);
    assertEquals(r.baseline.combined(), db.fingerprint(s.database()).combined());
    assertEquals("2", scalar(s, "SELECT count(*) FROM switchback.operations"));
  }

  @Test
  void incorrectBackfillRollsBackItsCandidateAndNeverTouchesTheTarget() throws Exception {
    Source s = source();
    Fingerprint before = db.fingerprint(s.database());
    Run r = waitFor(runner.rehearse(s.id(), pack("02-broken-backfill.json").id()), "running");
    assertEquals("failed", r.state);
    assertTrue(
        r.events.stream()
            .anyMatch(e -> e.state().equals("failed") && e.label().contains("003_validate.sql")));
    assertTrue(r.events.stream().anyMatch(e -> e.state().equals("rolled_back")));
    assertEquals(before.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void fingerprintsCatchAnIncompleteReverseEvenWhenItsSelectedChecksPass() throws Exception {
    Source s = source();
    Run r = waitFor(runner.rehearse(s.id(), pack("03-broken-reversal.json").id()), "running");
    assertEquals("failed", r.state);
    assertTrue(r.reason.contains("Reverse SQL"), r.reason);
    assertNotEquals(r.baseline.combined(), r.reversed.combined());
    assertTrue(
        r.events.stream()
            .filter(e -> e.phase().equals("reverse") && !e.checks().isEmpty())
            .flatMap(e -> e.checks().stream())
            .allMatch(Observation::passed));
    assertEquals(r.baseline.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void sourceWriteAfterSnapshotBlocksApproval() throws Exception {
    Source s = source();
    Run r = ready(s, normal());
    runner.drift(s.id(), REVIEW);
    Fault f = assertThrows(Fault.class, () -> runner.approve(r.id, r.version, REVIEW));
    assertEquals("source_changed", f.code);
    assertEquals("blocked", store.run(r.id).state);
  }

  @Test
  void packEditAfterRehearsalRequiresAnotherRehearsal() throws Exception {
    Source s = source();
    Pack p = normal();
    Run r = ready(s, p);
    Pack updated =
        store.updatePack(
            p.id(),
            p.revision(),
            new Pack(
                p.id(),
                p.name(),
                "A reasoned revised synthetic summary.",
                p.revision(),
                p.steps(),
                p.baselineChecks(),
                p.forwardChecks()));
    assertEquals(2, updated.revision());
    assertEquals(
        "pack_changed",
        assertThrows(Fault.class, () -> runner.approve(r.id, r.version, REVIEW)).code);
    assertEquals(p.fingerprint(), store.run(r.id).packHash);
  }

  @Test
  void stalePackAndRunVersionsCannotCommit() throws Exception {
    Source s = source();
    Pack p = normal();
    store.updatePack(p.id(), 1, p);
    assertEquals(
        "stale_pack", assertThrows(Fault.class, () -> store.updatePack(p.id(), 1, p)).code);
    Run r = ready(s, store.pack(p.id()));
    Run approved = runner.approve(r.id, r.version, REVIEW);
    assertEquals(
        "review_state",
        assertThrows(Fault.class, () -> runner.approve(r.id, r.version, REVIEW)).code);
    assertEquals("approved", store.run(approved.id).state);
  }

  @Test
  void backupChecksumMutationBlocksApprovalWithoutChangingTheTarget() throws Exception {
    Source s = source();
    Run r = ready(s, normal());
    Path file = runner.backup(r);
    byte[] bytes = Files.readAllBytes(file);
    bytes[0] ^= 1;
    Files.write(file, bytes);
    assertEquals(
        "backup_changed",
        assertThrows(Fault.class, () -> runner.approve(r.id, r.version, REVIEW)).code);
    assertEquals(r.baseline.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void wrongTargetConfirmationCannotAdmitAnApply() throws Exception {
    Source s = source();
    Run r = approved(s, normal());
    assertEquals(
        "target_confirmation",
        assertThrows(Fault.class, () -> runner.apply(r.id, r.version, "A different target")).code);
    assertEquals("approved", store.run(r.id).state);
    assertEquals(r.baseline.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void laterSourceWriteBlocksAnAlreadyApprovedApply() throws Exception {
    Source s = source();
    Run r = approved(s, normal());
    runner.drift(s.id(), REVIEW);
    assertEquals(
        "source_changed",
        assertThrows(Fault.class, () -> runner.apply(r.id, r.version, s.name())).code);
    assertEquals("blocked", store.run(r.id).state);
  }

  @Test
  void laterCoherentWriteBlocksReversalInsteadOfDiscardingNewData() throws Exception {
    Source s = source();
    Run r = approved(s, normal());
    r = waitFor(runner.apply(r.id, r.version, s.name()), "applying");
    assertEquals("applied", r.state);
    runner.drift(s.id(), REVIEW);
    Run applied = r;
    Fingerprint later = db.fingerprint(s.database());
    assertEquals(
        "target_changed",
        assertThrows(
                Fault.class, () -> runner.reverse(applied.id, applied.version, s.name(), REVIEW))
            .code);
    assertEquals(later.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void lostCommitAcknowledgementReconcilesWithoutASecondExecution() throws Exception {
    Source s = source();
    Run r = approved(s, normal());
    System.setProperty("switchback.test-lost-ack", "true");
    try {
      r = waitFor(runner.apply(r.id, r.version, s.name()), "applying");
    } finally {
      System.clearProperty("switchback.test-lost-ack");
    }
    assertEquals("uncertain", r.state);
    assertEquals("1", scalar(s, "SELECT execution_count FROM app.settings"));
    Run uncertain = r;
    assertEquals(
        "execution_state",
        assertThrows(Fault.class, () -> runner.apply(uncertain.id, uncertain.version, s.name()))
            .code);
    Run reconciled = runner.reconcile(r.id, r.version);
    assertEquals("applied", reconciled.state);
    assertTrue(reconciled.reason.contains("No SQL was repeated"));
    assertEquals("1", scalar(s, "SELECT count(*) FROM switchback.operations"));
    assertEquals("1", scalar(s, "SELECT execution_count FROM app.settings"));
  }

  @Test
  void exportedSnapshotKeepsTheDumpConsistentWhenALaterWriteCommits() throws Exception {
    Source s = source();
    String clone = db.createDatabase("probe");
    Path folder = db.directory.resolve("snapshot-test-" + id(""));
    Files.createDirectories(folder);
    Path file = folder.resolve("baseline.dump");
    try (Connection c = db.owner(s.database())) {
      c.setReadOnly(true);
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      c.setAutoCommit(false);
      Fingerprint before = db.fingerprint(c);
      try (Connection writer = db.writer(s.database());
          Statement st = writer.createStatement()) {
        st.executeUpdate("UPDATE app.orders SET amount=amount+0.01 WHERE id=1");
      }
      db.dump(c, s.database(), file, new AtomicBoolean());
      c.commit();
      db.restore(clone, file, new AtomicBoolean());
      assertEquals(before.combined(), db.fingerprint(clone).combined());
      assertNotEquals(before.combined(), db.fingerprint(s.database()).combined());
    } finally {
      try (Connection c = db.owner("swb_control");
          Statement st = c.createStatement()) {
        st.execute("DROP DATABASE " + Database.quote(clone));
      }
    }
  }

  Pack slow(double seconds) throws Exception {
    Pack p = normal();
    var steps = new ArrayList<>(p.steps());
    Step old = steps.get(1);
    steps.set(
        1,
        new Step(
            old.file(),
            old.label(),
            old.up()
                + "\nUPDATE app.settings SET execution_count=execution_count FROM (SELECT pg_sleep("
                + seconds
                + ")) pause;",
            old.down()));
    return register(
        store.createPack(
            new Pack(
                "",
                "Bounded slow synthetic pack",
                "A trusted query for cancellation/concurrency evidence.",
                1,
                steps,
                p.baselineChecks(),
                p.forwardChecks())));
  }

  void awaitRealSleep() throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    while (System.nanoTime() < end) {
      try (Connection c = db.owner("swb_control");
          Statement st = c.createStatement();
          var rows =
              st.executeQuery(
                  "SELECT count(*) FROM pg_stat_activity WHERE datname LIKE 'swb_probe_%' AND"
                      + " state='active' AND wait_event='PgSleep'")) {
        rows.next();
        if (rows.getInt(1) > 0) return;
      }
      Thread.sleep(15);
    }
    fail("The actual PostgreSQL sleep was not observed.");
  }

  @Test
  void twentyContendersAdmitOneRehearsalWhileTheDatabaseLockIsHeld() throws Exception {
    Source s = source();
    Pack p = slow(1.2);
    CountDownLatch ready = new CountDownLatch(20), start = new CountDownLatch(1);
    List<Future<String>> futures = new ArrayList<>();
    AtomicInteger blocked = new AtomicInteger();
    try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
      for (int i = 0; i < 20; i++)
        futures.add(
            pool.submit(() -> {
              ready.countDown();
              start.await();
              try {
                return runner.rehearse(s.id(), p.id()).id;
              } catch (Fault f) {
                assertEquals("source_busy", f.code);
                blocked.incrementAndGet();
                return null;
              }
            }));
      assertTrue(ready.await(5, TimeUnit.SECONDS));
      start.countDown();
      List<String> admitted = new ArrayList<>();
      for (var f : futures) {
        String id = f.get(10, TimeUnit.SECONDS);
        if (id != null) admitted.add(id);
      }
      assertEquals(1, admitted.size());
      assertEquals(19, blocked.get());
      Run done = waitFor(store.run(admitted.getFirst()), "running");
      assertEquals("ready", done.state, done.reason);
    }
  }

  @Test
  void cancellationStopsAnActualPostgresStatementAndPreservesTheTarget() throws Exception {
    Source s = source();
    Fingerprint before = db.fingerprint(s.database());
    Run r = runner.rehearse(s.id(), slow(2.0).id());
    awaitRealSleep();
    runner.cancel(r.id);
    r = waitFor(r, "running");
    assertEquals("cancelled", r.state, r.reason);
    assertEquals(before.combined(), db.fingerprint(s.database()).combined());
    assertTrue(r.events.stream().anyMatch(e -> e.state().equals("rolled_back")));
  }

  @Test
  void anotherInstanceRecoveryDoesNotInterruptAStillOwnedJob() throws Exception {
    Source s = source();
    Run r = runner.rehearse(s.id(), slow(1.2).id());
    awaitRealSleep();
    new Store(db).recover();
    assertEquals("running", store.run(r.id).state);
    assertEquals("ready", waitFor(r, "running").state);
  }

  @Test
  void statementDeadlineRollsBackAndLeavesTheTargetUnchanged() throws Exception {
    Source s = source();
    Fingerprint before = db.fingerprint(s.database());
    Run r = waitFor(runner.rehearse(s.id(), slow(5).id()), "running");
    assertEquals("failed", r.state);
    assertTrue(r.reason.contains("57014"), r.reason);
    assertTrue(
        r.events.stream()
            .anyMatch(e -> e.state().equals("failed") && e.label().contains("002_backfill.sql")));
    assertEquals(before.combined(), db.fingerprint(s.database()).combined());
  }

  @Test
  void migrationRoleCannotBecomeOwnerOrAlterTheControlStore() throws Exception {
    Source s = source();
    assertThrows(
        SQLException.class,
        () -> {
          try (Connection c = db.writer("swb_control")) {}
        });
    try (Connection c = db.writer(s.database());
        Statement st = c.createStatement()) {
      assertThrows(SQLException.class, () -> st.execute("SET ROLE swb_owner"));
      assertThrows(
          SQLException.class,
          () -> st.executeUpdate("DELETE FROM switchback.operations WHERE false"));
      try (ResultSet flags =
          st.executeQuery(
              "SELECT rolsuper,rolcreatedb,rolcreaterole FROM pg_roles WHERE"
                  + " rolname=current_user")) {
        flags.next();
        assertFalse(flags.getBoolean(1));
        assertFalse(flags.getBoolean(2));
        assertFalse(flags.getBoolean(3));
      }
    }
  }
}
