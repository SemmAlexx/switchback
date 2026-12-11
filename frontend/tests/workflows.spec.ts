import { test, expect, type Page } from "@playwright/test";
import { readFile } from "node:fs/promises";
import { createHash } from "node:crypto";
let sourceId = "",
  sourceName = "",
  packId = "",
  csrf = "";
let original: any;
test.beforeEach(async ({ page }, info) => {
  const session = await page.request.get("/api/session");
  csrf = (await session.json()).csrf;
  sourceName = "Browser " + info.testId;
  let response = await page.request.post("/api/sources", {
    headers: { "X-Switchback-CSRF": csrf },
    data: { name: sourceName },
  });
  expect(response.ok()).toBeTruthy();
  sourceId = (await response.json()).id;
  original = JSON.parse(await readFile("../packs/01-minor-units.json", "utf8"));
  original.name = "Browser pack " + info.testId;
  response = await page.request.post("/api/packs/import", {
    headers: { "X-Switchback-CSRF": csrf },
    multipart: {
      pack: {
        name: "trusted-pack.json",
        mimeType: "application/json",
        buffer: Buffer.from(JSON.stringify(original)),
      },
    },
  });
  expect(response.ok()).toBeTruthy();
  packId = (await response.json()).id;
  await open(page);
});
async function open(page: Page) {
  await page.goto("/");
  await page.getByLabel("Owned target", { exact: true }).selectOption(sourceId);
  await page.getByLabel("Change pack", { exact: true }).selectOption(packId);
}
async function start(page: Page, state = "ready") {
  await page
    .locator(".pack-toolbar")
    .getByRole("button", { name: "Rehearse this change ↗", exact: true })
    .click();
  await expect(page.locator(".record-banner .state-tag")).toHaveText(state, {
    timeout: 15000,
  });
}
async function run(page: Page) {
  const w = await (await page.request.get("/api/workspace")).json();
  return w.runs.find((r: any) => r.sourceId === sourceId);
}
async function approve(page: Page) {
  await page
    .getByRole("button", { name: "Review & approve ↗", exact: true })
    .click();
  await expect(
    page.getByRole("button", { name: "Approve exact evidence ↗", exact: true }),
  ).toBeDisabled();
  await page
    .getByLabel("Review note", { exact: true })
    .fill(
      "Reviewed actual forward assertions, exact reversal and independently restored backup.",
    );
  await page
    .getByRole("button", { name: "Approve exact evidence ↗", exact: true })
    .click();
  await expect(page.locator(".record-banner .state-tag")).toHaveText(
    "approved",
  );
}
async function apply(page: Page) {
  await page
    .getByRole("button", { name: "Apply to owned target ↗", exact: true })
    .click();
  await page
    .getByLabel("Confirm target label", { exact: true })
    .fill(sourceName);
  await page
    .getByRole("button", { name: "Apply reviewed change ↗", exact: true })
    .click();
  await expect(page.locator(".record-banner .state-tag")).toHaveText(
    "applied",
    { timeout: 10000 },
  );
}
async function revise(page: Page, edit: (p: any) => void) {
  const p = structuredClone(original);
  edit(p);
  const response = await page.request.put("/api/packs/" + packId, {
    headers: { "X-Switchback-CSRF": csrf },
    data: { version: 1, pack: p },
  });
  expect(response.ok()).toBeTruthy();
  await open(page);
}

