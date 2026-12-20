"""Hold SQLite across the old login, quit and new login. Disposable lab only."""
import asyncio
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import time

DB = Path("plugins/HMCCosmetics/database.db")
TARGET = "FieldTest"


def locked_read():
    with closing(sqlite3.connect(DB, timeout=0)) as other:
        try:
            other.execute("SELECT * FROM COSMETICDATABASE").fetchall()
        except sqlite3.OperationalError as exc:
            if exc.sqlite_errorcode == sqlite3.SQLITE_BUSY:
                return exc.sqlite_errorname
            raise
    raise RuntimeError("An independent reader got through the exclusive lock")


async def wait_for_spawn(player, joins):
    await player.connect()
    while not player.positions or player.entity is None or logs().count(TARGET + " joined the game") != joins:
        if player.task.done():
            await player.task
            raise RuntimeError("Session left before spawn")
        await asyncio.sleep(.02)


def logs():
    return Path("logs/latest.log").read_text(errors="replace")


async def connect(player, phase):
    if player.name != TARGET:
        await player.connect()
        return
    stale = type(player)(TARGET)
    sample = {}
    with closing(sqlite3.connect(DB, timeout=.4, isolation_level=None)) as db:
        if phase == "first":
            db.execute("CREATE TABLE race_writes (op TEXT, uuid TEXT, value TEXT)")
            for op in ("INSERT", "UPDATE", "DELETE"):
                ref = "OLD" if op == "DELETE" else "NEW"
                db.execute(f"""CREATE TRIGGER race_{op} AFTER {op} ON COSMETICDATABASE BEGIN
                               INSERT INTO race_writes VALUES ('{op}', {ref}.UUID, {ref}.COSMETICS); END""")
        sample["journal"] = db.execute("PRAGMA journal_mode").fetchone()[0]
        sample["writes_at_start"] = db.execute("SELECT COUNT(*) FROM race_writes").fetchone()[0]
        start = time.monotonic()
        db.execute("BEGIN EXCLUSIVE")
        print("RACE locked")
        try:
            async with asyncio.timeout(2.45):
                await wait_for_spawn(stale, 1)
                sample["first_locked"] = locked_read()
                sample["stale"] = stale.sample()
                await asyncio.sleep(.1)
                stale.close()
                await asyncio.gather(stale.task, return_exceptions=True)
                while TARGET + " left the game" not in logs():
                    await asyncio.sleep(.02)
                await wait_for_spawn(player, 2)
                await asyncio.sleep(.1)
                sample["second_locked"] = locked_read()
                sample["new_entity"] = player.entity
                sample["early_loads"] = logs().count("Run User Join for ")
                if sample["early_loads"] or player.task.done() or player.equipment:
                    raise RuntimeError("Unexpected activity before SQLite release")
        finally:
            print("RACE releasing")
            db.rollback()
            if hasattr(stale, "task") and not stale.closed:
                stale.close()
                await asyncio.gather(stale.task, return_exceptions=True)
        sample["held_ms"] = round((time.monotonic() - start) * 1000)
        Path(phase + "-race.json").write_text(json.dumps(sample, indent=2) + "\n")


def verify(world, phase, log, current, target_uid, expected):
    evidence = json.loads((world / (phase + "-race.json")).read_text())
    stale = evidence["stale"]
    if (evidence["journal"] != "delete" or not 200 <= evidence["held_ms"] < 2500
            or evidence["first_locked"] != "SQLITE_BUSY" or evidence["second_locked"] != "SQLITE_BUSY"
            or evidence["early_loads"] or evidence["writes_at_start"] != (0 if phase == "first" else 2)
            or not stale["online"] or stale["protocol"] != 777 or not stale["positions"]
            or stale["equipment"] or stale["actions"] or stale["windows"] or stale["gui"]
            or stale["entity"] == current["entity"] or current["entity"] != evidence["new_entity"]):
        raise ValueError("Incomplete delayed login test")
    if (log.count("RACE locked") != 1 or log.count("RACE releasing") != 1
            or "SQLITE_BUSY" in log or "SQLiteException" in log or "Failed to initialize cosmetics" in log):
        raise ValueError("Lock markers or asynchronous query failed")
    locked, after = log.split("RACE locked")[1].split("RACE releasing")
    uid_line = "UUID of player " + TARGET + " is " + target_uid
    if (locked.count(uid_line) != 2 or locked.count(TARGET + " joined the game") != 2
            or locked.count(TARGET + " left the game") != 1 or "Run User Join for " in locked
            or after.count("Run User Join for " + target_uid) != 1):
        raise ValueError("Expected two sessions under the lock and one successful load after release")
    for entity, section in zip((stale["entity"], current["entity"]), locked.split(TARGET + " left the game")):
        if uid_line not in section or f"logged in with entity id {entity} " not in section:
            raise ValueError("Unexpected login ordering")
    db_path = world / DB
    with closing(sqlite3.connect(db_path.as_uri() + "?mode=ro", uri=True)) as db:
        writes = db.execute("SELECT op,uuid,value FROM race_writes ORDER BY rowid").fetchall()
    goal = [("INSERT", uid, hat) for uid, hat in expected.items()]
    if len(writes) != 4 or any(sorted(writes[n:n + 2]) != sorted(goal) for n in (0, 2)):
        raise ValueError("Stale, missing or duplicate SQL write")
    offset = 0 if phase == "first" else 2
    return dict(held_ms=evidence["held_ms"], first_locked=evidence["first_locked"],
                second_locked=evidence["second_locked"], stale=stale["entity"], current=current["entity"],
                successful_loads=1, early_loads=0, writes=[list(w) for w in writes[offset:offset + 2]])
