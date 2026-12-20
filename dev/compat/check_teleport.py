"""Exercise real API transfers on four region workers with two native synthetic listeners."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import boot

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent/"legacy"))
from fingerprint import fingerprint


def require(ok,message):
    if not ok:
        raise ValueError(message)


def launch(root,phase,jars):
    args=boot.JAVA.copy()
    args[1:1]=["-Dlab.teleport=true","-Dsugarcane.traceTeleportMaterials=true",
               "-Dlab.restart="+str(phase=="restart").lower()]
    cmd=boot.BOX+[root,"/lab","--chdir","/lab","--ro-bind",HERE/"teleport_player.py","/test/driver.py",
          "--ro-bind",HERE.parent/"region-tests/client.py","/test/client.py",
          "python3","-Bu","/test/driver.py",phase,*args]
    log=root.parent/(phase+".log")
    with log.open("xb") as fp:
        result=subprocess.run(cmd,cwd=root,stdout=fp,stderr=subprocess.STDOUT,timeout=265)
    report=boot.summarize(log,result.returncode,jars)
    text=log.read_text(errors="replace")
    return report,text


def phase_run(root,phase,jars,delay,players):
    config=root/"config/sugarcane-legacy.properties"
    if phase=="first":
        pin=fingerprint(root/"plugins/PinnedProbe.jar")
        config.write_text("bridge.player-teleport-veto=true\nbridge.teleport-materials.PinnedProbe="+pin+"\n")
    report,text=launch(root,phase,jars)
    require(report["exit"]==0 and "PROBE_FAILURE" not in text,"Review transfer fixture")
    for name in ("local true","native false","redirect false","veto false","rewrite false","fault false",
                 "changed false","move true"):
        require(text.count("PROBE completed "+name)==1,name)
    for name in ("nested","blockdata","outside","write"):
        require(text.count("PROBE denied "+name)==1,name)
    require(text.count("PROBE denied unregistered")==5,"Listener isolation")
    require(text.count("PROBE retired false")==1,"Player did not retire")
    require(text.count("Could not pass event")==1 and "deliberate pinned listener failure" in text,
            "Unexpected plugin failure")
    require(text.count("Teleport material dispatch reads=1 failed=true allowed=false")==1,"Listener failure")
    rows=[json.loads(s.split("MATERIAL_CLIENT ",1)[1]) for s in text.splitlines() if s.startswith("MATERIAL_CLIENT ")]
    require(len(rows)==1 and rows[0]["arrival"],"Missing arrival")
    report["probe"]=rows[0]
    return report


def main(a):
    os.umask(0o077)
    work=a.out
    work.mkdir(mode=0o700)
    classes=work/"classes"
    cp=os.pathsep.join(map(str,sorted(a.libraries.rglob("*.jar"))))
    subprocess.run(["javac","-proc:none","-cp",cp,"-d",classes,HERE/"TeleportProbe.java"],check=True)
    a.jars=[]
    for name in ("PinnedProbe","OtherProbe"):
        target=work/(name+".jar")
        (classes/"plugin.yml").write_text(f"name: {name}\nmain: lab.TeleportProbe\nversion: '1'\n"
                                         "folia-supported: true\napi-version: '26.4.1'\n")
        subprocess.run(["jar","--create","--file",target,"--date=2026-01-01T00:00:00Z","-C",classes,"."],check=True)
        a.jars.append(target)
    a.region,a.players,a.profiles,a.delay=True,True,None,None
    a.out=work/"run"
    boot.main(a,runner=phase_run)
    print("PASS teleport snapshot integration, expected listener failure and denied accesses")


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ("server","mojang","eula","libraries","out"):
        parser.add_argument(name,type=lambda p:Path(p).resolve())
    main(parser.parse_args())
