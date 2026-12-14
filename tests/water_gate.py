"""Positive basins apply and roll back on hills; refusal cases must write nothing."""
import argparse
import json
from pathlib import Path
import shutil
import time
from berm_gate import archive_ledger, render
from fixture import physics_pack, sha
from hills_gate import ROOT, SITE, PROFILE, TARGET, SEED, ae, accept, plans, solve, snap, writes
from hills_cases import Case, box
from landscape_gate import selectors

OUT = ROOT/'build/water-records'
REGION = (92,80,106,95)
CAPTURE = Case('water', REGION, halo=12)
# Integer outline, checked independently by the known row spans below.
POND = [(96,85),(99,85),(101,87),(101,89),(99,91),(96,91),(94,89),(94,87)]
LEVEL, DEPTH = 64, 2
SOURCE = {'block':'minecraft:water','properties':{'level':'0'}}

def location(case):
    return (3918,1448,83) if case in ('pond','canal') else (0,0,65 if case=='bank-gap' else 64)

def grade_design(case, region):
    x1,z1,x2,z2=region
    floor=76 if case in ('pond','canal') else 50
    work=f'{{ min = [{x1},{floor},{z1}] max = [{x2},99,{z2}] }}'
    return 'earthwork grade { areas = [{ box = '+work+' }] cut_slope = 12 fill_slope = 12 replant = none fits = ['+case.replace('-','_')+'] }\n'

def design(case):
    dx,dz,level=location(case)
    if case=='canal':
        shape,points,width='channel',[(96,84),(96,91),(101,91)],'width = 3'
    else:
        shape,points,width='lake',POND if case!='bank-gap' else [(101,85),(104,85),(104,89),(101,89)],''
    return (f'water_body {case.replace("-","_")} {{ shape = {shape} points = '+json.dumps([(x+dx,0,z+dz) for x,z in points])+f' {width} level = {level} depth = {DEPTH} shore = "minecraft:sand" }}\n')

def footprint(case):
    dx,dz,_=location(case)
    if case=='canal':
        # The cells of the channel's Line at width 3, from the Engine's band of the walked path
        # through the points: no square end caps, so the canal ends at z 84 and at x 101.
        base={(x,z) for x in range(95,98) for z in range(84,93)} | {(x,z) for x in range(98,102) for z in range(90,93)}
    else:
        base={(x,z) for z,(lo,hi) in enumerate([(96,99),(95,100),(94,101),(94,101),(94,101),(95,100),(96,99)],85) for x in range(lo,hi+1)}
    return {(x+dx,z+dz) for x,z in base}

