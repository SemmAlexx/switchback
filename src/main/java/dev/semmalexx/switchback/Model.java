package dev.semmalexx.switchback;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

public final class Model {
  public static final JsonMapper JSON =
      JsonMapper.builder()
          .enable(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .build();

  public static String json(Object o) {
    return JSON.writeValueAsString(o);
  }

  public static <T> T read(String s, Class<T> c) {
    return JSON.readValue(s, c);
  }

  public static String hash(String s) {
    return hash(s.getBytes(StandardCharsets.UTF_8));
  }

  public static String hash(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public static String id(String prefix) {
    return prefix + UUID.randomUUID().toString().replace("-", "");
  }

  public static String now() {
    return Instant.now().toString();
  }

  public record Step(String file, String label, String up, String down) {}

  public record Check(String label, String sql, String expected) {}

  public record Pack(
      String id,
      String name,
      String summary,
      int revision,
      List<Step> steps,
      List<Check> baselineChecks,
      List<Check> forwardChecks) {
    public String fingerprint() {
      return hash(json(this));
    }
  }

  public record Source(String id, String name, String database, String createdAt) {}

  public record Fingerprint(
      String schemaHash,
      String dataHash,
      String combined,
      List<Map<String, Object>> relations,
      long rows) {}

  public record Observation(String label, String expected, String actual, boolean passed) {}

  public record Event(
      String phase,
      String label,
      String state,
      double durationMs,
      String at,
      List<Observation> checks,
      String detail) {}

  public static class Run {
    public String id,
        sourceId,
        sourceName,
        packHash,
        state,
        phase,
        createdAt,
        endedAt,
        reason = "",
        reviewNote = "",
        reviewedAt = "",
        operationId = "",
        operationKind = "",
        dumpSha256 = "";
    public int version = 1;
    public Pack pack;
    public Fingerprint baseline, forward, reversed, restored, applied;
    public List<Event> events = new ArrayList<>();
    public boolean cancellationRequested;
  }

  public static class Fault extends RuntimeException {
    public final int status;
    public final String code;

    public Fault(int status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }

  public static void require(boolean test, int status, String code, String message) {
    if (!test) throw new Fault(status, code, message);
  }

  public static String note(String value) {
    require(
        value != null && value.strip().length() >= 12 && value.length() <= 240,
        422,
        "review_note",
        "Add a review note of 12–240 characters.");
    return value.strip();
  }

  public record Config(
      String host,
      int port,
      String owner,
      String ownerPassword,
      String writer,
      String writerPassword,
      String controlDatabase,
      String workspaceId,
      String pgBin,
      String directory) {}
}
