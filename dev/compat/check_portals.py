"""Isolated 26.4.1 End portal claim regression with two connected guests and a cold restart."""
import argparse
import json
import os
from pathlib import Path
import subprocess

import boot
import yaml

HERE = Path(__file__).resolve().parent
CLIENT = Path(boot.__file__).resolve().parents[1]/"region-tests/client.py"
UPSTREAM = "83d199575808ddbab49de36990b99ed1e5549a8c4e844a9906ac30e90fe51701"
ADDON = "5129ee7d49790a0e661e5e9d7f2a6bc61cce149f44f1fcafc523cab6c4b10a46"
GP3D = "a6182b8bf3d82bc2c8c46c5b41a7ff422f61ea764ba57838d8189a1a99c8dcfc"
RULES = """GriefPrevention=owner-and-async:60ed1a49a6afeae4531f56d7462f2417f62fda624a260ea0f6c4a2b5664b6df8
GPDupeFix=reviewed
"""
DESCRIPTOR = """name: PortalProbe
version: '1.0'
main: lab.PortalProbe
api-version: '1.21'
folia-supported: true
commands:
  portalprobe: {}
"""


def require(ok, why):
    if not ok:
        raise ValueError(why)


def verify(client, phase):
    denied = "RESULT true false 2 0 true"
    partial = "RESULT false true 1 0 true"
    success = "RESULT false true 1 9 false"
    expected = [("denied",denied),("incomplete",partial),("wilderness",success),
                ("trusted",success),("revoked",denied)]
    require(client["phase"]==phase and
            [(row["case"],row["signal"]) for row in client["tests"]]==expected,
            "Check cancellation, frame, item count, portal blocks and protected block")
    require(all(row["denial"]==(row["case"] in ("denied","revoked")) for row in client["tests"]),
            "Unexpected guest feedback")


def launch(root,phase,jars,delay,players):
    java = [boot.JAVA[0],"-Dlab.portal=true",*boot.JAVA[1:]]
    flavor = "gp3d" if any(j["name"]=="GriefPrevention3D" for j in jars) else "gp"
    cmd = boot.BOX+[root,"/lab","--chdir","/lab",
          "--ro-bind",HERE/"portal_players.py","/test/driver.py",
          "--ro-bind",CLIENT,"/test/client.py","python3","-Bu","/test/driver.py",phase,flavor,*java]
    log = root.parent/(phase+".log")
    with log.open("xb") as fp:
        result = subprocess.run(cmd,cwd=root,stdout=fp,stderr=subprocess.STDOUT,timeout=265)
    report = boot.summarize(log,result.returncode,jars)
    text = log.read_text(errors="replace")
    require(not result.returncode and not report["unsafe_diagnostics"]
            and not any(w in text for w in ("Could not pass event","PORTAL_RETIRED","generated an exception",
                                            "Unhandled exception executing command","Dispatching command async")),
            "Review server, event or owner errors")
    require(all(v["status"]=="started" for v in report["jar_results"].values()),"Plugin lifecycle failure")
    client, = [json.loads(line.removeprefix("PORTAL_CLIENT ")) for line in text.splitlines()
               if line.startswith("PORTAL_CLIENT ")]
    verify(client,phase)
    claims = list((root/"plugins/GriefPreventionData/ClaimData").glob("*.yml"))
    require(len(claims)==1,"Missing or unexpected claim")
    claim = yaml.safe_load(claims[0].read_text())
    require(claim["Lesser Boundary Corner"]=="world;4099;-64;3"
            and claim["Greater Boundary Corner"]=="world;4109;320;13"
            and str(claim["Owner"])=="e3205d8c-0507-3edc-a06c-256bd61ad9ae"
            and claim["Builders"]==[],"Claim boundaries or trust changed")
    if flavor=="gp" and report["workers"]:
        require(text.count("Admitted GPDupeFix v1.0.0 using experimental EVENT_ONLY compatibility")==1,
                "Missing the reviewed event-only profile")
    report["claims"] = client
    return report


def run(a):
    os.umask(0o077)
    require(boot.digest(a.mojang)==boot.MC["26.4.1"],"Expected 26.4.1")
    if a.addon:
        require(boot.digest(a.gp)==UPSTREAM and boot.digest(a.addon)==ADDON,"Use reviewed GP and addon")
    else:
        require(boot.digest(a.gp)==GP3D,"Use the exact private GP3D build without the addon")
    work = a.out
    work.mkdir(mode=0o700)
    classes = work/"classes"
    cp = os.pathsep.join(map(str,sorted(a.libraries.rglob("*.jar"))))
    subprocess.run(["javac","-proc:none","--release","25","-cp",cp,"-d",classes,HERE/"PortalProbe.java"],check=True)
    (classes/"plugin.yml").write_text(DESCRIPTOR)
    probe = work/"PortalProbe.jar"
    subprocess.run(["jar","--create","--file",probe,"--date=2026-01-01T00:00:00Z","-C",classes,"."],check=True)
    a.profiles = None
    a.jars = [a.gp,probe]
    if a.addon:
        a.jars.append(a.addon)
        if a.region:
            a.profiles = work/"profiles.properties"
            a.profiles.write_text(RULES)
    a.players,a.delay,a.out = True,None,work/"run"
    boot.main(a,runner=launch)


if __name__=="__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for parameter in ("server","mojang","eula","libraries","out","gp"):
        cli.add_argument(parameter,type=lambda v:Path(v).resolve())
    cli.add_argument("--region",action="store_true")
    cli.add_argument("--addon",type=lambda v:Path(v).resolve())
    run(cli.parse_args())