def observed_biomes(capture,case):
    """Gate evidence only: these observations are never sent to the solver."""
    snapshot=json.loads(capture.path.read_bytes());grids={}
    for chunk in snapshot['chunks']:
        grid=[];data=chunk['biomes']
        for i,count in zip(data['runs'][::2],data['runs'][1::2],strict=True):grid.extend([data['palette'][i]]*count)
        grids[tuple(chunk['chunk'])]=grid
    counts={}
    for x,z in footprint(case):
        idx=(LEVEL-snapshot['min_y'])//4*16+(z%16)//4*4+(x%16)//4
        biome=grids[x//16,z//16][idx];counts[biome]=counts.get(biome,0)+1
    return counts

def contains_water(state):
    return state['block'] in {'minecraft:water','minecraft:seagrass','minecraft:tall_seagrass','minecraft:kelp','minecraft:kelp_plant','minecraft:bubble_column','minecraft:ice','minecraft:frosted_ice'} or state['properties'].get('waterlogged')=='true'

def tick(capture):return json.loads(capture.path.read_bytes())['tick']

def settled_capture(first):
    start=tick(first);deadline=time.monotonic()+90
    while time.monotonic()<deadline:
        time.sleep(10);later=snap(CAPTURE)
        if tick(later)-start>=200:return later,tick(later)-start
    raise RuntimeError('did not observe 200 server ticks after first post-transaction capture')

def verify_water(case,before,after,planned):
    changes=before.diff(after);assert changes==planned,(len(changes),len(planned))
    wet={p for p,(old,new) in changes.items() if contains_water(old) or contains_water(new)}
    expected={(x,y,z) for x,z in footprint(case) for y in range(LEVEL-DEPTH+1,LEVEL+1)}
    assert wet==expected,(wet-expected,expected-wet)
    assert all(not contains_water(changes[p][0]) and changes[p][1]==SOURCE for p in wet)
    assert all(after.block(x,LEVEL-DEPTH,z)=='minecraft:sand' for x,z in footprint(case))
    return {'whole_area_differences':len(changes),'new_source_cells':len(wet),'outside_basin_water_differences':0}

def run_case(case):
    global REGION, CAPTURE, LEVEL
    dx,dz,LEVEL = location(case)
    REGION = (92+dx,80+dz,106+dx,95+dz)
    CAPTURE = Case('water', REGION, halo=12)
    dest=ROOT/'build/water-results'/case
    assert not SITE.exists() and not dest.exists(),(SITE,dest)
    SITE.mkdir();(SITE/'data').mkdir()
    for name in ('receipts','index'):
        saved=ROOT/'build/hills-ledger'/name
        if saved.exists():shutil.copytree(saved,SITE/name)
    x1,z1,x2,z2=REGION
    floor=76 if case in ('pond','canal') else 50
    work=f'{{ min = [{x1},{floor},{z1}] max = [{x2},99,{z2}] }}'
    (SITE/'site.ae').write_text('site hills { language = 1 uses = ["earthworks"] dimension = "minecraft:overworld" bounds = '+work+' }\n')
    ae('component','add','--file',str(physics_pack()),'--file',str(ROOT/'build/libs/earthworks.jar'))
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem;b=snap(CAPTURE);sel=selectors(reg,b)
    (SITE/'grade.ae').write_text(grade_design(case, REGION))
    (SITE/'forms.ae').write_text('settings earthworks { shore_hold = 0 shore_blend = 0 }\n'+design(case))
    expected_stop={'bank-gap':'gap in bank','falling-bank':'temporarily leave falling blocks unsupported'}.get(case,'')
    e={'case':case,'seed':SEED,'registry':reg,'initial_snapshot':b.path.stem,'mode':'gate',
       'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes()),'work_box':REGION,
       'whole_area_cells':sum(map(len,b.chunks.values())),'before_content_sha256':b.digest()}
    if not expected_stop:e['observed_biomes_at_water_level']=observed_biomes(b,case)
    first=solve('grade','earthworks','earthwork',sel,expected_stop);second=solve('grade','earthworks','earthwork',sel,expected_stop)
    assert first['report']==second['report'];e.update(report=first['report'],outcome=first['outcome'])
    if not expected_stop:
        assert (SITE/first['files'][0]).read_bytes()==(SITE/second['files'][0]).read_bytes();e['solution_sha256']=accept(first)
    pid,path,files=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=files,writes=len(delta))
    if expected_stop:
        untouched=snap(CAPTURE);assert not delta and not b.diff(untouched)
        e.update(applied=False,untouched_snapshot=untouched.path.stem,untouched_content_sha256=untouched.digest())
        if case=='bank-gap':assert 'bank_gap' in first['report']['stops'][0]['reason']
    else:
        assert delta and all(REGION[0]<=x<=REGION[2] and REGION[1]<=z<=REGION[3] and 50<=y<=99 for x,y,z in delta)
        wet={p for p,(old,new) in delta.items() if contains_water(old) or contains_water(new)}
        expected={(x,y,z) for x,z in footprint(case) for y in range(LEVEL-DEPTH+1,LEVEL+1)}
        assert wet==expected and all(delta[p][1]==SOURCE and not contains_water(delta[p][0]) for p in wet)
        e['apply']=ae('apply',pid,*TARGET)
        try:
            a,ticks=settled_capture(snap(CAPTURE));e.update(after_apply=a.path.stem,ticks_after_apply=ticks,after_content_sha256=a.digest())
            e.update(verify_water(case,b,a,delta));e['check']=ae('check',e['apply']['receipt_id'],'--snapshot',a.path.stem)
            assert e['check']['verdict']=='landed' and not e['check']['not_checked'];render(e,OUT)
        finally:
            e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
            restored,ticks=settled_capture(snap(CAPTURE));assert not b.diff(restored)
            e.update(after_rollback=restored.path.stem,restored_content_sha256=restored.digest(),ticks_after_rollback=ticks)
    (OUT/(case+'.json')).write_text(json.dumps(e,sort_keys=True,indent=2)+'\n');return dest

def main():
    parser=argparse.ArgumentParser();parser.add_argument('cases',nargs='*');args=parser.parse_args()
    names=args.cases or ['pond','canal','bank-gap','falling-bank'];assert set(names)<={'pond','canal','bank-gap','falling-bank'}
    profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['port']==28756
    OUT.mkdir(parents=True,exist_ok=True);(ROOT/'build/water-results').mkdir(exist_ok=True)
    for name in names:
        try:dest=run_case(name)
        finally:archive_ledger()
        shutil.move(SITE,dest);print(dest.name,flush=True)

if __name__=='__main__':main()
