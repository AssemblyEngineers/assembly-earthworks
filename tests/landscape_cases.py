"""Seed-8675309 sites: coordinates are world coordinates, never planned material outputs."""
from dataclasses import dataclass
from collections import deque

@dataclass(frozen=True)
class Case:
    name: str
    box: tuple

CASES=[Case('knoll',(-818,-911,-786,-891)),Case('drained-sea',(93,76,116,90)),Case('built-since',(95,80,104,89)),Case('modded-block',(95,80,104,89)),Case('forest-replant',(61,77,87,103)),Case('desert-replant',(-813,-910,-792,-895)),Case('cleared-land',(8,70,27,88))]

def box(a,b):return '{ min = '+str(list(a))+' max = '+str(list(b))+' }'
def area(c):x,z,xx,zz=c.box;return box((x,38 if c.name=='drained-sea' else 54,z),(xx,94,zz))
def ridge(x,z,xx,zz,height,width):return f'landform shape {{ shape = ridge points = [[{x},0,{z}],[{xx},0,{zz}]] height = {height} width = {width} }}\n'

def design(c,b):
    name=c.name;other='';body='';road=''
    if name=='knoll':
        stations=[(x,b.top(x,z),z) for x,z in [(-814,-901),(-805,-902)]]
        road=f'fixture_road road {{ stations = {stations!s} west_faces = [[-796,78,-907]] }}'.replace('(','[').replace(')',']')
        body='fits = [road] keep = [{ box = '+box((-796,77,-909),(-792,83,-905))+' }] replant = none'
    elif name=='drained-sea':
        body='fits = [shape] replant = none';other='settings earthworks { shore_hold = 2 shore_blend = 3 }\n'+ridge(98,81,98,85,1,2)
    elif name=='built-since':
        body='fits = [shape] replant = none';other='landform shape { shape = bowl points = [[96,0,81],[103,0,81],[103,0,88],[96,0,88]] height = 1 }\n'
    elif name=='forest-replant':
        # Start past the leaf at (71, 65, 88) that the standing oak at (70, 65, 84) supports.
        body='fits = [shape] replant_from = '+box((91,58,88),(106,83,97))+' replant_slope = 2';other=ridge(72,89,79,95,2,5)
    elif name=='desert-replant':
        body='fits = [shape] replant_from = '+box((-805,65,-911),(-800,77,-906));other=ridge(-808,-906,-800,-900,2,4)
    elif name=='cleared-land':body='clear = all keep = [{ box = '+box((14,62,74),(15,67,77))+' }]'
    return 'earthwork grade { areas = [{ box = '+area(c)+' }] cut_slope = 12 fill_slope = 12 '+body+' }\n',other,road

def knoll(b):
    # Two target trunks and a same-level arm meeting the rooted neighbour at distance six.
    # Size the new fixture to the historical 91 removals, not to solver output.
    blocks={}; trunks=[(-814,-901,'dark_oak',4),(-805,-902,'spruce',5),(-793,-902,'dark_oak',4)]
    target_logs=set(); kept_logs=set(); target_leaves=set(); kept_leaves=set(); top=b.top(-805,-902)+5
    for n,(x,z,s,h) in enumerate(trunks):
        y0=b.top(x,z);h=h if n==0 else top-y0
        logs=target_logs if n<2 else kept_logs;leaves=target_leaves if n<2 else kept_leaves
        for y in range(y0+1,y0+h+1):blocks[x,y,z]=s+'_log';logs.add((x,y,z))
        for dy in (-1,0):
            for dx in range(-2,3):
                for dz in range(-2,3):
                    if (dx==dz==0) or abs(dx)+abs(dz)>3:continue
                    p=(x+dx,y0+h+dy,z+dz);blocks[p]=s+'_leaves';leaves.add(p)
        p=(x,y0+h+1,z);blocks[p]=s+'_leaves';leaves.add(p)
    for x in range(-802,-795):
        p=x,top,-902; kept=x>=-799;blocks[p]=('dark_oak' if kept else 'spruce')+'_leaves';(kept_leaves if kept else target_leaves).add(p)
    def removal():
        supported=set();wave=set(kept_logs)
        for _ in range(6):
            wave={(x+dx,y+dy,z+dz) for x,y,z in wave for dx,dy,dz in ((1,0,0),(-1,0,0),(0,1,0),(0,-1,0),(0,0,1),(0,0,-1))} & (target_leaves|kept_leaves) - supported;supported|=wave
        return target_logs | ((target_leaves|kept_leaves)-supported)
    # Trim peripheral corners on the first crown only; all remaining leaves still connect to a trunk.
    for p in sorted(target_leaves):
        if len(removal())<=91:break
        if p[0]<-813 and abs(p[2]+901)>0:del blocks[p];target_leaves.remove(p)
    for dx,dz in ((1,0),(-1,0),(0,1),(0,-1),(1,1),(-1,1),(-1,-1),(1,-1)):
        if len(removal())>=91:break
        p=(-814+dx,b.top(-814,-901)+5,-901+dz);blocks[p]='dark_oak_leaves';target_leaves.add(p)
    assert len(removal())==91,(len(removal()),b.top(-805,-902),b.top(-793,-902))
    for x in range(-796,-791):
        for z in range(-909,-904):
            for y in range(b.top(x,z)+1,79):blocks[x,y,z]='stone'
    for x in range(-796,-791):blocks[x,79,-908]='spruce_planks'
    return blocks,removal()

def house(b):
    blocks={}
    for x in range(98,102):
        for z in range(83,87):
            y=b.top(x,z);blocks[x,y,z]='bricks';blocks[x,68,z]='bricks'
            if x in (98,101) or z in (83,86):
                for yy in range(y+1,68):blocks[x,yy,z]='bricks'
    return blocks
