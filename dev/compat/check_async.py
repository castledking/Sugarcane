"""Check owner boundaries, cancellation and shutdown on a disposable 26.4 server."""
import argparse
import os
from pathlib import Path
import sys
import subprocess
import boot

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent/"legacy"))
from fingerprint import fingerprint

def check(a):
    work=a.out
    work.mkdir(mode=0o700,parents=True,exist_ok=False)
    a.jars=[]
    rules=[]
    cp=os.pathsep.join(map(str,sorted(a.libraries.rglob("*.jar"))))
    for name,profile in (("AsyncProbe","owner-and-async"),("TimerProbe","owner-timers"),("AsyncObserver",None)):
        cls="AsyncProbe" if profile else "AsyncObserver"
        classes=work/name
        subprocess.run(["javac","-proc:none","-cp",cp,"-d",classes,HERE/(cls+".java")],check=True)
        desc=f"name: {name}\nmain: lab.{cls}\nversion: '1'\napi-version: '26.4'\n"
        if not profile:
            desc+="folia-supported: true\ndepend: [AsyncProbe, TimerProbe]\n"
        (classes/"plugin.yml").write_text(desc)
        jar=work/(name+".jar")
        subprocess.run(["jar","--create","--file",jar,"--date=2026-01-01T00:00:00Z","-C",classes,"."],check=True)
        a.jars.append(jar)
        if profile: rules.append(name+"="+profile+":"+fingerprint(jar))
    a.profiles=work/"profiles.properties"
    a.profiles.write_text("\n".join(rules)+"\n")
    a.out=work/"run"
    a.region=True
    a.delay=7
    boot.main(a)
    for phase in ("first","restart"):
        log=(a.out/(phase+".log")).read_text()
        for mark in ("old profile denied","immediate and owner boundaries","nested","repeat cancelled",
                     "synchronous owner preserved","foreign denied","disable cleanup"):
            if log.count("PROBE "+mark)!=1: raise AssertionError(mark)
        if any(k in log for k in ("PROBE FAIL","generated an exception","Error occurred while","AssertionError")):
            raise AssertionError("probe failure")
    print("PASS asynchronous timer, cancellation and lifecycle checks")

if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for key in ("server","mojang","eula","libraries","out"):
        parser.add_argument(key,type=lambda s:Path(s).resolve())
    check(parser.parse_args())
