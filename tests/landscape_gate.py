"""Isolated sandbox transactions only. Stamp exact deltas and roll back in reverse order."""
import argparse
import contextlib
import itertools
import json
from pathlib import Path
import shutil
from hills_gate import SITE,ROOT,TARGET,PROFILE,SEED,ae,accept,carry_ledger,solve,plans,waits,writes,snap,Capture
from fixture import canonical, physics_pack, PACK_DIGEST, sha
from berm_gate import archive_ledger,render
from landscape_cases import CASES,Case,area,box,design,knoll,house
from fixture_world import assembly,binding_table,create,full,solved_file,state

OUT=ROOT/'build/landscape-records'

def capture(c):
    # Include a real halo around the work and any off-site donor box. Comparisons cover all cells in it.
    x,z,xx,zz=c.box
    if c.name=='forest-replant':xx=max(xx,106)
    return snap(Case(c.name,(x-4,z-4,xx+4,zz+4)))

def selectors(reg,b):return ('--registry',reg,'--snapshot',b.path.stem)

def stamp_plan(name,cells,sel):
    doc=assembly(SITE)/(name+'.ae'); by_column={}
    for (x,y,z),id in cells.items():by_column.setdefault((x,z),[]).append((y,id))
    lines=[]
    for (x,z),column in sorted(by_column.items()):
        for (_,id),rows in itertools.groupby(enumerate(sorted(column)),lambda r:(r[1][0]-r[0],r[1][1])):
            ys=[v[0] for _,v in rows];lines.append(f'cells {name}_{len(lines)} {{ box = '+box((x,ys[0],z),(x,ys[-1],z))+f' block = "minecraft:{id}" }}\n')
    doc.write_text(''.join(lines));pid,path,_=plans(sel);delta=writes(path)
    assert delta and delta.keys()<=cells.keys(),(len(delta),set(delta)-set(cells));return doc,pid,delta

def stamp(name,cells,sel):
    doc,pid,delta=stamp_plan(name,cells,sel);event=ae('apply',pid,*TARGET);doc.rename(doc.with_suffix('.input'));return event,delta

