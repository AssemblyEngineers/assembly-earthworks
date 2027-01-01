"""Validate reviewed history against retained captures or the isolated hills sandbox."""
import argparse
import json
from pathlib import Path
import shutil
import time
from hills_capture import Capture
from berm_gate import archive_ledger, render
from fixture import physics_pack, sha
from hills_cases import Case
from hills_gate import SITE, ROOT, PROFILE, TARGET, SEED, ae, accept, carry_ledger, plans, solve, snap, writes
from landscape_gate import canopy_delta, selectors
from terrace_gate import HILL, hill_design, bounds
from fixture_world import assembly, create, full, state

OUT=ROOT/'build/history-records'
ARCHIVE=ROOT/'build/history-results'
CAPTURE=Case('history',HILL,halo=3)

def stations(x):return [[x,73,z] for z in range(-913,-908)]
def road(x):return 'fixture_road road { stations = '+json.dumps(stations(x))+' }\n'
def archived_state():
    """Where the retained road keeps its captures: the one first recorded is a site."""
    root=ARCHIVE/'original-road'
    return state(root) if state(root).is_dir() else root/'.ae'
def archived_capture(key):
    evidence=json.loads((ARCHIVE/'original-road/record.json').read_bytes())
    digest=evidence[key]; source=archived_state()/'snapshots'/(digest+'.json')
    target=state(SITE)/'snapshots'/source.name; target.parent.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(source,target);return Capture(target)

