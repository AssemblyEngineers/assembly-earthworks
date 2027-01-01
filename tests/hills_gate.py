"""Only the isolated hills sandbox is writable. Every successful apply is rolled back."""
import argparse
import json
import os
from pathlib import Path
import shutil
from fixture import ROOT, accept_fixture, hashes, run, physics_pack, waits_for
from fixture_runtime import DEFAULT_RUNTIME
from hills_capture import Capture
from hills_cases import CASES, earth
from start_hills import HILLS, SITE, SEED
from fixture_world import assembly, create, records, solved_file

AE=Path(os.environ.get('AE_RUNTIME', DEFAULT_RUNTIME))/'ae'; PROFILE=HILLS/'servers.json'; TARGET=('--servers',str(PROFILE),'--server','earthworks-hills')

LEDGER=ROOT/'build/hills-ledger'

def carry_ledger(required=False):
    """Continue the receipt numbers of earlier gate worlds, which the server has already seen."""
    assert not (LEDGER/'index').exists(),f'{LEDGER} is the ledger of a site; use the converted one of that site'
    for name,path in records(SITE).items():
        if required or (LEDGER/name).exists(): shutil.copytree(LEDGER/name,path)

def archive_ledger():
    # `ae` writes the manifest with the first receipt.
    if not (records(SITE)['ownership']/'manifest.json').exists(): return
    LEDGER.mkdir(exist_ok=True)
    for name,path in records(SITE).items():
        if (LEDGER/name).exists(): shutil.rmtree(LEDGER/name)
        shutil.copytree(path,LEDGER/name)

def ae(*args,expect=0): return run(AE,SITE,*args,expect=expect)[-1]

def accept(result, element='grade', member='solved', component='earthworks'):
    return accept_fixture(SITE, result, element, member, component)

def solve(name,component,solver,selectors,stop=''):
    result=ae('solve',name,'--component',component,'--solver',solver,*selectors,expect=1 if stop else 0)['result']
    if stop:
        assert result['outcome']=='stopped' and result['edit'] is None and not result['files'] and result['report']['stops'],result
        assert stop in result['report']['stops'][0]['reason'],result
    return result

def plans(selectors):
    def plan():
        event=ae('plan',*selectors);path=SITE/event['path'];manifest=json.loads((path/'manifest.json').read_bytes());assert not manifest['blocking'],event
        return event['plan_id'],path
    first,path=plan(); original=hashes(path);archive=SITE/('first-'+first);shutil.move(path,archive)
    repeat,path=plan();assert first==repeat and original==hashes(path)
    return first,path,original

def waits(selectors):
    """A stopped earthwork stays unsolved, so planning waits for its solve and writes nothing."""
    event=ae('plan',*selectors,expect=1)
    # A fixture road writes nothing, which the plan notes beside the wait.
    event['findings']=[f for f in event['findings'] if f['code']!='AE5007']
    assert waits_for(event,'grade'),event

