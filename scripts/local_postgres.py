"""Create only Switchback's private loopback cluster. No existing databases are used."""
import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess
import uuid

parser=argparse.ArgumentParser()
parser.add_argument('command',choices=['start','stop'])
parser.add_argument('--bin',type=Path,required=True)
parser.add_argument('--directory',type=Path,default=Path('.switchback'))
parser.add_argument('--port',type=int,default=55470)
parser.add_argument('--test-workspace',action='store_true')
args=parser.parse_args()
root=args.directory.resolve();root.mkdir(parents=True,exist_ok=True,mode=0o700)
binary=args.bin.resolve();cluster=root/'postgres'
if not 1024<=args.port<=65535:raise SystemExit('Choose a non-privileged port.')
if not(binary/'pg_ctl').is_file():raise SystemExit('Provide an installed PostgreSQL bin directory.')
if args.command=='stop':
 subprocess.run([str(binary/'pg_ctl'),'-D',str(cluster),'-m','fast','-w','stop'],check=True)
 raise SystemExit()

def private(path,value):
 fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
 with os.fdopen(fd,'w') as f:f.write(value)

admin=root/'admin-password'
if not admin.exists():private(admin,secrets.token_urlsafe(40))
identity=root/'workspace-id'
if not identity.exists():private(identity,uuid.uuid4().hex)
workspace_id=identity.read_text().strip()
if not(cluster/'PG_VERSION').exists():
 subprocess.run([str(binary/'initdb'),'-D',str(cluster),'-U','swb_bootstrap','--pwfile',str(admin),'--auth-host=scram-sha-256','--auth-local=scram-sha-256','--encoding=UTF8','--locale=C'],check=True,stdout=subprocess.DEVNULL)
 with (cluster/'postgresql.conf').open('a') as f:f.write("\nlisten_addresses='127.0.0.1'\nport="+str(args.port)+"\nunix_socket_directories=''\ncluster_name='switchback:"+workspace_id+"'\n")
if subprocess.run([str(binary/'pg_ctl'),'-D',str(cluster),'status'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode:
 subprocess.run([str(binary/'pg_ctl'),'-D',str(cluster),'-l',str(root/'postgres.log'),'-w','start'],check=True,stdout=subprocess.DEVNULL)
config=root/'config.json'
if config.exists():
 if args.test_workspace and (not (root/'test-workspace').is_file() or (root/'test-workspace').read_text().strip()!=workspace_id):raise SystemExit('Existing workspace is interactive; it was not retagged for tests.')
 print('Existing Switchback cluster is running; private configuration preserved.')
 raise SystemExit()
import psycopg
from psycopg import sql
owner_secret=secrets.token_urlsafe(40);writer_secret=secrets.token_urlsafe(40)
with psycopg.connect(host='127.0.0.1',port=args.port,user='swb_bootstrap',password=admin.read_text().strip(),dbname='postgres',autocommit=True) as c:
 assert c.execute('SHOW cluster_name').fetchone()[0]=='switchback:'+workspace_id
 for role in ['swb_owner','swb_writer']:
  if c.execute('SELECT 1 FROM pg_roles WHERE rolname=%s',(role,)).fetchone():raise RuntimeError('Existing roles without configuration; nothing was overwritten.')
 c.execute(sql.SQL('CREATE ROLE swb_owner LOGIN CREATEDB NOSUPERUSER NOCREATEROLE PASSWORD {}').format(sql.Literal(owner_secret)))
 c.execute(sql.SQL('CREATE ROLE swb_writer LOGIN NOCREATEDB NOSUPERUSER NOCREATEROLE PASSWORD {}').format(sql.Literal(writer_secret)))
 c.execute('GRANT swb_writer TO swb_owner')
 c.execute('CREATE DATABASE swb_control OWNER swb_owner')
 c.execute('REVOKE ALL ON DATABASE swb_control FROM PUBLIC')
private(config,json.dumps({'host':'127.0.0.1','port':args.port,'owner':'swb_owner','ownerPassword':owner_secret,'writer':'swb_writer','writerPassword':writer_secret,'controlDatabase':'swb_control','workspaceId':workspace_id,'pgBin':str(binary),'directory':str(root)},indent=2)+'\n')
if args.test_workspace:private(root/'test-workspace',workspace_id)
print('Private Switchback PostgreSQL workspace created. Credentials remain only in ignored local files.')
