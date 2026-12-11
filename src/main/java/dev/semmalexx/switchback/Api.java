package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import jakarta.servlet.http.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public final class Api {
  private final Store store;
  private final Runner runner;
  private final LocalBoundary boundary;

  public Api(Store store, Runner runner, LocalBoundary boundary) {
    this.store = store;
    this.runner = runner;
    this.boundary = boundary;
  }

  @GetMapping("/health")
  public Map<String, Object> health() throws Exception {
    try (Connection c = store.db.owner("swb_control");
        Statement s = c.createStatement();
        ResultSet r = s.executeQuery("SHOW server_version")) {
      r.next();
      return Map.of(
          "name",
          "Switchback",
          "version",
          "1.0.0",
          "ready",
          true,
          "database",
          "PostgreSQL " + r.getString(1),
          "scope",
          "owned_local_synthetic_workspace");
    }
  }

  @GetMapping("/session")
  public Map<String, String> session(HttpServletRequest req, HttpServletResponse res) {
    return Map.of("csrf", boundary.session(req, res));
  }

  private Map<String, Object> sourceView(Source s) {
    return Map.of(
        "id",
        s.id(),
        "name",
        s.name(),
        "createdAt",
        s.createdAt(),
        "scope",
        "Owned local synthetic target");
  }

  @GetMapping("/workspace")
  public Map<String, Object> workspace() throws Exception {
    return Map.of(
        "sources",
        store.sources().stream().map(this::sourceView).toList(),
        "packs",
        store.packs(),
        "runs",
        store.runs(),
        "audit",
        store.audit(),
        "runtime",
        health());
  }

  @GetMapping("/sources/{id}")
  public Map<String, Object> source(@PathVariable String id) throws Exception {
    Source s = store.source(id);
    return Map.of("source", sourceView(s), "fingerprint", store.db.fingerprint(s.database()));
  }

  public record SourceRequest(String name) {}

  @PostMapping("/sources")
  public Map<String, Object> createSource(@RequestBody SourceRequest req) throws Exception {
    return sourceView(store.createSource(req.name()));
  }

  public record NoteRequest(String note) {}

  @PostMapping("/sources/{id}/synthetic-change")
  public Map<String, Object> drift(@PathVariable String id, @RequestBody NoteRequest request)
      throws Exception {
    return sourceView(runner.drift(id, request.note()));
  }

  @GetMapping("/packs/{id}")
  public Pack pack(@PathVariable String id) throws Exception {
    return store.pack(id);
  }

  @PostMapping(value = "/packs/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public Pack upload(@RequestPart("pack") MultipartFile file) throws Exception {
    require(
        !file.isEmpty() && file.getSize() <= 96000,
        422,
        "pack_size",
        "Import one trusted pack JSON file up to 96 KB.");
    try {
      return store.createPack(
          read(new String(file.getBytes(), java.nio.charset.StandardCharsets.UTF_8), Pack.class));
    } catch (Fault e) {
      throw e;
    } catch (Exception e) {
      throw new Fault(422, "pack_json", "The pack does not match the documented JSON schema.");
    }
  }

  public record PackEdit(int version, Pack pack) {}

  @PutMapping("/packs/{id}")
  public Pack edit(@PathVariable String id, @RequestBody PackEdit request) throws Exception {
    return store.updatePack(id, request.version(), request.pack());
  }

  public record RehearseRequest(String sourceId, String packId) {}

  @PostMapping("/runs")
  public ResponseEntity<Run> start(@RequestBody RehearseRequest request) throws Exception {
    return ResponseEntity.accepted().body(runner.rehearse(request.sourceId(), request.packId()));
  }

  @GetMapping("/runs/{id}")
  public Run run(@PathVariable String id) throws Exception {
    return store.run(id);
  }

  @PostMapping("/runs/{id}/cancel")
  public Run cancel(@PathVariable String id) throws Exception {
    runner.cancel(id);
    return store.run(id);
  }

  public record Review(int version, String note) {}

  @PostMapping("/runs/{id}/approve")
  public Run approve(@PathVariable String id, @RequestBody Review request) throws Exception {
    return runner.approve(id, request.version(), request.note());
  }

  public record Execute(int version, String confirmation, String note) {}

  @PostMapping("/runs/{id}/apply")
  public ResponseEntity<Run> apply(@PathVariable String id, @RequestBody Execute request)
      throws Exception {
    return ResponseEntity.accepted()
        .body(runner.apply(id, request.version(), request.confirmation()));
  }

  @PostMapping("/runs/{id}/reverse")
  public ResponseEntity<Run> reverse(@PathVariable String id, @RequestBody Execute request)
      throws Exception {
    return ResponseEntity.accepted()
        .body(runner.reverse(id, request.version(), request.confirmation(), request.note()));
  }

  public record Version(int version) {}

  @PostMapping("/runs/{id}/reconcile")
  public Run reconcile(@PathVariable String id, @RequestBody Version request) throws Exception {
    return runner.reconcile(id, request.version());
  }

  @GetMapping("/runs/{id}/evidence")
  public ResponseEntity<String> evidence(@PathVariable String id) throws Exception {
    Run run = store.run(id);
    return ResponseEntity.ok()
        .header(
            "Content-Disposition",
            "attachment; filename=\"switchback-" + run.id + "-evidence.json\"")
        .contentType(MediaType.APPLICATION_JSON)
        .body(
            json(
                Map.of(
                    "run",
                    run,
                    "scope",
                    "Actual local synthetic rehearsal; app-schema logical backup, trusted"
                        + " transactional SQL, one OS-local operator.",
                    "privacy",
                    "No credentials, database connection strings, physical workspace paths or"
                        + " backup contents are part of this evidence export.")));
  }

  @GetMapping("/runs/{id}/backup")
  public ResponseEntity<byte[]> backup(@PathVariable String id) throws Exception {
    Run run = store.run(id);
    byte[] bytes = Files.readAllBytes(runner.backup(run));
    return ResponseEntity.ok()
        .header(
            "Content-Disposition",
            "attachment; filename=\"switchback-" + run.id + "-baseline.dump\"")
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(bytes);
  }

  @GetMapping("/runs/{id}/runbook")
  public ResponseEntity<String> runbook(@PathVariable String id) throws Exception {
    Run r = store.run(id);
    String text =
        "# Switchback local rehearsal record\n\nTarget: "
            + r.sourceName
            + "\nRun: "
            + r.id
            + "\nPack: "
            + r.pack.name()
            + " / revision "
            + r.pack.revision()
            + "\nPack SHA-256: "
            + r.packHash
            + "\nRecorded state: "
            + r.state
            + "\nBackup SHA-256: "
            + r.dumpSha256
            + "\n\n"
            + "This is an evidence record for the owned local synthetic target, not permission or"
            + " instructions to run SQL on production. Verify the target, exact pack revision,"
            + " snapshot and archive checksum before any local apply.\n\n"
            + "If the connection drops at commit, inspect the matching durable operation stamp"
            + " through Reconcile. Never repeat an uncertain operation by guessing its"
            + " outcome.\n\n";
    text += "## Recorded checks\n\n";
    for (Event e : r.events)
      text +=
          "- "
              + e.phase()
              + " / "
              + e.label()
              + ": "
              + e.state()
              + " ("
              + String.format(java.util.Locale.ROOT, "%.2f", e.durationMs())
              + " ms)\n";
    text +=
        "\n## Review\n\n"
            + (r.reviewNote.isBlank() ? "No approval recorded." : r.reviewNote)
            + "\n\n"
            + "## Boundary\n\n"
            + "Application-schema logical dump/restore and trusted transactional migrations only."
            + " No production deployment, physical backup, WAL/PITR, continuous replication,"
            + " zero-downtime or regulatory-compliance claim.\n";
    return ResponseEntity.ok()
        .header(
            "Content-Disposition", "attachment; filename=\"switchback-" + r.id + "-runbook.md\"")
        .contentType(MediaType.TEXT_MARKDOWN)
        .body(text);
  }

  @ExceptionHandler(Fault.class)
  public ResponseEntity<?> fault(Fault e) {
    return ResponseEntity.status(e.status)
        .body(Map.of("error", Map.of("code", e.code, "message", e.getMessage())));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<?> error(Exception e) {
    return ResponseEntity.status(e instanceof SQLException ? 422 : 500)
        .body(Map.of("error", Map.of("code", "operation_stopped", "message", Runner.message(e))));
  }
}
