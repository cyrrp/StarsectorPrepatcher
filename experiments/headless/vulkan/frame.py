"""Pack a committed RC10 scene for the independent offscreen Vulkan probe."""
import argparse
from collections import deque
import math
from pathlib import Path
import random
import struct
import subprocess
import zlib
from capture import CapturedAtlas, Surface
import exhaust
import legacy_magic


# ARC records describe the initial discharge. There is no persistent arc ID or death event.
ARC_SECONDS = .18
MAX_ARCS = 256


def snapshots(path, *, only=None, magic=False, contrails=True):
    """Yield committed (tick, snapshot) pairs in one pass. No clock or render cadence input."""
    assets, splinters, effects = {}, {}, []
    timeline = legacy_magic.Timeline() if magic else None
    trails = None
    arcs = deque(maxlen=MAX_ARCS)
    active = None
    expected = 0
    with path.open(encoding="utf-8") as scene:
        if scene.readline().split()[:3] != ["SCENE", "1", "1"]:
            raise ValueError("Expected SCENE 1 with seed format 1")
        for line in scene:
            row = line.rstrip("\r\n").split("\t")
            tag = row[0]
            if tag == "TICK":
                if active is not None or int(row[1]) != expected:
                    raise ValueError("Interrupted or unordered tick")
                active, time = expected, float(row[2])
                objects, events = [], []
            elif active is None:
                raise ValueError("Missing TICK")
            elif tag == "END":
                if int(row[1]) != active or int(row[2]) != len(events):
                    raise ValueError("Invalid commit")
                effects = [(at, e) for at, e in effects if time - at < 4]
                while arcs and time - arcs[0][0] >= ARC_SECONDS:
                    arcs.popleft()
                # CombatEngine.advanceInner advances old trails before advancing entities.
                # Engine-slot points emitted by those entities start at age zero.
                if trails is not None:
                    trails.advance(time)
                for event in events:
                    ship, kind = event[2], event[5]
                    if kind == "SPLINTER":
                        # The server groups timers and emits one DROP when the last marker is removed.
                        splinters.setdefault(ship, []).append(tuple(map(float, event[6:12])))
                    elif kind == "DROP":
                        splinters.pop(ship, None)
                    elif kind in ("DEBRIS", "BURST", "TRAIL", "JET", "IMPACT"):
                        effects.append((time, event))
                    elif kind == "ARC":
                        arcs.append((time, event))
                    elif kind == "EXHAUST" and contrails:
                        if trails is None:
                            trails = exhaust.Timeline()
                            trails.advance(time)
                        trails.event(event)
                sampled = timeline.commit(active, time, events, objects) if timeline else []
                if only is None or active == only:
                    marks = {ship: tuple(entries) for ship, entries in splinters.items()}
                    visible = [(time - at, e) for at, e in effects]
                    visible.extend((time - at, e) for at, e in arcs)
                    if trails is not None:
                        current = trails.frame()
                        if current.strips:
                            visible.append((0., current))
                    yield active, (assets.copy(), objects, marks, visible + sampled)
                expected += 1
                active = None
            elif tag == "ASSET":
                # Keep the asset key as metadata; never open a path from the scene.
                assets[row[1]] = (row[2], *map(float, row[3:7]))
            elif tag == "SURFACE":
                if len(row) != 11 or row[1] not in assets:
                    raise ValueError("Invalid surface binding")
                binding = Surface(int(row[2]), *map(float, row[7:11]))
                assets[row[1]] = (binding, *map(float, row[3:7]))
            elif tag == "EVENT":
                if int(row[1]) != active:
                    raise ValueError("Out-of-order event")
                events.append(row)
            elif tag in ("SHIP", "SHOT", "MISSILE", "BEAM", "MOUNT"):
                objects.append(row)
        if active is not None:
            raise ValueError(f"Uncommitted tick {active}")


def tick_at(path, wanted, *, magic=False, contrails=True):
    for _, snapshot in snapshots(path, only=wanted, magic=magic, contrails=contrails):
        return snapshot
    raise ValueError(f"No committed tick {wanted}")


def rotate(x, y, angle):
    a = math.radians(angle)
    return x * math.cos(a) - y * math.sin(a), x * math.sin(a) + y * math.cos(a)


