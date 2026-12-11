import type { Archive } from "./types";
export const showcase = import.meta.env.VITE_PUBLIC_SHOWCASE === "true";
let csrf = "";
let archivePromise: Promise<Archive> | null = null;
export function archive(): Promise<Archive> {
  return (archivePromise ??= fetch("./snapshot.json").then(async (r) => {
    if (!r.ok) throw Error("Recorded evidence could not be loaded.");
    return r.json();
  }));
}
export async function api(
  path: string,
  method = "GET",
  body?: unknown,
): Promise<any> {
  if (showcase) {
    const a = await archive();
    if (method !== "GET")
      throw Error(
        "Run Switchback locally to rehearse or change an owned target.",
      );
    if (path === "/api/session") return { csrf: "" };
    if (path === "/api/workspace") return a.workspace;
    if (path.startsWith("/api/runs/"))
      return a.workspace.runs.find((r) => r.id === path.split("/")[3]);
    if (path.startsWith("/api/packs/"))
      return a.workspace.packs.find((p) => p.id === path.split("/")[3]);
    throw Error("This recorded workspace has no live database connection.");
  }
  const r = await fetch(path, {
    method,
    headers: {
      ...(body instanceof FormData
        ? {}
        : { "Content-Type": "application/json" }),
      ...(method !== "GET" ? { "X-Switchback-CSRF": csrf } : {}),
    },
    body:
      body === undefined
        ? undefined
        : body instanceof FormData
          ? body
          : JSON.stringify(body),
  });
  const data = await r.json();
  if (!r.ok)
    throw Error(data.error?.message ?? "The workspace operation stopped.");
  return data;
}
export async function session() {
  csrf = (await api("/api/session")).csrf;
}
export const exportHref = (
  runId: string,
  kind: "evidence" | "runbook" | "backup",
) =>
  showcase
    ? `./evidence/${runId}${kind === "runbook" ? "-runbook.md" : ".json"}`
    : `/api/runs/${runId}/${kind}`;
