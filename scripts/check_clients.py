"""Three loopback-only Minecraft 26.3 and 26.4 clients for disposable, uncompressed CI servers."""
import asyncio
import io
import struct
import time
import uuid


# Clientbound play packet IDs from Minecraft's generated reports/packets.json.
PROTOCOLS = {"26.3": 777, "26.4": 778}

def varint(value):
    out = bytearray()
    while value >= 128:
        out.append(128 | (value & 127))
        value >>= 7
    return bytes(out) + bytes([value])


def string(text):
    encoded = text.encode("utf8")
    return varint(len(encoded)) + encoded


def read_id(stream):
    value = 0
    for shift in range(0, 35, 7):
        part = stream.read(1)[0]
        value |= (part & 127) << shift
        if part < 128:
            return value
    raise ValueError("Invalid packet ID")


class Client:
    def __init__(self, name, version):
        self.name = name
        self.protocol = PROTOCOLS[version]
        self.bars = set()
        self.progress = []
        self.ready = asyncio.Event()
        self.messages = []

    def send(self, packet_id, payload=b""):
        body = varint(packet_id) + payload
        self.writer.write(varint(len(body)) + body)

    async def receive(self):
        size = 0
        for shift in range(0, 35, 7):
            part = (await self.reader.readexactly(1))[0]
            size |= (part & 127) << shift
            if part < 128:
                break
        if not 0 < size <= 2097151:
            raise ValueError(f"Bad frame length {size}")
        packet = io.BytesIO(await self.reader.readexactly(size))
        return read_id(packet), packet.read()

    async def run(self):
        self.reader, self.writer = await asyncio.open_connection("127.0.0.1", 25565)
        try:
            self.send(0, varint(self.protocol) + string("localhost") + struct.pack(">H", 25565) + varint(2))
            self.send(0, string(self.name) + uuid.uuid4().bytes)
            while True:
                kind, data = await self.receive()
                if kind == 2:  # login finished
                    self.send(3)
                    self.send(2, string("minecraft:brand") + string("vanilla"))
                    self.send(0, string("en_us") + bytes([2, 0, 1, 127, 1, 0, 1, 0]))
                    break
                if kind == 6 and data == b"\x00":
                    self.send(5)
                else:
                    raise RuntimeError(f"Unexpected login packet {kind}: {data[:160]!r}")
            while True:
                kind, data = await self.receive()
                if kind == 2:
                    raise RuntimeError(f"Configuration disconnect: {data[:256]!r}")
                if kind == 15:  # request known packs
                    self.send(7, varint(0))
                elif kind in (4, 5):  # keep-alive and Fabric configuration ping
                    self.send(kind, data)
                elif kind == 3:
                    self.send(3)
                    break
            offset = 1 if self.protocol == 778 else 0
            while True:
                kind, data = await self.receive()
                if kind == 32 + offset:
                    raise RuntimeError(f"Play disconnect: {data[:256]!r}")
                if kind == 45 + offset:
                    self.send(28, data)
                elif kind == 11 + offset:
                    self.send(11, struct.pack(">f", 8.0))
                elif kind == 73 + offset:
                    # Confirm the initial absolute position, without the velocity vector.
                    pos = io.BytesIO(data)
                    teleport_id = read_id(pos)
                    xyz = pos.read(24)
                    pos.read(24)
                    rotations = pos.read(8)
                    self.send(0, varint(teleport_id) + xyz + rotations)
                    if not self.ready.is_set():
                        self.send(44)  # player loaded
                        self.ready.set()
                        print(self.name, "joined")
                elif kind == 9 + offset:
                    bar, action = data[:16], data[16]
                    if action == 0:
                        self.bars.add(bar)
                    elif action == 1:
                        self.bars.discard(bar)
                    elif action == 2 and bar in self.bars:
                        self.progress.append(struct.unpack(">f", data[17:])[0])
                elif kind - offset in (33, 66, 124):
                    self.messages.append(data)
        finally:
            self.writer.close()

    async def check_countdown(self):
        for _ in range(100):
            if len(self.progress) >= 2:
                assert len(self.bars) == 1 and 0 < self.progress[-1] < self.progress[0] <= 1, self.progress
                print("PASS countdown", self.progress)
                return
            await asyncio.sleep(0.1)
        raise AssertionError(("Missing BossBar updates", len(self.bars), self.progress))

    async def expect(self, before, expected):
        for _ in range(100):
            if any(expected.encode() in packet for packet in self.messages[before:]):
                return
            await asyncio.sleep(0.1)
        raise AssertionError((self.name, expected, self.messages[before:][-6:]))

    async def command(self, command, expected):
        before = len(self.messages)
        self.send(7, string(command))
        await self.expect(before, expected)
        print("PASS", self.name, command, expected)

    async def private_chat(self, recipient, observer, token):
        before = len(recipient.messages)
        self.send(9, string(token) + struct.pack(">qq", int(time.time() * 1000), 0) + bytes(6))
        await recipient.expect(before, token)
        await asyncio.sleep(0.4)
        assert not any(token.encode() in packet for packet in observer.messages), "Private chat leaked"
        assert sum(token.encode() in packet for packet in recipient.messages) == 1
        print("PASS private chat", self.name, recipient.name)