def sprite(x, y, w, h, angle, rgba, glyph=0, arc=0, *, additive=False):
    # style.w is a shield arc for glyph 2. Other glyphs reserve -1 for SRC_ALPHA, ONE.
    if additive and glyph == 2:
        raise ValueError("A shield needs its arc angle")
    return x, y, w, h, *rotate(1, 0, angle), glyph, -1 if additive else arc, *rgba


def legacy_splinter(x, y, facing, event):
    """Vayra sprite parameters transformed from ship space, with no simulation or callback."""
    dx, dy, w, h, angle, ttl = event
    dx, dy = rotate(dx, dy, facing)
    return sprite(x + dx, y + dy, w, h, angle - 90 + facing, (1, .83, .12, 1), 3)


def arc(age, event):
    """Bounded procedural EMP approximation with no draws from the simulation or other events."""
    if not 0 <= age < ARC_SECONDS:
        return
    if len(event) != 17:
        raise ValueError("Invalid ARC payload")
    x, y, tx, ty = map(float, event[6:10])
    fringe, core = map(int, event[10:12])
    width, length_mult, reduction, zigzag, flicker = map(float, event[12:])
    distance = math.hypot(tx-x, ty-y)
    if not all(map(math.isfinite, (distance, width, length_mult, reduction, zigzag, flicker))):
        raise ValueError("Nonfinite ARC sample")
    if distance == 0 or width <= 0:
        return
    ux, uy = (tx-x) / distance, (ty-y) / distance
    distance = min(distance, 8192.)
    width = min(width, 256.)
    count = min(32, max(2, math.ceil(distance / max(4., 28 * length_mult))))
    spread = min(100., distance * .12) * min(3., max(0., zigzag)) * max(0., 1 - abs(reduction))
    phase = int(age * 24 * min(8., max(0., flicker)))
    rng = random.Random((int(event[4]) & ((1 << 64) - 1)) + (phase << 64))
    points = [(x, y)]
    for i in range(1, count):
        along = distance * i / count
        off = rng.uniform(-spread, spread) * math.sin(math.pi*i/count)
        points.append((x + ux * along - uy * off, y + uy * along + ux * off))
    points.append((x + ux * distance, y + uy * distance))
    fade = 1 - age / ARC_SECONDS
    for color, thickness in ((fringe, width), (core, width * .32)):
        tint = tuple(((color >> bit) & 255) / 255 for bit in (16, 8, 0, 24))
        if tint[3] == 0:
            continue
        for (x0, y0), (x1, y1) in zip(points, points[1:]):
            yield sprite((x0+x1)/2, (y0+y1)/2, math.hypot(x1-x0, y1-y0), thickness,
                         math.degrees(math.atan2(y1-y0, x1-x0)), (*tint[:3], tint[3]*fade))


def particles(age, event):
    # Representative particles for the probe, generated locally from the event seed.
    kind = event[5]
    args = event[6:]
    x, y, vx, vy = map(float, args[:4])
    rng = random.Random(int(event[4]))
    tint = (1, .58, .2)
    if kind == "BURST":
        count = int(args[5])
        angle, cone, speed, spread, spin = map(float, args[6:11])
        size, life = {"SMALL": (8, 2), "MEDIUM": (12, 3), "LARGE": (16, 4)}[args[4]]
        if args[11] != "null":
            tint = tuple(((int(args[11]) >> bit) & 255) / 255 for bit in (16, 8, 0))
    elif kind == "DEBRIS":
        angle, hp, damage = map(float, args[4:7])
        count = int((hp + min(1000, damage)) / 20) - int(hp / 20)
        cone, speed, spread, spin, size, life = rng.uniform(30, 60), 5, 50, 720, 8, 2
    else:
        if age >= .25:
            return
        facing, radius, level, heading, px, py = map(float, args[4:10])
        if kind == "IMPACT":
            x, y = px, py
        else:
            dx, dy = rotate(-radius * .65, 0, facing)
            x, y = x + dx, y + dy
            tint = (.16, .86, 1)
        count = 6 if kind == "IMPACT" else 2
        angle, cone, speed, spread, spin, size, life = heading + 180, 90, 50, 100, 60, 10, .25
    if age >= life:
        return
    for _ in range(min(count, 4096)):
        dx, dy = rotate(speed + spread * rng.random(), 0, angle + (rng.random() - .5) * cone)
        side = rng.uniform(size / 2, size)
        yield sprite(x + age * (vx + dx), y + age * (vy + dy), side, side,
                     angle + age * rng.uniform(-spin, spin), (*tint, 1 - age / life), 4)


