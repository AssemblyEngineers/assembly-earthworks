"""Compare snapshot content over every x/y/z and block property (tick and palette order are not cells)."""
from array import array
import json
from pathlib import Path
from fixture import canonical, sha

GROUND = {"minecraft:"+s for s in 'grass_block dirt coarse_dirt rooted_dirt podzol mycelium gravel sand red_sand clay mud stone andesite granite diorite deepslate tuff calcite sandstone red_sandstone'.split()}

class Capture:
    def __init__(self, path):
        self.path = Path(path); snap = json.loads(self.path.read_bytes()); self.min_y=snap['min_y']; self.height=snap['height']; self.chunks={}; self.palette=[]; states={}
        for chunk in snap['chunks']:
            assert chunk['status']=='ok',chunk['chunk']
            local=[]
            for state in chunk['palette']:
                key=canonical(state)
                if key not in states:
                    states[key]=len(self.palette); self.palette.append(state)
                local.append(states[key])
            cells=array('H')
            for idx,count in zip(chunk['runs'][::2],chunk['runs'][1::2],strict=True): cells.extend(array('H',[local[idx]])*count)
            assert len(cells)==self.height*256
            self.chunks[tuple(chunk['chunk'])]=cells
    def state(self,x,y,z): return self.palette[self.chunks[x//16,z//16][(y-self.min_y)*256+16*(z%16)+x%16]]
    def block(self,x,y,z): return self.state(x,y,z)['block']
    def top(self,x,z): return next(y for y in range(self.min_y+self.height-1,self.min_y-1,-1) if self.block(x,y,z) in GROUND)
    def digest(self):
        import hashlib,sys
        h=hashlib.sha256(); states=sorted(canonical(v) for v in self.palette);h.update(canonical([s.decode() for s in states])); mapping=[states.index(canonical(s)) for s in self.palette]
        for key,cells in sorted(self.chunks.items()):
            h.update(canonical(key)); normalized=array('H',(mapping[n] for n in cells));
            if sys.byteorder!='big': normalized.byteswap()
            h.update(normalized.tobytes())
        return h.hexdigest()
    def diff(self,other):
        assert self.chunks.keys()==other.chunks.keys() and self.min_y==other.min_y and self.height==other.height
        lut=[self.palette.index(s) if s in self.palette else -1 for s in other.palette]; changes={}
        for (cx,cz),cells in self.chunks.items():
            for idx,(a,b) in enumerate(zip(cells,other.chunks[cx,cz],strict=True)):
                if a!=lut[b]: changes[(cx*16+idx%16,self.min_y+idx//256,cz*16+idx//16%16)]=(self.palette[a],other.palette[b])
        return changes
