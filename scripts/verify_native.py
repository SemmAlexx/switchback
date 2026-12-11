"""Actual local PostgreSQL/HTTP verification, including two child-JVM SIGKILL cases.
Requires the owned cluster and a built target/switchback-1.0.0.jar. Never kills a
listener discovered on the host: only Popen children created by this script.
"""
import argparse
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import socket
import subprocess
import time
import urllib.error
import urllib.request

import psycopg
from psycopg import sql

parser=argparse.ArgumentParser();parser.add_argument('--java',type=Path,required=True);parser.add_argument('--directory',type=Path,default=Path('.artifacts/native-verification'));args=parser.parse_args()
ROOT=Path(__file__).resolve().parent.parent;OUT=args.directory.resolve()
if OUT.exists():raise SystemExit('Preserve existing evidence; choose a fresh verification directory.')
OUT.mkdir(parents=True);CONFIG=Path(os.environ.get('SWITCHBACK_CONFIG',ROOT/'.switchback/config.json')).resolve();cfg=json.loads(CONFIG.read_text())
BASE='http://127.0.0.1:8884';checks=[];guard_receipts=[];children=[];proc=None;opener=None;csrf=''
with socket.socket() as sock:sock.bind(('127.0.0.1',8884))

def record(name,condition):
 assert condition,name
 checks.append(name)

def request(path,body=None,method='GET',headers=None):
 payload=None if body is None else json.dumps(body).encode();h={'Content-Type':'application/json',**(headers or {})}
 if method!='GET':h['X-Switchback-CSRF']=csrf
 req=urllib.request.Request(BASE+path,payload,h,method=method)
 try:
  with opener.open(req,timeout=15) as r:
   raw=r.read();return r.status,dict(r.headers),json.loads(raw) if 'application/json' in r.headers.get('Content-Type','') else raw
 except urllib.error.HTTPError as e:
  raw=e.read();return e.code,dict(e.headers),json.loads(raw) if 'application/json' in e.headers.get('Content-Type','') else raw

def start(barrier=None):
 global proc,opener,csrf
 command=[str(args.java.resolve())]
 if barrier:command.append('-D'+barrier[0]+'='+str(barrier[1]))
 command+=['-jar',str(ROOT/'target/switchback-1.0.0.jar'),'--server.port=8884']
 env=os.environ.copy();env['SWITCHBACK_CONFIG']=str(CONFIG)
 proc=subprocess.Popen(command,cwd=ROOT,env=env,stdout=(OUT/'application.log').open('ab'),stderr=subprocess.STDOUT);children.append(proc)
 opener=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
 for _ in range(150):
  if proc.poll() is not None:raise RuntimeError('Owned verification JVM stopped before readiness.')
  try:
   status,_,session=request('/api/session')
   if status==200:csrf=session['csrf'];return
  except OSError:pass
  time.sleep(.05)
 raise RuntimeError('Owned verification JVM failed readiness.')

def stop():
 global proc
 if proc and proc.poll() is None:
  proc.terminate()
  try:proc.wait(timeout=12)
  except subprocess.TimeoutExpired:proc.kill();proc.wait()
 proc=None

def wait_run(run):
 for _ in range(160):
  run=request('/api/runs/'+run['id'])[2]
  if run['state'] not in ['running','applying','reverting']:return run
  time.sleep(.05)
 raise RuntimeError('Owned verification operation failed its bounded deadline.')

def new_source(label):
 code,_,data=request('/api/sources',{'name':label},'POST');assert code==200;return data

def rehearse(source,pack):
 code,_,data=request('/api/runs',{'sourceId':source['id'],'packId':pack['id']},'POST');assert code==202,(code,data);return wait_run(data)

def approve(run):
 code,_,data=request('/api/runs/'+run['id']+'/approve',{'version':run['version'],'note':'Inspected the native SQL, explicit assertions, exact reversal and independent restore.'},'POST');assert code==200,(code,data);return data

def database_for(source):
 with psycopg.connect(host=cfg['host'],port=cfg['port'],user=cfg['owner'],password=cfg['ownerPassword'],dbname=cfg['controlDatabase']) as c:
  body=c.execute('SELECT body FROM public.swb_sources WHERE id=%s',(source['id'],)).fetchone()[0]
  assert body['database'].startswith('swb_target_');return body['database']

def scalar(source,query):
 with psycopg.connect(host=cfg['host'],port=cfg['port'],user=cfg['owner'],password=cfg['ownerPassword'],dbname=database_for(source)) as c:return c.execute(query).fetchone()[0]

