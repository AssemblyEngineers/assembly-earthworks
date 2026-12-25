"""The only writable target is the dedicated, allowlisted seed-8675309 hills sandbox."""
import argparse
from collections import Counter
from contextlib import ExitStack
import civic_fixture as city
import json
from pathlib import Path
import shutil
import struct
import tempfile
import zlib
from hills_gate import ROOT,SITE,PROFILE,TARGET,SEED,ae,accept,plans,solve,snap,waits,writes
from berm_gate import archive_ledger,render
from landscape_cases import Case,box
from landscape_gate import canopy_delta,selectors
from fixture import physics_pack,sha

OUT=ROOT/'build/terrace-records'
HILL=(-824,-922,-782,-888)
BAND=(-818,-916,-792,-895)
SUMMIT=(-817,-917,-783,-894)
LINE=[(-806,0,-916),(-804,0,-909),(-805,0,-900),(-802,0,-895)]
# Each row z of the drawn edge's walk and its cells x, as the Engine's walked path lays LINE.
WALK={-916:[-806],-915:[-806],-914:[-806,-805],-913:[-805],-912:[-805],-911:[-805,-804],
      -910:[-804],-909:[-804],-908:[-804],-907:[-804],-906:[-804],-905:[-805,-804],-904:[-805],
      -903:[-805],-902:[-805],-901:[-805],-900:[-805],-899:[-805,-804],-898:[-804],
      -897:[-804,-803],-896:[-803,-802],-895:[-802]}
NAMES=('terraced-hillside','summit','axis-z','axis-x','drawn-edge','max-change','too-steep','crossing','civic-ground')

def bounds(region,low=54,high=99):
    x,z,xx,zz=region
    return box((x,low,z),(xx,high,zz))

def hill_design(case):
    layout=f' shape = axis axis = {case[-1]}' if case.startswith('axis-') else ''
    slope='1/12' if case=='too-steep' else '1'
    region,step,width=(SUMMIT,1,6) if case=='summit' else (BAND,2,4)
    terrace='{ box = '+bounds(region)+f' step = {step} min_width = {width}{layout} edge_slope = {slope}'+' }'
    body=f'terraces = [{terrace}] '+('max_change = 0' if case=='max-change' else '')
    forms='settings earthworks { shore_hold = 0 shore_blend = 0 }\n'
    if case in ('drawn-edge','crossing'):
        line=LINE if case=='drawn-edge' else [(-806,0,-916),(-818,0,-906),(-806,0,-895)]
        forms+='terrace_edge crest { level = 70 points = '+json.dumps(line)+' }\n';body+=' edges = [crest]'
    return 'earthwork grade { areas = [{ box = '+bounds(HILL)+' }] cut_slope = 12 fill_slope = 12 replant = none '+body+' }\n',forms

