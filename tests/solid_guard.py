"""Prove a later brick survives a frozen fill while an independent natural cut still plans."""
import itertools
import json
import os
from pathlib import Path
import shutil
import tempfile
from fixture import ROOT,canonical,restore_golden_design,run,sha,world
from fixture_runtime import DEFAULT_RUNTIME
from fixture_world import state
from hills_gate import writes

def probe():
    runtime=Path(os.environ.get('AE_RUNTIME',DEFAULT_RUNTIME))
    with tempfile.TemporaryDirectory() as tmp:
        site=Path(tmp)/'probe';shutil.copytree(ROOT/'build/fixture',site)
        restore_golden_design(site)
        registry, snapshot = world(site)
        def revise(folder,digest,change):
            p=state(site)/folder/(digest+'.json');obj=json.loads(p.read_bytes());change(obj);data=canonical(obj);digest=sha(data);p.with_name(digest+'.json').write_bytes(data);return digest
        def add_brick(reg):reg['blocks']['minecraft:bricks']=dict(reg['blocks']['minecraft:dirt'])
        def built(snap):
            c=snap['chunks'][0];cells=[n for n,count in zip(c['runs'][::2],c['runs'][1::2]) for _ in range(count)];pos=(-60-snap['min_y'])*256+5*16+5;cells[pos]=len(c['palette']);c['palette'].append({'block':'minecraft:bricks','properties':{}})
            order=list(dict.fromkeys(cells));c['palette']=[c['palette'][n] for n in order];c['runs']=[v for key,group in itertools.groupby(cells) for v in (order.index(key),sum(1 for _ in group))]
        reg=revise('registry',registry,add_brick); snap=revise('snapshots',snapshot,built)
        event=run(runtime/'ae',site,'plan','--registry',reg,'--snapshot',snap)[-1]
        plan=site/event['path']; delta=writes(plan)
        assert (5,-60,5) not in delta and (9,-61,9) in delta,delta
        assert not json.loads((plan/'manifest.json').read_bytes())['blocking']
        assert [f['cause'] for f in event['findings'] if f['code']=='AE5008']==['block_not_listed']
        return dict(case='post-solve-guarded-fill',at=[5,-60,5],preserved='minecraft:bricks',registry=reg,snapshot=snap,plan=event['plan_id'],applied=False)

if __name__=='__main__':
    result=probe();print(result)
    output=ROOT/'build/landscape-records/guarded-fill.json';output.parent.mkdir(parents=True,exist_ok=True)
    output.write_text(json.dumps(result,indent=2,sort_keys=True)+'\n')
