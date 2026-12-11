<script lang="ts">
  import { onMount } from "svelte";
  import Modal from "./Modal.svelte";
  import { api, session, archive, showcase, exportHref } from "./api";
  import type {
    Workspace,
    Pack,
    Run,
    Source,
    Fingerprint,
    Check,
  } from "./types";
  let workspace = $state<Workspace | null>(null),
    sourceId = $state(""),
    packId = $state(""),
    runId = $state(""),
    view = $state("change"),
    selectedStep = $state(0),
    sqlSide = $state<"up" | "down" | "checks">("up"),
    editing = $state(false),
    draft = $state<Pack | null>(null),
    error = $state(""),
    notice = $state(""),
    offline = $state(false),
    busy = $state(false),
    modal = $state<"source" | "approve" | "apply" | "reverse" | "drift" | null>(
      null,
    ),
    note = $state(""),
    confirmation = $state(""),
    targetName = $state(""),
    runSearch = $state(""),
    runFilter = $state("all");
  let fileInput = $state<HTMLInputElement>();
  let source = $derived(
    workspace?.sources.find((s) => s.id === sourceId) ?? workspace?.sources[0],
  );
  let pack = $derived(
    workspace?.packs.find((p) => p.id === packId) ?? workspace?.packs[0],
  );
  let run = $derived(workspace?.runs.find((r) => r.id === runId) ?? null);
  let currentRuns = $derived(
    (workspace?.runs ?? []).filter((r) => r.sourceId === source?.id),
  );
  let visibleRuns = $derived(
    currentRuns.filter(
      (r) =>
        (runFilter === "all" || r.state === runFilter) &&
        `${r.id} ${r.pack.name} ${r.state}`
          .toLowerCase()
          .includes(runSearch.toLowerCase()),
    ),
  );
  let active = $derived(
    currentRuns.some((r) =>
      ["running", "applying", "reverting"].includes(r.state),
    ),
  );
  let shownPack = $derived(editing && draft ? draft : pack);
  let step = $derived(
    shownPack?.steps[
      Math.min(selectedStep, (shownPack?.steps.length ?? 1) - 1)
    ],
  );

  const short = (s: string | undefined) =>
    s ? s.slice(0, 10) + "…" + s.slice(-5) : "—";
  const time = (s: string) =>
    new Date(s).toLocaleString("en-GB", {
      timeZone: "UTC",
      day: "2-digit",
      month: "short",
      hour: "2-digit",
      minute: "2-digit",
      hour12: false,
    });
  const stateLabel = (s: string) => s.replaceAll("_", " ");
  const duration = (n: number) =>
    n < 1000 ? Math.round(n) + " ms" : (n / 1000).toFixed(2) + " s";
  const label = (v: string) =>
    v === "change"
      ? "Change set"
      : v === "rehearsal"
        ? "Rehearsal"
        : "Evidence";
  async function load() {
    try {
      const w: Workspace = await api("/api/workspace");
      workspace = w;
      offline = false;
      if (!sourceId) sourceId = w.sources[0]?.id ?? "";
      if (!packId)
        packId =
          w.packs.find((p) => p.name.startsWith("Decimal"))?.id ??
          w.packs[0]?.id ??
          "";
    } catch (e) {
      offline = true;
      if (!workspace) error = (e as Error).message;
    }
  }
  onMount(() => {
    let timer: ReturnType<typeof setInterval>;
    let alive = true;
    (async () => {
      try {
        await session();
        if (showcase) {
          const a = await archive();
          sourceId = a.defaultSourceId;
          runId = a.defaultRunId;
          view = "rehearsal";
        }
        await load();
        if (alive && !showcase) timer = setInterval(load, 900);
      } catch (e) {
        error = (e as Error).message;
        offline = true;
      }
    })();
    return () => {
      alive = false;
      if (timer) clearInterval(timer);
    };
  });
  function selectSource(id: string) {
    sourceId = id;
    const latest = workspace?.runs.find((r) => r.sourceId === id);
    runId = latest?.id ?? "";
    if (latest) packId = latest.pack.id;
    error = "";
    notice = "";
    editing = false;
    draft = null;
  }
  function selectRun(r: Run) {
    runId = r.id;
    packId = r.pack.id;
    editing = false;
    draft = null;
    view = "rehearsal";
    error = "";
    notice = "";
  }
  async function rehearse() {
    if (!source || !pack) return;
    busy = true;
    error = "";
    notice = "";
    try {
      const r: Run = await api("/api/runs", "POST", {
        sourceId: source.id,
        packId: pack.id,
      });
      await load();
      runId = r.id;
      view = "rehearsal";
    } catch (e) {
      error = (e as Error).message;
    } finally {
      busy = false;
    }
  }
  async function cancel() {
    if (!run) return;
    try {
      await api(`/api/runs/${run.id}/cancel`, "POST", {});
      notice =
        "Cancellation requested. Inspect the final transaction and target evidence.";
      await load();
    } catch (e) {
      error = (e as Error).message;
    }
  }
  function open(which: typeof modal) {
    modal = which;
    note = "";
    confirmation = "";
    targetName = "";
    error = "";
  }
  async function saveModal() {
    if (!source) return;
    busy = true;
    error = "";
    try {
      if (modal === "source") {
        const s: Source = await api("/api/sources", "POST", {
          name: targetName,
        });
        await load();
        selectSource(s.id);
        notice =
          "A new owned synthetic target was created with 240 original order records.";
      } else if (modal === "drift") {
        await api(`/api/sources/${source.id}/synthetic-change`, "POST", {
          note,
        });
        notice =
          "A real synthetic source write was recorded. Earlier snapshot approvals will be checked against it.";
        await load();
      } else if (run) {
        if (modal === "approve")
          await api(`/api/runs/${run.id}/approve`, "POST", {
            version: run.version,
            note,
          });
        else
          await api(`/api/runs/${run.id}/${modal}`, "POST", {
            version: run.version,
            confirmation,
            note,
          });
        await load();
      }
      modal = null;
    } catch (e) {
      error = (e as Error).message;
    } finally {
      busy = false;
    }
  }
  async function reconcile() {
    if (!run) return;
    busy = true;
    error = "";
    try {
      await api(`/api/runs/${run.id}/reconcile`, "POST", {
        version: run.version,
      });
      await load();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      busy = false;
    }
  }
  function edit() {
    if (pack) {
      draft = JSON.parse(JSON.stringify(pack)) as Pack;
      editing = true;
      sqlSide = "up";
      error = "";
    }
  }
  async function savePack() {
    if (!draft || !pack) return;
    busy = true;
    error = "";
    try {
      await api(`/api/packs/${pack.id}`, "PUT", {
        version: pack.revision,
        pack: draft,
      });
      editing = false;
      draft = null;
      notice =
        "A new pack revision was saved. Earlier runs retain their recorded SQL; new approvals require a fresh rehearsal.";
      await load();
    } catch (e) {
      error = (e as Error).message;
    } finally {
      busy = false;
    }
  }
  async function upload(e: Event) {
    const input = e.target as HTMLInputElement;
    const f = input.files?.[0];
    if (!f) return;
    busy = true;
    error = "";
    try {
      const data = new FormData();
      data.append("pack", f);
      const p: Pack = await api("/api/packs/import", "POST", data);
      await load();
      packId = p.id;
      selectedStep = 0;
      view = "change";
      notice =
        "Trusted SQL pack imported. Inspect every forward and reverse script before rehearsal.";
    } catch (e) {
      error = (e as Error).message;
    } finally {
      input.value = "";
      busy = false;
    }
  }
  function countDiff(before: Fingerprint | null, after: Fingerprint | null) {
    if (!before || !after) return "Not yet observed";
    return before.combined === after.combined ? "Exact match" : "Changed";
  }
  let modalAllowed = $derived(
    !busy &&
      (modal === "source"
        ? targetName.trim().length > 0
        : modal === "apply"
          ? confirmation === source?.name
          : modal === "reverse"
            ? confirmation === source?.name && note.trim().length >= 12
            : note.trim().length >= 12),
  );
