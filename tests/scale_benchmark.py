"""Measure the full-height hills survey with the bundled launcher, then exercise its staged plan."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

from fixture import hashes, physics_pack
from hills_gate import AE, PROFILE, ROOT, SITE, TARGET, accept, ae
from scale_gate import RESULTS, exercise, snapshot
from scale_plots import generate


def measure(label, *args):
    """Use macOS time(1)'s process high-water RSS, not sampled heap or current RSS."""
    timing = RESULTS / (label + '.time')
    output = RESULTS / (label + '.ndjson')
    with output.open('x') as out:
        subprocess.run(['/usr/bin/time', '-l', '-o', timing, AE, '--json', *args],
                       cwd=SITE, stdout=out, check=True)
    text = timing.read_text()
    seconds = float(re.search(r'([\d.]+) real\b', text)[1])
    rss = int(re.search(r'(\d+)\s+maximum resident set size', text)[1])
    return json.loads(output.read_bytes().splitlines()[-1]), {'seconds': seconds, 'rss_bytes': rss}


def benchmark():
    profile = json.loads(PROFILE.read_bytes())
    assert list(profile) == ['earthworks-hills']
    target = profile['earthworks-hills']
    assert target['sandbox'] is True and target['sites'] == [str(SITE)] and target['port'] == 28756
    assert not os.environ.get('AE_PLAN_MAX_HEAP'), 'measure the unmodified launcher default'
    assert not SITE.exists(), 'preserve the previous site and reconcile all receipts first'
    RESULTS.mkdir(exist_ok=True)
    assert not any(RESULTS.iterdir()), 'archive previous measurements first'
    SITE.mkdir()
    (SITE/'data').mkdir()
    for name in ('index', 'receipts'):
        shutil.copytree(ROOT/'build/hills-ledger'/name, SITE/name)
    (SITE/'site.ae').write_text('site hills { language = 1 uses = ["earthworks"] dimension = "minecraft:overworld" '
                                'bounds = { min = [2048,-64,2048] max = [3647,319,3647] } }\n')
    ae('component', 'add', '--file', str(physics_pack()), '--file', str(ROOT/'build/libs/earthworks.jar'))
    registry = Path(ae('fetch', 'registry', *TARGET)['path']).stem
    manifest = snapshot()
    survey = generate(SITE, manifest, SITE/'grade.ae')
    selectors = ('--registry', registry, '--snapshot', manifest)
    solved, solve_time = measure('solve', 'solve', 'grade', '--component', 'earthworks', '--solver', 'earthwork', *selectors)
    solution = accept(solved['result'])

    measurements = []
    reference = None
    for run in range(1, 4):
        event, sample = measure(f'plan-{run}', 'plan', *selectors, '--stage', '256')
        assert not event['findings'], event
        plan = event['plan_id']
        path = SITE/event['path']
        identity = (plan, hashes(path))
        if reference is not None:
            assert identity == reference, 'repeated planning changed plan bytes'
        reference = identity
        measurements.append(sample)
        if run < 3:
            path.rename(RESULTS/f'plan-{run}')

    report = dict(registry=registry, snapshot=manifest, survey=survey, solve=solve_time,
                  solution_sha256=solution, plan=plan, measurements=measurements)
    (RESULTS/'benchmark.json').write_text(json.dumps(report, indent=2) + '\n')
    exercise(manifest, plan)
    assert all(m['seconds'] < 600 and m['rss_bytes'] < 8_589_934_592 for m in measurements), measurements
    print(json.dumps(report, sort_keys=True))


if __name__ == '__main__':
    benchmark()
