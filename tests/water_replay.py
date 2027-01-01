"""Replay native water captures through the CLI with no server profile or network commands."""
import json
from pathlib import Path
import shutil
import tempfile
from time import monotonic
import hills_gate as gate
from fixture import physics_pack, sha
from fixture_world import assembly, declaration_files, state
from water_gate import OUT, SOURCE, footprint, location, contains_water, grade_design


def replay(name):
    started = monotonic()
    record = json.loads((OUT / (name + '.json')).read_bytes())
    archive = gate.ROOT / 'build/water-results' / name
    with tempfile.TemporaryDirectory() as scratch:
        site = Path(scratch).resolve()
        previous = gate.SITE
        gate.SITE = site
        try:
            state(site).mkdir()
            assembly(site).mkdir()
            for f in (*declaration_files(archive), state(archive) / 'format.json', assembly(archive) / 'forms.ae'):
                shutil.copyfile(f, site / f.relative_to(archive))
            (assembly(site) / 'grade.ae').write_text(grade_design(name, record['work_box']))
            (assembly(site) / 'data').mkdir()
            gate.ae('component','add','--file',str(physics_pack()),'--file',str(gate.ROOT/'build/libs/earthworks.jar'))
            for folder, digest in [('registry',record['registry']),('snapshots',record['initial_snapshot'])]:
                source = state(archive) / folder / (digest + '.json')
                dest = state(site) / folder / source.name
                dest.parent.mkdir(exist_ok=True)
                shutil.copyfile(source,dest)
            sel = ('--registry',record['registry'],'--snapshot',record['initial_snapshot'])
            first, second = [gate.solve('grade','earthworks','earthwork',sel) for _ in range(2)]
            assert first['report'] == second['report']
            def digests(job):return {Path(f).name:sha((site/f).read_bytes()) for f in job['files'] if Path(f).name!='evidence.json'}  # it names its job
            assert digests(first) == digests(second)
            solution = gate.accept(first)
            plan, path, files = gate.plans(sel)
            delta = gate.writes(path)
            assert delta == gate.writes(archive/'first-{}'.format(record['plan']))
            level = location(name)[2]
            water = {p for p,(old,new) in delta.items() if contains_water(old) or contains_water(new)}
            assert water == {(x,y,z) for x,z in footprint(name) for y in (level-1,level)}
            assert all(delta[p][1] == SOURCE for p in water)
            return dict(case=name, initial_snapshot=record['initial_snapshot'], registry=record['registry'],
                        component_sha256=sha((gate.ROOT/'build/libs/earthworks.jar').read_bytes()),
                        solution_sha256=solution,plan=plan,plan_files_sha256=files,writes=len(delta),
                        new_source_cells=len(water),seconds=monotonic()-started)
        finally:
            gate.SITE = previous


if __name__ == '__main__':
    for case in ('pond','canal'):
        result = replay(case)
        (OUT / (case+'-offline.json')).write_text(json.dumps(result,sort_keys=True,indent=2)+'\n')
        print(case,result['plan'],result['writes'],flush=True)
