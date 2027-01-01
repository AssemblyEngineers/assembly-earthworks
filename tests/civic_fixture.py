"""A physical, full-size civic fixture from a measured cross-shore hills surface.

The End void lets the model use the original top-solid datum of 67. Nothing is copied
from a live city. The two fixture transactions and the earthwork use normal Engine receipts.
"""
from collections import deque
from contextlib import contextmanager
from itertools import groupby
from pathlib import Path
import json
from hills_gate import SITE,TARGET,ae,writes,snap,Capture
from fixture_world import assembly,create
from landscape_cases import Case,box
from landscape_gate import selectors

CIVIC=(66,66,219,220)
SITE_BOX=(64,64,221,222)
DIM='minecraft:the_end'
VILLAGES=((166,99,181,108),(171,166,186,175))
SOURCE=(-825,-916)

def capture():
    event=ae('fetch','snapshot',*TARGET,'--dimension',DIM,'--cx','3','--cz','3','--count-x','11','--count-z','11')
    return Capture(SITE/event['path'])

def mesh(source):
    # Bilinear interpolation in integer arithmetic. Scale horizontally, never normalize elevations.
    x0,z0,xx,zz=CIVIC;scale=12
    native={(i,j):source.top(SOURCE[0]+i,SOURCE[1]+j) for i in range(15) for j in range(15)}
    surface={}
    for x in range(x0,xx+1):
        for z in range(z0,zz+1):
            i,dx=divmod(x-x0,scale);j,dz=divmod(z-z0,scale)
            h=(native[i,j]*(scale-dx)*(scale-dz)+native[i+1,j]*dx*(scale-dz)+native[i,j+1]*(scale-dx)*dz+native[i+1,j+1]*dx*dz+scale*scale//2)//(scale*scale)
            surface[x,z]=h
    return surface

def layer_boxes(surface):
    # Coalesce runs first across x and then across adjacent z rows; one element per rectangular solid.
    x0,z0,xx,zz=CIVIC
    for y in range(min(surface.values())-5,max(surface.values())+1):
        open_rows={}
        for z in range(z0,zz+2):
            def material(x):
                d=surface[x,z]-y
                return None if d<0 or d>5 else ('grass_block' if d==0 else 'dirt' if d==1 else 'stone')
            spans=set()
            if z<=zz:
                for id,xs in groupby(range(x0,xx+1),material):
                    if id is not None:
                        xs=list(xs);spans.add((id,xs[0],xs[-1]))
            for key in sorted(open_rows.keys()-spans):
                id,x,end=key;yield ((x,y,open_rows.pop(key)),(end,y,z-1),id)
            for key in spans:open_rows.setdefault(key,z)
    # Natural banks outside the horizontal work footprint contain the active water during setup and rollback.
    for x,z,xx,zz in [(65,65,65,221),(220,65,220,221),(66,65,219,65),(66,221,219,221)]:
        yield ((x,54,z),(xx,62,zz),'stone')
    # The northwest footing lands on the surveyed native End stone at Y41.
    yield ((65,42,65),(65,53,65),'stone')

def settlements(surface):
    for x,z,xx,zz in VILLAGES:
        for ox,oz in [(1,1),(9,3)]:
            left=x+ox;front=z+oz;h=max(surface[i,j] for i in range(left,left+4) for j in range(front,front+4))
            for i in range(left,left+4):
                for j in range(front,front+4):
                    yield ((i,surface[i,j]+1,j),(i,h+1,j),'bricks')
                    if i in (left,left+3) or j in (front,front+3):yield ((i,h+2,j),(i,h+3,j),'oak_planks')
            yield ((left,h+4,front),(left+3,h+4,front+3),'bricks')

def water(surface):
    for (x,z),y in surface.items():
        if y<62:yield ((x,y+1,z),(x,62,z),'water')

def blueprint(name,boxes):
    return ''.join('cells '+name+str(n)+' { box = '+box(a,b)+' block = "minecraft:'+id+'" }\n' for n,(a,b,id) in enumerate(boxes))

def native_source():
    """The measured surface. It is in the overworld, and a world reads only its assembly's dimension,
    so the assembly starts there. The caller declares it in the End afterwards."""
    case=Case('native-source',(-829,-919,-809,-898));x,z,xx,zz=case.box
    create(SITE,'hills',['earthworks'],box((x,54,z),(xx,99,zz)))
    return snap(case)

@contextmanager
def installation(reg,source,initial,e):
    surface=mesh(source)
    e.update(source_dimension='minecraft:overworld',source_snapshot=source.path.stem,source_origin=SOURCE,horizontal_scale=12,model_dimension=DIM,model_columns=len(surface),model_range=[min(surface.values()),max(surface.values())],fixture_receipts=[])
    b=initial
    try:
        assert initial.block(65,41,65)=='minecraft:end_stone'
        for name,boxes in [('land',layer_boxes(surface)),('settlements',list(settlements(surface))+list(water(surface)))]:
            doc=assembly(SITE)/(name+'.ae');doc.write_text(blueprint(name,boxes));p=ae('plan',*selectors(reg,b));path=SITE/p['path'];manifest=json.loads((path/'manifest.json').read_bytes());assert not manifest['blocking'],p['findings']
            expected=writes(path);assert expected and all(SITE_BOX[0]<=x<=SITE_BOX[2] and SITE_BOX[1]<=z<=SITE_BOX[3] and 42<=y<=78 and old['block'] in ('minecraft:air','minecraft:end_stone') for (x,y,z),(old,new) in expected.items())
            receipt=ae('apply',p['plan_id'],*TARGET);e['fixture_receipts'].append(receipt);doc.rename(doc.with_suffix('.input'));a=capture();diff=b.diff(a);assert diff==expected,(len(diff),len(expected),[(k,v,expected.get(k)) for k,v in diff.items() if v!=expected.get(k)][:5]);b=a
        yield b,surface
    finally:
        e['fixture_rollbacks']=[]
        for receipt in reversed(e['fixture_receipts']):e['fixture_rollbacks'].append(ae('rollback',receipt['receipt_id'],*TARGET))
        r=capture();assert not initial.diff(r);e['original_restored_sha256']=r.digest()

def design():
    # Leave 15 columns for daylight and leave the villages as surveyed with space for their joins.
    # The park stands on level ground in the outer shore blend, where its two blocks taper to one.
    # Nearer the water they taper to none, and the blend would change nothing.
    pads=[(120,99,153,191),(154,127,203,150),(197,93,203,191)]
    def region(r):x,z,xx,zz=r;return box((x,54,z),(xx,78,zz))
    return ('earthwork grade { areas = [{ box = '+region(CIVIC)+' }] pads = ['+', '.join('{ box = '+region(r)+' level = 67 }' for r in pads)+'] keep = ['+', '.join('{ box = '+region(r)+' }' for r in VILLAGES)+'] fits = [park] cut_slope = 1/3 fill_slope = 1/3 bench_every = 1 bench_width = 2 replant = none }\n',
            'settings earthworks { shore_hold = 12 shore_blend = 20 extra_natural = [{ block = "minecraft:end_stone" }] }\nlandform park { shape = ridge points = [[97,0,190],[97,0,192]] height = 2 width = 8 }\n')

def check(b,a,changes,surface):
    x,z,xx,zz=CIVIC;wet={p for p,h in surface.items() if h<62};distance={p:0 for p in wet};queue=deque(wet)
    while queue:
        i,j=queue.popleft()
        for q in ((i-1,j),(i+1,j),(i,j-1),(i,j+1)):
            if q not in distance and q in surface:distance[q]=1+distance[i,j];queue.append(q)
    def top(c,i,j):return next(y for y in range(75,52,-1) if c.block(i,y,j) in ('minecraft:stone','minecraft:dirt','minecraft:grass_block'))
    heights={p:top(a,*p) for p in surface};assert all(top(b,*p)==h for p,h in surface.items())
    changed={p for p in heights if heights[p]!=surface[p]};assert changed and min(distance[p] for p in changed)>12
    blend=sum(distance[p]<32 for p in changed);assert blend>0,'blend was not exercised'
    maximum=max(abs(h-heights[q]) for (i,j),h in heights.items() for q in ((i+1,j),(i,j+1)) if q in heights);assert maximum<=1
    # Independent full cardinal runs, including previously unmodified shoreline and village interfaces.
    for (i,j),h in heights.items():
        for dx,dz in ((1,0),(0,1)):
            n=1
            while (q:=(i+dx*n,j+dz*n)) in heights:
                assert abs(h-heights[q])<=(n+2)//3,((i,j),q,h,heights[q]);n+=1
    assert all(old['block']!='minecraft:water' and new['block']!='minecraft:water' for old,new in changes.values())
    assert not any(i<=px<=ii and j<=pz<=jj for px,y,pz in changes for i,j,ii,jj in VILLAGES)
    count=sum(b.block(i,y,j) in ('minecraft:oak_planks','minecraft:bricks') for x1,z1,x2,z2 in VILLAGES for i in range(x1,x2+1) for j in range(z1,z2+1) for y in range(60,78));assert count>=150
    return dict(maximum_step=maximum,cardinal_run_rule='1/3',protected_village_blocks=count,villages=VILLAGES,held_columns=sum(v<=12 for v in distance.values()),blend_changed_columns=blend,changed_height_columns=len(changed),civic_level_67=sum(y==67 for y in heights.values()))