def hill_check(case,b,a):
    region=SUMMIT if case=='summit' else BAND;x,z,xx,zz=region
    heights={(i,j):a.top(i,j) for i in range(x,xx+1) for j in range(z,zz+1)}
    result={'level_histogram':dict(sorted(Counter(heights.values()).items())),'terrace_box':region}
    assert any(v!=b.top(*p) for p,v in heights.items())
    if case=='summit':
        native={p:b.top(*p) for p in heights};upper=set()
        for (i,j) in native:
            samples=[native[ii,jj] for ii in range(max(x,i-4),min(xx,i+4)+1) for jj in range(max(z,j-4),min(zz,j+4)+1)]
            if (2*sum(samples)+len(samples))//(2*len(samples))==71:upper.add((i,j))
        assert upper=={p for p,y in heights.items() if y==71}
        assert all(x<i<xx and z<j<zz for i,j in upper)
        def contains_square(n):return any(all((i+di,j+dj) in upper for di in range(n) for dj in range(n)) for i,j in upper)
        assert contains_square(6) and not contains_square(7)
        result.update(isolated_top_columns=len(upper),patch_own_width=6,minimum_width=6);return result
    if case.startswith('axis-'):
        rows=[[heights[i,j] for i in range(x,xx+1)] for j in range(z,zz+1)]
        if case=='axis-x':rows=list(zip(*rows))
        assert len(set(map(tuple,rows)))==1 and len(set(rows[0]))>1,rows
        result['straight_profiles']=len(rows);result['profile']=list(rows[0]);return result
    if case=='drawn-edge':
        # The crest is the walk of the edge's Line, taken from the Engine's band of the walked path
        # through LINE. Each row's walk cells are at the level and the cell west of them is lower.
        # The west-is-lower check is carried over from the old raster check and is unconfirmed
        # for the walk until this sandbox gate runs.
        pixels=[(i,j) for j,xs in WALK.items() for i in xs]
        for j,xs in WALK.items():
            for i in xs:assert heights[i,j]==70,(i,j,heights[i,j])
            assert heights[min(xs)-1,j]<70,(min(xs)-1,j,heights[min(xs)-1,j])
        result['drawn_crest_columns']=len(set(pixels));return result
    profiles=[next(i for i in range(x,xx+1) if heights[i,j]>=70) for j in range(z,zz+1)]
    assert max(profiles)-min(profiles)>=4 and max(abs(b-a) for a,b in zip(profiles,profiles[1:]))<=2,profiles
    # At the south tip only a few columns of the upper shelf remain, against the intact coastal hill.
    tip=xx-profiles[-1]+1;assert 4<=tip<=10 and heights[xx,zz]==70 and b.top(xx,zz)>=69,(tip,b.top(xx,zz))
    result.update(crest_x_by_z=profiles,narrow_shelf_width=tip);return result

def resolve_applied(sel,after):
    """Treat the landed surface as hand-stepped ground, without assuming an accepted intact store."""
    with tempfile.TemporaryDirectory(dir=SITE) as scratch:
        saved = Path(scratch)
        pair = (SITE/'data/solved/grade.solved', SITE/'data/stores/earthworks/grade/ground.aeground')
        with ExitStack() as restore:
            for p in pair:
                backup = p.rename(saved/p.name)
                restore.callback(backup.rename, p)
            result=solve('grade','earthworks','earthwork',sel)
    data=(SITE/result['files'][0]).read_bytes();assert data[:9]==b'AEJOBDAT\x01'
    payload=data[13+int.from_bytes(data[9:13],'big'):]
    assert payload[:5]==b'AEWS\x03' and zlib.crc32(payload[:-4])==int.from_bytes(payload[-4:],'big')
    offset=37
    def integer():
        nonlocal offset
        value=struct.unpack_from('>i',payload,offset)[0];offset+=4;return value
    for _ in range(2):
        count=integer();offset+=32*count
    def token():
        nonlocal offset
        offset+=payload[offset]+1
    for _ in range(integer()):
        token()
        for _ in range(integer()):token();token()
    x,z,xx,zz=BAND;before={(i,j):after.top(i,j) for i in range(x,xx+1) for j in range(z,zz+1)};target=before.copy()
    for _ in range(integer()):
        i,j,old,y,_,runs=struct.unpack_from('>6i',payload,offset);offset+=24+12*runs
        if (i,j) in before:assert before[i,j]==old;target[i,j]=y
    def flats(grid):
        return sorted({v for (i,j),v in grid.items() if v%2==0 and all(grid.get((i+di,j+dj))==v for di,dj in ((0,1),(1,0),(1,1)))})
    first=flats(before);second=flats(target);assert first==second and len(first)>=3,(first,second)
    return {'landed_levels':first,'resolved_levels':second,'solution_sha256':sha(data),'report':result['report']}