def synthetic_mod(reg,b,c):
    obj=json.loads(b.path.read_bytes());x,z=c.box[0]+4,c.box[1]+4;y=b.top(x,z)+4; id='fixturemod:survey_machine'
    chunk=next(chunk for chunk in obj['chunks'] if chunk['chunk']==[x//16,z//16]);pos=(y-obj['min_y'])*256+(z%16)*16+x%16;new=len(chunk['palette']);chunk['palette'].append({'block':id,'properties':{}})
    offset=0;out=[]
    for n,length in zip(chunk['runs'][::2],chunk['runs'][1::2],strict=True):
        if offset<=pos<offset+length:
            pre=pos-offset;post=length-pre-1
            if pre:out.extend((n,pre))
            out.extend((new,1))
            if post:out.extend((n,post))
        else:out.extend((n,length))
        offset+=length
    first_seen=list(dict.fromkeys(out[::2]));mapping={old:new for new,old in enumerate(first_seen)}
    chunk['palette']=[chunk['palette'][index] for index in first_seen];out[::2]=[mapping[index] for index in out[::2]];chunk['runs']=out
    def save(folder,obj):
        data=canonical(obj);p=state(SITE)/folder/(sha(data)+'.json');p.write_bytes(data);return p
    regfile=state(SITE)/'registry'/(reg+'.json');r=json.loads(regfile.read_bytes());r['mods']['fixturemod']='1';r['blocks'][id]={'mod':'fixturemod','states':{'default':{},'properties':{}},'traits':{'block_entity':False}}
    return save('registry',r).stem,Capture(save('snapshots',obj)),id

def canopy_delta(before,written):
    # Physics predicts written leaves. Neighbour updates also recompute untouched leaves.
    # Derive those independently from both log graphs, without reading the after capture.
    def organic(id):return id.endswith(('_log','_leaves'))
    if not any(organic(v['block']) for pair in written.values() for v in pair):return {}
    palette={n for n,v in enumerate(before.palette) if organic(v['block'])};state={}
    for (cx,cz),chunk in before.chunks.items():
        for n,idx in enumerate(chunk):
            if idx in palette:state[cx*16+n%16,before.min_y+n//256,cz*16+n//16%16]=before.palette[idx]
    def distances(terrain):
        leaves={p for p,v in terrain.items() if v['block'].endswith('_leaves')};front=terrain.keys()-leaves;result={}
        for step in range(1,7):
            front={(x+dx,y+dy,z+dz) for x,y,z in front for dx,dy,dz in ((0,0,1),(0,0,-1),(1,0,0),(-1,0,0),(0,1,0),(0,-1,0))} & leaves
            result.update(dict.fromkeys(front,step));leaves-=front
        return result
    initial=distances(state)
    for p,(_,v) in written.items():
        if organic(v['block']):state[p]=v
        else:state.pop(p,None)
    final=distances(state);result={}
    for p,v in state.items():
        if p not in written and 'distance' in v['properties'] and initial.get(p,7)!=final.get(p,7):
            assert final.get(p,7)<7,'stranded crown';new=dict(v['properties'],distance=str(final[p]))
            if new!=v['properties']:result[p]=(v,dict(v,properties=new))
    return result

def verify_case(c,b,a,delta,e,expected_knoll,house_cells):
    x1,z1,x2,z2=c.box
    if c.name=='knoll':
        assert set(delta)==expected_knoll,(len(delta),len(expected_knoll),set(delta)^expected_knoll)
        assert all(a.block(x,y,z)=='minecraft:air' for x,y,z in expected_knoll)
        assert all(a.top(x,z)==b.top(x,z) for x in range(x1,x2+1) for z in range(z1,z2+1));e.update(selective_tree_cells=91,crest_y=78,crest_assembly_y=79,face=[-796,78,-907,'west'])
    elif c.name=='drained-sea':
        aquatic={'minecraft:water','minecraft:seagrass','minecraft:tall_seagrass','minecraft:kelp','minecraft:kelp_plant','minecraft:ice','minecraft:bubble_column'}
        def wet(state):return state['block'] in aquatic or state['properties'].get('waterlogged')=='true'
        count=sum(sum(1 for n in cells if wet(b.palette[n])) for cells in b.chunks.values());assert count>0 and all(not wet(f) and not wet(t) for f,t in delta.values());e.update(water_cells_checked=count,water_delta=0)
    elif c.name=='built-since':
        # The house is gone again by now, so the ground where it stood is worked after all.
        assert house_cells and set(delta)&house_cells.keys()
    elif c.name.endswith('replant'):
        species={state['block'] for _,state in delta.values() if state['block'].endswith(('_log','_leaves')) or state['block'] in ('minecraft:dead_bush','minecraft:grass','minecraft:dandelion')};assert species,species
        if c.name=='desert-replant':assert species=={'minecraft:dead_bush'},species
        else:assert any(s.endswith('_log') for s in species) and any(s.endswith('_leaves') for s in species),species
        for (x,y,z),(_,state) in delta.items():
            if state['block'].endswith('_leaves'):assert int(state['properties']['distance'])<7
            if state['block']=='minecraft:dead_bush':assert a.block(x,y-1,z)=='minecraft:sand'
        e['planted_species']=sorted(species)
    elif c.name=='cleared-land':
        assert all(a.top(x,z)==b.top(x,z) for x in range(x1,x2+1) for z in range(z1,z2+1));assert all(to['block']=='minecraft:air' for _,to in delta.values());assert any(f['block'].endswith('_log') for f,_ in delta.values()) and any(f['block']=='minecraft:grass' for f,_ in delta.values())
        for x,y,z,id in e['kept_garden']:assert a.state(x,y,z)==b.state(x,y,z) and a.block(x,y,z)==id
        assert a.block(8,64,77)==b.block(8,64,77)=='minecraft:birch_log';assert any('edge' in s['reason'] for s in e['report']['stops']);e.update(retained_edge_trunk=[8,64,77],height_changes=0)

def lay(c):
    """The world of a case, with the pinned physics and the built components."""
    create(SITE,'hills',['earthworks','roadfixture'],area(c))
    ae('component','add','--file',str(physics_pack()))
    for jar in ('earthworks','roadfixture'):ae('component','add','--file',str(ROOT/f'build/libs/{jar}.jar'))

def draft(c,b):
    grade,extra,road=design(c,b);(assembly(SITE)/'grade.ae').write_text(grade);(assembly(SITE)/'forms.ae').write_text(extra)
    return road

def decided():
    """The payload and saved ground of the accepted earthwork. What the solve read is left out,
    since a solve that has saved ground reads less."""
    solved=(assembly(SITE)/'data/solved/grade.solved').read_bytes()
    return solved[13+int.from_bytes(solved[9:13],'big'):],(assembly(SITE)/'data/stores/earthworks/grade/ground.aeground').read_bytes()

@contextlib.contextmanager
def earthwork_aside():
    """The whole earthwork stands aside while something else is planned: unsolved it would hold the
    plan, and the Engine refuses a solved file that no element owns."""
    doc=assembly(SITE)/'grade.ae'; solved=assembly(SITE)/'data/solved/grade.solved'
    design_aside=doc.rename(SITE/'grade.aside'); saved=solved.rename(SITE/'grade.frozen')
    try: yield
    finally: design_aside.rename(doc); saved.rename(solved)

def waiting_plan(sel):
    """The findings of the plan of an accepted earthwork that waits for a new solve."""
    refused=ae('plan',*sel,expect=1)
    assert refused['event']=='refused' and refused['reason']=='needs_solve',refused
    assert [(f['code'],f['cause'],f['name']) for f in refused['findings']]==[('AE3005','stale',full('grade'))],refused
    return refused['findings']

def built_house(sel,house_cells,capture):
    """A house of the design stands where the accepted earthwork would write, though the earthwork
    was never built. The Engine has the receipt of the house, so the new solve knows it, and the
    plan writes in none of its cells and not right under one. The files of the first solve are put
    back, since the case goes on without the house."""
    saved=[assembly(SITE)/'data/solved/grade.solved',assembly(SITE)/'data/stores/earthworks/grade/ground.aeground',binding_table(SITE)]
    kept=[p.read_bytes() for p in saved];built=capture();waiting=waiting_plan(sel)
    solved=solve('grade','earthworks','earthwork',sel);accept(solved);_,path,_=plans(sel);delta=writes(path)
    guarded=house_cells.keys()|{(x,y-1,z) for x,y,z in house_cells}
    assert delta and not delta.keys()&guarded,sorted(delta.keys()&guarded)
    for p,data in zip(saved,kept,strict=True):p.write_bytes(data)
    standing=capture();assert not built.diff(standing) and all(standing.block(*p)=='minecraft:bricks' for p in house_cells)
    return {'plan':waiting,'report':solved['report'],'planned_cells':len(delta),'house_cells_preserved':len(house_cells)}

def house_in_the_way(sel,house_cells,capture):
    """A house that the Engine has no receipt for stands where the accepted earthwork would write.
    Its plan waits for a new solve, that solve stops at the house, and nothing is written."""
    saved=[assembly(SITE)/'data/solved/grade.solved',assembly(SITE)/'data/stores/earthworks/grade/ground.aeground']
    kept=[p.read_bytes() for p in saved];built=capture();waiting=waiting_plan(sel)
    stop,=solve('grade','earthworks','earthwork',sel,'The survey found a built or unknown block in Area 1: minecraft:bricks.')['report']['stops']
    assert stop['subject']=={'element':full('grade'),'member':'areas','row':0,'field':'box'},stop
    assert stop['box']['min']==stop['box']['max'] and tuple(stop['box']['min']) in house_cells,stop
    standing=capture();assert not built.diff(standing) and all(standing.block(*p)=='minecraft:bricks' for p in house_cells)
    assert kept==[p.read_bytes() for p in saved]
    return {'plan':waiting,'stop':stop,'house_cells_preserved':len(house_cells)}

def execute(c):
    dest=ROOT/'build/landscape-results'/c.name;assert not SITE.exists() and not dest.exists(),(SITE,dest);SITE.mkdir();(assembly(SITE)/'data').mkdir(parents=True)
    carry_ledger()
    lay(c)
    reg=Path(ae('fetch','registry',*TARGET)['path']).stem;initial=capture(c);b=initial
    e={'case':c.name,'seed':SEED,'registry':reg,'initial_snapshot':initial.path.stem};setup=None;built=None;expected_knoll=set();house_cells={}
    e['physics_pack_sha256']=PACK_DIGEST
    try:
        if c.name=='knoll':
            cells,expected_knoll=knoll(b);setup,setup_delta=stamp('knoll_fixture',cells,selectors(reg,b));b=capture(c);assert initial.diff(b)==setup_delta;e['fixture_receipt']=setup
        if c.name=='cleared-land':
            flowers={(x,b.top(x,z)+1,z):id for x,z,id in ((14,74,'poppy'),(14,75,'cornflower'),(15,74,'allium'),(15,75,'dandelion'))}
            setup,delta=stamp('garden',flowers,selectors(reg,b));b=capture(c);assert initial.diff(b)==delta
            e['fixture_receipt']=setup;e['kept_garden']=[[*p,'minecraft:'+id] for p,id in flowers.items()]
        stop=''
        if c.name=='modded-block':reg,b,stop=synthetic_mod(reg,b,c);e['synthetic_registry']=reg
        sel=selectors(reg,b);e['solve_snapshot']=b.path.stem
        road=draft(c,b)
        if road:
            (assembly(SITE)/'road.ae').write_text(road);e['formation_sha256']=accept(solve('road','roadfixture','stations',sel), 'road', 'formation', 'roadfixture')
        first=solve('grade','earthworks','earthwork',sel,stop);second=solve('grade','earthworks','earthwork',sel,stop);assert first['report']==second['report'];e['report']=first['report'];e['outcome']=first['outcome']
        if not stop:
            assert 'Independent terrain checks passed' in e['report']['summary'] and (SITE/solved_file(first)).read_bytes()==(SITE/solved_file(second)).read_bytes();e['solution_sha256']=accept(first)
        if c.name=='built-since':
            pre,path,_=plans(sel);original=writes(path);house_cells=house(b);e['original_house_intersections']=len(set(original)&house_cells.keys());assert e['original_house_intersections']>0
            accepted=decided()
            with earthwork_aside():built,hd=stamp('later_house',house_cells,sel)
            b=capture(c);assert initial.diff(b)==hd;e['house_receipt']=built
            e['built_house']=built_house(selectors(reg,b),house_cells,lambda:capture(c))
            # The house is taken away again, and the case goes on over the ground as it was.
            e['fixture_rollback']=ae('rollback',built['receipt_id'],*TARGET);built=None
            b=capture(c);assert not initial.diff(b);e['original_content_restored']=b.digest();sel=selectors(reg,b)
            again=solve('grade','earthworks','earthwork',sel);assert again['report']==first['report'];e['solution_sha256']=accept(again);assert decided()==accepted
        if stop:waits(sel)
        else:
            pid,path,digests=plans(sel);delta=writes(path);e.update(plan=pid,plan_files_sha256=digests,plan_snapshot=b.path.stem)
            if c.name=='built-since':assert delta==original
            implicit=canopy_delta(b,delta);predicted=delta|implicit
            assert delta and all(c.box[0]<=x<=c.box[2] and c.box[1]<=z<=c.box[3] and (38 if c.name=='drained-sea' else 54)<=y<=94 for x,y,z in predicted)
            e['predicted_neighbour_updates']=len(implicit);e['apply']=ae('apply',pid,*TARGET)
            try:
                a=capture(c);actual=b.diff(a);assert actual==predicted,(len(actual),len(predicted),[(k,v,predicted.get(k)) for k,v in actual.items() if v!=predicted.get(k)][:8]);verify_case(c,b,a,delta,e,expected_knoll,house_cells)
                e['check']=ae('check',e['apply']['receipt_id'],'--snapshot',a.path.stem);assert e['check']['verdict']=='landed' and not e['check']['not_checked'];e.update(after_apply=a.path.stem,before_content_sha256=b.digest(),after_content_sha256=a.digest(),changed_cells=len(actual),whole_area_cells=sum(map(len,b.chunks.values())))
                if c.name in ('knoll','forest-replant','desert-replant','cleared-land'):render(e,OUT)
                if c.name=='cleared-land':
                    doc=assembly(SITE)/'grade.ae'; frozen=doc.read_text(); post=selectors(reg,a)
                    ground=assembly(SITE)/'data/stores/earthworks/grade/ground.aeground'; saved=ground.rename(SITE/'grade.ground')
                    try: missing=solve('grade','earthworks','earthwork',post,'matching accepted intact-ground store unavailable')
                    finally: saved.rename(ground)
                    doc.write_text(frozen.replace('clear = all','clear = changed'))
                    try:
                        revised=solve('grade','earthworks','earthwork',post)
                        e['switch_back']={'missing_store':missing['report'],'restoration_proposed':revised['report'],'restoration_applied':False}
                    finally: doc.write_text(frozen)
            finally:e['rollback']=ae('rollback',e['apply']['receipt_id'],*TARGET)
            r=capture(c);assert not r.diff(b);e.update(after_rollback=r.path.stem,restored_content_sha256=r.digest())
    finally:
        for staged in (built,setup):
            if staged:
                e['fixture_rollback']=ae('rollback',staged['receipt_id'],*TARGET);r=capture(c);assert not r.diff(initial);e['original_content_restored']=r.digest()
    (OUT/(c.name+'.json')).write_text(json.dumps(e,indent=2,sort_keys=True)+'\n');return dest,e

def main():
    p=argparse.ArgumentParser();p.add_argument('cases',nargs='*');names=p.parse_args().cases;assert set(names)<={c.name for c in CASES};profile=json.loads(PROFILE.read_bytes());assert list(profile)==['earthworks-hills'] and profile['earthworks-hills']['sites']==[str(SITE)] and profile['earthworks-hills']['sandbox'] is True and profile['earthworks-hills']['port']==28756
    OUT.mkdir(parents=True,exist_ok=True)
    for c in CASES:
        if names and c.name not in names:continue
        try:dest,e=execute(c)
        finally:archive_ledger()
        shutil.move(SITE,dest);print(c.name,e['report'],flush=True)
if __name__=='__main__':main()
