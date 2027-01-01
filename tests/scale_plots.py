"""Derive a reproducible surface vegetation survey from every chunk of a real tiled capture."""
from collections import Counter
import json
from pathlib import Path
import sys
from fixture import sha
from hills_capture import GROUND
from fixture_world import state

# Single-block native plants only: removing one cannot detach an upper half or displace a fluid.
PLANTS = {'minecraft:'+id for id in ('grass','short_grass','fern','dead_bush','dandelion','poppy',
        'oxeye_daisy','cornflower','azure_bluet','allium','blue_orchid','lily_of_the_valley')}


def plot(chunk, min_y):
    # Prefer the plant nearest the centre of the chunk. Barren chunks still contribute a survey
    # column but do not manufacture a change. Disallow a boundary cell so the solver has a halo.
    cx,cz=chunk['chunk']; palette=[p['block'] for p in chunk['palette']]; offset=0; best=None
    runs=iter(chunk['runs'])
    for index,length in zip(runs,runs,strict=True):
        if palette[index] in PLANTS:
            for i in range(offset,offset+length):
                x=i%16; z=i//16%16; y=min_y+i//256
                if 1<=x<=14 and 1<=z<=14 and y>=50:
                    rank=((x-8)**2+(z-8)**2,-y,x,z)
                    if best is None or rank<best[0]:best=(rank,x,z,y,palette[index])
        offset+=length
    if best:
        _,x,z,y,kind=best
        return 16*cx+x,16*cz+z,y,y,kind
    return 16*cx+8,16*cz+8,48,48,'no selected plant'


def column_range(chunk, min_y, x, z):
    """The surface band contains the highest ground and every non-air block above it."""
    column=z%16*16+x%16;offset=0;ground=None;top=None
    runs=iter(chunk['runs'])
    for index,length in zip(runs,runs,strict=True):
        end=offset+length
        first=(offset-column+255)//256;last=(end-1-column)//256
        if first<=last:
            kind=chunk['palette'][index]['block']
            if kind in GROUND:ground=min_y+last
            if kind not in ('minecraft:air','minecraft:cave_air','minecraft:void_air'):top=min_y+last
        offset=end
    assert ground is not None and top is not None
    return ground,top

def generate(site, manifest, target):
    data=json.loads((state(site)/'manifests'/(manifest+'.json')).read_bytes()); plots={}; histogram=Counter()
    low=320;high=-65
    for tile in data['tiles']:
        payload=(state(site)/'snapshots'/(tile['digest']+'.json')).read_bytes();assert sha(payload)==tile['digest']
        obj=json.loads(payload)
        for chunk in obj['chunks']:
            key=tuple(chunk['chunk']);assert key not in plots and chunk['status']=='ok'
            x,z,y,hi,kind=plot(chunk,obj['min_y']);histogram[kind]+=1
            ground,top=column_range(chunk,obj['min_y'],x,z)
            low=min(low,ground,y);high=max(high,top,hi)
            plots[key]=f'{{ box = {{ min = [{x},{y},{z}] max = [{x},{hi},{z}] }} }}'
    assert set(plots)=={(x,z) for x in range(128,228) for z in range(128,228)}
    target.write_text('earthwork grade { areas = [\n'+',\n'.join(plots[k] for k in sorted(plots))+'\n] clear = all replant = none }\n')
    return dict(chunks=len(plots),tiles=len(data['tiles']),selected=dict(sorted(histogram.items())),
                surface_band=[low-3,high+2],design_sha256=sha(target.read_bytes()))


if __name__=='__main__':
    site,digest,target=sys.argv[1:]
    print(json.dumps(generate(Path(site),digest,Path(target)),sort_keys=True))