class Atlas:
    """One explicit TXR1 upload. Regions are top-left pixel rectangles keyed by asset name."""
    def __init__(self, data, regions):
        if len(data) < 16:
            raise ValueError("Missing TXR1")
        magic, self.name, width, height = struct.unpack_from("<4sIII", data)
        if magic != b"TXR1" or not self.name or not width or not height or len(data) != 16 + width * height * 4:
            raise ValueError("Invalid TXR1 storage")
        self.data = bytes(data)
        self.uv = {}
        for key, (x, y, w, h) in regions.items():
            if not (0 <= x < x+w <= width and 0 <= y < y+h <= height):
                raise ValueError("Invalid texture region")
            self.uv[key] = (x / width, y / height, (x+w) / width, (y+h) / height)

    def lookup(self, key):
        return self.uv.get(key)


def instances(snapshot, legacy=False, *, atlas=None, camera=(0, 0, 3000)):
    assets, objects, splinters, effects = snapshot
    magic = effects[-1][1] if effects and isinstance(effects[-1][1], legacy_magic.MagicFrame) else None
    trails = next((e for _, e in effects[-2:] if isinstance(e, exhaust.Frame)), None)
    if trails:
        yield from trails.strips
    yield from legacy_magic.instances(magic, "below", sprite, atlas=atlas, camera=camera)
    overlays = []
    for row in objects:
        tag, key = row[:2]
        if tag == "BEAM":
            x, y, u, v, w, brightness = map(float, row[2:8])
            yield sprite((x + u) / 2, (y + v) / 2, math.hypot(u-x, v-y), w,
                         math.degrees(math.atan2(v-y, u-x)), (.68, .93, 1, brightness))
            continue
        x, y = map(float, row[4:6])
        if tag == "MOUNT":
            yield sprite(x, y, 7, 3, float(row[6]), (.85, .95, 1, .8))
            continue
        facing = float(row[8])
        rgb = (.21, .86, .98) if row[2] == "0" else (1, .33, .24)
        if tag == "SHIP":
            radius = float(row[15])
            uv = None
            if key in assets:
                name, w, h, cx, cy = assets[key]
                dx, dy = rotate(w / 2 - cx, h / 2 - cy, facing - 90)
                if atlas is not None and w != 0 and h != 0:
                    uv = atlas.lookup(name)
            else:
                h = max(30, radius * 1.4)
                w, dx, dy = h * .65, 0, 0
            alpha = .36 if row[11] == "1" else 1
            if w != 0 and h != 0:
                if uv is None:
                    yield sprite(x + dx, y + dy, h, w, facing, (*rgb, alpha), 1)
                else:
                    yield sprite(x + dx, y + dy, w, h, facing - 90, (1, 1, 1, alpha), 5) + uv
            if row[12] == "1":
                yield sprite(x, y, radius * 2, radius * 2, float(row[13]), (*rgb, .7), 2,
                             math.radians(float(row[14])))
            if legacy:
                overlays.extend(legacy_splinter(x, y, facing, mark) for mark in splinters.get(key, ()))
        else:
            length = 20 if tag == "MISSILE" else 10
            yield sprite(x, y, length, length / 4, facing, (*rgb, 1), 7 if tag == "MISSILE" else 0)
    for age, event in effects:
        if event is magic or event is trails:
            continue
        if event[5] == "ARC":
            yield from arc(age, event)
        else:
            yield from particles(age, event)
    yield from overlays
    yield from legacy_magic.instances(magic, "above", sprite, atlas=atlas, camera=camera)


