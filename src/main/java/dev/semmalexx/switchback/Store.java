package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

public final class Store {
  public final Database db;

  public Store(Database db) throws Exception {
    this.db = db;
    try (Connection c = db.owner("swb_control");
        Statement s = c.createStatement()) {
      s.execute(
          "CREATE TABLE IF NOT EXISTS public.swb_sources(id text PRIMARY KEY, body jsonb NOT"
              + " NULL)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS public.swb_packs(id text PRIMARY KEY, revision integer NOT"
              + " NULL, body jsonb NOT NULL)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS public.swb_runs(id text PRIMARY KEY, version integer NOT"
              + " NULL, state text NOT NULL, cancel_requested boolean NOT NULL DEFAULT false,"
              + " created_at timestamptz NOT NULL, body jsonb NOT NULL)");
      s.execute(
          "CREATE TABLE IF NOT EXISTS public.swb_audit(id bigserial PRIMARY KEY, source_id text NOT"
              + " NULL, action text NOT NULL, note text NOT NULL, at timestamptz NOT NULL DEFAULT"
              + " clock_timestamp())");
    }
  }

  public List<Source> sources() throws Exception {
    return list(
        "SELECT body::text FROM public.swb_sources ORDER BY body->>'createdAt'", Source.class);
  }

  public List<Pack> packs() throws Exception {
    return list("SELECT body::text FROM public.swb_packs ORDER BY body->>'name'", Pack.class);
  }

  private <T> List<T> list(String sql, Class<T> type) throws Exception {
    List<T> rows = new ArrayList<>();
    try (Connection c = db.owner("swb_control");
        Statement s = c.createStatement();
        ResultSet r = s.executeQuery(sql)) {
      while (r.next()) rows.add(read(r.getString(1), type));
    }
    return rows;
  }

  public Source source(String id) throws Exception {
    return find("public.swb_sources", id, Source.class);
  }

  public Pack pack(String id) throws Exception {
    return find("public.swb_packs", id, Pack.class);
  }

