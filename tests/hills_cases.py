"""Coordinates measured on the seed-8675309 survey; fixture defects are staged via ae plan/apply."""
from dataclasses import dataclass

@dataclass(frozen=True)
class Case:
    name: str
    box: tuple
    members: str = ''
    fits: str = ''
    road: tuple = ()
    setup: tuple = ()
    stop: str = ''
    areas: tuple = ()
    slope: str = '1'
    halo: int = 0

def box(x1,z1,x2,z2): return f'{{ min = [{x1}, 50, {z1}] max = [{x2}, 99, {z2}] }}'
def record(*coords): return '{ box = '+box(*coords)+' }'
PATCH=(96,85,104,93)
CASES = (
    Case('bad-cut', PATCH, 'repair = ['+record(97,86,102,86)+', '+record(97,88,102,88)+']', road=tuple((x,65,87) for x in range(97,103)),
         setup=tuple((x,66,z,x,65+n,z) for x,z,n in [(97,86,3),(99,86,4),(100,86,2),(102,86,3),(98,88,3),(100,88,4),(102,88,2)])),
    Case('internal-drop', (97,86,102,89), setup=((100,66,86,102,90,89),), stop='The terrain exceeds the', areas=((97,86,99,89),(100,86,102,89))),
    Case('stepped-road', PATCH, road=tuple((x,65+(x>=100),87) for x in range(97,103)),slope='1/3'),
    Case('two-slopes', PATCH, road=((99,66,87),(100,63,87)), stop='The slopes cannot meet here.'),
    Case('berm-and-bowl',(95,80,104,89), 'fits = [berm, basin]',
         'landform berm { shape = ridge points = [[98,0,83],[98,0,86]] height = 1 width = 2 }\n'
         'landform basin { shape = bowl points = [[100,0,82],[104,0,82],[104,0,88],[100,0,88]] height = 1 }', slope='2'),
    # The intact escarpment has a seven-block face. Preserve it and its crest. The two
    # floating grass blocks are naturally generated; only the solid spike is staged.
    Case('rough-hillside',(3923,1558,3928,1563),
         'smooth = [{ box = '+box(3926,1560,3926,1561)+' radius = 1 }, { box = '+box(3927,1559,3927,1559)+' radius = 1 }]',
         setup=((3927,63,1559,3927,66,1559),),slope='7'),
)

def earth(case):
    areas=', '.join(record(*b) for b in (case.areas or (case.box,)))
    fits='fits = [road]' if case.road else ''
    return 'earthwork grade {\n areas = ['+areas+']\n cut_slope = '+case.slope+'\n fill_slope = '+case.slope+'\n '+fits+'\n '+case.members+'\n}\n'
