"""Compare one supplied native Bukkit listener on a disposable cross-region player transfer."""
from argparse import ArgumentParser
import json
import os
from pathlib import Path
import re
import subprocess
import boot
from check_teleport import HERE, launch, require, fingerprint


def phase_run(root,phase,jars,delay,players):
    config=root/"config/sugarcane-legacy.properties"
    if phase=="first":
        target=root/"plugins"/a.plugin.name
        name=boot.describe(target)["name"]
        rule="bridge.player-teleport-veto=true\n"
        if a.mode!="off":
            pin=fingerprint(target) if a.mode=="on" else "0"*64
            rule+="bridge.teleport-materials."+name+"="+pin+"\n"
        config.write_text(rule)
    report,text=launch(root,phase,jars)
    observed=[json.loads(row[16:]) for row in text.splitlines() if row.startswith("MATERIAL_CLIENT ")]
    require(report["exit"]==0 and len(observed)==1,"Missing client observation")
    report["transfer"]=dict(client_arrived=observed[0]["arrival"],
        server_arrived="PROBE transfer outcome=true arrived=true vetoes=1 exception=false" in text,
        dispatch=re.findall(r"Teleport material dispatch reads=(\d+) failed=(\w+) allowed=(\w+)",text),
        listener_errors=text.count("Could not pass event PlayerTeleportEvent"),
        unowned_reads=text.count("Thread failed main thread check: Cannot read world asynchronously"),
        enabled=text.count("Enabled destination material snapshots for "),
        rejected=text.count("Denied destination snapshot profile for "))
    print(phase,report["transfer"],flush=True)
    return report


if __name__=="__main__":
    os.umask(0o077)
    parser=ArgumentParser(description=__doc__)
    parser.add_argument("mode",choices=["on","off","mismatch"])
    for name in ("server","mojang","eula","libraries","out","plugin"):
        parser.add_argument(name,type=lambda p:Path(p).resolve())
    parser.add_argument("dependencies",type=Path,nargs="*")
    a=parser.parse_args()
    require(boot.describe(a.plugin)["declares_folia"],"Requires a native reader")
    a.out.mkdir(mode=0o700)
    cp=os.pathsep.join(map(str,sorted(a.libraries.rglob("*.jar"))))
    classes=a.out/"classes"
    subprocess.run(["javac","-proc:none","-cp",cp,"-d",classes,HERE/"TransferCheck.java"],check=True)
    (classes/"plugin.yml").write_text("name: TransferCheck\nmain: lab.TransferCheck\nversion: '1'\n"
                                     "folia-supported: true\napi-version: '26.4.1'\n")
    jar=a.out/"TransferCheck.jar"
    subprocess.run(["jar","--create","--file",jar,"--date=2026-01-01T00:00:00Z","-C",classes,"."],check=True)
    a.jars=[jar,a.plugin,*a.dependencies]
    a.region,a.players,a.profiles,a.delay=True,True,None,None
    a.out=a.out/"run"
    boot.main(a,runner=phase_run)
