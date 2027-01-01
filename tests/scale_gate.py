"""Apply one reviewed, staged vegetation survey to the dedicated hills sandbox and roll it back."""
import argparse
import json
from pathlib import Path
import subprocess
from time import monotonic
from berm_gate import archive_ledger
from fixture import sha
from hills_gate import AE,ROOT,SITE,PROFILE,TARGET,ae,writes
from scale_plots import plot
from fixture_world import command, state

RESULTS=ROOT/'build/scale-results'
AIR={'block':'minecraft:air','properties':{}}


def tiles(manifest):
    obj=json.loads((state(SITE)/'manifests'/(manifest+'.json')).read_bytes())
    for t in obj['tiles']:
        data=(state(SITE)/'snapshots'/(t['digest']+'.json')).read_bytes()
        assert sha(data)==t['digest']
        yield json.loads(data)


def snapshot():
    return Path(ae('fetch','snapshot',*TARGET,'--dimension','minecraft:overworld',
                   '--region','128,128,100,100')['path']).stem


def spans(chunk):
    runs=iter(chunk['runs']); end=0
    for i,n in zip(runs,runs,strict=True):
        end+=n;yield end,chunk['palette'][i]


def compare(before,after,expected):
    """Walk run boundaries instead of expanding almost one billion block states."""
    changes=0; chunks=0
    for left,right in zip(tiles(before),tiles(after),strict=True):
        assert left['box']==right['box'] and left['min_y']==right['min_y'] and left['height']==right['height']
        for a,b in zip(left['chunks'],right['chunks'],strict=True):
            assert a['status']==b['status']=='ok' and a['chunk']==b['chunk'] and a['biomes']==b['biomes']
            chunks+=1
            if a==b:continue
            cx,cz=a['chunk'];ls=spans(a);rs=spans(b);lend,old=next(ls);rend,new=next(rs);offset=0
            while offset<256*left['height']:
                end=min(lend,rend)
                if old!=new:
                    for i in range(offset,end):
                        pos=(cx*16+i%16,left['min_y']+i//256,cz*16+i//16%16)
                        assert expected.get(pos)==(old,new),(pos,old,new,expected.get(pos));changes+=1
                offset=end
                if offset==256*left['height']:break
                if lend==end:lend,old=next(ls)
                if rend==end:rend,new=next(rs)
    assert chunks==10000 and changes==len(expected),(chunks,changes,len(expected))
    return changes


def events(label,*args):
    t=monotonic();r=subprocess.run([str(AE),'--json',*command(args)],cwd=SITE,capture_output=True,text=True)
    (RESULTS/(label+'.ndjson')).write_text(r.stdout);(RESULTS/(label+'.stderr')).write_text(r.stderr)
    return dict(exit=r.returncode,seconds=monotonic()-t,events=[json.loads(l) for l in r.stdout.splitlines()])


def exercise(manifest,plan):
    profile=json.loads(PROFILE.read_bytes());settings=profile['earthworks-hills']
    assert list(profile)==['earthworks-hills'] and settings['sandbox'] is True and settings['sites']==[str(SITE)] and settings['port']==28756
    path=state(SITE)/'plans'/plan; m=json.loads((path/'manifest.json').read_bytes());assert not m['blocking']
    stages=json.loads((path/'stages.json').read_bytes());assert len(stages['stages'])>1
    delta=writes(path);expected={};surveyed=set()
    for t in tiles(manifest):
        for c in t['chunks']:
            assert c['status']=='ok';key=tuple(c['chunk']);assert key not in surveyed;surveyed.add(key)
            x,z,y,_,kind=plot(c,t['min_y'])
            if kind!='no selected plant':expected[(x,y,z)]=({'block':kind,'properties':{}},AIR)
    assert len(surveyed)==10000 and delta and expected==delta
    e=dict(plan=plan,plan_manifest_sha256=sha((path/'manifest.json').read_bytes()),snapshot=manifest,
           stages=stages,chunks_surveyed=len(surveyed),chunks_changed=len({(x//16,z//16) for x,_,z in delta}),planned_cells=len(delta))
    def save():(RESULTS/'transaction.json').write_text(json.dumps(e,indent=2,sort_keys=True)+'\n')
    def receipts():return {f.parent.name:json.loads(f.read_bytes()) for f in (state(SITE)/'history/entries').glob('*/receipt.json')}
    previous=set(receipts());save()
    try:
        e['apply']=events('apply','apply',plan,*TARGET);save()
        assert not e['apply']['exit'],e['apply']['events'][-1]
        after=snapshot();e['after_apply']=after;e['observed_changes']=compare(manifest,after,delta);save()
    finally:
        current=receipts(); new=[r for n,r in sorted(current.items()) if n not in previous and r['kind']=='apply' and r['plan_id']==plan]
        e['apply_receipts']=[{'receipt':r['receipt_id'],'state':r['state'],'stage':r.get('stage')} for r in new]
        try:
            for r in new:
                if r['state']!='done':
                    e.setdefault('incomplete_recovery',[]).append(events('rollback-'+r['receipt_id'],'rollback',r['receipt_id'],*TARGET))
            done=[r for r in new if r['state']=='done']
            if done:
                e['rollback']=events('rollback','rollback','--stage',done[-1]['receipt_id'],*TARGET);save()
                assert not e['rollback']['exit'],e['rollback']['events'][-1]
            restored=snapshot();e['after_rollback']=restored;e['remaining_differences']=compare(manifest,restored,{})
        finally:
            save();archive_ledger()
    return e


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('snapshot');p.add_argument('plan');args=p.parse_args()
    report=exercise(args.snapshot,args.plan);print(json.dumps({k:v for k,v in report.items() if k not in ('apply','rollback')},sort_keys=True))
