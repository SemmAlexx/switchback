"""Explicit publication of only this project's original synthetic native receipts."""
import argparse
import copy
import json
from pathlib import Path

parser=argparse.ArgumentParser();parser.add_argument('directory',type=Path);args=parser.parse_args()
root=Path(__file__).resolve().parent.parent
proof=json.loads((args.directory/'verification.json').read_text());snapshot=json.loads((args.directory/'snapshot.json').read_text())
assert proof['status']=='passed' and proof['usesActualPostgres'] and not proof['usesMockDatabase'] and len(proof['crashCases'])==2
assert snapshot['curation']['readOnly'] and snapshot['workspace']['runtime']['database'].startswith('PostgreSQL 19.')
used={r['pack']['id'] for r in snapshot['workspace']['runs']};snapshot['workspace']['packs']=[p for p in snapshot['workspace']['packs'] if p['id'] in used]
assert len(snapshot['workspace']['packs'])==3
out=root/'showcase';(out/'evidence').mkdir(parents=True,exist_ok=True)
(out/'snapshot.json').write_text(json.dumps(snapshot,indent=2)+'\n')
(root/'docs/NATIVE_VERIFICATION.json').write_text(json.dumps(proof,indent=2)+'\n')
for run in snapshot['workspace']['runs']:
 data={'run':run,'scope':'Actual local synthetic PostgreSQL rehearsal. Application-schema logical backup, trusted transactional SQL and one OS-local operator.','privacy':'No credentials, database connection strings, physical workspace paths or backup contents are part of this export.'}
 (out/'evidence'/(run['id']+'.json')).write_text(json.dumps(data,indent=2)+'\n')
 lines=['# Switchback recorded local rehearsal','',f'Target: {run["sourceName"]}',f'Run: {run["id"]}',f'Pack: {run["pack"]["name"]} / revision {run["pack"]["revision"]}',f'Pack SHA-256: {run["packHash"]}',f'Backup SHA-256: {run["dumpSha256"]}',f'Recorded state: {run["state"]}','','## Actual observations','']
 lines += [f'- {e["phase"]}: {e["label"]} — {e["state"]}, {e["durationMs"]:.2f} ms.' for e in run['events']]
 lines += ['','## Review','',run['reviewNote'] or 'No approval recorded.','','## Outcome','',run['reason'],'','## Scope','','This record authorizes no production operation. The public viewer runs no database, accepts no credentials and hosts no private backup archive. Run the full owned local workbench to create new rehearsals.','']
 (out/'evidence'/(run['id']+'-runbook.md')).write_text('\n'.join(lines))
(out/'verification.json').write_text(json.dumps(proof,indent=2)+'\n')
print({'curated_actual_runs':len(snapshot['workspace']['runs']),'trusted_packs':len(used),'native_checks':proof['nativeCheckCount']})
