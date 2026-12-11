package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Database {
  public final Config config;
  public final Path directory;

  public Database(Config config) throws Exception {
    this.config = config;
    this.directory = Path.of(config.directory()).toAbsolutePath().normalize();
    require(
        config.host().equals("127.0.0.1")
            && config.port() >= 1024
            && config.port() <= 65535
            && config.controlDatabase().equals("swb_control")
            && config.workspaceId().matches("[a-f0-9]{32}")
            && config.owner().equals("swb_owner")
            && config.writer().equals("swb_writer"),
        500,
        "workspace_configuration",
        "Use the private workspace created by scripts/local_postgres.py.");
    Files.createDirectories(directory.resolve("runs"));
    try (Connection c = owner("swb_control");
        Statement s = c.createStatement()) {
      var r = s.executeQuery("SHOW cluster_name");
      r.next();
      require(
          r.getString(1).equals("switchback:" + config.workspaceId()),
          500,
          "wrong_cluster",
          "The connected PostgreSQL cluster is not this owned Switchback workspace.");
      r = s.executeQuery("SELECT rolsuper,rolcreaterole FROM pg_roles WHERE rolname=current_user");
      r.next();
      require(
          !r.getBoolean(1) && !r.getBoolean(2),
          500,
          "role_boundary",
          "The application owner must not be a PostgreSQL superuser or role administrator.");
    }
  }

  public Connection owner(String db) throws SQLException {
    return connect(db, true);
  }

  public Connection writer(String db) throws SQLException {
    return connect(db, false);
  }

  private Connection connect(String db, boolean owner) throws SQLException {
    require(
        db.matches("swb_(control|target_[a-f0-9]{24}|probe_[a-f0-9]{24})"),
        500,
        "database_boundary",
        "Only Switchback's owned database names are accepted.");
    Properties p = new Properties();
    p.setProperty("user", owner ? config.owner() : config.writer());
    p.setProperty("password", owner ? config.ownerPassword() : config.writerPassword());
    p.setProperty("connectTimeout", "3");
    p.setProperty("socketTimeout", "12");
    p.setProperty("ApplicationName", "Switchback");
    Connection c =
        DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" + config.port() + "/" + db, p);
    try (Statement s = c.createStatement()) {
      s.execute("SET statement_timeout='3s'");
      s.execute("SET lock_timeout='800ms'");
      s.execute("SET standard_conforming_strings=on");
      s.execute("SET search_path=app,pg_catalog");
    }
    return c;
  }

  public static String quote(String name) {
    return '"' + name.replace("\"", "\"\"") + '"';
  }

  public String createDatabase(String kind) throws Exception {
    require(
        kind.equals("target") || kind.equals("probe"),
        500,
        "database_kind",
        "Unknown workspace database kind.");
    String name = "swb_" + kind + "_" + id("").substring(0, 24);
    try (Connection c = owner("swb_control");
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + quote(name));
      s.execute("REVOKE ALL ON DATABASE " + quote(name) + " FROM PUBLIC");
      s.execute("GRANT CONNECT,CREATE,TEMP ON DATABASE " + quote(name) + " TO swb_writer");
    }
    return name;
  }

  public void seed(String name) throws Exception {
    try (Connection c = writer(name);
        Statement s = c.createStatement()) {
      c.setAutoCommit(false);
      s.execute("CREATE SCHEMA app AUTHORIZATION swb_writer");
      s.execute(
          "CREATE TABLE app.orders (id bigint PRIMARY KEY, reference text NOT NULL UNIQUE, currency"
              + " text NOT NULL CHECK(currency IN ('USD','EUR')), amount numeric(12,2) NOT NULL"
              + " CHECK(amount>=0), status text NOT NULL, created_on date NOT NULL)");
      s.execute(
          "INSERT INTO app.orders SELECT n, 'SYN-'||lpad(n::text,5,'0'), CASE WHEN n%4=0 THEN 'EUR'"
              + " ELSE 'USD' END, (((n*7919)%125000+100)::numeric/100)::numeric(12,2), CASE WHEN"
              + " n%3=0 THEN 'settled' ELSE 'open' END, DATE '2026-01-01'+(n%180) FROM"
              + " generate_series(1,240) n");
      s.execute(
          "CREATE TABLE app.settings (id integer PRIMARY KEY CHECK(id=1), execution_count integer"
              + " NOT NULL)");
      s.execute("INSERT INTO app.settings VALUES(1,0)");
      c.commit();
    }
    ensureLedger(name);
  }

  public void ensureLedger(String name) throws Exception {
    try (Connection c = owner(name);
        Statement s = c.createStatement()) {
      s.execute("CREATE SCHEMA IF NOT EXISTS switchback AUTHORIZATION swb_owner");
      s.execute(
          "CREATE TABLE IF NOT EXISTS switchback.operations (operation_id text PRIMARY KEY, run_id"
              + " text NOT NULL, kind text NOT NULL, pack_hash text NOT NULL, before_hash text NOT"
              + " NULL, after_hash text NOT NULL, recorded_at timestamptz NOT NULL DEFAULT"
              + " clock_timestamp())");
      s.execute("GRANT USAGE ON SCHEMA switchback TO swb_writer");
      s.execute("GRANT SELECT,INSERT ON switchback.operations TO swb_writer");
    }
  }

  public Fingerprint fingerprint(String name) throws Exception {
    try (Connection c = owner(name)) {
      c.setReadOnly(true);
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      c.setAutoCommit(false);
      Fingerprint f = fingerprint(c);
      c.commit();
      return f;
    }
  }

  public Fingerprint fingerprint(Connection c) throws Exception {
    List<Map<String, Object>> schema = new ArrayList<>();
    List<Map<String, Object>> relations = new ArrayList<>();
    List<String[]> tables = new ArrayList<>();
    try (Statement s = c.createStatement();
        ResultSet r =
            s.executeQuery(
                "SELECT c.relname,c.relkind::text FROM pg_class c JOIN pg_namespace n ON"
                    + " n.oid=c.relnamespace WHERE n.nspname='app' AND c.relkind IN ('r','p','v')"
                    + " ORDER BY c.relname")) {
      while (r.next()) {
        String name = r.getString(1), kind = r.getString(2);
        tables.add(new String[] {name, kind});
      }
    }
    MessageDigestBox data = new MessageDigestBox();
    long total = 0;
    for (String[] item : tables) {
      String name = item[0], kind = item[1];
      List<Map<String, Object>> columns = new ArrayList<>();
      try (PreparedStatement s =
          c.prepareStatement(
              "SELECT"
                  + " a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,coalesce(pg_get_expr(d.adbin,d.adrelid),'')"
                  + " FROM pg_attribute a JOIN pg_class t ON t.oid=a.attrelid JOIN pg_namespace n"
                  + " ON n.oid=t.relnamespace LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND"
                  + " d.adnum=a.attnum WHERE n.nspname='app' AND t.relname=? AND a.attnum>0 AND NOT"
                  + " a.attisdropped ORDER BY a.attnum")) {
        s.setString(1, name);
        try (ResultSet r = s.executeQuery()) {
          while (r.next())
            columns.add(
                Map.of(
                    "name",
                    r.getString(1),
                    "type",
                    r.getString(2),
                    "notNull",
                    r.getBoolean(3),
                    "default",
                    r.getString(4)));
        }
      }
      List<String> constraints = new ArrayList<>(), indexes = new ArrayList<>();
      String view = "";
      try (PreparedStatement s =
          c.prepareStatement(
              "SELECT conname||':'||pg_get_constraintdef(x.oid,true) FROM pg_constraint x JOIN"
                  + " pg_class t ON t.oid=x.conrelid JOIN pg_namespace n ON n.oid=t.relnamespace"
                  + " WHERE n.nspname='app' AND t.relname=? ORDER BY conname")) {
        s.setString(1, name);
        try (var r = s.executeQuery()) {
          while (r.next()) constraints.add(r.getString(1));
        }
      }
      try (PreparedStatement s =
          c.prepareStatement(
              "SELECT indexdef FROM pg_indexes WHERE schemaname='app' AND tablename=? ORDER BY"
                  + " indexname")) {
        s.setString(1, name);
        try (var r = s.executeQuery()) {
          while (r.next()) indexes.add(r.getString(1));
        }
      }
      if (kind.equals("v")) {
        try (PreparedStatement s =
            c.prepareStatement("SELECT pg_get_viewdef(('app.'||quote_ident(?))::regclass,true)")) {
          s.setString(1, name);
          try (var r = s.executeQuery()) {
            r.next();
            view = r.getString(1);
          }
        }
      }
      schema.add(
          new TreeMap<>(
              Map.of(
                  "name",
                  name,
                  "kind",
                  kind,
                  "columns",
                  columns,
                  "constraints",
                  constraints,
                  "indexes",
                  indexes,
                  "view",
                  view)));
      long count = 0;
      if (!kind.equals("v")) {
        data.add(name);
        try (Statement s = c.createStatement()) {
          s.setFetchSize(500);
          try (ResultSet r =
              s.executeQuery(
                  "SELECT to_jsonb(t)::text FROM app."
                      + quote(name)
                      + " t ORDER BY to_jsonb(t)::text")) {
            while (r.next()) {
              data.add(r.getString(1));
              count++;
              require(
                  count <= 10000,
                  422,
                  "row_boundary",
                  "This bounded local workbench supports up to 10,000 rows per table.");
            }
          }
        }
        total += count;
      }
      relations.add(
          Map.of(
              "name",
              name,
              "kind",
              kind.equals("v") ? "view" : "table",
              "rows",
              count,
              "columns",
              columns));
    }
    String sh = hash(json(schema)), dh = data.finish();
    return new Fingerprint(sh, dh, hash(sh + ":" + dh), relations, total);
  }

  private static class MessageDigestBox {
    private final java.security.MessageDigest digest;

    MessageDigestBox() throws Exception {
      digest = java.security.MessageDigest.getInstance("SHA-256");
    }

    void add(String s) {
      byte[] b = s.getBytes(StandardCharsets.UTF_8);
      digest.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());
      digest.update(b);
    }

    String finish() {
      return HexFormat.of().formatHex(digest.digest());
    }
  }

  public List<Observation> checks(Connection c, List<Check> checks) throws Exception {
    List<Observation> out = new ArrayList<>();
    for (Check check : checks) {
      SqlContract.assertion(check.sql());
      String actual;
      try (Statement s = c.createStatement()) {
        s.setMaxRows(2);
        try (ResultSet r = s.executeQuery(check.sql())) {
          require(
              r.getMetaData().getColumnCount() == 1 && r.next(),
              422,
              "check_shape",
              "Each assertion must return one row and one column.");
          actual = r.getString(1);
          require(!r.next(), 422, "check_shape", "Each assertion must return exactly one row.");
        }
      }
      out.add(
          new Observation(
              check.label(), check.expected(), actual, Objects.equals(check.expected(), actual)));
    }
    return out;
  }

  public void dump(Connection snapshot, String name, Path file, AtomicBoolean cancel)
      throws Exception {
    String snapshotId;
    try (Statement s = snapshot.createStatement();
        ResultSet r = s.executeQuery("SELECT pg_export_snapshot()")) {
      r.next();
      snapshotId = r.getString(1);
    }
    runTool(
        "pg_dump",
        name,
        List.of(
            "--format=custom",
            "--schema=app",
            "--no-owner",
            "--no-privileges",
            "--snapshot=" + snapshotId,
            "--file=" + file),
        file.resolveSibling("dump.log"),
        cancel);
  }

  public void restore(String name, Path file, AtomicBoolean cancel) throws Exception {
    runTool(
        "pg_restore",
        name,
        List.of(
            "--exit-on-error",
            "--single-transaction",
            "--no-owner",
            "--no-privileges",
            "--role=swb_writer",
            file.toString()),
        file.resolveSibling("restore-" + name.substring(name.length() - 8) + ".log"),
        cancel);
  }

  private void runTool(String tool, String db, List<String> args, Path log, AtomicBoolean cancel)
      throws Exception {
    List<String> command = new ArrayList<>();
    command.add(Path.of(config.pgBin(), tool).toString());
    command.addAll(
        List.of(
            "--host=127.0.0.1",
            "--port=" + config.port(),
            "--username=" + config.owner(),
            "--dbname=" + db,
            "--no-password"));
    command.addAll(args);
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.environment().put("PGPASSWORD", config.ownerPassword());
    builder.redirectErrorStream(true);
    builder.redirectOutput(log.toFile());
    Process p = builder.start();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    try {
      while (!p.waitFor(100, TimeUnit.MILLISECONDS)) {
        if (cancel.get() || Thread.currentThread().isInterrupted())
          throw new InterruptedException("Operator cancelled.");
        if (System.nanoTime() > deadline)
          throw new Fault(
              408, "tool_timeout", "The PostgreSQL tool exceeded its 45-second deadline.");
      }
      require(
          p.exitValue() == 0,
          422,
          "postgres_tool",
          tool + " did not complete; inspect the private local tool log.");
    } finally {
      if (p.isAlive()) {
        p.destroy();
        if (!p.waitFor(1, TimeUnit.SECONDS)) p.destroyForcibly();
      }
    }
  }

  public Connection claim(String source) throws Exception {
    Connection c = owner("swb_control");
    c.setAutoCommit(false);
    try (PreparedStatement s =
        c.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtextextended(?,7001))")) {
      s.setString(1, source);
      try (var r = s.executeQuery()) {
        r.next();
        if (!r.getBoolean(1)) {
          c.close();
          throw new Fault(
              409, "source_busy", "Another operation holds this target's database advisory lock.");
        }
      }
    }
    return c;
  }
}