def snap(case):
    x1,z1,x2,z2=case.box;halo=getattr(case,'halo',0);cx=(x1-halo)//16;cz=(z1-halo)//16;x2+=halo;z2+=halo
    event=ae('fetch','snapshot',*TARGET,'--dimension','minecraft:overworld','--cx',str(cx),'--cz',str(cz),'--count-x',str(x2//16-cx+1),'--count-z',str(z2//16-cz+1));return Capture(SITE/event['path'])

def writes(path):
    result={}
    for file in sorted((path/'cells').glob('*.json')):
        for cell in json.loads(file.read_bytes()):
            key=tuple(cell['at']);assert key not in result
            result[key]=(cell['from'],cell['to'] if cell['kind']=='write' else {'block':'minecraft:air','properties':{}})
    return result

def case_assert(case,survey,before,after):
    if case.name=='bad-cut':
        for x,lo,z,_,hi,_ in case.setup: assert before.top(x,z)==hi and after.top(x,z)==survey.top(x,z)==65
        assert all(after.top(x,z)==y for x,y,z in case.road)
    elif case.name=='stepped-road': assert all(after.top(x,z)==y for x,y,z in case.road) and len({after.top(x,z) for x,_,z in case.road})==2
    elif case.name=='berm-and-bowl':
        for x,z,d in [(98,84,1),(102,85,-1)]: assert after.top(x,z)==before.top(x,z)+d
        x1,z1,x2,z2=case.box
        assert all(after.top(x,z)==before.top(x,z) for x in range(x1,x2+1) for z in range(z1,z2+1) if x in (x1,x2) or z in (z1,z2))
    elif case.name=='rough-hillside':
        assert before.top(3927,1559)==66 and after.top(3927,1559)==survey.top(3927,1559)==62
        for z in (1560,1561):
            assert survey.block(3926,68,z)=='minecraft:grass_block' and survey.block(3926,67,z)=='minecraft:air'
            assert after.block(3926,68,z)=='minecraft:air' and after.top(3926,z)==62
        assert survey.top(3924,1560)==after.top(3924,1560)==69 and after.top(3924,1560)-after.top(3926,1560)==7

def execute(case):
    assert not SITE.exists(),'preserve the previous gate directory first';SITE.mkdir();(assembly(SITE)/'data').mkdir(parents=True)
    carry_ledger()
    x1,z1,x2,z2=case.box
    create(SITE,'hills',['earthworks','roadfixture'],f'{{ min = [{x1}, 50, {z1}] max = [{x2}, 99, {z2}] }}')
    ae('component','add','--file',str(physics_pack()))
    for jar in ['earthworks','roadfixture']: ae('component','add','--file',str(ROOT/f'build/libs/{jar}.jar'))
    registry=Path(ae('fetch','registry',*TARGET)['path']).stem; initial=snap(case);before=initial
    result={'case':case.name,'registry':registry,'initial_snapshot':initial.path.stem,'seed':SEED,'setup':case.setup}
    setupReceipt=None
    try:
        if case.setup:
            prep=assembly(SITE)/'defects.ae';prep.write_text(''.join(f'cells defect_{n} {{ box = {{ min = [{x},{y},{z}] max = [{xx},{yy},{zz}] }} block = "minecraft:stone" }}\n' for n,(x,y,z,xx,yy,zz) in enumerate(case.setup)))
            pid,path,_=plans(('--registry',registry,'--snapshot',initial.path.stem));desired=writes(path)
            permitted={(x,y,z) for x1,y1,z1,x2,y2,z2 in case.setup for x in range(x1,x2+1) for y in range(y1,y2+1) for z in range(z1,z2+1)}
            assert desired and desired.keys()<=permitted
            setupReceipt=ae('apply',pid,*TARGET)['receipt_id'];before=snap(case);assert initial.diff(before)==desired
            prep.rename(SITE/'defects.input');result['setup_receipt']=setupReceipt
        selectors=('--registry',registry,'--snapshot',before.path.stem);result['solve_snapshot']=before.path.stem
        (assembly(SITE)/'grade.ae').write_text(earth(case));
        if case.fits: (assembly(SITE)/'forms.ae').write_text(case.fits+'\n')
        if case.road:
            (assembly(SITE)/'road.ae').write_text('fixture_road road { stations = '+json.dumps(case.road)+' }\n')
            result['formation_sha256']=accept(solve('road','roadfixture','stations',selectors), 'road', 'formation', 'roadfixture')
        first=solve('grade','earthworks','earthwork',selectors,case.stop);second=solve('grade','earthworks','earthwork',selectors,case.stop)
        assert first['report']==second['report'];result['report']=first['report'];result['outcome']=first['outcome']
        if not case.stop:
            assert 'Independent terrain checks passed' in first['report']['summary']
            f=(SITE/solved_file(first)).read_bytes();s=(SITE/solved_file(second)).read_bytes();assert f==s
            result['solution_sha256']=accept(first)
        if case.stop:
            waits(selectors);return result
        pid,path,digests=plans(selectors);expected=writes(path);result.update(plan=pid,plan_files_sha256=digests)
        assert expected and all(case.box[0]<=x<=case.box[2] and case.box[1]<=z<=case.box[3] and 50<=y<=99 for x,y,z in expected)
        result['apply']=ae('apply',pid,*TARGET)
        try:
            after=snap(case);diff=before.diff(after);assert diff==expected,(len(diff),len(expected),[(k,v,expected.get(k)) for k,v in diff.items() if expected.get(k)!=v][:5]);case_assert(case,initial,before,after)
            result['check']=ae('check',result['apply']['receipt_id'],'--snapshot',after.path.stem);assert result['check']['verdict']=='landed' and not result['check']['not_checked'],result['check']
            result.update(after_apply=after.path.stem,changed_cells=len(diff),whole_area_cells=sum(map(len,before.chunks.values())),before_content_sha256=before.digest(),after_content_sha256=after.digest())
        finally: result['rollback']=ae('rollback',result['apply']['receipt_id'],*TARGET)
        restored=snap(case);assert not before.diff(restored);result.update(after_rollback=restored.path.stem,restored_content_sha256=restored.digest())
        return result
    finally:
        if setupReceipt:
            result['setup_rollback']=ae('rollback',setupReceipt,*TARGET);restored=snap(case);assert not initial.diff(restored);result['pristine_after_setup_rollback']=restored.path.stem

def main():
    parser=argparse.ArgumentParser();parser.add_argument('cases',nargs='*');opts=parser.parse_args(); selected=opts.cases or [case.name for case in CASES];assert set(selected)<={case.name for case in CASES}
    profile=json.loads(PROFILE.read_text());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['port']==28756
    for case in CASES:
        if case.name not in selected: continue
        dest=ROOT/'build/hills-results'/case.name;assert not dest.exists(),dest
        assert not SITE.exists(),'preserve the previous gate directory first'
        try: evidence=execute(case)
        finally:
            # Transaction keys include the receipt number. Keep actual receipt history
            # across worlds and reruns rather than attempting to reuse an accepted key.
            archive_ledger()
        (SITE/'evidence.json').write_text(json.dumps(evidence,indent=2,sort_keys=True)+'\n');dest.parent.mkdir(exist_ok=True);shutil.move(SITE,dest);print(case.name,evidence['report'],flush=True)

if __name__=='__main__': main()