def batch(snapshot, legacy=False, *, atlas=None, camera=(0, 0, 3000)):
    """Ready stream batch: count + 12 floats per instance, or 16 including UV bounds with an atlas."""
    result = bytearray(4)
    stride = struct.Struct("<12f" if atlas is None else "<16f")
    for instance in instances(snapshot, legacy, atlas=atlas, camera=camera):
        if len(result) >= 4 + 65536 * stride.size or not all(map(math.isfinite, instance)):
            raise ValueError("Invalid or oversized batch")
        if atlas is not None and len(instance) == 12:
            instance += (0, 0, 0, 0)
        result.extend(stride.pack(*instance))
    struct.pack_into("<I", result, 0, (len(result) - 4) // stride.size)
    return bytes(result)


def packet(snapshot, legacy=False, *, atlas=None, camera=(0, 0, 3000)):
    data = batch(snapshot, legacy, atlas=atlas, camera=camera)
    return data if atlas is None else atlas.data + data


HEADER = b"P6\n1024 640\n255\n"
SIZE = len(HEADER) + 1024 * 640 * 3


class Stream:
    """Submit one ready batch per camera sample. Return P6, or None after a device-only frame."""
    def __init__(self, renderer, *, atlas=None, readback=True, profile=False):
        self.renderer = renderer.resolve()
        self.atlas = atlas
        self.readback = readback
        self.profile = profile

    def __enter__(self):
        args = [self.renderer, "--stream"]
        if not self.readback:
            args.append("--no-readback")
        if self.profile:
            args.append("--profile")
        self.process = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        try:
            self.process.stdin.write(self.atlas.data if self.atlas else bytes(4))
            self.process.stdin.flush()
        except BaseException:
            with self.process as proc:
                proc.kill()
            raise
        return self

    def render(self, data, camera):
        count, = struct.unpack_from("<I", data)
        if count > 65536 or len(data) != 4 + count * (64 if self.atlas else 48):
            raise ValueError("Invalid stream batch")
        self.process.stdin.write(struct.pack("<3f", *camera))
        self.process.stdin.write(data)
        self.process.stdin.flush()
        if not self.readback:
            if self.process.stdout.read(4) != data[:4]:
                raise ValueError("Missing or corrupt frame acknowledgement")
            return None
        result = self.process.stdout.read(SIZE)
        if len(result) != SIZE or not result.startswith(HEADER):
            raise ValueError("Missing or corrupt Vulkan image")
        return result

    def __exit__(self, exc, value, tb):
        with self.process as proc:
            if exc:
                proc.kill()
                return
            proc.stdin.close()
            extra = proc.stdout.read()
        if proc.returncode:
            raise subprocess.CalledProcessError(proc.returncode, proc.args)
        if extra:
            raise ValueError("Trailing stream output")


def render(renderer, batch, camera):
    data = subprocess.run([renderer.resolve(), *map(str, camera)], input=batch, stdout=subprocess.PIPE,
                          check=True).stdout
    if not data.startswith(HEADER) or len(data) != SIZE:
        raise ValueError("Unexpected image or Vulkan diagnostics on stdout")
    return data


def png(ppm):
    """Lossless RGB encoding of the Vulkan readback, using only the standard library."""
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    _, dimensions, _, pixels = ppm.split(b"\n", 3)
    w, h = map(int, dimensions.split())
    header = struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)
    scanlines = b"".join(b"\0" + pixels[i:i + 3*w] for i in range(0, len(pixels), 3*w))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(scanlines)) + chunk(b"IEND", b""))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("scene", type=Path)
    cli.add_argument("tick", type=int)
    cli.add_argument("output", type=Path, help="new .ppm or .png file")
    cli.add_argument("--renderer", required=True, type=Path)
    cli.add_argument("--camera", type=float, nargs=3, metavar=("X", "Y", "HEIGHT"), default=(0, 0, 3000))
    cli.add_argument("--legacy-splinters", action="store_true")
    cli.add_argument("--legacy-magic", action="store_true", help="replay recorded MagicLib visual effects")
    cli.add_argument("--no-contrails", action="store_true", help="ignore recorded EXHAUST events")
    cli.add_argument("--textures", type=Path, help="directory with the matching CPU capture index and TXR1 files")
    args = cli.parse_args()
    atlas = CapturedAtlas(args.textures) if args.textures else None
    data = batch(tick_at(args.scene, args.tick, magic=args.legacy_magic, contrails=not args.no_contrails),
                 args.legacy_splinters,
                 atlas=atlas, camera=args.camera)
    image = render(args.renderer, data if not atlas else atlas.data + data, args.camera)
    with args.output.open("xb") as file:
        file.write(png(image) if args.output.suffix.lower() == ".png" else image)
    print(f"tick={args.tick} instances={struct.unpack_from('<I', data)[0]} output={args.output}")
    if atlas and atlas.missing:
        print(f"Procedural placeholders for uncaptured texture IDs: {sorted(atlas.missing)}")
    if atlas and atlas.missing_magic:
        print(f"Procedural placeholders for missing or ambiguous MagicLib textures: {sorted(atlas.missing_magic)}")