def prepare(case,offline):
    assert not SITE.exists(),'preserve unfinished evidence and its receipts'
    SITE.mkdir();(assembly(SITE)/'data').mkdir(parents=True)
    if not offline:carry_ledger()
    site_bounds = (HILL[0], HILL[1], HILL[2]+1, HILL[3]) if case=='combined' else HILL
    create(SITE,'hills',['earthworks','roadfixture'],bounds(site_bounds))
    ae('component','add','--file',str(physics_pack()),'--file',str(ROOT/'build/libs/earthworks.jar'),'--file',str(ROOT/'build/libs/roadfixture.jar'))
    if offline:
        source=archived_state()/'registry'
        shutil.copytree(source,state(SITE)/'registry',dirs_exist_ok=True)
        reg=next(source.glob('*.json')).stem;b=archived_capture('initial_snapshot')
    else:
        reg=Path(ae('fetch','registry',*TARGET)['path']).stem;b=snap(CAPTURE)
    sel=selectors(reg,b)
    if case=='move-road':
        grade='earthwork grade { areas = [{ box = '+bounds((-802,-919,-782,-900))+' }] fits = [road] cut_slope = 1 fill_slope = 1 replant = none }\n'
        forms='settings earthworks { shore_hold = 0 shore_blend = 0 }\n'
    else:
        # The peer owns the next column. Its donor, unlike its work box, lies inside grade.
        peer_box = bounds((HILL[2]+1,HILL[3],HILL[2]+1,HILL[3]),72,72)
        donor = bounds((HILL[2],HILL[3],HILL[2],HILL[3]),72,72)
        (assembly(SITE)/'peer.ae').write_text(f'earthwork peer {{ areas = [{{ box = {peer_box} }}] replant_from = {donor} }}\n')
        grade,forms=hill_design('terraced-hillside')
        grade=grade.replace('replant = none','fits = [road, berm, pond] replant = match replant_from = '+bounds((-802,-910,-801,-909),65,77)+
                            ' pads = [{ box = '+bounds((-788,-899,-786,-898))+' level = 70 }] smooth = [{ box = '+bounds((-785,-908,-785,-908))+' radius = 2 }]')
        forms+='landform berm { shape = ridge points = [[-797,0,-892],[-793,0,-892]] height = 1 width = 2 }\n'
        forms+='water_body pond { shape = lake points = [[-807,0,-920],[-805,0,-920],[-805,0,-918],[-807,0,-918]] level = 68 depth = 1 }\n'
    (assembly(SITE)/'grade.ae').write_text(grade);(assembly(SITE)/'forms.ae').write_text(forms)
    road_design=road(-788);(assembly(SITE)/'road.ae').write_text(road_design)
    peer={}
    if case=='combined':
        # Every plan of the site waits for an earthwork that was never solved, so the peer is solved first.
        peer={'peer_solution_sha256':accept(solve('peer','earthworks','earthwork',sel),'peer')}
    formation=accept(solve('road','roadfixture','stations',sel), 'road', 'formation', 'roadfixture')
    e={'case':case,'sandbox':'earthworks-hills','seed':SEED,'registry':reg,'initial_snapshot':b.path.stem,'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes()),'formation_sha256':formation,'initial_design':grade+forms+road_design,**peer}
    return e,b,reg

def refusal(sel,code):
    event=ae('plan',*sel,expect=1);findings=[f for f in event['findings'] if f['code']==code]
    assert event['event']=='refused' and event['reason']=='needs_solve' and findings,event
    assert all(f['cause']=='stale' for f in findings),findings
    # The peer can be stale too, which says nothing about the earthwork under test.
    grade,=[f for f in findings if f['name']==full('grade')]
    return {'code':code,'message':grade['message'],'written_cells':0}

def stale_inputs(sel):
    cases=[('pad','grade.ae','level = 70','level = 71'),('terrace','grade.ae','step = 2','step = 3'),
           ('smooth','grade.ae','radius = 2','radius = 1'),('replant','grade.ae','replant = match','replant = none'),
           ('landform','forms.ae','height = 1','height = 2'),('road member','road.ae','-788','-789'),
           ('pond','forms.ae','depth = 1','depth = 2'),
           ('settings','forms.ae','shore_hold = 0','shore_hold = 1'),('bounds','assembly.ae','-824','-825')]
    result={}
    for name,file,old,new in cases:
        doc=assembly(SITE)/file;text=doc.read_text();assert old in text;text2=text.replace(old,new);doc.write_text(text2)
        try:result[name]=refusal(sel,'AE3005')
        finally:doc.write_text(text)
    return result

def peer_exclusion(sel):
    doc=assembly(SITE)/'peer.ae'; original=doc.read_text()
    x,z=HILL[2],HILL[3]
    # The second box shares just its minimum corner with the solved earthwork.
    crossing=bounds((x,z,x+1,z),72,72)
    doc.write_text(original.replace('}] replant_from',f'}}, {{ box = {crossing} }}] replant_from'))
    try:
        stale=refusal(sel,'AE3005')
        result=solve('grade','earthworks','earthwork',sel,'Work area overlaps peer.areas[1].box')
        stop,=result['report']['stops']
        assert stop['box']=={'min':[x,72,z],'max':[x,72,z]},stop
        return {'stale':stale,'overlap':stop,'proposed_files':result['files'],'disjoint_peer':original}
    finally:
        doc.write_text(original)

def solve_twice(sel):
    first=solve('grade','earthworks','earthwork',sel);repeat=solve('grade','earthworks','earthwork',sel)
    def files(result):return {Path(f).name:sha((SITE/f).read_bytes()) for f in result['files'] if Path(f).name!='evidence.json'}
    def evidence(result):
        # The record of one job names that job, and its set digest covers the name.
        name,=[f for f in result['files'] if Path(f).name=='evidence.json']
        record=json.loads((SITE/name).read_bytes().replace(result['job'].encode(),b'job'));del record['set']
        return record
    assert first['report']==repeat['report'] and files(first)==files(repeat) and evidence(first)==evidence(repeat)
    return {'report':first['report'],'solution_sha256':accept(first),'proposals':files(first)}

def move(e,b,a,reg,offline):
    post=selectors(reg,a); store=assembly(SITE)/'data/stores/earthworks/grade/ground.aeground'; original=store.read_bytes()
    # A reviewed solution without accepted history must not silently adopt the applied ground.
    store.unlink()
    try:e['without_store']=solve('grade','earthworks','earthwork',post,'matching accepted intact-ground store unavailable')['report']
    finally:store.write_bytes(original)
    doc=assembly(SITE)/'road.ae';doc.write_text(doc.read_text().replace('-788','-796'))
    e['stale_after_move']=refusal(selectors(reg,b),'AE3005')
    e['moved_formation_sha256']=accept(solve('road','roadfixture','stations',post), 'road', 'formation', 'roadfixture')
    assert e['moved_formation_sha256']!=e['formation_sha256']
    e['moved_solution']=solve_twice(post)
    pid,path,hashes=plans(post);delta=writes(path)
    retired=b.diff(a)
    assert retired and all(delta.get(p)==(after,before) for p,(before,after) in retired.items())
    assert all((x,y,z) in delta for x,y,z in stations(-796))
    e.update(moved_plan=pid,moved_files_sha256=hashes,retired_cells=len(retired),moved_writes=len(delta))
    if offline:return
    e['moved_apply']=ae('apply',pid,*TARGET);rid=e['moved_apply']['receipt_id']
    try:
        moved=snap(CAPTURE);assert a.diff(moved)==delta
        assert all(moved.state(*p)==before for p,(before,_) in retired.items())
        assert all(moved.top(x,z)==y for x,y,z in stations(-796))
        e['moved_check']=ae('check',rid,'--snapshot',moved.path.stem)
        assert e['moved_check']['verdict']=='landed' and not e['moved_check']['not_checked']
    finally:
        e['moved_rollback']=ae('rollback',rid,*TARGET);assert not a.diff(snap(CAPTURE))

def gate(case,offline):
    start=time.monotonic();e,b,reg=prepare(case,offline);sel=selectors(reg,b)
    e.update(solve_twice(sel));pid,path,hashes=plans(sel);delta=writes(path);assert delta
    predicted=delta|canopy_delta(b,delta)
    assert all(HILL[0]<=x<=HILL[2] and HILL[1]<=z<=HILL[3] and 54<=y<=99 for x,y,z in predicted)
    e.update(plan=pid,plan_files_sha256=hashes,before_content_sha256=b.digest(),whole_area_cells=sum(map(len,b.chunks.values())))
    if case=='combined':
        assert any(new['block']=='minecraft:dead_bush' and old!=new for old,new in delta.values())
        wet={p for p,(_,new) in delta.items() if new['block']=='minecraft:water'}
        assert wet=={(x,68,z) for x in range(-807,-804) for z in range(-920,-917)}
        e['stale_probes']=stale_inputs(sel)
        e['peer_exclusion']=peer_exclusion(sel)
    if offline:
        if case=='move-road':
            a=archived_capture('after_apply');assert b.diff(a)==predicted;move(e,b,a,reg,True)
        e['seconds']=time.monotonic()-start
        return e
    e['apply']=ae('apply',pid,*TARGET)
    try:
        a=snap(CAPTURE);actual=b.diff(a);assert actual==predicted,(len(actual),len(predicted),[(k,v,predicted.get(k)) for k,v in actual.items() if v!=predicted.get(k)][:6]);post=selectors(reg,a)
        rid=e['apply']['receipt_id'];e['check']=ae('check',rid,'--snapshot',a.path.stem);assert e['check']['verdict']=='landed' and not e['check']['not_checked']
        assert all(a.top(x,z)==y>b.top(x,z) for x,y,z in stations(-788))
        e.update(after_apply=a.path.stem,after_content_sha256=a.digest(),changed_cells=len(actual))
        if case=='move-road':
            move(e,b,a,reg,False)
        else:
            assert all(a.top(x,z)==70 for x in range(-788,-785) for z in range(-899,-897))
            assert a.top(-785,-908)==70<b.top(-785,-908)
            assert all(a.top(x,-892)>b.top(x,-892) for x in range(-797,-792))
            replanted=[p for p,(old,new) in actual.items() if new['block']=='minecraft:dead_bush' and old['block']!=new['block']];assert replanted
            terrace_levels={a.top(x,z) for x in range(-818,-791) for z in range(-916,-894) if a.top(x,z)!=b.top(x,z)};assert {66,68,70}<=terrace_levels
            e.update(terrace_changed_levels=sorted(terrace_levels),new_dead_bushes=len(replanted),pond_sources=len(wet))
    finally:
        e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
        restored=snap(CAPTURE);assert not b.diff(restored);e.update(after_rollback=restored.path.stem,restored_content_sha256=restored.digest())
    e['seconds']=time.monotonic()-start
    return e

def main():
    cases=['move-road','combined'];p=argparse.ArgumentParser();p.add_argument('--offline',action='store_true');p.add_argument('cases',nargs='*');args=p.parse_args();names=args.cases or cases;assert set(names)<=set(cases)
    profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['port']==28756
    OUT.mkdir(parents=True,exist_ok=True);ARCHIVE.mkdir(exist_ok=True)
    for case in names:
        label=case+('-offline' if args.offline else '-live')
        assert not (ARCHIVE/label).exists()
        try:e=gate(case,args.offline)
        finally:
            if not args.offline:archive_ledger()
        (OUT/(label+'.json')).write_text(json.dumps(e,indent=2,sort_keys=True)+'\n')
        shutil.move(SITE,ARCHIVE/label);print(label,'recorded',flush=True)

if __name__=='__main__':main()