def fault(name,code,data):
 guard_receipts.append({'check':name,'httpStatus':code,'code':data.get('error',{}).get('code'),'observedAt':time.time()})

try:
 start();health=request('/api/health')[2]
 record('actual_postgresql_19_and_owned_scope',health['ready'] and health['database'].startswith('PostgreSQL 19.') and health['scope']=='owned_local_synthetic_workspace')
 workspace=request('/api/workspace')[2]
 good=next(p for p in workspace['packs'] if p['name'].startswith('Decimal'))
 bad=next(p for p in workspace['packs'] if p['name'].startswith('Incorrect'))
 # Import the exact current original reverse-failure pack through the JSON edit API.
 reverse=next(p for p in workspace['packs'] if p['name'].startswith('Incomplete'))
 original=json.loads((ROOT/'packs/03-broken-reversal.json').read_text())
 reverse=request('/api/packs/'+reverse['id'],{'version':reverse['revision'],'pack':original},'PUT')[2]
 source=new_source('Native change review')
 baseline=request('/api/sources/'+source['id'])[2]['fingerprint']
 run=rehearse(source,good)
 record('actual_snapshot_backup_forward_reverse_and_independent_restore',run['state']=='ready' and run['baseline']['combined']==run['reversed']['combined']==run['restored']['combined']==baseline['combined'])
 record('rehearsal_preserves_owned_target',request('/api/sources/'+source['id'])[2]['fingerprint']['combined']==baseline['combined'])
 code,headers,backup=request('/api/runs/'+run['id']+'/backup')
 record('actual_downloadable_pg_dump_archive_matches_sha256',code==200 and backup.startswith(b'PGDMP') and hashlib.sha256(backup).hexdigest()==run['dumpSha256'])
 code,_,evidence=request('/api/runs/'+run['id']+'/evidence')
 serialized=json.dumps(evidence)
 record('metadata_export_excludes_both_generated_passwords_and_private_paths',cfg['ownerPassword'] not in serialized and cfg['writerPassword'] not in serialized and cfg['directory'] not in serialized)
 record('actual_runbook_download',request('/api/runs/'+run['id']+'/runbook')[0]==200)
 run=approve(run);code,_,denied=request('/api/runs/'+run['id']+'/approve',{'version':run['version']-1,'note':'A deliberately stale review must not replace the approved evidence.'},'POST');fault('stale_review',code,denied)
 record('stale_review_refused',code==409)
 code,_,denied=request('/api/runs/'+run['id']+'/apply',{'version':run['version'],'confirmation':'A different target'},'POST');fault('wrong_target',code,denied)
 record('wrong_target_confirmation_refused',code==422)
 run=wait_run(request('/api/runs/'+run['id']+'/apply',{'version':run['version'],'confirmation':source['name']},'POST')[2])
 record('actual_apply_and_one_durable_stamp',run['state']=='applied' and scalar(source,'SELECT execution_count FROM app.settings')==1 and scalar(source,"SELECT count(*) FROM switchback.operations WHERE kind='apply'")==1)
 run=wait_run(request('/api/runs/'+run['id']+'/reverse',{'version':run['version'],'confirmation':source['name'],'note':'The owned target still matches its recorded applied fingerprint.'},'POST')[2])
 record('actual_reverse_restores_original_target',run['state']=='reverted' and request('/api/sources/'+source['id'])[2]['fingerprint']['combined']==baseline['combined'])
 original_success=run
 failed=rehearse(source,bad)
 record('bad_backfill_rejected_with_rolled_back_transaction',failed['state']=='failed' and any(e['state']=='failed' and '003_validate.sql' in e['label'] for e in failed['events']) and any(e['state']=='rolled_back' for e in failed['events']))
 reverse_failed=rehearse(source,reverse)
 record('incomplete_reversal_detected_by_full_fingerprint',reverse_failed['state']=='failed' and 'Reverse SQL' in reverse_failed['reason'] and all(c['passed'] for e in reverse_failed['events'] if e['phase']=='reverse' for c in e['checks']))
 stale=rehearse(source,good);request('/api/sources/'+source['id']+'/synthetic-change',{'note':'A real synthetic cent change invalidates the earlier source snapshot.'},'POST')
 code,_,denied=request('/api/runs/'+stale['id']+'/approve',{'version':stale['version'],'note':'This deliberately stale snapshot must be refused before apply.'},'POST');fault('source_drift',code,denied)
 record('actual_source_drift_blocks_review',code==409 and denied['error']['code']=='source_changed')
 # Verify both sides of a real commit boundary by killing only the child JVM.
 crash_results=[]
 for position,property_name in [('before','switchback.test-before-commit-barrier'),('after','switchback.test-barrier')]:
  stop();marker=OUT/(position+'-commit.marker');start((property_name,marker))
  target=new_source('Commit boundary — '+position)
  candidate=approve(rehearse(target,good))
  before_candidate=candidate
  code,_,started=request('/api/runs/'+candidate['id']+'/apply',{'version':candidate['version'],'confirmation':target['name']},'POST');assert code==202
  for _ in range(200):
   if marker.exists():break
   time.sleep(.02)
  assert marker.exists(),'Actual native commit barrier was not reached.'
  checkpoint=json.loads(marker.read_text());assert checkpoint['runId']==candidate['id']
  stamps=scalar(target,'SELECT count(*) FROM switchback.operations')
  record(position+'_commit_visibility_matches_the_real_boundary',stamps==(0 if position=='before' else 1))
  code,_,busy=request('/api/runs',{'sourceId':target['id'],'packId':good['id']},'POST');fault(position+'_commit_busy',code,busy)
  record(position+'_commit_concurrent_operation_blocked',code==409 and busy['error']['code']=='source_busy')
  proc.kill();proc.wait(timeout=10);proc=None
  start();recovered=request('/api/runs/'+candidate['id'])[2]
  record(position+'_commit_real_sigkill_recovers_as_uncertain',recovered['state']=='uncertain')
  code,_,refused=request('/api/runs/'+recovered['id']+'/apply',{'version':recovered['version'],'confirmation':target['name']},'POST')
  record(position+'_commit_uncertain_operation_not_reexecuted',code==409)
  code,_,reconciled=request('/api/runs/'+recovered['id']+'/reconcile',{'version':recovered['version']},'POST');assert code==200,(code,reconciled)
  record(position+'_commit_reconciles_actual_stamp_without_replay',reconciled['state']==('not_applied' if position=='before' else 'applied') and 'No SQL was repeated' in reconciled['reason'])
  record(position+'_commit_counter_and_stamp_remain_exact',scalar(target,'SELECT execution_count FROM app.settings')==(0 if position=='before' else 1) and scalar(target,'SELECT count(*) FROM switchback.operations')==(0 if position=='before' else 1))
  if position=='before':record('pre_commit_actual_transaction_rolled_back_to_recorded_baseline',request('/api/sources/'+target['id'])[2]['fingerprint']['combined']==reconciled['baseline']['combined'])
  crash_results.append({'position':position,'runId':reconciled['id'],'operationId':reconciled['operationId'],'state':reconciled['state'],'stampCount':scalar(target,'SELECT count(*) FROM switchback.operations')})
 record('completed_receipt_unchanged_across_multiple_jvm_restarts',request('/api/runs/'+original_success['id'])[2]==original_success)
 workspace=request('/api/workspace')[2]
 curated_ids={source['id'],*(r['sourceId'] for r in workspace['runs'] if r['id'] in {x['runId'] for x in crash_results})}
 workspace['sources']=[s for s in workspace['sources'] if s['id'] in curated_ids]
 workspace['runs']=[r for r in workspace['runs'] if r['sourceId'] in curated_ids]
 workspace['audit']=[a for a in workspace['audit'] if a['sourceId'] in curated_ids]
 default=next(r for r in workspace['runs'] if r['id']==crash_results[-1]['runId'])
 workspace['sources'].sort(key=lambda s:s['id']!=default['sourceId'])
 snapshot={'workspace':workspace,'defaultSourceId':default['sourceId'],'defaultRunId':default['id'],'curation':{'readOnly':True,'scope':'Only original synthetic targets, trusted original SQL and actual native PostgreSQL outcomes. No customer data or production credentials.'}}
 text=json.dumps(snapshot,indent=2)
 assert cfg['ownerPassword'] not in text and cfg['writerPassword'] not in text and cfg['directory'] not in text
 (OUT/'snapshot.json').write_text(text+'\n')
 proof={'status':'passed','runtime':health,'checks':checks,'nativeCheckCount':len(checks),'crashCases':crash_results,'guardResponses':guard_receipts,'defaultRunId':default['id'],'usesActualPostgres':True,'usesMockDatabase':False,'boundary':'Controlled original synthetic local data, application-schema logical dump/restore and a bounded trusted SQL contract; no production or compliance claim.'}
 (OUT/'verification.json').write_text(json.dumps(proof,indent=2)+'\n')
 print(json.dumps({'status':'passed','nativeChecks':len(checks),'curatedRuns':len(workspace['runs']),'actualJvmSigkillCases':len(crash_results)}))
finally:
 stop()
 for child in children:
  if child.poll() is None:child.kill();child.wait()
