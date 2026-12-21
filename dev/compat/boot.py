#!/usr/bin/env python3
"""Two-boot compatibility evidence. Fresh worlds, no player data, network or installed overrides."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from zipfile import ZipFile

import yaml

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"region-tests"))
from run import MC_SHA, PROPERTIES, digest, configure_workers

MC = {
    "26.4.1": MC_SHA,
    "26.3": "d052f14d7a173734fba553711e5b570162e2f2a313267ee31a21b975a679be64",
    "26.4": "1b7108022d738aa558ae4834cc361f9fc0082f63b9d4962f21b191866e62465d",
}
# Only the fresh test world is writable. Do not inherit credentials or proxy settings.
BOX = """bwrap --unshare-all --die-with-parent --new-session --clearenv
--ro-bind /usr /usr --symlink usr/lib /lib --symlink usr/lib /lib64 --symlink usr/bin /bin
--proc /proc --dev /dev --tmpfs /tmp --setenv PATH /usr/lib/jvm/java-25-openjdk/bin:/usr/bin
--setenv LANG C.UTF-8 --setenv HOME /lab/home --ro-bind /etc/java25-openjdk /etc/java25-openjdk
--ro-bind /etc/ca-certificates /etc/ca-certificates --ro-bind /etc/fonts /etc/fonts
--ro-bind /etc/hosts /etc/hosts --ro-bind /etc/ssl/certs /etc/ssl/certs --bind""".split()
JAVA = """java -XX:ActiveProcessorCount=6 -Xms512M -Xmx2800M -Duser.home=/lab/home
-Djava.awt.headless=true -Dterminal.ansi=false -Dterminal.jline=false -jar server.jar nogui""".split()


def describe(path):
    with ZipFile(path) as jar:
        kind = next((name for name in ("paper-plugin.yml","plugin.yml") if name in jar.namelist()),None)
        if not kind or jar.getinfo(kind).file_size>1_000_000:
            raise ValueError("Expected a Paper/Bukkit descriptor for "+path.name)
        raw=jar.read(kind)
        meta=yaml.safe_load(raw)
        # Numeric-looking versions such as 2.20 and 2026.50 must keep trailing zeros.
        version=yaml.load(raw,Loader=yaml.BaseLoader)["version"]
        if not re.fullmatch(r"[A-Za-z0-9_ .-]+",str(meta["name"])):
            raise ValueError("Unexpected plugin name")
        return {"name":str(meta["name"]), "version":str(version), "descriptor":kind,
                "sha256":digest(path), "declares_folia":meta.get("folia-supported") is True,
                "async_only_eligible":kind=="plugin.yml" and meta.get("folia-supported") is True
                    and meta.get("libraries",[]) == [] and "paper-plugin-loader" not in meta,
                # LegacyProfiles checks getLibraries().isEmpty(). Treat an explicit
                # empty list exactly like an absent list, without accepting nulls,
                # malformed values, external dependencies or custom loaders.
                "eligible":kind=="plugin.yml" and meta.get("libraries",[]) == []
                    and "folia-supported" not in meta and "paper-plugin-loader" not in meta}


def reviewed_packs():
    resource = (Path(__file__).resolve().parents[2] / "canvas-server/src/main/resources"
                / "io/papermc/paper/sugarcane/compat/reviewed-packs.properties")
    pins = {}
    for line in resource.read_text().splitlines():
        if line.startswith("#") or not line.strip():
            continue
        name, _, pin = line.partition("=")
        if name in pins or not re.fullmatch(r"[a-z0-9-]+",name) or not re.fullmatch(r"[a-f0-9]{64}",pin):
            raise ValueError("Invalid bundled pack review")
        pins[name] = pin
    return pins


def is_reviewed_pack(path, row, fingerprint):
    if row["descriptor"] != "paper-plugin.yml" or row["declares_folia"]:
        return False
    expected = reviewed_packs().get(row["name"])
    return expected is not None and fingerprint(path) == expected


def is_reviewed_economy(path, row, fingerprint):
    return (row["descriptor"] == "paper-plugin.yml" and not row["declares_folia"]
            and (row["name"], row["version"]) == ("CoinsEngine", "2.7.0")
            and fingerprint(path) == "4426d19c7b288945161dc5511b455324d6ed02731deada5b124fd7af57bd267c")


def is_reviewed_generator(path, row, fingerprint):
    return (row["descriptor"] == "paper-plugin.yml" and not row["declares_folia"]
            and (row["name"], row["version"]) == ("VoidWorld", "1.0.0")
            and fingerprint(path) == "8d2392d0454ff11f8a1ee57041d170d50baca4edde78022be15f7c460f44254e")


def is_reviewed_teams(path, row, fingerprint):
    return (row["name"] == "BetterTeams" and row["version"] == "5.1.9" and row["async_only_eligible"]
            and fingerprint(path) == "feda6a5f39ab8de62614b4e176bcb8f1a7050e91c493c7f78651ade7964787d5")


def is_reviewed_event(path, row, fingerprint):
    # Match only the explicitly reviewed versions and loader contents in LegacyProfiles.
    reviews = {
        ("GPDupeFix", "1.0.0"): "658b836a6b69a875f86d2fd5f790b8421f74d34c51a81bf8499d978a930dcecd",
        ("TradableClaimBlocks", "1.0"): "883c8d674ed19d6e678d07b340984e1c06ecfe6719e21f45c88c89f062f2327f",
    }
    pin = reviews.get((row["name"], row["version"]))
    return (pin is not None and row["descriptor"] == "plugin.yml" and row["eligible"]
            and not row["declares_folia"] and fingerprint(path) == pin)


def assess(text,meta):
    name=re.escape(meta["name"])
    run,_,stop=text.partition("Stopping server")
    enabled=bool(re.search(r"\] Enabling "+name+r"(?: v|$)",run,re.M|re.I))
    disabled=bool(re.search(r"\] Disabling "+name+r"(?: v|$)",run,re.M|re.I))
    # Some plugins leave the Bukkit container enabled while disabling the
    # service. Only accept the plugin's own, named banner before shutdown.
    inactive=bool(re.search(r"^\[[^\]\r\n]*INFO\]: "+name+r" \| Status: Disabled[ \t]*\r?$",
                            run,re.M|re.I))
    # FancyNpcs can announce self-disable without a Bukkit disable line until shutdown.
    inactive = inactive or bool(re.search(
        r"^\[[^\]\r\n]*WARN\]: \["+name+r"\] Disabling the "+name+r" plugin\.[ \t]*\r?$",
        run, re.M | re.I))
    # Minepacks reports unsupported versions in color, without a Bukkit disable line.
    if meta["name"] == "Minepacks":
        plain = re.sub(r"\x1b\[[0-9;]*m", "", run)
        inactive |= bool(re.search(
            r"^\[[^\]\r\n]*INFO\]: \[Minepacks\][ \t]+Minepacks has been disabled\.[ \t]*(?::\()?[ \t]*\r?$",
            plain, re.M))
    stopped=bool(re.search(r"\] Disabling "+name+r"(?: v|$)",stop,re.M|re.I))
    rejected=bool(re.search(r"Could not load plugin '"+name+r" v[^']+' as it is not marked as supporting Folia",run,re.I))
    failed=bool(re.search(r"Error occurred while (?:loading|enabling|disabling) "+name+r"(?: v| )",text,re.I))
    # Folia reports "Async task for ..." without a task ID. Paper can include
    # an ID between "Task" and "for". Restrict attribution to the named plugin.
    faults=bool(re.search(
        r"(?:Could not pass event .* to "+name+r" v|"
        r"(?:Plugin |\bTask(?: #\d+)? for )"+name+r" v\S+"
        r"(?: in world [^\r\n]+? at -?\d+, -?\d+)? generated an exception|"
        r"Unhandled exception executing command .* in plugin "+name+r" v\S+)",text,re.I))
    # FAWE logs some worker failures without a plugin prefix. Match the
    # command's exact plugin name or the first adapter frame of the linkage
    # error, never a later frame that happens to involve another plugin.
    if meta["name"] == "FastAsyncWorldEdit":
        faults |= bool(re.search(
            r"ERROR\]: \[com\.fastasyncworldedit\.[^\]]+\] Catching\s*$|"
            r"ERROR\]: An unexpected error while handling a FastAsyncWorldEdit command\s*$|"
            r"ERROR\]: Error occurred executing player action\r?\n"
            r"java\.lang\.NoSuchFieldError: [^\r\n]*\r?\n[ \t]+at (?:[^\r\n ]+\.jar//)?"
            r"com\.sk89q\.worldedit\.bukkit\.adapter\.impl\.fawe\.", text, re.M))
    # ItemJoin, among others, uses [Plugin_ERROR] for failures while staying enabled.
    errors=len(re.findall(r"(?:ERROR|SEVERE)\]: \["+name+r"(?:_ERROR)?\]",text,re.I))
    # Skript logs parse errors at INFO and attributes failed triggers to the script
    # in its own error dump. Require the exact bundled script, even on shutdown.
    if meta["name"] == "EssentialsLite":
        faults |= bool(re.search(
            r"^\[[^\]\r\n]*ERROR\]: #!#! Current trigger: [^\r\n]*"
            r"\(EssentialsLite/EssentialsLite\.sk, line \d+\)[ \t]*\r?$", text, re.M))
        errors += len(re.findall(
            r"^\[[^\]\r\n]*INFO\]: \[Skript\] Line \d+: \(EssentialsLite/EssentialsLite\.sk\)\r?\n"
            r"\[[^\]\r\n]*INFO\]: +Can't understand this structure:", text, re.M))
    # A failed legacy class conversion can fall back to the original bytecode and still enable.
    errors += len(re.findall(r"ERROR\]: Fatal error trying to convert "+name+r" v[^: \r\n]+:", text, re.I))
    denied=bool(re.search(r"\[SugarcaneLegacy\] "+name+r" [^\n]* denied \(",text))
    missing=bool(re.search(r"Unknown/missing dependency plugins: .* to run '"+name+r"'",text,re.I))
    if rejected:
        status="rejected-folia"
    elif missing and not enabled:
        status="missing-dependency"
    elif disabled or failed or inactive:
        status="failed-or-disabled"
    elif enabled and stopped:
        status="started-with-errors" if errors or faults or denied else "started"
    else:
        status="unconfirmed"
    result=dict(status=status,enable_attempt=enabled,early_disable=disabled,disabled_at_stop=stopped,
                lifecycle_error=failed,plugin_errors=errors,event_or_task_error=faults,owner_denied=denied)
    if inactive:
        result["reported_disabled"]=True
    return result


def boot(root,phase,jars,delay,players=False):
    log=root.parent/(phase+".log")
    cmd=BOX+[root,"/lab","--chdir","/lab"]+JAVA
    if players:
        here=Path(__file__).resolve().parent
        driver={"rtp":"rtp_players.py", "rewards":"reward_players.py"}.get(players, "stock_players.py")
        # The offline Maven resolver needs a host name resolvable inside the namespace.
        box=BOX[:-1]+["--hostname","localhost",BOX[-1]] if players=="rewards" else BOX
        cmd=box+[root,"/lab","--chdir","/lab",
                 "--ro-bind",here/driver,"/test/stock_players.py",
                 "--ro-bind",here.parent/"region-tests/client.py","/test/client.py",
                 "python3","-Bu","/test/stock_players.py",phase]+(["--"+players] if players in ("chat","menus") else [])+JAVA
    with log.open("xb") as stream, subprocess.Popen(cmd,cwd=root,stdin=subprocess.PIPE,
           stdout=stream,stderr=subprocess.STDOUT) as proc:
        try:
            limit=time.monotonic()+200
            if players:
                proc.wait(timeout=260)
            while proc.poll() is None and time.monotonic()<limit:
                if b')! For help, type "help"' in log.read_bytes():
                    time.sleep(delay)
                    break
                time.sleep(.5)
            if proc.poll() is None:
                proc.stdin.write(b"plugins\n")
                proc.stdin.flush()
                time.sleep(1)
                proc.stdin.write(b"stop\n")
                proc.stdin.flush()
                proc.wait(timeout=100)
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
    return summarize(log,proc.returncode,jars)


def summarize(log,exit_code,jars):
    text=log.read_text(errors="replace")
    match=re.search(r"\[TickRegionScheduler\] Initialized \S+ scheduler entry with (\d+) target thread",text)
    # A plugin can request shutdown during enable, before the server prints Done.
    startup = text.partition("Stopping server")[0]
    return dict(exit=exit_code,ready=')! For help, type "help"' in startup,
                stopped="Stopping server" in text,workers=int(match[1]) if match else None,
                unsafe_diagnostics=sum(text.count(msg) for msg in ("Thread failed main thread check",
                   "Unsupported in region threading","Cannot read world asynchronously","Cannot modify server settings off of the global region")),
                jar_results={j["name"]:assess(text,j) for j in jars})


def main(a, *, runner=None, player_version="26.4.1"):
    mc=digest(a.mojang)
    version=next(k for k,v in MC.items() if v==mc)
    with ZipFile(a.server) as jar:
        if jar.read("META-INF/download-context").decode().split()[0]!=mc:
            raise ValueError("Mojang jar differs from the server pin")
    if "eula=true" not in a.eula.read_text().splitlines():
        raise ValueError("Need an accepted EULA file")
    jars=[describe(path) for path in a.jars]
    if len({row["name"].lower() for row in jars})!=len(jars):
        raise ValueError("Run conflicting plugins in separate tests")
    a.out.mkdir(mode=0o700,parents=True,exist_ok=False)
    root=a.out/"world-copy"
    root.mkdir()
    for directory in ("cache","plugins","home"):
        (root/directory).mkdir()
    configure_workers(root, config_version=31 if version == "26.3" else 32)
    if a.profiles:
        if not a.region:
            raise ValueError("Only the region build accepts a compatibility profile")
        sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"legacy"))
        from fingerprint import fingerprint
        rules=a.profiles.read_text().splitlines()
        pins={row["name"]:p for row,p in zip(jars,a.jars) if row["eligible"]}
        native={row["name"]:p for row,p in zip(jars,a.jars) if row["async_only_eligible"]}
        inputs={row["name"]:(p,row) for row,p in zip(jars,a.jars)}
        selected=set()
        for rule in rules:
            name,_,value=rule.partition("=")
            if name=="admission.default" and value in ("strict","auto"):
                continue
            if name=="bridge.auraskills-fill" and name not in selected and "AuraSkills" in inputs:
                jar,meta=inputs["AuraSkills"]
                if (not meta["declares_folia"] or meta["descriptor"]!="plugin.yml" or meta["version"]!="2.4.2"
                        or value!="c1fb8cd4c5bb74d10a856493abeb1f0b5f7877cccb845081f2f8c1aabadb7148"
                        or fingerprint(jar)!=value):
                    raise ValueError("Expected the reviewed AuraSkills menu build")
                selected.add(name)
                continue
            if name=="bridge.nightcore-format" and name not in selected and "nightcore" in inputs:
                jar,meta=inputs["nightcore"]
                if (not meta["declares_folia"] or meta["descriptor"]!="paper-plugin.yml" or meta["version"]!="2.15.1"
                        or value!="edc8e5ad677f6208412859b5099ea4a0995b73ed9221743f954cc2ea266ee592"
                        or fingerprint(jar)!=value):
                    raise ValueError("Expected the reviewed native nightcore formatter")
                selected.add(name)
                continue
            if value=="deny" and name in inputs:
                continue
            if value=="reviewed" and name in inputs and name not in selected:
                if not (is_reviewed_pack(*inputs[name],fingerprint)
                        or is_reviewed_generator(*inputs[name],fingerprint)
                        or is_reviewed_economy(*inputs[name],fingerprint)
                        or is_reviewed_teams(*inputs[name],fingerprint)
                        or is_reviewed_event(*inputs[name],fingerprint)):
                    raise ValueError("Profile must pin an exact reviewed build")
                selected.add(name)
                continue
            mode,_,pin=value.partition(":")
            choices=native if mode=="async-only" else pins
            if (name in selected or name not in choices or mode not in ("owner-timers","owner-and-async","owner-and-async-worker","async-only")
                    or pin!=fingerprint(choices[name])):
                raise ValueError("Profile must uniquely pin an eligible Bukkit jar in this run")
            selected.add(name)
        if not selected:
            raise ValueError("Profile must pin a jar in this run")
        if not any(rule.startswith("admission.default=") for rule in rules):
            rules.insert(0,"admission.default=strict")
        (root/"config/sugarcane-legacy.properties").write_text("\n".join(rules)+"\n")
    elif getattr(a,"region",False) and not getattr(a,"auto",False):
        (root/"config/sugarcane-legacy.properties").write_text("admission.default=strict\n")
    players=getattr(a,"players",False)
    props=PROPERTIES.replace("server-port=0","server-port=25566")
    rtp=getattr(a,"rtp_config",None)
    if getattr(a,"rtp_no_queue",False) and not rtp:
        raise ValueError("Provide the measured BetterRTP config")
    if rtp:
        if (players or len(jars)!=1 or jars[0]["name"]!="BetterRTP" or (a.region and not a.profiles)
                or jars[0]["sha256"]!="aa85636dfd82bf53d336b67e713beb865aee4be00140f15bcfddcfecf23376b0"
                or digest(rtp)!="8fb92ecc7046ad52d82500421919f60bfcf49200df803a0ab8890b21ebe5c098"):
            raise ValueError("Use the reviewed BetterRTP 3.4.2-1 fixture alone")
        players="rtp"
        props=props.split("generator-settings=")[0].replace("minecraft:flat","minecraft:normal")
        directory=root/"plugins/BetterRTP"
        (directory/"data").mkdir(parents=True)
        cfg=rtp.read_text()
        if a.rtp_no_queue:
            cfg=cfg.replace("  Queue:\n    Enabled: true","  Queue:\n    Enabled: false")
        (directory/"config.yml").write_text(cfg)
    if players:
        if version != player_version or (runner is None and player_version != "26.4.1"):
            raise ValueError("Loopback clients must match the server protocol")
        from client import java_uuid
        (root/"whitelist.json").write_text(json.dumps([
            {"name":name,"uuid":str(java_uuid(("OfflinePlayer:"+name).encode()))}
            for name in ("FieldTest","RidgeTest",*(f"Sched{i}" for i in range(8)))]))
        props=props.replace("online-mode=true","online-mode=false")
        props+="network-compression-threshold=-1\nenforce-secure-profile=false\nwhite-list=true\nrate-limit=0\n"
    (root/"server.properties").write_text(props)
    shutil.copyfile(a.server,root/"server.jar")
    shutil.copyfile(a.mojang,root/"cache"/f"mojang_{version}.jar")
    shutil.copyfile(a.eula,root/"eula.txt")
    for path,row in zip(a.jars,jars):
        dest=root/"plugins"/path.name
        if dest.exists(): raise ValueError("Duplicate filename")
        shutil.copyfile(path,dest)
        if digest(dest)!=row["sha256"]: raise ValueError("Jar changed")
    result=dict(minecraft=version,java=25,network="isolated",plugins=jars,server=digest(a.server),
                profiles=rules if a.profiles else [],players=2 if players else 0,post_start_seconds=None if players else a.delay)
    if getattr(a,"auto",False):
        result["admission"]="auto-default"
    for phase in ("first","restart"):
        if any(digest(root/"plugins"/p.name)!=j["sha256"] for p,j in zip(a.jars,jars)):
            raise RuntimeError("Input changed before restart")
        run=(runner or boot)(root,phase,jars,a.delay,players)
        if rtp:
            observation=json.loads((root/(phase+"-rtp.json")).read_text())
            if not observation.get("origin_ok") or observation.get("connected")!=[True,True]:
                raise RuntimeError("Invalid BetterRTP player fixture")
            run["rtp"]=dict(**observation,queue_configured=not a.rtp_no_queue)
        result[phase]=run
        (a.out/"result.json").write_text(json.dumps(result,indent=2)+"\n")
        print(phase,run["ready"],run["exit"],run["workers"],{n:r["status"] for n,r in run["jar_results"].items()},flush=True)
        if not run["ready"] or run["exit"] or not run["stopped"]:
            raise RuntimeError("Incomplete boot")
        if a.region and run["workers"]!=4:
            raise RuntimeError("Expected four region workers")


if __name__=="__main__":
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ("server","mojang","eula","out"):
        parser.add_argument(name,type=lambda s:Path(s).resolve())
    parser.add_argument("--region",action="store_true")
    parser.add_argument("--players",action="store_true",help="Run the 26.4.1 stock EssentialsX and GP player scenario")
    parser.add_argument("--rtp-config",type=Path,help="Run the private two-client BetterRTP probe with its generated config")
    parser.add_argument("--rtp-no-queue",action="store_true",help="Turn off background queuing only in the disposable copy")
    parser.add_argument("--profiles",type=Path,help="Explicit jar fingerprints for a separate opt-in experiment")
    parser.add_argument("--auto",action="store_true",help="Drop-in mode: write no compatibility config at all")
    parser.add_argument("--delay",type=int,default=6)
    parser.add_argument("jars",type=lambda s:Path(s).resolve(),nargs="+")
    main(parser.parse_args())