test("inspect both SQL directions and explicit checks", async ({ page }) => {
  await expect(page.locator(".sql-code")).toContainText(
    "ADD COLUMN amount_minor",
  );
  await page.getByRole("tab", { name: "↶ Reverse SQL", exact: true }).click();
  await expect(page.locator(".sql-code")).toContainText(
    "DROP COLUMN amount_minor",
  );
  await page
    .getByRole("tab", { name: "✓ Explicit checks", exact: true })
    .click();
  await expect(page.locator(".check-definitions")).toContainText(
    "SELECT count(*)",
  );
});
test("actual rehearsal produces matching reverse and restore evidence", async ({
  page,
}) => {
  const before = await (
    await page.request.get("/api/sources/" + sourceId)
  ).json();
  await start(page);
  await expect(page.locator(".proof-summary .positive")).toHaveCount(2);
  await expect(page.locator(".proof-summary")).toContainText("241");
  const r = await run(page);
  expect(r.baseline.combined).toBe(r.reversed.combined);
  expect(r.restored.combined).toBe(before.fingerprint.combined);
  const after = await (
    await page.request.get("/api/sources/" + sourceId)
  ).json();
  expect(after.fingerprint.combined).toBe(before.fingerprint.combined);
});
test("review, confirmed apply and actual reversal complete the UI workflow", async ({
  page,
}) => {
  await start(page);
  await approve(page);
  await apply(page);
  let r = await run(page);
  expect(r.operationId).toMatch(/^op_/);
  expect(r.applied.schemaHash).toBe(r.forward.schemaHash);
  await page
    .getByRole("button", { name: "Reverse this local change ↶", exact: true })
    .click();
  await page
    .getByLabel("Confirm target label", { exact: true })
    .fill(sourceName);
  await page
    .getByLabel("Review note", { exact: true })
    .fill(
      "Checked the unchanged target before reversing the local schema change.",
    );
  await page
    .getByRole("button", { name: "Reverse local change ↗", exact: true })
    .click();
  await expect(page.locator(".record-banner .state-tag")).toHaveText(
    "reverted",
    { timeout: 10000 },
  );
  r = await run(page);
  const target = await (
    await page.request.get("/api/sources/" + sourceId)
  ).json();
  expect(target.fingerprint.combined).toBe(r.baseline.combined);
});
test("incorrect backfill shows the actual failed file and rollback", async ({
  page,
}) => {
  await revise(
    page,
    (p) =>
      (p.steps[1].up = "UPDATE app.orders SET amount_minor=trunc(amount)*100;"),
  );
  await start(page, "failed");
  await expect(page.locator(".event.failed")).toContainText("003_validate.sql");
  await expect(page.locator(".phase-journal")).toContainText(
    "Roll back the failed rehearsal transaction",
  );
  await expect(
    page.getByRole("button", { name: "Review & approve ↗", exact: true }),
  ).toHaveCount(0);
});
test("incomplete reverse fails despite selected checks passing", async ({
  page,
}) => {
  await revise(page, (p) => {
    p.steps[0].down = "ALTER TABLE app.orders DROP COLUMN amount_minor;";
    p.baselineChecks = p.baselineChecks.filter(
      (c: any) => !c.label.includes("counter"),
    );
  });
  await start(page, "failed");
  await expect(page.locator(".record-intro")).toContainText(
    "Reverse SQL did not reproduce",
  );
  const r = await run(page);
  expect(r.reversed.combined).not.toBe(r.baseline.combined);
});
test("source drift is refused before approval", async ({ page }) => {
  await start(page);
  await page
    .getByRole("button", { name: "Simulate a source write ↗", exact: true })
    .click();
  await page
    .getByLabel("Review note", { exact: true })
    .fill(
      "A controlled synthetic write after snapshot must invalidate review.",
    );
  await page
    .getByRole("button", { name: "Record source write ↗", exact: true })
    .click();
  await page
    .getByRole("button", { name: "Review & approve ↗", exact: true })
    .click();
  await page
    .getByLabel("Review note", { exact: true })
    .fill("This deliberately stale evidence must be refused before approval.");
  await page
    .getByRole("button", { name: "Approve exact evidence ↗", exact: true })
    .click();
  await expect(page.getByRole("alert")).toContainText("target changed after");
  await expect(page.getByRole("dialog")).toBeVisible();
});
test("pack revision change invalidates earlier rehearsal", async ({ page }) => {
  await start(page);
  await page
    .getByRole("button", { name: "01 Change set", exact: true })
    .click();
  await page.getByRole("button", { name: "Edit pack", exact: true }).click();
  await page
    .getByLabel("Forward SQL", { exact: true })
    .fill(
      original.steps[0].up +
        "\nCOMMENT ON COLUMN app.orders.amount_minor IS 'Synthetic reviewed revision';",
    );
  await page
    .getByRole("button", { name: "Save new revision", exact: true })
    .click();
  await expect(page.locator(".revision")).toContainText("2");
  const r = await run(page);
  const response = await page.request.post("/api/runs/" + r.id + "/approve", {
    headers: { "X-Switchback-CSRF": csrf },
    data: {
      version: r.version,
      note: "Earlier evidence must not authorize a changed SQL revision.",
    },
  });
  expect(response.status()).toBe(409);
  expect((await response.json()).error.code).toBe("pack_changed");
});
test("wrong target label keeps the apply action disabled", async ({ page }) => {
  await start(page);
  await approve(page);
  await page
    .getByRole("button", { name: "Apply to owned target ↗", exact: true })
    .click();
  await page
    .getByLabel("Confirm target label", { exact: true })
    .fill("Wrong target");
  await expect(
    page.getByRole("button", { name: "Apply reviewed change ↗", exact: true }),
  ).toBeDisabled();
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  expect((await run(page)).state).toBe("approved");
});
test("cancel an actual in-flight database rehearsal", async ({ page }) => {
  await revise(
    page,
    (p) =>
      (p.steps[1].up +=
        "\nUPDATE app.settings SET execution_count=execution_count FROM (SELECT pg_sleep(2.0)) pause;"),
  );
  await page
    .locator(".pack-toolbar")
    .getByRole("button", { name: "Rehearse this change ↗", exact: true })
    .click();
  await page
    .getByRole("button", { name: "Cancel rehearsal", exact: true })
    .click();
  await expect(page.locator(".record-banner .state-tag")).toHaveText(
    "cancelled",
    { timeout: 10000 },
  );
  const r = await run(page);
  const target = await (
    await page.request.get("/api/sources/" + sourceId)
  ).json();
  if (r.baseline) expect(target.fingerprint.combined).toBe(r.baseline.combined);
});
test("metadata, runbook and real pg_dump downloads are usable", async ({
  page,
}) => {
  await start(page);
  const r = await run(page);
  for (const name of [
    "↓ Metadata evidence",
    "↓ Recorded runbook",
    "↓ Private baseline backup",
  ]) {
    const next = page.waitForEvent("download");
    await page.getByRole("link", { name, exact: true }).click();
    const download = await next;
    const path = await download.path();
    expect(path).toBeTruthy();
    const bytes = await readFile(path!);
    if (name.includes("baseline")) {
      expect(bytes.subarray(0, 5).toString()).toBe("PGDMP");
      expect(createHash("sha256").update(bytes).digest("hex")).toBe(
        r.dumpSha256,
      );
    } else expect(bytes.toString()).toContain(r.id);
  }
});
test("import an actual trusted JSON file through the file input", async ({
  page,
}) => {
  const imported = structuredClone(original);
  imported.name = "Actual uploaded synthetic pack";
  await page
    .getByLabel("Import trusted SQL pack", { exact: true })
    .setInputFiles({
      name: "reviewed-change.json",
      mimeType: "application/json",
      buffer: Buffer.from(JSON.stringify(imported)),
    });
  await expect(page.locator(".sheet-heading h2")).toHaveText(imported.name);
  await start(page);
  expect((await run(page)).state).toBe("ready");
});
test("unsafe transaction control in an imported pack is rejected", async ({
  page,
}) => {
  const bad = structuredClone(original);
  bad.steps[0].up += "\nCOMMIT;";
  await page
    .getByLabel("Import trusted SQL pack", { exact: true })
    .setInputFiles({
      name: "unsupported-pack.json",
      mimeType: "application/json",
      buffer: Buffer.from(JSON.stringify(bad)),
    });
  await expect(page.getByRole("alert")).toContainText("Transaction control");
  expect(
    (await (await page.request.get("/api/workspace")).json()).runs.filter(
      (r: any) => r.sourceId === sourceId,
    ),
  ).toHaveLength(0);
});
test("history filtering and stored run selection survive reload", async ({
  page,
}) => {
  await start(page);
  const r = await run(page);
  await page.reload();
  await page.getByLabel("Owned target", { exact: true }).selectOption(sourceId);
  await page
    .getByLabel("Filter run state", { exact: true })
    .selectOption("ready");
  await page.getByLabel("Search recorded runs", { exact: true }).fill(r.id);
  await expect(page.locator(".run-table tbody tr")).toHaveCount(1);
  await page
    .getByRole("button", { name: "Inspect run " + r.id, exact: true })
    .click();
  await expect(page.locator(".record-banner")).toContainText("ready");
});
test("schema evidence exposes the real added column", async ({ page }) => {
  await start(page);
  await page.getByRole("button", { name: "03 Evidence", exact: true }).click();
  await expect(page.locator(".schema-pair>article").nth(0)).not.toContainText(
    "amount_minor",
  );
  await expect(page.locator(".schema-pair>article").nth(1)).toContainText(
    "amount_minor",
  );
  await expect(page.locator(".evidence-grid")).toContainText("Exact match");
});
test("local mutation boundary rejects missing CSRF and foreign Origin", async ({
  page,
}) => {
  let response = await page.request.post("/api/sources", {
    data: { name: "Rejected source" },
  });
  expect(response.status()).toBe(403);
  response = await page.request.post("/api/sources", {
    headers: { "X-Switchback-CSRF": csrf, Origin: "https://outside.invalid" },
    data: { name: "Rejected source" },
  });
  expect(response.status()).toBe(403);
});
test("all three views fit four widths with an eighty-character target label", async ({
  page,
}) => {
  await page
    .getByRole("button", { name: "＋ New target", exact: true })
    .click();
  await page
    .getByLabel("Target label", { exact: true })
    .fill("Target " + "long_name_".repeat(7).slice(0, 73));
  await page
    .getByRole("button", { name: "Create owned target ↗", exact: true })
    .click();
  sourceId = await page
    .getByLabel("Owned target", { exact: true })
    .inputValue();
  await start(page);
  for (const width of [360, 390, 768, 1440]) {
    await page.setViewportSize({ width, height: 1000 });
    for (const name of ["01 Change set", "02 Rehearsal", "03 Evidence"]) {
      await page.getByRole("button", { name, exact: true }).click();
      await expect(page.locator("h1")).toBeVisible();
      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth + 1,
        ),
        `${width}px ${name}`,
      ).toBe(true);
    }
  }
});
test("recorded native viewer stays read-only with real crash evidence", async ({
  page,
}) => {
  await page.goto("http://127.0.0.1:8883/");
  await expect(page.locator(".recorded-strip")).toContainText(
    "No database runs on this website",
  );
  await expect(
    page
      .locator(".pack-toolbar")
      .getByRole("button", { name: "Rehearse this change ↗", exact: true }),
  ).toBeDisabled();
  await expect(page.locator(".record-intro")).toContainText(
    "No SQL was repeated",
  );
  const snapshot = await (
    await page.request.get("http://127.0.0.1:8883/snapshot.json")
  ).json();
  expect(snapshot.workspace.runtime.database).toContain("PostgreSQL 19.");
  expect(
    snapshot.workspace.runs.find((r: any) => r.id === snapshot.defaultRunId)
      .state,
  ).toBe("applied");
  const next = page.waitForEvent("download");
  await page
    .getByRole("link", { name: "↓ Metadata evidence", exact: true })
    .click();
  expect(await (await next).path()).toBeTruthy();
});
