package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import java.util.*;
import java.util.regex.Pattern;

/** A lexer for the declared transactional subset, not a hostile-SQL sandbox. */
public final class SqlContract {
  public record Statement(String sql, List<String> words) {}

  public static List<Statement> statements(String text) {
    require(
        text != null && !text.isBlank() && text.length() <= 16384 && text.indexOf('\0') < 0,
        422,
        "sql_size",
        "Each SQL script needs 1–16,384 characters without NUL bytes.");
    List<Statement> out = new ArrayList<>();
    List<String> words = new ArrayList<>();
    int start = 0, n = text.length(), i = 0;
    while (i < n) {
      char c = text.charAt(i);
      if (c == '-' && i + 1 < n && text.charAt(i + 1) == '-') {
        i += 2;
        while (i < n && text.charAt(i) != '\n') i++;
        continue;
      }
      if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
        int depth = 1;
        i += 2;
        while (i < n && depth > 0) {
          if (i + 1 < n && text.startsWith("/*", i)) {
            depth++;
            i += 2;
          } else if (i + 1 < n && text.startsWith("*/", i)) {
            depth--;
            i += 2;
          } else i++;
        }
        require(depth == 0, 422, "sql_comment", "Unclosed SQL comment.");
        continue;
      }
      if (c == '\'' || c == '"') {
        char quote = c;
        boolean escapes =
            quote == '\''
                && i > 0
                && (text.charAt(i - 1) == 'E' || text.charAt(i - 1) == 'e')
                && (i < 2 || !Character.isJavaIdentifierPart(text.charAt(i - 2)));
        i++;
        boolean closed = false;
        while (i < n) {
          if (text.charAt(i) == quote) {
            i++;
            if (i < n && text.charAt(i) == quote) {
              i++;
              continue;
            }
            closed = true;
            break;
          }
          if (text.charAt(i) == '\\' && escapes) i++;
          i++;
        }
        require(closed, 422, "sql_quote", "Unclosed SQL quote.");
        continue;
      }
      if (c == '$') {
        var m = Pattern.compile("\\$[A-Za-z_][A-Za-z0-9_]*\\$|\\$\\$").matcher(text.substring(i));
        if (m.lookingAt()) {
          String tag = m.group();
          int end = text.indexOf(tag, i + tag.length());
          require(end >= 0, 422, "sql_dollar_quote", "Unclosed SQL dollar quote.");
          i = end + tag.length();
          continue;
        }
      }
      if (c == ';') {
        if (!words.isEmpty()) out.add(new Statement(text.substring(start, i), List.copyOf(words)));
        words.clear();
        start = ++i;
        continue;
      }
      if (c == '\\')
        throw new Fault(
            422, "psql_metacommand", "psql metacommands are not part of a transactional SQL pack.");
      if (Character.isLetter(c) || c == '_') {
        int j = i + 1;
        while (j < n
            && (Character.isLetterOrDigit(text.charAt(j))
                || text.charAt(j) == '_'
                || text.charAt(j) == '$')) j++;
        words.add(text.substring(i, j).toUpperCase(Locale.ROOT));
        i = j;
        continue;
      }
      i++;
    }
    if (!words.isEmpty()) out.add(new Statement(text.substring(start), List.copyOf(words)));
    require(
        !out.isEmpty() && out.size() <= 40,
        422,
        "sql_statements",
        "Use 1–40 statements per script.");
    return out;
  }

  public static void migration(String sql) {
    for (Statement s : statements(sql)) {
      var w = s.words();
      String first = w.getFirst();
      boolean allowed = Set.of("UPDATE", "INSERT", "DELETE").contains(first);
      if (first.equals("ALTER")) allowed = w.size() > 1 && w.get(1).equals("TABLE");
      if (first.equals("CREATE")) {
        int i = 1;
        if (i < w.size() && w.get(i).equals("OR")) i += 2;
        if (i < w.size() && w.get(i).equals("UNIQUE")) i++;
        allowed = i < w.size() && Set.of("TABLE", "INDEX", "VIEW").contains(w.get(i));
      }
      if (first.equals("DROP"))
        allowed = w.size() > 1 && Set.of("TABLE", "INDEX", "VIEW").contains(w.get(1));
      if (first.equals("COMMENT"))
        allowed =
            w.size() > 2
                && w.get(1).equals("ON")
                && Set.of("TABLE", "COLUMN", "INDEX", "CONSTRAINT", "VIEW").contains(w.get(2));
      boolean advanced =
          w.stream()
              .anyMatch(
                  Set.of(
                          "CONCURRENTLY",
                          "PARTITION",
                          "INHERIT",
                          "INHERITS",
                          "IDENTITY",
                          "SERIAL",
                          "BIGSERIAL",
                          "SMALLSERIAL",
                          "SEQUENCE",
                          "GENERATED",
                          "SECURITY",
                          "TRIGGER",
                          "RULE")
                      ::contains);
      require(
          allowed && !advanced,
          422,
          "transactional_subset",
          "Use transactional table/index/view DDL or INSERT/UPDATE/DELETE. Transaction control,"
              + " functions, DO/CALL, COPY, SET, role/database changes and concurrent indexes are"
              + " unsupported.");
    }
  }

  public static void assertion(String sql) {
    var statements = statements(sql);
    require(
        statements.size() == 1,
        422,
        "assertion_statement",
        "Each assertion needs exactly one SELECT.");
    var w = statements.getFirst().words();
    require(
        w.getFirst().equals("SELECT")
            && w.stream()
                .noneMatch(
                    Set.of(
                            "INSERT", "UPDATE", "DELETE", "MERGE", "INTO", "CREATE", "ALTER",
                            "DROP", "COPY", "CALL", "DO", "SET", "RESET", "GRANT", "REVOKE")
                        ::contains),
        422,
        "assertion_readonly",
        "Assertions support one read-only scalar SELECT.");
  }

  public static Pack validate(Pack p) {
    require(
        p != null
            && p.name() != null
            && !p.name().isBlank()
            && p.name().length() <= 90
            && p.summary() != null
            && p.summary().length() <= 600,
        422,
        "pack_identity",
        "A pack needs a name up to 90 characters and a summary up to 600.");
    require(
        p.steps() != null && p.steps().size() >= 1 && p.steps().size() <= 12,
        422,
        "pack_steps",
        "Use 1–12 ordered steps.");
    Set<String> files = new HashSet<>();
    for (Step s : p.steps()) {
      require(
          s.file() != null
              && s.file().matches("[a-zA-Z0-9_-]{1,65}\\.sql")
              && files.add(s.file())
              && s.label() != null
              && !s.label().isBlank()
              && s.label().length() <= 120,
          422,
          "step_identity",
          "Use unique simple .sql filenames and labels up to 120 characters.");
      migration(s.up());
      migration(s.down());
    }
    for (var checks :
        List.of(
            p.baselineChecks() == null ? List.<Check>of() : p.baselineChecks(),
            p.forwardChecks() == null ? List.<Check>of() : p.forwardChecks())) {
      require(
          !checks.isEmpty() && checks.size() <= 12,
          422,
          "pack_checks",
          "Supply 1–12 explicit checks for both baseline and forward states.");
      for (Check c : checks) {
        require(
            c.label() != null
                && !c.label().isBlank()
                && c.label().length() <= 140
                && c.expected() != null
                && c.expected().length() <= 200,
            422,
            "check_identity",
            "Checks need a label and a bounded scalar expectation.");
        assertion(c.sql());
      }
    }
    require(
        json(p).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 96000,
        422,
        "pack_size",
        "Pack JSON exceeds 96 KB.");
    return p;
  }
}
