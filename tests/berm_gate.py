"""Run the original beach berm and the same design on grass, preserving prior evidence."""
import json
import os
import shutil
from dataclasses import replace
from pathlib import Path
from fixture import sha
from hills_gate import AE, CASES, SITE, ROOT, PROFILE, execute, run, Capture
from hills_cases import Case

BEACH = replace(CASES[4],halo=4)
GRASS = Case('grassy-berm', (70,86,79,95), BEACH.members,
             'landform berm { shape = ridge points = [[73,0,89],[73,0,92]] height = 1 width = 2 }\n'
             'landform basin { shape = bowl points = [[75,0,88],[79,0,88],[79,0,94],[75,0,94]] height = 1 }', slope='2',halo=4)

def archive_ledger():
    if not (SITE/'index').exists(): return
    ledger=ROOT/'build/hills-ledger'; ledger.mkdir(exist_ok=True)
    for name in ('index','receipts'):
        if (ledger/name).exists(): shutil.rmtree(ledger/name)
        shutil.copytree(SITE/name,ledger/name)

def render(evidence,output):
    assets = Path(os.environ.get('AE_CLIENT_JAR', ROOT/'build/hills-results/berm-and-bowl/client.jar'))
    shutil.copyfile(assets, SITE/'client.jar')
    evidence['renders_sha256']={}
    for image in ('before','after'):
        run(AE,SITE,'render',evidence['plan'],'--assets','client.jar','--view','iso','--image',image)
        path=SITE/'.ae/plans'/evidence['plan']/'renders'/f'iso.{image}.png'
        dest=output/f"{evidence['case']}.{image}.png";shutil.copyfile(path,dest)
        evidence['renders_sha256'][dest.name]=sha(dest.read_bytes())

def main():
    profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['port']==28756
    output=ROOT/'build/landscape-records';output.mkdir(parents=True,exist_ok=True)
    for case,surface,under in ((BEACH,'sand','sand'),(GRASS,'grass_block','dirt')):
        dest=ROOT/'build/landscape-results'/case.name;assert not SITE.exists() and not dest.exists()
        try: e=execute(case)
        finally: archive_ledger()
        before=Capture(SITE/f".ae/snapshots/{e['solve_snapshot']}.json");after=Capture(SITE/f".ae/snapshots/{e['after_apply']}.json")
        x1,z1,x2,z2=case.box;changed=0
        for x in range(x1,x2+1):
            for z in range(z1,z2+1):
                y=after.top(x,z)
                if y>before.top(x,z):
                    assert after.block(x,y,z)=='minecraft:'+surface and after.block(x,y-1,z)=='minecraft:'+under,(x,y,z)
                    changed+=1
        assert changed>0;e.update(berm_columns=changed,surface=surface,subsurface=under);render(e,output)
        (output/(case.name+'.json')).write_text(json.dumps(e,indent=2,sort_keys=True)+'\n');dest.parent.mkdir(exist_ok=True);shutil.move(SITE,dest)
        print(case.name,changed,surface,under)

if __name__=='__main__': main()
