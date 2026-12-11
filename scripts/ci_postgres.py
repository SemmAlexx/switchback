"""Start/stop one digest-pinned, loopback-only PostgreSQL container for CI.
Native macOS use scripts/local_postgres.py with installed PostgreSQL tools.
No fixed credentials are committed or printed.
"""
import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
import uuid

IMAGE='postgres:19.0@sha256:4ea94de574c17f0372722806c949757050fbb1cd7648410fe45d6bba275cc00e'
parser=argparse.ArgumentParser();parser.add_argument('command',choices=['start','stop']);args=parser.parse_args()
root=Path(__file__).resolve().parent.parent
folder=root/'.switchback';folder.mkdir(mode=0o700,exist_ok=True)
identity=folder/'ci-container.json'
if args.command=='stop':
 if identity.exists():
  record=json.loads(identity.read_text());assert record['name'].startswith('switchback-ci-')
  info=json.loads(subprocess.check_output(['docker','inspect',record['id']],text=True))[0]
  assert info['Name']=='/'+record['name']
  subprocess.run(['docker','stop',record['id']],check=True,stdout=subprocess.DEVNULL)
 print('Owned CI PostgreSQL container stopped.');raise SystemExit()
if identity.exists() or (folder/'config.json').exists():raise SystemExit('An owned workspace already exists; no state was replaced.')
nonce=uuid.uuid4().hex;name='switchback-ci-'+nonce[:12];secret=secrets.token_urlsafe(40)
env=os.environ.copy();env['POSTGRES_PASSWORD']=secret
cid=subprocess.check_output(['docker','run','--detach','--name',name,'--publish','127.0.0.1:55470:5432','--env','POSTGRES_PASSWORD','--mount','type=bind,source='+str(root)+',target='+str(root),IMAGE,'postgres','-c','cluster_name=switchback:'+nonce],env=env,text=True).strip()
identity.write_text(json.dumps({'id':cid,'name':name})+'\n');identity.chmod(0o600)
import psycopg
from psycopg import sql
for _ in range(90):
 try:
  c=psycopg.connect(host='127.0.0.1',port=55470,user='postgres',password=secret,dbname='postgres',connect_timeout=2,autocommit=True);break
 except psycopg.OperationalError:time.sleep(.5)
else:raise RuntimeError('Owned PostgreSQL container did not become ready.')
owner=secrets.token_urlsafe(40);writer=secrets.token_urlsafe(40)
with c:
 assert c.execute('SHOW cluster_name').fetchone()[0]=='switchback:'+nonce
 c.execute(sql.SQL('CREATE ROLE swb_owner LOGIN CREATEDB NOSUPERUSER NOCREATEROLE PASSWORD {}').format(sql.Literal(owner)))
 c.execute(sql.SQL('CREATE ROLE swb_writer LOGIN NOCREATEDB NOSUPERUSER NOCREATEROLE PASSWORD {}').format(sql.Literal(writer)))
 c.execute('GRANT swb_writer TO swb_owner');c.execute('CREATE DATABASE swb_control OWNER swb_owner');c.execute('REVOKE ALL ON DATABASE swb_control FROM PUBLIC')
clients=root/'.artifacts/pg-client';clients.mkdir(parents=True,exist_ok=True)
(clients/'context.json').write_text(json.dumps({'container':cid,'root':str(root),'uid':os.getuid(),'gid':os.getgid()}))
for tool in ['pg_dump','pg_restore']:
 wrapper=clients/tool
 wrapper.write_text((root/'scripts/ci_pg_client.py').read_text())
 wrapper.chmod(0o700)
config=folder/'config.json';config.write_text(json.dumps({'host':'127.0.0.1','port':55470,'owner':'swb_owner','ownerPassword':owner,'writer':'swb_writer','writerPassword':writer,'controlDatabase':'swb_control','workspaceId':nonce,'pgBin':str(clients),'directory':str(folder)},indent=2)+'\n');config.chmod(0o600)
(folder/'test-workspace').write_text(nonce)
print('Owned digest-pinned PostgreSQL 19 CI workspace ready. Credentials remain private.')
