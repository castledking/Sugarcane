"""Check owner boundaries, cancellation and shutdown on a disposable 26.4.1 server."""
import argparse
import os
from pathlib import Path
import sys
import subprocess
import boot

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent/"legacy"))
from fingerprint import fingerprint

def check(a, chat=False):
    work=a.out
    work.mkdir(mode=0o700,parents=True,exist_ok=False)
    a.jars=[]
    rules=[]
    cp=os.pathsep.join(map(str,sorted(a.libraries.rglob("*.jar"))))
    probes = (("ChatProbe","owner-and-async"),("ChatTimers","owner-timers"),("NativeChat","async-only")) if chat else (
        ("AsyncProbe","owner-and-async"),("TimerProbe","owner-timers"),("WorkerProbe","owner-and-async-worker"),
        ("NativeAsync","async-only"),("NativeControl",None),("AsyncObserver",None))
    for name,profile in probes:
        cls="ChatProbe" if chat else "AsyncObserver" if name=="AsyncObserver" else "AsyncProbe"
        classes=work/name
        subprocess.run(["javac","-proc:none","-cp",cp,"-d",classes,HERE/(cls+".java")],check=True)
        desc=f"name: {name}\nmain: lab.{cls}\nversion: '1'\napi-version: '26.4.1'\n"
        if name.startswith("Native"):
            desc+="folia-supported: true\n"
        if name=="AsyncObserver":
            desc+="folia-supported: true\ndepend: [AsyncProbe, WorkerProbe, TimerProbe, NativeAsync, NativeControl]\n"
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
    a.players="chat" if chat else False
    boot.main(a)
    if chat:
        for phase in ("first","restart"):
            log=(a.out/(phase+".log")).read_text()
            for mark,count in (("CHAT owner FieldTest",1),("CHAT owner RidgeTest",1),
                               ("CHAT detached",2),("[NativeChat] CHAT refused",2),("[ChatTimers] CHAT refused",2)):
                if log.count(mark)!=count: raise AssertionError(mark)
            if any(k in log for k in ("Could not pass event","generated an exception","AssertionError","Thread failed")):
                raise AssertionError("chat probe failure")
        print("PASS chat handoff, profile isolation and nested task checks")
        return
    # The normal runner rejects invalid rules before launch. Write two negative
    # controls in this disposable world to check the server's independent guard.
    root = a.out/"world-copy"
    extra = root/"plugins/UnmarkedAsync.jar"
    classes = work/"TimerProbe"
    desc = (classes/"plugin.yml").read_text().replace("name: TimerProbe","name: UnmarkedAsync")
    (classes/"plugin.yml").write_text(desc)
    subprocess.run(["jar","--create","--file",extra,"--date=2026-01-01T00:00:00Z","-C",classes,"."],check=True)
    with (root/"config/sugarcane-legacy.properties").open("a") as config:
        config.write("NativeControl=async-only:"+"0"*64+"\n")
        config.write("UnmarkedAsync=async-only:"+fingerprint(extra)+"\n")
    negative = boot.boot(root,"invalid",[boot.describe(p) for p in a.jars+[extra]],a.delay)
    if (not negative["ready"] or negative["exit"] or not negative["stopped"] or negative["workers"]!=4
            or negative["jar_results"]["UnmarkedAsync"]["status"]!="rejected-folia"
            or negative["jar_results"]["NativeControl"]["status"]!="started"
            or "Denied NativeControl. Jar fingerprint mismatch" not in (a.out/"invalid.log").read_text()):
        raise AssertionError("invalid async profile changed admission")
    for phase in ("first","restart","invalid"):
        log=(a.out/(phase+".log")).read_text()
        for mark in ("worker default denied","worker async only","worker foreign caller denied","armed WorkerProbe",
                     "worker BukkitRunnable","worker foreign wrapper denied",
                     "worker pre-enable denied","worker cancel all",
                     "old profile denied","immediate and owner boundaries","nested","repeat cancelled",
                     "synchronous owner preserved","foreign denied","disable cleanup",
                     "native unchanged","native async only","armed AsyncProbe","armed NativeAsync"):
            if log.count("PROBE "+mark)!=1: raise AssertionError(mark)
        for name in ("AsyncProbe","NativeAsync","WorkerProbe"):
            if not log.index("Disabling "+name+" v1") < log.index("PROBE armed "+name) < log.index("PROBE disable cleanup"):
                raise AssertionError("Wrong disable order for "+name)
        if any(k in log for k in ("PROBE FAIL","Could not pass event","generated an exception","Error occurred while","AssertionError")):
            raise AssertionError("probe failure")
    print("PASS asynchronous timer, cancellation and lifecycle checks")
    a.out=work/"chat"
    check(a,chat=True)

if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for key in ("server","mojang","eula","libraries","out"):
        parser.add_argument(key,type=lambda s:Path(s).resolve())
    check(parser.parse_args())