def run_case(case):
    civic=case=='civic-ground';region=city.CIVIC if civic else HILL
    dest=ROOT/'build/terrace-results'/case;assert not SITE.exists() and not dest.exists(),(SITE,dest)
    SITE.mkdir();(SITE/'data').mkdir();
    for name in ('index','receipts'):shutil.copytree(ROOT/'build/hills-ledger'/name,SITE/name)
    sitebox=bounds(city.SITE_BOX,41,78) if civic else bounds(region)
    dimension=city.DIM if civic else 'minecraft:overworld'
    (SITE/'site.ae').write_text(f'site hills {{ language = 1 uses = ["earthworks"] dimension = "{dimension}" bounds = '+sitebox+' }\n')
    ae('component','add','--file',str(physics_pack()),'--file',str(ROOT/'build/libs/earthworks.jar'))
    x,z,xx,zz=region;c=Case(case,(x-3,z-3,xx+3,zz+3));capture=city.capture if civic else lambda:snap(c)
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem;initial=capture();b=initial
    e={'case':case,'seed':SEED,'work_box':region,'initial_snapshot':b.path.stem,'registry':reg,'earthworks_jar':sha((ROOT/'build/libs/earthworks.jar').read_bytes())}
    with ExitStack() as fixtures:
        if civic:
            b,surface=fixtures.enter_context(city.installation(reg,initial,e));grade,forms=city.design()
        else:grade,forms=hill_design(case)
        (SITE/'grade.ae').write_text(grade);(SITE/'forms.ae').write_text(forms);sel=selectors(reg,b);e['solve_snapshot']=b.path.stem
        stop={'too-steep':'Try a Terrace slope of 2','max-change':'Height change limit','crossing':'crosses another terrace edge'}.get(case,'')
        result=solve('grade','earthworks','earthwork',sel,stop);repeat=solve('grade','earthworks','earthwork',sel,stop);assert result['report']==repeat['report'];e.update(report=result['report'],outcome=result['outcome'])
        if not stop:
            assert 'Independent terrain checks passed' in result['report']['summary'] and (SITE/result['files'][0]).read_bytes()==(SITE/repeat['files'][0]).read_bytes();e['solution_sha256']=accept(result)
        if stop:
            waits(sel);assert not b.diff(capture());e['writes']=0;e['unchanged_content_sha256']=b.digest()
        else:
            pid,path,files=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=files)
            assert delta;predicted=delta|canopy_delta(b,delta);assert all(x<=i<=xx and z<=j<=zz for i,y,j in predicted)
            e['apply']=ae('apply',pid,*TARGET)
            try:
                a=capture();actual=b.diff(a);assert actual==predicted,(len(actual),len(predicted),[(k,v,predicted.get(k)) for k,v in actual.items() if predicted.get(k)!=v][:5]);e['check']=ae('check',e['apply']['receipt_id'],'--snapshot',a.path.stem);assert e['check']['verdict']=='landed' and not e['check']['not_checked']
                e.update(after_apply=a.path.stem,changed_cells=len(actual),whole_area_cells=sum(map(len,b.chunks.values())),before_content_sha256=b.digest(),after_content_sha256=a.digest())
                if civic:e.update(city.check(b,a,actual,surface))
                else:e.update(hill_check(case,b,a));render(e,OUT)
                if case=='terraced-hillside':e['applied_resolve']=resolve_applied(selectors(reg,a),a)
            finally:e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
            restored=capture();assert not b.diff(restored);e['restored_content_sha256']=restored.digest();e['after_rollback']=restored.path.stem
    (OUT/(case+'.json')).write_text(json.dumps(e,sort_keys=True,indent=2)+'\n');return dest,e

def main():
    p=argparse.ArgumentParser();p.add_argument('cases',nargs='*');names=p.parse_args().cases or NAMES;assert set(names)<=set(NAMES)
    profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['port']==28756
    OUT.mkdir(parents=True,exist_ok=True);(ROOT/'build/terrace-results').mkdir(exist_ok=True)
    for name in names:
        try:dest,e=run_case(name)
        finally:archive_ledger()
        shutil.move(SITE,dest);print(name,e['report'],flush=True)

if __name__=='__main__':main()
