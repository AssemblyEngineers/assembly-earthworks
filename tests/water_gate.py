"""Positive basins apply and roll back on hills; refusal cases must write nothing.

Water stays where it was put in a chunk that does not tick, so the hills sandbox has to keep the
chunks of the pond, canal, quay, lock and weir cases ticking. Run
`/forceload add 4010 1528 4024 1543` on it once. Each of those cases first puts water into closed
troughs at its place, and fails if the water does not flow.
"""
import argparse
import json
from pathlib import Path
import shutil
import time
from berm_gate import archive_ledger, render
from fixture import physics_pack, sha
from hills_gate import ROOT, SITE, PROFILE, TARGET, SEED, ae, accept, plans, solve, snap, waits, writes
from hills_cases import Case, box
from landscape_gate import selectors

OUT = ROOT/'build/water-records'
REGION = (92,80,106,95)
CAPTURE = Case('water', REGION, halo=12)
# Integer outline, checked independently by the known row spans below.
POND = [(96,85),(99,85),(101,87),(101,89),(99,91),(96,91),(94,89),(94,87)]
LEVEL, DEPTH = 64, 2
SOURCE = {'block':'minecraft:water','properties':{'level':'0'}}

# The quay case is the pond with part of its eastern bank dug away, which a stand-in quay closes.
# The lock and weir cases are two channels in line with one column between them, which is dug away
# and closed by a stand-in structure. The lower water is STEP below the upper.
BETWEEN = ('lock','weir')
WALL_X, STEP = 98, 2
CHANNELS = {'upper':(95,97,0),'lower':(99,101,STEP)}
ON_HILLS = ('pond','canal','quay',*BETWEEN)

def location(case):
    return (3918,1448,83) if case in ON_HILLS else (0,0,65 if case=='bank-gap' else 64)

def grade_design(case, region):
    x1,z1,x2,z2=region
    floor=76 if case in ON_HILLS else 50
    work=f'{{ min = [{x1},{floor},{z1}] max = [{x2},99,{z2}] }}'
    fits=', '.join(['wall',*CHANNELS]) if case in BETWEEN else ('wall, ' if case=='quay' else '')+case.replace('-','_')
    return 'earthwork grade { areas = [{ box = '+work+' }] cut_slope = 12 fill_slope = 12 replant = none fits = ['+fits+'] }\n'

def design(case):
    dx,dz,level=location(case)
    if case in BETWEEN:
        return ''.join(f'water_body {name} {{ shape = channel points = '+json.dumps([(x1+dx,0,88+dz),(x2+dx,0,88+dz)])
            +f' width = 3 level = {level-drop} depth = {DEPTH} shore = "minecraft:sand" }}\n' for name,(x1,x2,drop) in CHANNELS.items())
    if case=='canal':
        shape,points,width='channel',[(96,84),(96,91),(101,91)],'width = 3'
    else:
        shape,points,width='lake',POND if case!='bank-gap' else [(101,85),(104,85),(104,89),(101,89)],''
    return (f'water_body {case.replace("-","_")} {{ shape = {shape} points = '+json.dumps([(x+dx,0,z+dz) for x,z in points])+f' {width} level = {level} depth = {DEPTH} shore = "minecraft:sand" }}\n')

def footprint(case):
    dx,dz,_=location(case)
    if case in BETWEEN:
        base={(x,z) for lo,hi,_ in CHANNELS.values() for x in range(lo,hi+1) for z in range(87,90)}
    elif case=='canal':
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

def trough_site(capture,cx,cz):
    """A place in the work box's part of a chunk for a trough on a pillar, clear down to ground."""
    x1,z1,x2,z2=REGION
    for x in range(max(x1,cx*16)+1,min(x2,cx*16+15)-1):
        for z in range(max(z1,cz*16)+1,min(z2,cz*16+15)):
            ground=capture.top(x,z)
            open_cells=[(x,y,z) for y in range(ground+1,97)]
            open_cells+=[(x+i,y,z+j) for i in (-1,0,1,2) for y in (97,98) for j in (-1,0,1)]
            if all(capture.block(*at)=='minecraft:air' for at in open_cells):return x,ground,z
    raise RuntimeError(f'no clear column for a water trough in chunk {cx},{cz}')

