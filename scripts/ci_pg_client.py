#!/usr/bin/env python3
"""A generated CI client entrypoint; PostgreSQL itself runs as its image user.
The client uses the SQL owner role, and returns archive ownership to the CI user.
"""
import json
import os
from pathlib import Path
import re
import subprocess
import sys

context=json.loads((Path(__file__).parent/'context.json').read_text())
tool=Path(__file__).name
assert tool in ['pg_dump','pg_restore'] and re.fullmatch(r'[a-f0-9]{64}',context['container'])
args=['--port=5432' if item.startswith('--port=') else item for item in sys.argv[1:]]
prefix=['docker','exec','--user','0','-e','PGPASSWORD','-i',context['container']]
result=subprocess.run([*prefix,'/usr/lib/postgresql/19/bin/'+tool,*args])
if result.returncode==0 and tool=='pg_dump':
 name=next(item.split('=',1)[1] for item in args if item.startswith('--file='))
 archive=Path(name).resolve();assert archive.is_relative_to(Path(context['root'])/'.switchback')
 subprocess.run(['docker','exec','--user','0',context['container'],'chown',str(context['uid'])+':'+str(context['gid']),str(archive)],check=True)
sys.exit(result.returncode)
