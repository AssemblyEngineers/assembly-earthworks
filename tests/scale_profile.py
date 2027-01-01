"""Profile the exact staged plan offline; attach only to the freshly spawned candidate JVM."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
from hills_gate import AE, SITE
from fixture_world import LOCK, assembly, declaration_files, records, state
from fixture_world import command as selecting


def clone(source,dest):
    # Use the registry, tiled snapshot and receipt ledger of this exact offline witness.
    plan_file,=(state(source)/'plans').glob('*/manifest.json')
    plan=json.loads(plan_file.read_bytes())
    registry=plan['files']['registry.json'].removeprefix('sha256:')
    snapshot=plan['info']['snapshot'].removeprefix('sha256:')
    dest.mkdir();state(dest).mkdir();assembly(dest).mkdir()
    for file in (source/LOCK,*declaration_files(source),state(source)/'format.json',assembly(source)/'grade.ae'):
        shutil.copyfile(file,dest/file.relative_to(source))
    # The bindings say which solved files were accepted.
    for folder in (assembly(source)/'data',state(source)/'components',state(source)/'bindings'):
        shutil.copytree(folder,dest/folder.relative_to(source),copy_function=os.link)
    for sub,n in [('registry',registry),('manifests',snapshot)]:
        (state(dest)/sub).mkdir();os.link(state(source)/sub/(n+'.json'),state(dest)/sub/(n+'.json'))
    (state(dest)/'snapshots').mkdir();manifest=json.loads((state(dest)/'manifests'/(snapshot+'.json')).read_bytes())
    for tile in manifest['tiles']:
        f=tile['digest']+'.json';os.link(state(source)/'snapshots'/f,state(dest)/'snapshots'/f)
    shutil.copyfile(state(source)/'protections.json',state(dest)/'protections.json')
    shutil.copytree(records(source)['receipts'],records(dest)['receipts'],copy_function=os.link)
    shutil.copytree(records(source)['ownership'],records(dest)['ownership'])
    return registry,snapshot


def profile(source,dest,threshold,histogram):
    registry,snapshot=clone(source,dest); evidence=dest/'profile';evidence.mkdir();jcmd=AE.parent/'jdk/bin/jcmd'
    command=[str(AE),'--json',*selecting(('plan','--registry',registry,'--snapshot',snapshot,'--stage','256'))]
    (evidence/'command.json').write_text(json.dumps(command))
    def diagnostic(pid,label,*args):
        with (evidence/(label+'.txt')).open('w') as out:
            rc=subprocess.run([str(jcmd),str(pid),*args],stdout=out,stderr=subprocess.STDOUT).returncode
        assert rc==0,(label,rc)
    t=time.monotonic();dump=None
    with (evidence/'rss.tsv').open('w') as samples,(evidence/'plan.ndjson').open('w') as out,(evidence/'plan.stderr').open('w') as err:
        proc=subprocess.Popen(command,cwd=dest,stdout=out,stderr=err)
        time.sleep(.4)
        diagnostic(proc.pid,'recording','JFR.start','settings=profile','dumponexit=true','filename='+str(evidence/'plan.jfr'))
        while proc.poll() is None:
            reading=subprocess.run(['ps','-o','rss=','-p',str(proc.pid)],capture_output=True,text=True)
            if not reading.stdout.strip():break
            kib=int(reading.stdout);elapsed=time.monotonic()-t;samples.write(f'{elapsed:.3f}\t{kib}\n');samples.flush()
            if kib>=threshold and dump is None:
                dump=(elapsed,kib);diagnostic(proc.pid,'threads','Thread.print')
                if histogram:diagnostic(proc.pid,'histogram','GC.class_histogram')
                else:diagnostic(proc.pid,'heap','GC.heap_dump','-all',str(evidence/'plan.hprof'))
            time.sleep(.08)
        assert proc.wait()==0
    assert dump is not None,'The requested RSS threshold was not reached; use a lower diagnostic threshold.'
    print('Captured at',dump,'(seconds, RSS KiB);',evidence,flush=True)


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--source',type=Path,default=SITE);p.add_argument('--dest',type=Path,required=True);p.add_argument('--rss-kib',type=int,default=8000000);p.add_argument('--histogram',action='store_true');a=p.parse_args()
    profile(a.source.resolve(),a.dest.resolve(),a.rss_kib,a.histogram)