def require_fluid_ticks(reg,case):
    """Fail unless water moves at the case's place, and leave the world as it was.

    The game time that settled_capture waits on goes on whether or not a chunk ticks, so a case
    could otherwise find no spread of water that never ticked. Over each chunk of the work box, a
    plan builds a closed stone trough with a source beside one empty cell, which only a fluid tick
    fills. Each trough stands on a pillar, so that the plan leaves nothing in the air.
    """
    x1,z1,x2,z2=REGION
    before=snap(CAPTURE)
    troughs=[trough_site(before,cx,cz) for cx in range(x1//16,x2//16+1) for cz in range(z1//16,z2//16+1)]
    cells=[]
    for x,ground,z in troughs:
        # The pillar, the floor, the four sides at the water, and the source.
        cells+=[((x,ground+1,z),(x,96,z),'stone'),((x-1,97,z-1),(x+2,97,z+1),'stone'),
                ((x-1,98,z-1),(x+2,98,z-1),'stone'),((x-1,98,z+1),(x+2,98,z+1),'stone'),
                ((x-1,98,z),(x-1,98,z),'stone'),((x+2,98,z),(x+2,98,z),'stone'),((x,98,z),(x,98,z),'water')]
    control=SITE/'control.ae'
    control.write_text(''.join(f'cells control_{n} {{ box = {{ min = {list(low)} max = {list(high)} }} block = "minecraft:{block}" }}\n'
        for n,(low,high,block) in enumerate(cells)))
    pid,path,_=plans(selectors(reg,before));receipt=ae('apply',pid,*TARGET)['receipt_id']
    try:
        later,ticks=settled_capture(snap(CAPTURE))
        still=[(x+1,98,z) for x,_,z in troughs if later.block(x+1,98,z)!='minecraft:water']
        if still:
            raise RuntimeError(f'Water did not flow in {ticks} ticks into {still}, so fluids at the site do not tick '
                f'and the gate cannot tell a leak from still water. Run "/forceload add {x1} {z1} {x2} {z2}" on the sandbox.')
    finally:
        ae('rollback',receipt,*TARGET)
        restored,_=settled_capture(snap(CAPTURE));assert not before.diff(restored)
        control.rename(SITE/'control.input')
    return {'troughs':troughs,'ticks':ticks}

def verify_water(case,before,after,planned):
    changes=before.diff(after);assert changes==planned,(len(changes),len(planned))
    wet={p for p,(old,new) in changes.items() if contains_water(old) or contains_water(new)}
    expected={(x,y,z) for x,z in footprint(case) for y in range(LEVEL-DEPTH+1,LEVEL+1)}
    assert wet==expected,(wet-expected,expected-wet)
    assert all(not contains_water(changes[p][0]) and changes[p][1]==SOURCE for p in wet)
    assert all(after.block(x,LEVEL-DEPTH,z)=='minecraft:sand' for x,z in footprint(case))
    return {'whole_area_differences':len(changes),'new_source_cells':len(wet),'outside_basin_water_differences':0}

def open_site(case, components):
    """A new gate site at the case's place, carrying the ledger of earlier transactions."""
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
    floor=76 if case in ON_HILLS else 50
    work=f'{{ min = [{x1},{floor},{z1}] max = [{x2},99,{z2}] }}'
    uses=json.dumps(['earthworks',*components])
    (SITE/'site.ae').write_text('site hills { language = 1 uses = '+uses+' dimension = "minecraft:overworld" bounds = '+work+' }\n')
    jars=[physics_pack(),*(ROOT/f'build/libs/{name}.jar' for name in ('earthworks',*components))]
    ae('component','add',*(part for jar in jars for part in ('--file',str(jar))))
    return dest

def run_case(case):
    dest=open_site(case,[])
    expected_stop={'bank-gap':'gap in bank','falling-bank':'temporarily leave falling blocks unsupported'}.get(case,'')
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem
    control=None if expected_stop else require_fluid_ticks(reg,case)
    b=snap(CAPTURE);sel=selectors(reg,b)
    (SITE/'grade.ae').write_text(grade_design(case, REGION))
    (SITE/'forms.ae').write_text('settings earthworks { shore_hold = 0 shore_blend = 0 }\n'+design(case))
    e={'fluid_control':control,'case':case,'seed':SEED,'registry':reg,'initial_snapshot':b.path.stem,'mode':'gate',
       'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes()),'work_box':REGION,
       'whole_area_cells':sum(map(len,b.chunks.values())),'before_content_sha256':b.digest()}
    if not expected_stop:e['observed_biomes_at_water_level']=observed_biomes(b,case)
    first=solve('grade','earthworks','earthwork',sel,expected_stop);second=solve('grade','earthworks','earthwork',sel,expected_stop)
    assert first['report']==second['report'];e.update(report=first['report'],outcome=first['outcome'])
    if not expected_stop:
        assert (SITE/first['files'][0]).read_bytes()==(SITE/second['files'][0]).read_bytes();e['solution_sha256']=accept(first)
    if expected_stop:
        waits(sel);untouched=snap(CAPTURE);assert not b.diff(untouched)
        e.update(writes=0,applied=False,untouched_snapshot=untouched.path.stem,untouched_content_sha256=untouched.digest())
        if case=='bank-gap':assert 'bank_gap' in first['report']['stops'][0]['reason']
    else:
        pid,path,files=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=files,writes=len(delta))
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

def publish_quay(sel, cells, seals, spills=()):
    """Accept the quay's blocks and then its formation, which seals and spills the cells given."""
    marks=f'seals = {json.dumps(seals)}'+(f' spills = {json.dumps(spills)}' if spills else '')
    (SITE/'wall.ae').write_text(f'fixture_abutment wall {{ cells = {json.dumps(cells)} stations = [] {marks} }}\n')
    for solver,member in (('abutment','solved'),('abutment_formation','formation')):
        accept(solve('wall','roadfixture',solver,sel),'wall',member,'roadfixture')

def run_quay():
    dest=open_site('quay',['roadfixture'])
    dx,dz,_=location('quay');bed=LEVEL-DEPTH
    cells=[[102+dx,y,z+dz] for z in range(87,90) for y in range(bed+1,LEVEL+1)]
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem
    control=require_fluid_ticks(reg,'quay');initial=snap(CAPTURE)
    e={'fluid_control':control,'case':'quay','seed':SEED,'registry':reg,'initial_snapshot':initial.path.stem,'mode':'gate',
       'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes()),'work_box':REGION,'sealing_cells':cells}
    # Dig the eastern bank away from the water's lowest block up, and a column behind it, so that
    # water has somewhere to go if the quay does not hold it.
    trench=SITE/'trench.ae'
    trench.write_text(f'cells trench {{ box = {{ min = [{102+dx},{bed+1},{87+dz}] max = [{103+dx},99,{89+dz}] }} block = "minecraft:air" }}\n')
    pid,path,_=plans(selectors(reg,initial));dug=writes(path)
    assert dug and all(102+dx<=x<=103+dx and bed<y<=99 and 87+dz<=z<=89+dz for x,y,z in dug)
    e['setup']=ae('apply',pid,*TARGET)
    try:
        b=snap(CAPTURE);assert initial.diff(b)==dug;trench.rename(SITE/'trench.input');sel=selectors(reg,b)
        e.update(dug_cells=len(dug),dug_snapshot=b.path.stem,observed_biomes_at_water_level=observed_biomes(b,'quay'))
        (SITE/'grade.ae').write_text(grade_design('quay',REGION))
        (SITE/'forms.ae').write_text('settings earthworks { shore_hold = 0 shore_blend = 0 }\n'+design('quay'))
        publish_quay(sel,cells,[])
        e['unsealed_stop']=solve('grade','earthworks','earthwork',sel,'gap in bank')['report']['stops'][0]['reason']
        publish_quay(sel,cells,cells)
        first=solve('grade','earthworks','earthwork',sel);second=solve('grade','earthworks','earthwork',sel)
        assert first['report']==second['report'] and (SITE/first['files'][0]).read_bytes()==(SITE/second['files'][0]).read_bytes()
        e.update(report=first['report'],outcome=first['outcome'],solution_sha256=accept(first))
        # A formation accepted again without its seals leaves the earthwork to be solved again.
        publish_quay(sel,cells,[])
        refused=ae('plan',*sel,expect=1)['findings']
        assert ('AE3005','grade') in [(f['code'],f['name']) for f in refused],refused
        publish_quay(sel,cells,cells)
        pid,path,files=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=files,writes=len(delta))
        quay={tuple(at) for at in cells}
        assert all(delta[at][1]['block']=='minecraft:stone_bricks' for at in quay)
        wet={p for p,(old,new) in delta.items() if contains_water(old) or contains_water(new)}
        expected={(x,y,z) for x,z in footprint('quay') for y in range(bed+1,LEVEL+1)}
        assert wet==expected and all(delta[p][1]==SOURCE and not contains_water(delta[p][0]) for p in wet)
        e['apply']=ae('apply',pid,*TARGET)
        try:
            a,ticks=settled_capture(snap(CAPTURE));e.update(after_apply=a.path.stem,ticks_after_apply=ticks,after_content_sha256=a.digest())
            e.update(verify_water('quay',b,a,delta));e['check']=ae('check',e['apply']['receipt_id'],'--snapshot',a.path.stem)
            assert e['check']['verdict']=='landed' and not e['check']['not_checked'];render(e,OUT)
            built=selectors(reg,a);publish_quay(built,cells,cells);accept(solve('grade','earthworks','earthwork',built))
            _,again,_=plans(built);assert not writes(again),writes(again);e['writes_after_solving_over_the_built_quay']=0
        finally:
            e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
            restored,ticks=settled_capture(snap(CAPTURE));assert not b.diff(restored)
            e.update(after_rollback=restored.path.stem,restored_content_sha256=restored.digest(),ticks_after_rollback=ticks)
    finally:
        e['setup_rollback']=ae('rollback',e['setup']['receipt_id'],*TARGET)
        pristine=snap(CAPTURE);assert not initial.diff(pristine);e['pristine_after_setup_rollback']=pristine.path.stem
    (OUT/'quay.json').write_text(json.dumps(e,sort_keys=True,indent=2)+'\n');return dest

def run_between(case):
    """Two channels at two levels with a stand-in lock or weir on the one column between them.

    The weir's crest stops one block short of the upper water, so that block leaves over it and
    falls onto the lower water. The structure claims the cells that the water reaches, which the
    setup digs, so that the earthwork can be solved again over them.
    """
    dest=open_site(case,['roadfixture'])
    dx,dz,_=location(case);g=WALL_X+dx;rows=range(87+dz,90+dz);low=LEVEL-STEP-DEPTH
    weir=case=='weir';crest=LEVEL-1 if weir else LEVEL
    wall=[[g,y,z] for z in rows for y in range(low+1,LEVEL+1)]
    cells=[at for at in wall if at[1]<=crest]
    over=[at for at in wall if at[1]>crest]
    fall=[[g+1,y,z] for z in rows for y in range(LEVEL-STEP+1,LEVEL+1)] if weir else []
    spills=over+fall;flowing={tuple(at) for at in spills}
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem
    control=require_fluid_ticks(reg,case);initial=snap(CAPTURE)
    e={'fluid_control':control,'case':case,'seed':SEED,'registry':reg,'initial_snapshot':initial.path.stem,'mode':'gate',
       'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes()),'work_box':REGION,
       'sealing_cells':cells,'spill_cells':spills}
    boxes=[(g,low+1)]+([(g+1,LEVEL-STEP+1)] if weir else [])
    trench=SITE/'trench.ae'
    trench.write_text(''.join(f'cells trench_{x} {{ box = {{ min = [{x},{y},{rows[0]}] max = [{x},99,{rows[-1]}] }} block = "minecraft:air" }}\n'
        for x,y in boxes))
    pid,path,_=plans(selectors(reg,initial));dug=writes(path)
    assert dug and all(at[2] in rows and any(at[0]==x and y<=at[1]<=99 for x,y in boxes) for at in dug)
    e['setup']=ae('apply',pid,*TARGET)
    try:
        b=snap(CAPTURE);assert initial.diff(b)==dug;trench.rename(SITE/'trench.input');sel=selectors(reg,b)
        e.update(dug_cells=len(dug),dug_snapshot=b.path.stem,observed_biomes_at_water_level=observed_biomes(b,case))
        (SITE/'grade.ae').write_text(grade_design(case,REGION))
        (SITE/'forms.ae').write_text('settings earthworks { shore_hold = 0 shore_blend = 0 }\n'+design(case))
        # Open air between the two bodies stops while no structure marks it.
        publish_quay(sel,cells,[],fall)
        e['unmarked_stop']=solve('grade','earthworks','earthwork',sel,'overlaps or shares a bank with')['report']['stops'][0]['reason']
        if not weir:
            # Gates that are bound to nothing leave every gate cell a spill.
            publish_quay(sel,[],[],wall)
            opened=solve('grade','earthworks','earthwork',sel)
            told=json.dumps(opened['report'])
            assert all(f'Water leaves {name} at a spill of wall' in told for name in CHANNELS),told
            e['open_gate_report']=opened['report']
        publish_quay(sel,cells,cells,spills)
        first=solve('grade','earthworks','earthwork',sel);second=solve('grade','earthworks','earthwork',sel)
        assert first['report']==second['report'] and (SITE/first['files'][0]).read_bytes()==(SITE/second['files'][0]).read_bytes()
        told=json.dumps(first['report'])
        assert ('Water leaves upper at a spill of wall' in told)==weir and 'Water leaves lower' not in told,told
        e.update(report=first['report'],outcome=first['outcome'],solution_sha256=accept(first))
        pid,path,files=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=files,writes=len(delta))
        assert all(delta[tuple(at)][1]['block']=='minecraft:stone_bricks' for at in cells)
        assert not flowing&set(delta)
        sources={(x+dx,y,z) for lo,hi,drop in CHANNELS.values() for x in range(lo,hi+1) for z in rows
            for y in range(LEVEL-drop-DEPTH+1,LEVEL-drop+1)}
        wet={p for p,(old,new) in delta.items() if contains_water(old) or contains_water(new)}
        assert wet==sources and all(delta[p][1]==SOURCE and not contains_water(delta[p][0]) for p in wet)
        e['apply']=ae('apply',pid,*TARGET)
        try:
            a,ticks=settled_capture(snap(CAPTURE));e.update(after_apply=a.path.stem,ticks_after_apply=ticks,after_content_sha256=a.digest())
            changes=b.diff(a);assert {p:change for p,change in changes.items() if p not in flowing}==delta
            ran={p:changes[p][1] for p in changes if p in flowing}
            # Water runs over a weir's crest and down, and nowhere else.
            assert set(ran)==flowing and all(new['block']=='minecraft:water' and new!=SOURCE for new in ran.values()),ran
            assert all(a.block(x+dx,LEVEL-drop-DEPTH,z)=='minecraft:sand'
                for lo,hi,drop in CHANNELS.values() for x in range(lo,hi+1) for z in rows)
            e.update(new_source_cells=len(sources),flowing_cells=len(ran))
            e['check']=ae('check',e['apply']['receipt_id'],'--snapshot',a.path.stem)
            assert e['check']['verdict']=='landed' and not e['check']['not_checked'];render(e,OUT)
            built=selectors(reg,a);publish_quay(built,cells,cells,spills);accept(solve('grade','earthworks','earthwork',built))
            _,again,_=plans(built);assert not writes(again),writes(again);e['writes_after_solving_over_the_built_wall']=0
        finally:
            e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
            restored,ticks=settled_capture(snap(CAPTURE));assert not b.diff(restored),b.diff(restored)
            e.update(after_rollback=restored.path.stem,restored_content_sha256=restored.digest(),ticks_after_rollback=ticks)
    finally:
        e['setup_rollback']=ae('rollback',e['setup']['receipt_id'],*TARGET)
        pristine=snap(CAPTURE);assert not initial.diff(pristine);e['pristine_after_setup_rollback']=pristine.path.stem
    (OUT/(case+'.json')).write_text(json.dumps(e,sort_keys=True,indent=2)+'\n');return dest

def main():
    parser=argparse.ArgumentParser();parser.add_argument('cases',nargs='*');args=parser.parse_args()
    cases=['pond','canal','bank-gap','falling-bank','quay',*BETWEEN];names=args.cases or cases;assert set(names)<=set(cases)
    profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['port']==28756
    OUT.mkdir(parents=True,exist_ok=True);(ROOT/'build/water-results').mkdir(exist_ok=True)
    for name in names:
        try:dest=run_between(name) if name in BETWEEN else run_quay() if name=='quay' else run_case(name)
        finally:archive_ledger()
        shutil.move(SITE,dest);print(dest.name,flush=True)

if __name__=='__main__':main()