async def exercise(version, restart, upgrade, config):
    mod, target, observer = [Client("Clover" + suffix, version) for suffix in ("One", "Two", "Three")]
    async with asyncio.TaskGroup() as group:
        clients = [group.create_task(c.run()) for c in (mod, target, observer)]
        await asyncio.gather(mod.ready.wait(), target.ready.wait(), observer.ready.wait())
        await asyncio.sleep(1)
        await observer.command("check reload", "нет права")
        if not restart:
            await mod.command("check CloverTwo first", "вызван на проверку")
            await target.command("list", "недоступна")
            await target.command("check confess confirm", "Подтверждение истекло")
            if not upgrade:
                await target.check_countdown()
            await mod.command("check clean CloverTwo", "CLEAN")
            await asyncio.sleep(0.4)
            assert not target.bars, "BossBar still present after clean"
            await mod.command("check start CloverTwo second", "вызван на проверку")
        else:
            await target.command("check status", "second")
            await target.check_countdown()
            await target.private_chat(mod, observer, "cc_private_target")
            await mod.private_chat(target, observer, "cc_private_staff")
            await target.command("check confess confirm extra", "Используйте")
            await target.command("check confess", "Для подтверждения")
            await target.command("check confess confirm", "признание подтверждено")
            await target.command("check confess confirm", "не находитесь")
            await mod.command("check history CloverTwo", "CONFESSED")
        await asyncio.sleep(0.8)
        if restart:
            assert not target.bars, "BossBar still present after confession"
            await exercise_policies(mod, target, clients[1], config)
        for task in clients:
            task.cancel()


async def exercise_policies(mod, target, target_task, config):
    original = config.read_bytes()
    settings = original.decode().replace('policy: "NOTIFY_ONLY"', 'policy: "EXECUTE_COMMANDS"')
    settings = settings.replace("tempban %player% 7d Уход с проверки", "say CC_LEFT_%player%")
    settings = settings.replace("duration-seconds: 900", "duration-seconds: 3")
    assert "CC_LEFT_" in settings and "duration-seconds: 3" in settings and "tempban " not in settings
    try:
        config.write_bytes(settings.encode())
        await mod.command("check reload", "успешно перезагружен")
        await mod.command("check CloverTwo expiry", "вызван на проверку")
        await target.expect(0, "Время на прохождение проверки закончилось")
        await mod.command("check history CloverTwo", "TIMEOUT")
        await mod.command("check CloverTwo departure", "вызван на проверку")
        before = len(mod.messages)
        target_task.cancel()
        await mod.expect(before, "LEFT")
        await mod.command("check history CloverTwo", "LEFT")
        assert config.read_bytes() == settings.encode()
        print("PASS timeout and departure policies")
    finally:
        config.write_bytes(original)