</script>

<svelte:head><title>Switchback · Database change rehearsal</title></svelte:head>
<header class="masthead">
  <a
    class="brand"
    href="/"
    onclick={(e) => {
      e.preventDefault();
      view = "change";
    }}
  >
    <svg viewBox="0 0 34 34" aria-hidden="true">
      <path d="M27 5H13a6 6 0 0 0 0 12h8a6 6 0 0 1 0 12H7" /><path
        d="m23 1 4 4-4 4M11 25l-4 4 4 4"
      />
    </svg><span>switchback<small>DATABASE CHANGE REHEARSAL</small></span>
  </a>
  <nav aria-label="Workspace views">
    {#each ["change", "rehearsal", "evidence"] as key}<button
        class:current={view === key}
        onclick={() => (view = key)}
      >
        <span>
          {key === "change" ? "01" : key === "rehearsal" ? "02" : "03"}
        </span>{label(key)}
      </button>{/each}
  </nav>
  <span class="connection">
    <i class:connected={!offline && !!workspace}></i>{showcase
      ? "Recorded evidence"
      : offline
        ? "Connection unavailable"
        : "Local workspace"}
  </span>
</header>
{#if showcase}<div class="recorded-strip">
    <span>
      Actual PostgreSQL rehearsal records · Read-only viewer · No database runs
      on this website
    </span><a
      href="https://github.com/SemmAlexx/switchback/blob/main/docs/LOCAL_SETUP.md"
    >
      Run the complete workbench ↗
    </a>
  </div>{/if}
<main>
  <div class="workspace-context">
    <div class="target-picker">
      <label for="source">OWNED TARGET</label><select
        id="source"
        aria-label="Owned target"
        value={source?.id ?? ""}
        onchange={(e) => selectSource(e.currentTarget.value)}
        disabled={active || busy}
      >
        {#each workspace?.sources ?? [] as s}<option value={s.id}>
            {s.name}
          </option>{/each}
      </select><button
        class="text-button"
        disabled={showcase || active || busy}
        onclick={() => open("source")}
      >
        ＋ New target
      </button>
    </div>
    <span class="runtime">
      {workspace?.runtime.database ?? "Connecting to PostgreSQL…"}<i></i>Trusted
      SQL · Isolated local data
    </span>
  </div>
  {#if offline}<div class="message error" role="alert">
      <strong>Workspace unavailable.</strong> Previously recorded evidence
      remains in the private local workspace.<button
        class="text-button"
        onclick={load}
      >
        Reconnect
      </button>
    </div>{/if}
  {#if error && !modal}<div class="message error" role="alert">
      <span>{error}</span><button
        class="icon-button"
        aria-label="Dismiss error"
        onclick={() => (error = "")}
      >
        ×
      </button>
    </div>{/if}
  {#if notice}<div class="message notice" role="status">
      <span>{notice}</span><button
        class="icon-button"
        aria-label="Dismiss notice"
        onclick={() => (notice = "")}
      >
        ×
      </button>
    </div>{/if}
  {#if !workspace && !offline}<div class="opening">
      Opening the change workbook…
    </div>{/if}
  {#if workspace && source}
    <div class="page-heading">
      <div>
        <p class="eyebrow">
          {view === "change"
            ? "01 / CHANGE WORKBOOK"
            : view === "rehearsal"
              ? "02 / REHEARSAL RECORD"
              : "03 / DECISION EVIDENCE"}
        </p>
        <h1>
          {view === "change"
            ? "Review the change before the change."
            : view === "rehearsal"
              ? "Prove the way forward. And back."
              : "A decision tied to exact evidence."}
        </h1>
      </div>
      <p class="heading-note">
        {view === "change"
          ? "Read the trusted SQL, define explicit checks, then rehearse against a snapshot."
          : view === "rehearsal"
            ? "Actual database outcomes, including failed assumptions and interrupted work."
            : "Snapshot, SQL revision, backup checksum and transaction outcome belong together."}
      </p>
    </div>
    <div class="pack-toolbar">
      <div class="pack-picker">
        <label for="pack">CHANGE PACK</label><select
          id="pack"
          aria-label="Change pack"
          value={pack?.id ?? ""}
          disabled={active || editing || busy}
          onchange={(e) => {
            packId = e.currentTarget.value;
            selectedStep = 0;
            runId = "";
            error = "";
          }}
        >
          {#each workspace.packs as p}<option value={p.id}>
              {p.name}
            </option>{/each}
        </select>{#if pack}<span class="revision">
            revision {pack.revision}
          </span>{/if}
      </div>
      <div class="toolbar-actions">
        <input
          class="visually-hidden"
          bind:this={fileInput}
          type="file"
          accept=".json,application/json"
          aria-label="Import trusted SQL pack"
          onchange={upload}
          disabled={showcase || busy}
        /><button
          class="button secondary small"
          disabled={showcase || busy || active || editing}
          onclick={() => fileInput?.click()}
        >
          ↑ Import pack
        </button><button
          class="button primary"
          disabled={showcase || busy || active || editing || !pack}
          onclick={rehearse}
        >
          {busy ? "Starting…" : "Rehearse this change"}<span>↗</span>
        </button>
      </div>
    </div>
    {#if view === "change" && shownPack && step}
      <section class="change-workbook" aria-label="Change workbook">
        <aside class="file-rail">
          <div class="rail-title">
            <span>ORDERED SQL FILES</span><strong>
              {shownPack.steps.length}
            </strong>
          </div>
          {#each shownPack.steps as s, i}<button
              class:selected={selectedStep === i}
              onclick={() => (selectedStep = i)}
            >
              <span class="file-index">
                {String(i + 1).padStart(2, "0")}
              </span><span>
                <strong>{s.file}</strong><small>{s.label}</small>
              </span><span class="file-arrow">↗</span>
            </button>{/each}
          <div class="rail-note">
            <span>↶</span>
            <p>
              Reverse scripts run in the opposite order. The final schema and
              rows must match the baseline fingerprint.
            </p>
          </div>
        </aside>
        <div class="sql-sheet">
          <div class="sheet-heading">
            <div>
              <p class="eyebrow">TRUSTED TRANSACTIONAL PACK</p>
              {#if editing && draft}<label
                  class="visually-hidden"
                  for="pack-name"
                >
                  Pack name
                </label><input
                  class="pack-name"
                  id="pack-name"
                  bind:value={draft.name}
                  maxlength="90"
                />{:else}<h2>{shownPack.name}</h2>{/if}
            </div>
            <div class="sheet-actions">
              {#if editing}<button
                  class="text-button"
                  onclick={() => {
                    editing = false;
                    draft = null;
                  }}
                >
                  Discard edits
                </button><button
                  class="button primary small"
                  disabled={busy}
                  onclick={savePack}
                >
                  Save new revision
                </button>{:else}<button
                  class="button secondary small"
                  disabled={showcase || active || busy}
                  onclick={edit}
                >
                  Edit pack
                </button>{/if}
            </div>
          </div>
          <p class="sheet-summary">{shownPack.summary}</p>
          <div class="sql-tabs" role="tablist" aria-label="SQL direction">
            <button
              role="tab"
              aria-selected={sqlSide === "up"}
              class:active={sqlSide === "up"}
              onclick={() => (sqlSide = "up")}
            >
              ↑ Forward SQL
            </button><button
              role="tab"
              aria-selected={sqlSide === "down"}
              class:active={sqlSide === "down"}
              onclick={() => (sqlSide = "down")}
            >
              ↶ Reverse SQL
            </button><button
              role="tab"
              aria-selected={sqlSide === "checks"}
              class:active={sqlSide === "checks"}
              onclick={() => (sqlSide = "checks")}
            >
              ✓ Explicit checks
            </button>
          </div>
          {#if sqlSide === "checks"}<div class="check-definitions">
              {#each [{ title: "Baseline & reversal", checks: shownPack.baselineChecks }, { title: "Forward state", checks: shownPack.forwardChecks }] as group}<h3>
                  {group.title}
                </h3>
                {#each group.checks as check}<article>
                    <div>
                      <strong>{check.label}</strong><span>
                        expect <code>{check.expected}</code>
                      </span>
                    </div>
                    <pre><code>{check.sql}</code></pre>
                  </article>{/each}{/each}
            </div>{:else}<div class="code-caption">
              <span>{step.file}</span><span>
                {sqlSide === "up"
                  ? "FORWARD / ONE TRANSACTION"
                  : "REVERSE / ONE TRANSACTION"}
              </span>
            </div>
            {#if editing && draft}<label
                class="visually-hidden"
                for="sql-editor"
              >
                {sqlSide === "up" ? "Forward SQL" : "Reverse SQL"}
              </label><textarea
                id="sql-editor"
                class="sql-editor"
                spellcheck="false"
                bind:value={draft.steps[selectedStep][sqlSide]}
              ></textarea>{:else}<pre class="sql-code"><code
                  >{step[sqlSide]}</code
                ></pre>{/if}
            <div class="sql-footnote">
              <span class="stamp-symbol">↳</span>
              <p>
                Supported: transactional table, index and view changes; INSERT,
                UPDATE and DELETE. Transaction control, concurrent indexes,
                functions, COPY and psql commands are rejected.
              </p>
            </div>{/if}
          <div class="sheet-bottom">
            <span>
              Source retained in every run · Edits create a new revision
            </span><a
              href="https://github.com/SemmAlexx/switchback/blob/main/docs/SQL_CONTRACT.md"
            >
              SQL contract ↗
            </a>
          </div>
        </div>
      </section>
      <div class="workflow-explainer">
        <p class="eyebrow">THE PROOF CHAIN</p>
        <div>
          {#each [["01", "Snapshot", "Bind schema and rows to a consistent logical backup."], ["02", "Forward", "Run the SQL and observe explicit data assertions."], ["03", "Back again", "Reverse exactly, then restore the backup independently."], ["04", "Decide", "Approve the exact revision and current owned target."]] as item}<article>
              <span>{item[0]}</span>
              <h3>{item[1]}</h3>
              <p>{item[2]}</p>
            </article>{/each}
        </div>
      </div>
    {:else if view === "rehearsal"}
      {#if run && run.sourceId === source.id}
        <section class="run-record" aria-label="Rehearsal record">
          <div class="record-banner">
            <div>
              <span class={"state-tag " + run.state}>
                {stateLabel(run.state)}
              </span><code>{short(run.id)}</code><span class="run-revision">
                Recorded revision {run.pack.revision}
              </span>
            </div>
            <span>{time(run.createdAt)} UTC</span>
          </div>
          <div class="record-intro">
            <div>
              <h2>{run.pack.name}</h2>
              <p>
                {run.reason ||
                  "The current phase is executing against the recorded source and isolated copies."}
              </p>
            </div>
            <div class="record-buttons">
              {#if run.state === "running"}<button
                  class="button secondary"
                  disabled={showcase || run.cancellationRequested}
                  onclick={cancel}
                >
                  {run.cancellationRequested
                    ? "Cancellation requested"
                    : "Cancel rehearsal"}
                </button>{:else if run.state === "ready"}<button
                  class="button primary"
                  disabled={showcase}
                  onclick={() => open("approve")}
                >
                  Review & approve <span>↗</span>
                </button>{:else if run.state === "approved"}<button
                  class="button primary"
                  disabled={showcase}
                  onclick={() => open("apply")}
                >
                  Apply to owned target <span>↗</span>
                </button>{:else if run.state === "applied"}<button
                  class="button secondary"
                  disabled={showcase}
                  onclick={() => open("reverse")}
                >
                  Reverse this local change ↶
                </button>{:else if run.state === "uncertain"}<button
                  class="button primary"
                  disabled={showcase || busy}
                  onclick={reconcile}
                >
                  Reconcile transaction stamp ↗
                </button>{/if}<button
                class="text-button"
                onclick={() => (view = "evidence")}
              >
                Inspect all evidence →
              </button>
            </div>
          </div>
          <div class="proof-summary">
            <div>
              <span>SQL PACK</span><strong>
                {run.pack.steps.length} ordered files
              </strong><small>{short(run.packHash)}</small>
            </div>
            <div>
              <span>BASELINE ROWS</span><strong>
                {run.baseline?.rows ?? "—"}
              </strong><small>Actual application-table rows</small>
            </div>
            <div>
              <span>EXACT REVERSAL</span><strong
                class:positive={countDiff(run.baseline, run.reversed) ===
                  "Exact match"}
              >
                {countDiff(run.baseline, run.reversed)}
              </strong><small>Schema + data fingerprint</small>
            </div>
            <div>
              <span>INDEPENDENT RESTORE</span><strong
                class:positive={countDiff(run.baseline, run.restored) ===
                  "Exact match"}
              >
                {countDiff(run.baseline, run.restored)}
              </strong><small>A separate fresh database</small>
            </div>
          </div>
          <div class="run-columns">
            <div class="phase-journal">
              <div class="section-title">
                <div>
                  <p class="eyebrow">DATABASE OBSERVATIONS</p>
                  <h3>The actual execution journal</h3>
                </div>
                <span>{run.events.length} records</span>
              </div>
              {#if run.events.length === 0}<p class="empty-note">
                  The first database phase is running. No successful
                  measurements have been recorded yet.
                </p>{/if}{#each run.events as event, i}<details
                  class={"event " + event.state}
                  open={event.state === "failed" ||
                    event.state === "blocked" ||
                    event.checks.some((c) => !c.passed)}
                >
                  <summary>
                    <span class="event-symbol">
                      {event.state === "passed"
                        ? "✓"
                        : event.state === "failed" || event.state === "blocked"
                          ? "!"
                          : event.state === "rolled_back"
                            ? "↶"
                            : "·"}
                    </span><span>
                      <small>{event.phase.replaceAll("-", " ")}</small><strong>
                        {event.label}
                      </strong>
                    </span><span class="event-time">
                      {duration(event.durationMs)}<small>
                        {stateLabel(event.state)}
                      </small>
                    </span>
                  </summary>
                  <div class="event-detail">
                    <p>{event.detail}</p>
                    {#if event.checks.length}<table class="assertion-table">
                        <thead>
                          <tr>
                            <th>Assertion</th><th>Expected</th><th>Observed</th>
                          </tr>
                        </thead><tbody>
                          {#each event.checks as check}<tr
                              class:failed={!check.passed}
                            >
                              <td>
                                <span>
                                  {check.passed ? "✓" : "!"}
                                </span>{check.label}
                              </td><td><code>{check.expected}</code></td><td>
                                <code>{check.actual ?? "NULL"}</code>
                              </td>
                            </tr>{/each}
                        </tbody>
                      </table>{/if}<small>{time(event.at)} UTC</small>
                  </div>
                </details>{/each}{#if ["running", "applying", "reverting"].includes(run.state)}<div
                  class="phase-running"
                >
                  <i></i>{run.phase.replaceAll("-", " ")} is active. Transaction success
                  is recorded after commit.
                </div>{/if}
            </div>
            <aside class="record-aside">
              <div class="aside-title">
                <span>CHANGE RECORD</span><strong>{source.name}</strong><small>
                  Owned local synthetic target
                </small>
              </div>
              <div class="review-card">
                <span class="eyebrow">
                  OPERATOR REVIEW
                </span>{#if run.reviewNote}<blockquote>
                    {run.reviewNote}
                  </blockquote>
                  <small>{time(run.reviewedAt)} UTC</small>{:else}<p>
                    No approval has been recorded for this run.
                  </p>{/if}
              </div>
              <div class="hash-card">
                <span>BACKUP SHA-256</span><code>
                  {run.dumpSha256 || "Not yet recorded"}
                </code><small>Application schema logical archive</small>
              </div>
              <div class="operation-card">
                <span>TRANSACTION STAMP</span><code>
                  {run.operationId || "No target transaction admitted"}
                </code>
                <p>
                  {run.operationId
                    ? "The stamp is committed with target changes. Reconciliation reads it without repeating SQL."
                    : "Rehearsal changes only isolated copies. The owned target needs a separate reviewed action."}
                </p>
              </div>
              <div class="download-links">
                <a href={exportHref(run.id, "evidence")} download>
                  ↓ Metadata evidence
                </a><a href={exportHref(run.id, "runbook")} download>
                  ↓ Recorded runbook
                </a>{#if !showcase && run.dumpSha256}<a
                    href={exportHref(run.id, "backup")}
                    download
                  >
                    ↓ Private baseline backup
                  </a>{/if}
              </div>
            </aside>
          </div>
        </section>
      {:else}<section class="no-run">
          <span class="large-arrow">↶</span>
          <h2>A rehearsal produces evidence.</h2>
          <p>
            Select a trusted change pack and rehearse it, or open a stored run
            below. No placeholder database outcomes are shown.
          </p>
          <button
            class="button primary"
            disabled={showcase || busy || active || !pack}
            onclick={rehearse}
          >
            Rehearse this change ↗
          </button>
        </section>{/if}
    {:else if view === "evidence"}
      {#if run && run.sourceId === source.id}<section class="evidence-sheet">
          <div class="section-title">
            <div>
              <p class="eyebrow">{short(run.id)} / {stateLabel(run.state)}</p>
              <h2>Check the identity of the decision.</h2>
            </div>
            <a
              class="button secondary"
              href={exportHref(run.id, "evidence")}
              download
            >
              Download metadata ↓
            </a>
          </div>
          <div class="evidence-grid">
            {#each [["Pack revision", `${run.pack.revision}`, run.packHash], ["Baseline snapshot", run.baseline ? "Observed" : "Not observed", run.baseline?.combined ?? ""], ["Forward state", run.forward ? "Observed" : "Not observed", run.forward?.combined ?? ""], ["Reverse state", countDiff(run.baseline, run.reversed), run.reversed?.combined ?? ""], ["Independent restore", countDiff(run.baseline, run.restored), run.restored?.combined ?? ""], ["Backup archive", "SHA-256", run.dumpSha256]] as item}<article>
                <span>{item[0]}</span><strong>{item[1]}</strong><code>
                  {item[2] || "No recorded fingerprint"}
                </code>
              </article>{/each}
          </div>
          <div class="schema-comparison">
            <div class="section-title">
              <div>
                <p class="eyebrow">ACTUAL CATALOG OBSERVATIONS</p>
                <h3>The schema before and after</h3>
              </div>
              <span>
                Ownership, ACLs, physical OIDs and statistics are outside this
                fingerprint.
              </span>
            </div>
            <div class="schema-pair">
              {#each [{ title: "Baseline", fingerprint: run.baseline }, { title: "Forward", fingerprint: run.forward }] as item}<article>
                  <h4>{item.title}</h4>
                  {#if item.fingerprint}{#each item.fingerprint.relations as rel}<div
                        class="relation"
                      >
                        <div>
                          <strong>app.{rel.name}</strong><small>
                            {rel.kind}{rel.kind === "table"
                              ? ` · ${rel.rows} rows`
                              : ""}
                          </small>
                        </div>
                        {#each rel.columns as col}<p>
                            <code>{col.name}</code><span>
                              {col.type}{col.notNull ? " · required" : ""}
                            </span>
                          </p>{/each}
                      </div>{/each}{:else}<p class="empty-note">
                      No catalog observation was recorded.
                    </p>{/if}
                </article>{/each}
            </div>
          </div>
          <div class="evidence-boundary">
            <strong>What this evidence establishes</strong>
            <p>
              A bounded local rehearsal of trusted transactional SQL with
              explicit checks, an exact reversal fingerprint and a separate
              logical restore. Application compatibility, production uptime,
              WAL/PITR and regulated-system compliance need separate evidence.
            </p>
          </div>
        </section>{:else}<section class="no-run">
          <h2>Choose a recorded run.</h2>
          <p>
            Its exact SQL revision, source snapshot, backup checksum and
            database observations will appear here.
          </p>
        </section>{/if}
    {/if}
    <section class="run-register">
      <div class="section-title">
        <div>
          <p class="eyebrow">RETAINED DECISIONS</p>
          <h2>Rehearsal history <span>{currentRuns.length}</span></h2>
        </div>
        <div class="register-filters">
          <label class="visually-hidden" for="run-search">
            Search recorded runs
          </label><input
            id="run-search"
            bind:value={runSearch}
            placeholder="Run, pack or outcome…"
          /><label class="visually-hidden" for="run-filter">
            Filter run state
          </label><select id="run-filter" bind:value={runFilter}>
            <option value="all">
              All outcomes
            </option>{#each ["running", "ready", "approved", "applied", "reverted", "failed", "blocked", "cancelled", "interrupted", "uncertain", "not_applied"] as state}<option
                value={state}
              >
                {stateLabel(state)}
              </option>{/each}
          </select>
        </div>
      </div>
      <div class="register-scroll">
        <table class="run-table">
          <thead>
            <tr>
              <th>Run / UTC</th><th>Recorded pack</th><th>Outcome</th><th>
                Backup
              </th><th>Reversal</th><th>Restore</th><th>Open</th>
            </tr>
          </thead><tbody>
            {#each visibleRuns as r}<tr class:chosen={r.id === runId}>
                <td>
                  <code>{short(r.id)}</code><small>{time(r.createdAt)}</small>
                </td><td>
                  <strong>{r.pack.name}</strong><small>
                    revision {r.pack.revision} · {r.pack.steps.length} files
                  </small>
                </td><td>
                  <span class={"state-tag " + r.state}>
                    {stateLabel(r.state)}
                  </span>
                </td><td>{r.dumpSha256 ? "Recorded" : "—"}</td><td>
                  {countDiff(r.baseline, r.reversed)}
                </td><td>{countDiff(r.baseline, r.restored)}</td><td>
                  <button
                    class="inspect-run"
                    aria-label={"Inspect run " + r.id}
                    onclick={() => selectRun(r)}
                  >
                    ↗
                  </button>
                </td>
              </tr>{/each}
          </tbody>
        </table>
      </div>
      {#if !visibleRuns.length}<p class="empty-note">
          {currentRuns.length
            ? "No recorded runs match this filter."
            : "No rehearsal has been recorded for this owned target yet."}
        </p>{/if}
      <div class="register-footer">
        <span>
          {visibleRuns.length} shown · newest 100 workspace runs retained in this
          view
        </span><button
          class="text-button"
          disabled={showcase || active || busy}
          onclick={() => open("drift")}
        >
          Simulate a source write ↗
        </button>
      </div>
    </section>
    <div class="scope-line">
      <span>↳ One local operator. Trusted SQL. Isolated synthetic data.</span><a
        href="https://github.com/SemmAlexx/switchback/blob/main/docs/SCOPE.md"
      >
        Read the release scope ↗
      </a>
    </div>
  {/if}
  <footer>
    <span>SWITCHBACK / 1.0 <i></i>Change with a way back.</span><span>
      {showcase
        ? "Actual recorded PostgreSQL outcomes · Read-only walkthrough"
        : "Actual PostgreSQL · Logical backup & transactional SQL"}
    </span><a href="https://github.com/SemmAlexx/switchback">
      Source & verification ↗
    </a>
  </footer>
</main>
{#if modal}<Modal
    title={modal === "source"
      ? "Create a synthetic target"
      : modal === "approve"
        ? "Review this exact rehearsal"
        : modal === "apply"
          ? "Apply to the owned local target"
          : modal === "reverse"
            ? "Reverse the recorded local change"
            : "Record a synthetic source write"}
    close={() => {
      if (!busy) {
        modal = null;
        error = "";
      }
    }}
  >
    {#if error}<div class="message error" role="alert">{error}</div>{/if}
    {#if modal === "source"}<p class="modal-copy">
        Creates a fresh isolated PostgreSQL database with 240 original synthetic
        orders. No existing database or external credentials are used.
      </p>
      <label class="modal-label">
        Target label<input
          bind:value={targetName}
          maxlength="80"
          placeholder="e.g. Catalog rehearsal two"
        />
      </label>
    {:else if modal === "approve"}<p class="modal-copy">
        Approval is bound to the recorded SQL revision, baseline fingerprint and
        backup checksum. The current owned target must still match that
        snapshot.
      </p>
      <div class="review-identity">
        <span>{source?.name}</span><strong>{run?.pack.name}</strong><code>
          {short(run?.packHash)}
        </code>
      </div>
    {:else if modal === "apply" || modal === "reverse"}<p class="modal-copy">
        {modal === "apply"
          ? "The trusted SQL will change only this owned local synthetic target. The changes and operation stamp commit together."
          : "The target must still match its recorded applied fingerprint. Later writes block automatic reversal."}
      </p>
      <label class="modal-label">
        Type the exact target label: <strong>{source?.name}</strong><input
          aria-label="Confirm target label"
          bind:value={confirmation}
          autocomplete="off"
        />
      </label>
    {:else}<p class="modal-copy">
        Adds one real cent to a synthetic order in this owned local target.
        Earlier snapshot evidence will become stale. This is a controlled
        data-change drill.
      </p>{/if}
    {#if modal === "approve" || modal === "reverse" || modal === "drift"}<label
        class="modal-label"
      >
        Review note<textarea
          bind:value={note}
          minlength="12"
          maxlength="240"
          placeholder="What evidence did you inspect, and why is this action appropriate?"
        ></textarea>
      </label>{/if}
    <div class="modal-actions">
      <button
        class="button secondary"
        disabled={busy}
        onclick={() => (modal = null)}
      >
        Cancel
      </button><button
        class="button primary"
        disabled={!modalAllowed}
        onclick={saveModal}
      >
        {busy
          ? "Saving…"
          : modal === "source"
            ? "Create owned target"
            : modal === "approve"
              ? "Approve exact evidence"
              : modal === "apply"
                ? "Apply reviewed change"
                : modal === "reverse"
                  ? "Reverse local change"
                  : "Record source write"} ↗
      </button>
    </div>
  </Modal>{/if}