  private <T> T find(String table, String id, Class<T> type) throws Exception {
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement("SELECT body::text FROM " + table + " WHERE id=?")) {
      s.setString(1, id);
      try (var r = s.executeQuery()) {
        require(r.next(), 404, "not_found", "Workspace record not found.");
        return read(r.getString(1), type);
      }
    }
  }

  public Source createSource(String name) throws Exception {
    require(
        name != null && !name.isBlank() && name.length() <= 80,
        422,
        "source_name",
        "Use a target label of 1–80 characters.");
    require(
        sources().size() < 64,
        422,
        "source_count",
        "This local workspace supports up to sixty-four synthetic targets.");
    String database = db.createDatabase("target");
    db.seed(database);
    Source source = new Source(id("src_"), name.strip(), database, now());
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement("INSERT INTO public.swb_sources VALUES(?,?::jsonb)")) {
      s.setString(1, source.id());
      s.setString(2, json(source));
      s.executeUpdate();
    }
    audit(
        source.id(),
        "target_created",
        "Original synthetic application schema created in an owned local database.");
    return source;
  }

  public Pack createPack(Pack input) throws Exception {
    require(
        packs().size() < 50,
        422,
        "pack_count",
        "This bounded workspace supports up to fifty packs.");
    Pack p =
        SqlContract.validate(
            new Pack(
                id("pack_"),
                input.name(),
                input.summary(),
                1,
                input.steps(),
                input.baselineChecks(),
                input.forwardChecks()));
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement("INSERT INTO public.swb_packs VALUES(?,?,?::jsonb)")) {
      s.setString(1, p.id());
      s.setInt(2, 1);
      s.setString(3, json(p));
      s.executeUpdate();
    }
    return p;
  }

  public Pack updatePack(String id, int expected, Pack input) throws Exception {
    Pack p =
        SqlContract.validate(
            new Pack(
                id,
                input.name(),
                input.summary(),
                expected + 1,
                input.steps(),
                input.baselineChecks(),
                input.forwardChecks()));
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement(
                "UPDATE public.swb_packs SET revision=?,body=?::jsonb WHERE id=? AND revision=?")) {
      s.setInt(1, p.revision());
      s.setString(2, json(p));
      s.setString(3, id);
      s.setInt(4, expected);
      require(
          s.executeUpdate() == 1, 409, "stale_pack", "The pack changed. Reload it before saving.");
    }
    return p;
  }

  public Run run(String id) throws Exception {
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement(
                "SELECT body::text,cancel_requested FROM public.swb_runs WHERE id=?")) {
      s.setString(1, id);
      try (var r = s.executeQuery()) {
        require(r.next(), 404, "not_found", "Run not found.");
        Run run = read(r.getString(1), Run.class);
        run.cancellationRequested = r.getBoolean(2);
        return run;
      }
    }
  }

  public List<Run> runs() throws Exception {
    return list(
        "SELECT (body || jsonb_build_object('cancellationRequested',cancel_requested))::text FROM"
            + " public.swb_runs ORDER BY created_at DESC LIMIT 100",
        Run.class);
  }

  public void insert(Run run) throws Exception {
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement(
                "INSERT INTO public.swb_runs(id,version,state,created_at,body)"
                    + " VALUES(?,?,?,?::timestamptz,?::jsonb)")) {
      s.setString(1, run.id);
      s.setInt(2, run.version);
      s.setString(3, run.state);
      s.setString(4, run.createdAt);
      s.setString(5, json(run));
      s.executeUpdate();
    }
  }

  public void save(Run run) throws Exception {
    try (Connection c = db.owner("swb_control")) {
      writeRun(c, run);
    }
  }

  public void complete(Run run, Connection claim) throws Exception {
    // Publishing a terminal receipt and releasing its transaction-level source lock
    // share one control-database commit. A visible ready result is actionable.
    writeRun(claim, run);
    claim.commit();
  }

  private void writeRun(Connection c, Run run) throws Exception {
    int old = run.version;
    run.version++;
    try (PreparedStatement s =
        c.prepareStatement(
            "UPDATE public.swb_runs SET version=?,state=?,body=?::jsonb WHERE id=? AND"
                + " version=?")) {
      s.setInt(1, run.version);
      s.setString(2, run.state);
      s.setString(3, json(run));
      s.setString(4, run.id);
      s.setInt(5, old);
      if (s.executeUpdate() != 1) {
        run.version = old;
        throw new Fault(409, "stale_run", "The run changed. Reload before making a decision.");
      }
    }
  }

  public void cancel(String id) throws Exception {
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement(
                "UPDATE public.swb_runs SET cancel_requested=true WHERE id=? AND"
                    + " state='running'")) {
      s.setString(1, id);
      require(
          s.executeUpdate() == 1,
          409,
          "cancel_state",
          "Only an active rehearsal can be cancelled.");
    }
  }

  public void recover() throws Exception {
    for (Run observed :
        list(
            "SELECT body::text FROM public.swb_runs WHERE state IN"
                + " ('running','applying','reverting')",
            Run.class))
      if (Set.of("running", "applying", "reverting").contains(observed.state)) {
        try (Connection claim = db.claim(observed.sourceId)) {
          Run run = run(observed.id);
          if (!Set.of("running", "applying", "reverting").contains(run.state)) continue;
          if (run.state.equals("running")) {
            run.state = "interrupted";
            run.reason =
                "The process stopped during rehearsal. No target changes were made by rehearsal;"
                    + " inspect the retained evidence before a new run.";
          } else {
            run.state = "uncertain";
            run.reason =
                "The process stopped during a target transaction. Reconcile the durable transaction"
                    + " stamp before any retry.";
          }
          run.phase = "inspection";
          run.endedAt = now();
          complete(run, claim);
        } catch (Fault e) {
          if (e.status != 409) throw e;
        }
      }
  }

  public List<Map<String, Object>> audit() throws Exception {
    List<Map<String, Object>> rows = new ArrayList<>();
    try (Connection c = db.owner("swb_control");
        Statement s = c.createStatement();
        ResultSet r =
            s.executeQuery(
                "SELECT source_id,action,note,at::text FROM public.swb_audit ORDER BY id DESC LIMIT"
                    + " 200")) {
      while (r.next())
        rows.add(
            Map.of(
                "sourceId",
                r.getString(1),
                "action",
                r.getString(2),
                "note",
                r.getString(3),
                "at",
                r.getString(4)));
    }
    return rows;
  }

  public void audit(String source, String action, String note) throws Exception {
    try (Connection c = db.owner("swb_control");
        PreparedStatement s =
            c.prepareStatement(
                "INSERT INTO public.swb_audit(source_id,action,note) VALUES(?,?,?)")) {
      s.setString(1, source);
      s.setString(2, action);
      s.setString(3, note);
      s.executeUpdate();
    }
  }

  public void seedPacks() throws Exception {
    if (!packs().isEmpty()) return;
    try (var paths = Files.list(Path.of("packs"))) {
      for (Path path : paths.filter(p -> p.toString().endsWith(".json")).sorted().toList())
        createPack(read(Files.readString(path), Pack.class));
    }
  }
}
