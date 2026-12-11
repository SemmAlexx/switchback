package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ContractTest {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "COMMIT;",
        "BEGIN; UPDATE app.settings SET execution_count=7;",
        "UPDATE app.settings SET execution_count=7; END;",
        "ROLLBACK;",
        "SAVEPOINT x;",
        "SET ROLE swb_owner;",
        "COPY app.orders TO PROGRAM 'id';",
        "CREATE INDEX CONCURRENTLY idx ON app.orders(id);",
        "VACUUM app.orders;",
        "CREATE FUNCTION app.f() RETURNS int LANGUAGE SQL AS $$SELECT 1$$;",
        "DO $$BEGIN COMMIT; END$$;",
        "CALL app.f();",
        "\\i /tmp/other.sql",
        "CREATE DATABASE another;",
        "ALTER DATABASE swb_control RENAME TO another;",
        "UPDATE app.settings SET execution_count=0; /* nested /* comment */ ok */ COMMIT;"
      })
  void rejectsUnsupportedAndTransactionControl(String sql) {
    assertThrows(Fault.class, () -> SqlContract.migration(sql));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE app.settings SET execution_count=1;",
        "/* COMMIT; */ ALTER TABLE app.orders ADD COLUMN note text;",
        "UPDATE app.orders SET reference='quoted; COMMIT; text' WHERE id=1;",
        "UPDATE app.orders SET reference=$tag$O'Reilly; COMMIT;$tag$ WHERE id=1;",
        "UPDATE app.orders SET reference=E'escaped\\\' quote; COMMIT;' WHERE id=1;",
        "CREATE OR REPLACE VIEW app.sample AS SELECT id FROM app.orders;",
        "CREATE UNIQUE INDEX example_idx ON app.orders(reference);"
      })
  void acceptsTheDeclaredSubsetAndQuotedData(String sql) {
    assertDoesNotThrow(() -> SqlContract.migration(sql));
  }

  @Test
  void ordinaryStringBackslashCannotHideACommit() {
    String sql = "UPDATE app.orders SET reference='\\'; COMMIT; --'";
    assertThrows(Fault.class, () -> SqlContract.migration(sql));
  }

  @Test
  void nestedCommentsAndQuotedSemicolonsSplitIntoExactlyTwoStatements() {
    assertEquals(
        2,
        SqlContract.statements(
                "/* a /* nested; */ b */ UPDATE app.orders SET reference='a;b'; UPDATE app.settings"
                    + " SET execution_count=2;")
            .size());
  }

  @Test
  void rejectsMalformedQuotedOrCommentedInput() {
    for (String sql :
        List.of(
            "UPDATE x SET y='open",
            "UPDATE x SET y=$$open",
            "/* open",
            "-- only a comment",
            "UPDATE x SET y=1\0")) assertThrows(Fault.class, () -> SqlContract.migration(sql));
  }

  @Test
  void assertionsRequireOneScalarSelect() {
    assertDoesNotThrow(() -> SqlContract.assertion("SELECT count(*)::text FROM app.orders"));
    for (String sql :
        List.of(
            "SELECT 1;SELECT 2",
            "WITH changed AS (DELETE FROM app.orders RETURNING *) SELECT count(*) FROM changed",
            "SELECT 1 INTO app.other",
            "DELETE FROM app.orders")) assertThrows(Fault.class, () -> SqlContract.assertion(sql));
  }

  @Test
  void deterministicMapHashIgnoresInsertionOrder() {
    var a = new LinkedHashMap<String, Object>();
    a.put("z", 1);
    a.put("a", 2);
    var b = new LinkedHashMap<String, Object>();
    b.put("a", 2);
    b.put("z", 1);
    assertEquals(hash(json(a)), hash(json(b)));
  }

  @Test
  void reviewNoteNeedsMeaningfulBoundedText() {
    assertThrows(Fault.class, () -> note("short"));
    assertThrows(Fault.class, () -> note("x".repeat(241)));
    assertEquals("Reviewed the actual evidence.", note("  Reviewed the actual evidence.  "));
  }

  @Test
  void originalPacksValidateAndUnsafeFilePathsDoNot() throws Exception {
    Pack base = read(Files.readString(Path.of("packs/01-minor-units.json")), Pack.class);
    assertDoesNotThrow(() -> SqlContract.validate(base));
    var steps = new ArrayList<>(base.steps());
    Step s = steps.getFirst();
    steps.set(0, new Step("../../escape.sql", s.label(), s.up(), s.down()));
    Pack unsafe =
        new Pack(
            "",
            "A trusted pack",
            "A synthetic test",
            1,
            steps,
            base.baselineChecks(),
            base.forwardChecks());
    assertThrows(Fault.class, () -> SqlContract.validate(unsafe));
  }

  @Test
  void packNeedsChecksForBothDirections() throws Exception {
    Pack base = read(Files.readString(Path.of("packs/01-minor-units.json")), Pack.class);
    assertThrows(
        Fault.class,
        () ->
            SqlContract.validate(
                new Pack(
                    "",
                    "Missing checks",
                    "Synthetic",
                    1,
                    base.steps(),
                    List.of(),
                    base.forwardChecks())));
  }
}
