"""Import only the closed consumer-auth source dependency set from the approved monolith revision."""
import hashlib
import json
from pathlib import Path
import re
ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT.parent/'Roamly'
if (ROOT/'roamly-identity/src/main/java/com/roamly/identity/controller/AuthController.java').exists():
    raise SystemExit('Historical import is retired after adaptation; refusing to recreate com.ray packages.')
index={}
for module in ['ray-server','ray-common','ray-pojo']:
    for path in (SOURCE/module/'src/main/java').rglob('*.java'):
        text=path.read_text(encoding='utf-8-sig')
        package=re.search(r'^package ([\w.]+);',text,re.M)
        if package: index[package[1]+'.'+path.stem]=(path,text)
roots=['com.ray.utils.validation.RegexPatterns','com.ray.controller.AuthController','com.ray.service.impl.ConsumerAuthServiceImpl',
       'com.ray.handler.GlobalExceptionHandler','com.ray.config.SmsProperties']
pending=list(roots); copied={}
while pending:
    name=pending.pop()
    if name in copied: continue
    path,text=index[name]
    if '.entity.' in name and name.rsplit('.',1)[1] not in {'User','UserProfile'}:
        raise RuntimeError('Cross-domain entity dependency: '+name)
    if '.mapper.' in name and name.rsplit('.',1)[1] not in {'UserMapper','UserProfileMapper'}:
        raise RuntimeError('Cross-domain mapper dependency: '+name)
    copied[name]={'source':path.relative_to(SOURCE).as_posix(),'sha256':hashlib.sha256(path.read_bytes()).hexdigest()}
    target=ROOT/'roamly-identity/src/main/java'/Path(*name.split('.')).with_suffix('.java')
    target.parent.mkdir(parents=True,exist_ok=True)
    if target.exists() and target.read_text(encoding='utf-8')!=text: raise RuntimeError('Refusing to overwrite adapted source: '+name)
    target.write_text(text,encoding='utf-8')
    for dependency in re.findall(r'\b(com\.ray\.[\w.]+)',text):
        while dependency not in index and '.' in dependency: dependency=dependency.rsplit('.',1)[0]
        if dependency in index and dependency!=name: pending.append(dependency)
manifest=ROOT/'docs/verification/identity-auth-source.json'
manifest.write_text(json.dumps({'sourceCommit':'61530c8','classes':copied},ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
print('Imported '+str(len(copied))+' consumer-auth classes, no foreign domain entities or mappers.')
