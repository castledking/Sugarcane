#!/usr/bin/env python3
"""A 26.4.1 startup test with an open plugin, a disabled dependency and a surviving provider."""
import argparse
import asyncio
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "region-tests"))
from run import JAVA, PROPERTIES, check_version, configure_workers, digest, require

READER = """
    @Override public void onEnable() {
        var manager = getServer().getPluginManager();
        var retired = manager.getPlugin("Retiring");
        var active = manager.getPlugin("Surviving");
        if (retired == null || active == null || !retired.isEnabled() || !active.isEnabled()
                || !manager.isPluginEnabled("SharedAccess")) throw new AssertionError("load order");
        manager.disablePlugin(retired);
        if (retired.isEnabled()) throw new AssertionError("still enabled");
        try {
            Class.forName("test.NoSuchClass", false, getClassLoader());
            throw new AssertionError("unexpected class");
        } catch (ClassNotFoundException expected) {
            getLogger().info("MISSING_OK");
        }
        try {
            if (Class.forName("test.Surviving", false, getClassLoader()) != active.getClass())
                throw new AssertionError("wrong provider");
            getLogger().info("PROVIDER_OK");
        } catch (ClassNotFoundException failure) {
            throw new AssertionError(failure);
        }
    }
"""


def plugins(out):
    classes = out / "fixtures"
    classes.mkdir()
    files = []
    descriptions = {
        "SharedAccess": ("paper-plugin.yml", "has-open-classloader: true\n"),
        "Retiring": ("plugin.yml", "depend: [SharedAccess]\n"),
        "Surviving": ("plugin.yml", "depend: [Retiring]\n"),
        "LookupProbe": ("paper-plugin.yml", "dependencies:\n  server:\n"
                        "    Retiring: {load: BEFORE, required: true, join-classpath: true}\n"
                        "    Surviving: {load: BEFORE, required: true, join-classpath: true}\n"),
    }
    for name in descriptions:
        file = classes / (name + ".java")
        file.write_text("package test;\npublic final class " + name + " extends org.bukkit.plugin.java.JavaPlugin {"
                        + (READER if name == "LookupProbe" else "") + "}\n")
        files.append(file)
    cp = os.pathsep.join(str(p) for p in (out / "libraries").rglob("*.jar"))
    subprocess.run(["javac", "-proc:none", "-cp", cp, "-d", classes, *files], check=True)
    for name, (metadata, extra) in descriptions.items():
        with ZipFile(out / "plugins" / (name + ".jar"), "x") as jar:
            jar.writestr(metadata, f"name: {name}\nversion: '1'\nmain: test.{name}\n"
                         "api-version: '26.4.1'\nfolia-supported: true\n" + extra)
            jar.write(classes / "test" / (name + ".class"), "test/" + name + ".class")


async def main(args):
    require({name for _, name in socket.if_nameindex()} == {"lo"}, "use a loopback-only namespace")
    out, server = args.out, args.server
    check_version(server, args.mojang)
    require("eula=true" in args.eula.read_text().splitlines(), "supply an accepted EULA")
    out.mkdir(mode=0o700, exist_ok=False)
    configure_workers(out)
    (out / "plugins").mkdir()
    (out / "cache").mkdir()
    shutil.copyfile(args.mojang, out / "cache/mojang_26.4.1.jar")
    shutil.copyfile(args.eula, out / "eula.txt")
    (out / "server.properties").write_text(PROPERTIES + "white-list=true\n")
    subprocess.run([*JAVA, "-Dpaperclip.patchonly=true", "-jar", server], check=True, cwd=out, timeout=180)
    plugins(out)
    proc = await asyncio.create_subprocess_exec(*JAVA, "-jar", server, "nogui", cwd=out,
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT)
    try:
        with (out / "console.log").open("wb") as log:
            async with asyncio.timeout(120):
                async for line in proc.stdout:
                    log.write(line)
                    if b"Done (" in line and b"For help" in line:
                        proc.stdin.write(b"stop\n")
                        await proc.stdin.drain()
                await proc.wait()
    finally:
        if proc.returncode is None:
            proc.kill()
            await proc.wait()
    text = (out / "console.log").read_text()
    result = dict(server_sha256=digest(server), exit=proc.returncode,
                  disabled="[Retiring] Disabling Retiring" in text,
                  closed="The plugin classloader for Retiring has thrown a zip file error" in text,
                  missing="[LookupProbe] MISSING_OK" in text, provider="[LookupProbe] PROVIDER_OK" in text)
    (out / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(result)
    require(result["exit"] == 0 and result["disabled"] and "Done (" in text, "incomplete run")
    if args.expect_failure:
        require(result["closed"] and not result["missing"] and not result["provider"], "missing regression")
    else:
        require(result["missing"] and result["provider"] and not result["closed"], "dependency lookup failed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("server", "mojang", "eula", "out"):
        parser.add_argument(arg, type=lambda s: Path(s).resolve())
    parser.add_argument("--expect-failure", action="store_true")
    asyncio.run(main(parser.parse_args()))
