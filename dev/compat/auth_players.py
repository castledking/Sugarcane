"""Exercise the default pre-join forms with two disposable loopback players."""
import asyncio
import json
from pathlib import Path
import secrets
import sys

from client import string, var
import stock_players
from stock_players import Visitor


def nbt_string(text):
    raw = text.encode("ascii")
    return len(raw).to_bytes(2, "big") + raw


class Subject(Visitor):
    def __init__(self, name, action, fields):
        super().__init__(name)
        self.action = "authme:prejoin-" + action
        self.fields = fields
        self.submitted = False

    def show_dialog(self, data):
        if self.submitted or nbt_string(self.action) not in data:
            raise ValueError("Unexpected AuthMe dialog")
        payload = bytearray(b"\x0a")  # Unnamed NBT compound in a configuration custom click.
        for key, value in self.fields.items():
            if nbt_string(key) not in data:
                raise ValueError("Missing dialog field")
            payload += b"\x08" + nbt_string(key) + nbt_string(value)
        payload += b"\0"
        self.send(8, string(self.action) + var(len(payload)) + payload)
        self.submitted = True


async def exercise(server, phase):
    # Only used inside the private network namespace. No console or command arguments.
    local = Path("local-test-input")
    if phase == "first":
        local.write_text("Aa3" + secrets.token_hex(10))
    secret = local.read_text()
    if phase == "first":
        member = Subject("FieldTest", "register/submit", dict(password=secret, confirm=secret))
    else:
        member = Subject("FieldTest", "login/submit", dict(password=secret))
    guest = Subject("RidgeTest", "register/cancel", {})
    players = [member, guest]
    results = {}

    async def test_access(key):
        replies = await asyncio.gather(*(p.command("checkaccess") for p in players))
        results[key] = [[s for _, s in group if "Probe-access-" in s] for group in replies]

    try:
        for p in players:
            await p.connect()
            async with asyncio.timeout(18):
                while not p.positions:
                    if p.task.done():
                        await p.task
                        raise RuntimeError("Disconnected before spawn")
                    await asyncio.sleep(.1)
            await asyncio.sleep(1)
        results["dialogs"] = [p.action if p.submitted else None for p in players]
        await test_access("member")
        results["unknown"] = any("isn't registered!" in msg for _, msg in member.messages)
        if phase != "first" or not explicit:
            await member.command("logout")
            await asyncio.sleep(1)
            await test_access("logged_out")
        results["connected"] = [not p.task.done() for p in players]
        Path(phase + "-access.json").write_text(json.dumps(results, indent=2))
    finally:
        for p in players:
            if hasattr(p, "task"):
                p.close()
                await asyncio.gather(p.task, return_exceptions=True)
        await asyncio.sleep(1)


if __name__ == "__main__":
    explicit = sys.argv[2] == "--explicit"
    if explicit:
        del sys.argv[2]
    stock_players.exercise = exercise
    sys.exit(asyncio.run(stock_players.main()))
