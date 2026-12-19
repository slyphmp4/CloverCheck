"""Start isolated Minecraft servers and check the same CloverCheck JAR on every version."""
import asyncio
import re
import sqlite3
import sys
import time
import uuid
from contextlib import closing
from pathlib import Path

from check_clients import PROTOCOLS, exercise

FAILURE = re.compile(
    r"Error occurred while (?:enabling|disabling|loading) CloverCheck|Could not load.*CloverCheck|"
    r"(?:NoClassDefFound|NoSuchMethod|AbstractMethod|Linkage)Error|Could not pass event .* to CloverCheck|"
    r"CloverCheck.*(?:generated an exception|startup stopped|could not apply|is unavailable|failed to)|"
    r"Failed to (?:persist|initialize|close) CloverCheck|[Ee]xception executing command .*check|"
    r"\[CloverCheck\].*event=INTERNAL_ERROR", re.I)


async def boot(root, version, jar, restart=False):
    plugin_version = jar.stem.split("-")[1]
    server = await asyncio.create_subprocess_exec(
        "java", "-Xms512M", "-Xmx2G", "-jar", "server.jar", "nogui", cwd=root,
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.STDOUT, limit=1024 * 1024)
    seen = []
    changed = asyncio.Event()

    async def read_console():
        with (root / f"smoke-{int(restart)}.log").open("wb") as log:
            async for data in server.stdout:
                log.write(data)
                line = data.decode(errors="replace").strip()
                print(line)
                seen.append(line)
                changed.set()
        changed.set()

    async def expect(marker, start=0, timeout=30):
        async with asyncio.timeout(timeout):
            while True:
                changed.clear()
                errors = [line for line in seen if FAILURE.search(line)]
                if errors or reader.done():
                    raise AssertionError((marker, errors))
                if any(marker in line for line in seen[start:]):
                    return
                await changed.wait()

    async def command(text, marker):
        before = len(seen)
        server.stdin.write((text + "\n").encode())
        await server.stdin.drain()
        await expect(marker, before)

    reader = asyncio.create_task(read_console())
    try:
        await expect(f"Enabling CloverCheck v{plugin_version}", timeout=260)
        await expect("Done (", timeout=100)
        await expect("Protection listener registration: move=true, inventory=true, interact=true")
        restored = int(restart)
        await expect(f"CloverCheck initialized with {restored} persisted active session")
        await command("check reload", "успешно перезагружен")
        if not restored:
            await command("check list", "проверок сейчас нет")
        elif version not in PROTOCOLS:
            await command("check status Fixture", "restore_probe")
            await command("check clean Fixture", "CLEAN")
            await command("check history Fixture", "CLEAN")
        if version in PROTOCOLS:
            config = root / "plugins/CloverCheck/config.yml"
            await asyncio.wait_for(exercise(version, restart, plugin_version == "1.1.1", config), timeout=95)
            if restart:
                await expect("CC_CONFIRMED_CloverTwo")
                await expect("CC_LEFT_CloverTwo")
                await command("check history CloverTwo", "CONFESSED")
                for marker in ("CC_CONFIRMED_CloverTwo", "CC_LEFT_CloverTwo"):
                    assert sum(marker in line for line in seen) == 1
            else:
                await expect("event=PLAYER_QUIT")
        server.stdin.write(b"stop\n")
        await server.stdin.drain()
        await asyncio.wait_for(reader, 60)
        assert await asyncio.wait_for(server.wait(), 10) == 0
        assert any(f"Disabling CloverCheck v{plugin_version}" in line for line in seen)
        assert not [line for line in seen if FAILURE.search(line)]
        print("PASS", version, plugin_version, "restart" if restart else "first boot")
    finally:
        if server.returncode is None:
            server.kill()
        await server.wait()
        await reader


def seed_offline_session(db):
    now = int(time.time() * 1000)
    with closing(sqlite3.connect(db)) as conn:
        conn.execute("""INSERT INTO checks
            (id, player_uuid, player_name, moderator_name, started_at, deadline_at,
             reason, state, comment, disconnect_flag, disconnected_at, updated_at)
            VALUES (?, ?, 'Fixture', 'CONSOLE', ?, ?, 'restore_probe', 'DISCONNECTED', '', 1, ?, ?)""",
            (str(uuid.uuid4()), str(uuid.uuid4()), now, now + 900000, now, now))
        conn.commit()


def verify(db, version, restart):
    with closing(sqlite3.connect(f"file:{db}?mode=ro", uri=True)) as conn:
        assert conn.execute("PRAGMA integrity_check").fetchone() == ("ok",)
        rows = conn.execute("SELECT id, reason, state, result FROM checks ORDER BY started_at").fetchall()
        if version in PROTOCOLS:
            expected = ("COMPLETED", "CONFESSED") if restart else ("DISCONNECTED", None)
            results = [("first", "COMPLETED", "CLEAN"), ("second", *expected)]
            if restart:
                results.extend([("expiry", "COMPLETED", "TIMEOUT"), ("departure", "COMPLETED", "LEFT")])
            assert [row[1:] for row in rows] == results, rows
            count = conn.execute("SELECT count(*) FROM audit_events WHERE event_type='COMMAND_EXECUTION'").fetchone()[0]
            assert count == (2 if restart else 0), count
        else:
            state = ("COMPLETED", "CLEAN") if restart else ("DISCONNECTED", None)
            assert [row[1:] for row in rows] == [("restore_probe", *state)], rows
        return [row[0] for row in rows]


async def main():
    directory, version = sys.argv[1:]
    root = Path(directory)
    plugin = root / "plugins/CloverCheck"
    previous = root / "CloverCheck-1.1.1.jar"
    settings = {file: file.read_bytes() for file in plugin.glob("*.yml")}
    assert len(settings) == 3
    dist, = (root / "plugins").glob("CloverCheck-*.jar")
    if previous.exists():
        old = dist.parent / previous.name
        staged = root / dist.name
        dist.rename(staged)
        previous.rename(old)
        await boot(root, version, old)
        old.rename(previous)
        staged.rename(dist)
    else:
        await boot(root, version, dist)
    if version not in PROTOCOLS:
        seed_offline_session(plugin / "checks.db")
    ids = verify(plugin / "checks.db", version, False)
    assert all(file.read_bytes() == original for file, original in settings.items())
    await boot(root, version, dist, restart=True)
    assert ids == verify(plugin / "checks.db", version, True)[:len(ids)]
    assert all(file.read_bytes() == original for file, original in settings.items())
    print("PASS settings, history, session IDs, SQLite integrity and audit")


if __name__ == "__main__":
    asyncio.run(main())
