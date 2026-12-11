"""Record exact resolved dependencies and preserve available upstream license texts.
Run after Maven dependency:build-classpath with includeScope=runtime and npm ci.
"""
import importlib.metadata as metadata
import hashlib
import json
import os
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

ROOT=Path(__file__).resolve().parent.parent
CACHE=ROOT/'.artifacts/m2'
NS={'m':'http://maven.apache.org/POM/4.0.0'}
notices=['Switchback 1.0 — third-party attribution',
 'Original source, UI, SQL packs and synthetic inputs: MIT, copyright 2026 SemmAlexx.',
 'Source releases exclude dependency JARs, JDK/Maven/PostgreSQL binaries, Python environments and node_modules. Dependencies retain their upstream terms.',
 'The static evidence viewer includes Svelte runtime code; complete upstream browser production notices follow. Java/Python license declarations and available license texts are also retained.']
records={'browserProductionGraph':[],'javaRuntime':[],'pythonDevelopment':[]}
lock=json.loads((ROOT/'frontend/package-lock.json').read_text())
for key,pkg in lock['packages'].items():
 if not key or pkg.get('dev'):continue
 name=key.split('node_modules/')[-1];directory=ROOT/'frontend'/key
 files=[p for p in directory.iterdir() if p.is_file() and p.name.lower().startswith(('license','copying','notice'))]
 if not files:
  assert name in ['is-reference','locate-character'] and pkg.get('license')=='MIT'
  upstream=json.loads((directory/'package.json').read_text())
  assert upstream['author']=='Rich Harris' and '## License\n\nMIT' in (directory/'README.md').read_text()
  notices += ['Package declares MIT in both its exact npm metadata and README; no separate license file was shipped. Author attribution: Rich Harris.', (ROOT/'docs/MIT_LICENSE_TEMPLATE.txt').read_text()]
 records['browserProductionGraph'].append({'name':name,'version':pkg['version'],'license':pkg.get('license','See upstream notices')})
 notices+=['\n'+'='*70,f'Frontend production graph: {name} {pkg["version"]}',*[p.read_text(errors='replace') for p in files]]

def pom_path(group,artifact,version):return CACHE/Path(*group.split('.'))/artifact/version/(artifact+'-'+version+'.pom')
def licenses(path,visited=None):
 visited=set() if visited is None else visited
 if path in visited or not path.is_file():return []
 visited.add(path);tree=ET.parse(path).getroot()
 result=[{'name':e.findtext('m:name',default='',namespaces=NS),'url':e.findtext('m:url',default='',namespaces=NS)} for e in tree.findall('m:licenses/m:license',NS)]
 if result:return result
 parent=tree.find('m:parent',NS)
 if parent is None:return []
 group=parent.findtext('m:groupId',namespaces=NS);artifact=parent.findtext('m:artifactId',namespaces=NS);version=parent.findtext('m:version',namespaces=NS)
 if group and artifact and version and '${' not in version:return licenses(pom_path(group,artifact,version),visited)
 return []

paths=[Path(x) for x in (ROOT/'.artifacts/classpath.txt').read_text().strip().split(os.pathsep)]
for path in paths:
 relative=path.relative_to(CACHE);parts=relative.parts;group='.'.join(parts[:-3]);artifact,version=parts[-3:-1]
 declared=licenses(pom_path(group,artifact,version));assert declared,'Maven license declaration missing: '+str(relative)
 coordinate=group+':'+artifact+':'+version
 records['javaRuntime'].append({'coordinate':coordinate,'licenses':declared,'jarSha256':hashlib.sha256(path.read_bytes()).hexdigest(),'pom':'https://repo.maven.apache.org/maven2/'+pom_path(group,artifact,version).relative_to(CACHE).as_posix()})
 notices+=['\n'+'='*70,'Java runtime dependency: '+coordinate,'Upstream license declarations: '+json.dumps(declared)]
 with zipfile.ZipFile(path) as jar:
  names=[n for n in jar.namelist() if n.upper().startswith('META-INF/') and len(n.split('/'))<=3 and any(Path(n).name.upper().startswith(x) for x in ['LICENSE','NOTICE','COPYING']) and not n.endswith('/')]
  for name in names:notices+=[name,jar.read(name).decode(errors='replace')]

for name in ['psycopg','psycopg-binary']:
 d=metadata.distribution(name);info=d.metadata
 texts=[d.locate_file(p) for p in d.files or [] if '.dist-info/' in str(p) and any(x in str(p).lower() for x in ['license','notice','copying']) and not str(p).endswith('.py')]
 assert texts,'Python distribution license text missing: '+name
 records['pythonDevelopment'].append({'name':name,'version':d.version,'license':info.get('License-Expression') or info.get('License') or 'See bundled license texts'})
 notices+=['\n'+'='*70,f'Python development/provisioning dependency: {name} {d.version}',*[p.read_text(errors='replace') for p in texts if p.is_file()]]
notices+=['\n'+'='*70,'External tools, not redistributed:',
 'PostgreSQL 19: PostgreSQL License. Official documentation: https://www.postgresql.org/about/licence/ .',
 'Eclipse Temurin JDK 25: OpenJDK GPLv2 with Classpath Exception and upstream third-party notices. No JDK binary is included.',
 'Apache Maven 3.9.16: Apache License 2.0; no Maven binary included.',
 'The CI PostgreSQL image is the official Docker Library postgres:19.0 pinned by its registry digest. No container image layers are included in this source release.']
for key in records:records[key]=sorted(records[key],key=lambda x:x.get('name',x.get('coordinate','')).lower())
(ROOT/'docs/DEPENDENCY_INVENTORY.json').write_text(json.dumps(records,indent=2)+'\n')
(ROOT/'THIRD_PARTY_NOTICES.txt').write_text('\n\n'.join(notices)+'\n')
print({k:len(v) for k,v in records.items()})
