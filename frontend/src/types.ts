export type Step = { file: string; label: string; up: string; down: string };
export type Check = { label: string; sql: string; expected: string };
export type Pack = {
  id: string;
  name: string;
  summary: string;
  revision: number;
  steps: Step[];
  baselineChecks: Check[];
  forwardChecks: Check[];
};
export type Source = {
  id: string;
  name: string;
  createdAt: string;
  scope: string;
};
export type Column = {
  name: string;
  type: string;
  notNull: boolean;
  default: string;
};
export type Relation = {
  name: string;
  kind: string;
  rows: number;
  columns: Column[];
};
export type Fingerprint = {
  schemaHash: string;
  dataHash: string;
  combined: string;
  relations: Relation[];
  rows: number;
};
export type Observation = {
  label: string;
  expected: string;
  actual: string | null;
  passed: boolean;
};
export type Event = {
  phase: string;
  label: string;
  state: string;
  durationMs: number;
  at: string;
  checks: Observation[];
  detail: string;
};
export type Run = {
  id: string;
  sourceId: string;
  sourceName: string;
  packHash: string;
  pack: Pack;
  state: string;
  phase: string;
  version: number;
  createdAt: string;
  endedAt: string;
  reason: string;
  reviewNote: string;
  reviewedAt: string;
  operationId: string;
  operationKind: string;
  dumpSha256: string;
  baseline: Fingerprint | null;
  forward: Fingerprint | null;
  reversed: Fingerprint | null;
  restored: Fingerprint | null;
  applied: Fingerprint | null;
  events: Event[];
  cancellationRequested: boolean;
};
export type Audit = {
  sourceId: string;
  action: string;
  note: string;
  at: string;
};
export type Workspace = {
  sources: Source[];
  packs: Pack[];
  runs: Run[];
  audit: Audit[];
  runtime: {
    name: string;
    version: string;
    ready: boolean;
    database: string;
    scope: string;
  };
};
export type Archive = {
  workspace: Workspace;
  defaultSourceId: string;
  defaultRunId: string;
  curation: { readOnly: boolean; scope: string };
};
