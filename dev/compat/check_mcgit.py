"""Exercise one approved McGit build on fresh, isolated 26.4.1 worlds with a private file remote."""
import argparse
from functools import partial
import os
from pathlib import Path
import subprocess
import time
from zipfile import ZipFile

import boot

PIN="c5be24eafa1f294005848aac5b0bf83c7d1d750354f038ecf08fc3357196f5ac"
BRANCH="servers/test"
FILE="plugins/Probe/config.yml"
SECRET="mcgit-test-only-44217"


def require(condition,msg):
    if not condition:
        raise ValueError(msg)


def run(root,phase,jars,delay,players,*,mode):
    first=phase=="first"
    remote=root.parent/"local.git"
    if first:
        remote.mkdir()
        data=root/"plugins/McGit"
        data.mkdir()
        (root/"plugins/Probe").mkdir()
        with ZipFile(next((root/"plugins").glob("*.jar"))) as z:
            cfg=z.read("config.template.yml").decode()
        for old,new in [('  url: ""','  url: "file:///remote"'),('  branch: "servers/default"','  branch: "'+BRANCH+'"'),
                        ('\n  enabled: true\n','\n  enabled: false\n')]:
            require(cfg.count(old)==1,"Review config entry")
            cfg=cfg.replace(old,new)
        if mode=="offline":
            cfg=cfg.replace("  auto-push: true","  auto-push: false")
        if mode=="push":
            (data/"token.local").write_text("mcgit-fixture-only-never-a-credential\n")
        (data/"mcgit.yml").write_text(cfg)
    def sample(label):
        (root/FILE).write_text("stage: "+label+"\npassword: "+SECRET+"\n")
    sample(phase)
    cmd=boot.BOX+[root,"/lab","--bind",remote,"/remote","--chdir","/lab","--hostname","mcgit-test"]
    def git(*args,bare=False,optional=False):
        result=subprocess.run(cmd+["git","-C","/remote" if bare else "/lab",*args],
                              capture_output=True,timeout=12,text=True)
        if result.returncode and optional:
            return ""
        require(not result.returncode,"Git observation failed")
        return result.stdout.strip()
    if first:
        git("init","--bare",bare=True)
    log=root.parent/(phase+".log")
    def wait_for(pred,timeout=9):
        limit=time.monotonic()+timeout
        while time.monotonic()<limit and proc.poll() is None:
            if pred():
                return True
            time.sleep(.35)
        return False
    def send(line):
        proc.stdin.write(line.encode()+b"\n")
        proc.stdin.flush()
    ref="refs/heads/"+BRANCH
    def observe(rev,label=phase):
        blob=git("show",rev+":"+FILE,optional=True)
        return dict(saved=("stage: "+label) in blob.splitlines(),redacted="password: ********" in blob.splitlines() and SECRET not in blob)
    with log.open("xb") as out,subprocess.Popen(cmd+boot.JAVA,stdin=subprocess.PIPE,
                                                 stdout=out,stderr=subprocess.STDOUT) as proc:
        try:
            require(wait_for(lambda:b')! For help, type "help"' in log.read_bytes(),200),"Boot timeout")
            time.sleep(2)
            send("mcgit status")
            time.sleep(1)
            send("mcgit commit -m lab-"+phase)
            wait_for(lambda:observe(ref)["saved"],12)
            time.sleep(1)
            manual=observe(ref)
            send("mcgit last")
            send("mcgit log")
            if first:
                send("mcgit tree tag lab-first")
                time.sleep(2)
            else:
                send("mcgit tree restore lab-first")
                time.sleep(3)
            untouched=(root/FILE).read_text()=="stage: "+phase+"\npassword: "+SECRET+"\n"
            send("mcgit reload")
            time.sleep(2)
            send("mcgit doctor")
            time.sleep(1)
            sample("shutdown-"+phase)
            send("stop")
            proc.wait(timeout=100)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    summary=boot.summarize(log,proc.returncode,jars)
    restored=list(root.glob("backups/restore-*/"+FILE))
    text=log.read_text(errors="replace")
    final=git("rev-parse","--verify",ref,optional=True)
    pushed=git("rev-parse","--verify",ref,optional=True,bare=True)
    files=git("ls-tree","-r","--name-only",ref,optional=True).splitlines()
    summary["mcgit"]=dict(mode=mode,manual=manual,shutdown=observe(ref,"shutdown-"+phase),
        backup_errors=text.lower().count("backup failed"),
        reloaded="[McGit] McGit reloaded." in text,doctor="[McGit] Repository health:" in text,
        remote_matches=bool(final) and final==pushed,remote_empty=not pushed,
        tagged=observe("refs/tags/lab-first","first"),
        stored_files=len(files),excluded=bool(files) and not any(
            f.endswith((".jar","token.local","secrets.local.yml")) or f.startswith(("world/","backups/")) for f in files),
        commits=int(git("rev-list","--count",ref)) if final else 0,
        restored_first=None if first else len(restored)==1 and not restored[0].is_symlink()
            and restored[0].read_text().splitlines()==["stage: first","password: ********"],
        live_untouched=untouched)
    check(summary,phase,mode)
    return summary


def check(summary,phase,mode):
    info=summary["mcgit"]
    receipt={"saved":True,"redacted":True}
    require(summary["exit"]==0 and summary["ready"] and summary["stopped"] and
            not summary["unsafe_diagnostics"] and summary["jar_results"]["McGit"]["status"]=="started",
            "Inspect plugin lifecycle")
    require(info["mode"]==mode and info["manual"]==info["shutdown"]==info["tagged"]==receipt and
            info["commits"]==(2 if phase=="first" else 4),"Missing or unredacted commit")
    require(info["doctor"] and info["reloaded"] and info["excluded"] and info["live_untouched"]
            and info["restored_first"] is (None if phase=="first" else True),"Check restore and settings")
    require(info["remote_matches"]==(mode=="push") and info["remote_empty"]==(mode!="push") and
            (info["backup_errors"]>0)==(mode=="missing"),"Unexpected repository or push result")


if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for k in ("server","mojang","eula","out","plugin"):
        parser.add_argument(k,type=lambda p:Path(p).resolve())
    parser.add_argument("--region",action="store_true")
    parser.add_argument("--mode",choices=("offline","push","missing"),required=True)
    a=parser.parse_args()
    require(boot.digest(a.plugin)==PIN and boot.digest(a.mojang)==boot.MC["26.4.1"],"Review inputs")
    a.profiles=None
    a.jars=[a.plugin]
    a.delay=None
    boot.main(a,runner=partial(run,mode=a.mode))
