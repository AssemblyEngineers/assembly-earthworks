"""Live sandbox gate. Refuses every target except the dedicated local Earthworks sandbox."""
import json
import os
from pathlib import Path
import shutil
from fixture import ROOT, canonical, hashes, restore_golden_design, run, sha, validate_runtime
from fixture_runtime import DEFAULT_RUNTIME
from sandbox_servers import FLAT_NAME, FLAT_PORT, FOLDER

SITE = ROOT / 'build/gate'
RUNTIME = Path(os.environ.get('AE_RUNTIME', DEFAULT_RUNTIME))
PROFILE = FOLDER / 'servers.json'
SERVER = FLAT_NAME
TARGET = ('--servers',str(PROFILE),'--server',SERVER)
TARGETS = {(5,-60,5):('minecraft:air','minecraft:dirt'), (9,-61,9):('minecraft:grass_block','minecraft:air')}

def ae(*args):
    events = run(RUNTIME/'ae',SITE,*args); end = events[-1]
    if end.get('event') != 'finished': raise ValueError(end)
    return end

def fetch():
    return Path(ae('fetch','snapshot',*TARGET,'--dimension','minecraft:overworld',
                   '--cx','0','--cz','0','--count-x','1','--count-z','1')['path']).stem

def content(snap):
    query = ae('query','--snapshot',snap,'--min','0,-64,0','--max','15,319,15')
    assert query['cells']==98304 and not query['unknown']
    return {k:query[k] for k in ('cells','dimension','palette','runs','unknown')}

def decoded(query):
    for row in query['runs']:
        x,y,z = row['from']; end = row['to'][0]
        for at in range(x,end+1): yield (at,y,z),query['palette'][row['content']]

def main():
    revision = validate_runtime(RUNTIME)
    profile = json.loads(PROFILE.read_text())[SERVER]
    if profile['sandbox'] is not True or profile['sites'] != [str(SITE)] or profile['port'] != FLAT_PORT:
        raise ValueError('not the dedicated Earthworks sandbox profile')
    if SITE.exists(): raise ValueError(f'{SITE} already exists; preserve or move it before another gate')
    shutil.copytree(ROOT/'build/fixture',SITE,ignore=shutil.ignore_patterns('registry','snapshots','plans'))
    restore_golden_design(SITE)
    registry = Path(ae('fetch','registry',*TARGET)['path']).stem
    before = fetch(); initial = content(before)
    plan_args = ('plan','--registry',registry,'--snapshot',before)
    event = ae(*plan_args); plan = SITE/event['path']; plan_id = event['plan_id']
    first = hashes(plan); shutil.move(plan,SITE/'first-plan')
    repeat = ae(*plan_args); assert repeat['plan_id']==plan_id and first==hashes(plan)
    cells = [c for path in (plan/'cells').glob('*.json') for c in json.loads(path.read_text())]
    expected_changes = {tuple(c['at']):(c['from']['block'],'minecraft:air' if c['kind']=='clear' else c['to']['block']) for c in cells}
    if len(cells) != 2 or expected_changes != TARGETS:
        raise ValueError(f'gate would write unexpected cells: {cells}')
    result = ae('apply',plan_id,*TARGET); receipt = result['receipt_id']
    try:
        after = fetch(); changed = content(after); differences = {}
        for (a,old),(b,new) in zip(decoded(initial),decoded(changed),strict=True):
            assert a==b
            if old != new: differences[a]=(old['block'],new['block'])
        assert differences == TARGETS and result['cells']==2, differences
    finally:
        rollback = ae('rollback',receipt,*TARGET)
    restored = fetch(); final = content(restored)
    assert initial == final and rollback['cells']==2 and not rollback.get('left'), rollback
    evidence = {'sandbox':SERVER,'runtime':revision, 'registry':registry,
                'before':before,'after_apply':after,'after_rollback':restored,'cells_compared':initial['cells'],
                'before_content_sha256':sha(canonical(initial)),'restored_content_sha256':sha(canonical(final)),
                'after_apply_content_sha256':sha(canonical(changed)),'changed_cells':sorted([list(p),*blocks] for p,blocks in differences.items()),
                'plan':plan_id,'plan_files_sha256':first,'apply':result,'rollback':rollback}
    text = json.dumps(evidence,indent=2,sort_keys=True); (SITE/'gate-evidence.json').write_text(text+'\n'); print(text)

if __name__ == '__main__': main()
