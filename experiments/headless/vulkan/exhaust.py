"""Client-side RC10 engine-slot trails. No simulation objects or render clock."""
from collections import deque
import math
from typing import NamedTuple


# Bounds for a single client. The clock counts only steps with advancing combat time.
STEPS = 1024
HISTORY = 256
SOURCES = 4096
SEGMENTS = 16384


class Frame(NamedTuple):
    strips: tuple


class _Motion:
    """All points born at the same time with the same lifetime share a drag integral."""
    __slots__ = "born", "time", "through", "distance", "speed"

    def __init__(self, clock):
        self.born = self.through = clock.step
        self.time = clock.now
        self.distance, self.speed = 0., 1.

    def travel(self, clock, duration):
        # Integrate only for sampled points and when the next minSeg test needs the head.
        while self.through < clock.step:
            self.through += 1
            now, dt = clock.history[self.through % STEPS]
            self.speed *= max(0., 1 - (now - self.time) / duration)
            self.distance += self.speed * dt
        return self.distance


class _Point(NamedTuple):
    motion: _Motion
    x: float
    y: float
    vx: float
    vy: float
    alpha: float

    def position(self, clock, duration):
        shift = self.motion.travel(clock, duration)
        return self.x + self.vx * shift, self.y + self.vy * shift


def _numbers(fields):
    values = tuple(map(float, fields))
    if not all(map(math.isfinite, values)):
        raise ValueError("Nonfinite EXHAUST parameter")
    return values


def _strip(a, b, color, blend):
    x, y, w, left = a
    tx, ty, tw, right = b
    if (left or right) and (x != tx or y != ty):
        # Glyph 6 uses two world endpoints, full widths and two bytes of endpoint opacity.
        return x, y, tx, ty, w, tw, 6, blend, *color, left + 256 * right


class _Trail:
    def __init__(self, row):
        argb = int(row[8])
        self.color = tuple(((argb >> n) & 255) / 255 for n in (16, 8, 0))
        self.alpha = (argb >> 24) & 255
        self.width, self.ttl, self.minimum, maximum, self.mult = _numbers(row[9:14])
        self.mode, blend = row[14:16]
        if self.mode not in ("WIDEN", "CONSTANT", "NARROW") or blend not in ("GLOW", "SMOKE"):
            raise ValueError("Invalid EXHAUST style")
        # In RC10 the maxSeg branch computes a distance and discards it. Only minSeg rejects.
        self.blend = -1 if blend == "GLOW" else 0
        self.points = deque(maxlen=HISTORY)
        self.head = self.direction = self.stopped = None

    def trim(self, clock):
        # As in the original, keep one expired predecessor to begin the fade at zero alpha.
        cutoff = clock.now - self.ttl
        if self.stopped is not None:
            cutoff += (clock.now - self.stopped) / 3
        while len(self.points) > 1 and self.points[1].motion.time <= cutoff:
            self.points.popleft()
        while self.points and clock.step - self.points[0].motion.born > STEPS:
            self.points.popleft()
        if len(self.points) < 2:
            self.direction = None

    def point(self, clock, x, y, vx, vy, alpha):
        if self.ttl <= 0 or self.width <= 0:
            return
        self.trim(clock)
        self.head = x, y
        if self.points:
            px, py = self.points[-1].position(clock, self.ttl)
            length = math.hypot(x - px, y - py)
            if len(self.points) >= 2 and length < self.minimum:
                return
            self.direction = ((x - px) / length, (y - py) / length) if length else (0., 0.)
        else:
            alpha = 0.
        self.points.append(_Point(clock.motion(self.ttl), x, y, vx, vy, alpha))

    def close(self, clock, stop):
        self.trim(clock)
        if self.direction is not None:
            # G.return() tapers the end. A missile interrupt additionally records two dark
            # points at its new position. No segment between two dark endpoints is visible.
            last = self.points[-1]
            x, y = last.position(clock, self.ttl)
            dx, dy = self.direction
            self.point(clock, x + 20*dx, y + 20*dy, last.vx * last.motion.speed, last.vy * last.motion.speed, 0.)
        if stop:
            self.stopped = clock.now
            # Stopped trails freeze in place and age at 4/3 speed. Snapshot only this source.
            frozen = deque(maxlen=HISTORY)
            for p in self.points:
                x, y = p.position(clock, self.ttl)
                frozen.append(_Point(p.motion, x, y, 0., 0., p.alpha))
            self.points = frozen

    def strips(self, clock):
        if len(self.points) < 2:
            return
        now = clock.now
        if self.stopped is not None:
            now += (now - self.stopped) / 3
        threshold = min(.5, .05 / self.ttl)
        prev = None
        for p in self.points:
            life = min(1., (now - p.motion.time) / self.ttl)
            width = self.width
            if self.mode == "WIDEN":
                width *= 1 + self.mult * life
            elif self.mode == "NARROW":
                width *= 1 - .75 * life
            opacity = 10 * life if life < threshold else (1 - life) / (1 - threshold)
            a = min(255, max(0, int(self.alpha * p.alpha * opacity))) if prev else 0
            xy = p.position(clock, self.ttl) if self.stopped is None else (p.x, p.y)
            cur = (*xy, max(0., width), a)
            if prev is not None:
                strip = _strip(prev, cur, self.color, self.blend)
                if strip:
                    yield strip
            prev = cur
        # The unfiltered head is transparent and half as wide even when minSeg rejected it.
        strip = _strip(prev, (*self.head, prev[2] / 2, 0), self.color, self.blend)
        if strip:
            yield strip


class Timeline:
    """Read ordered input once. Materialize immutable geometry only at requested samples."""
    def __init__(self):
        self.trails = {}
        self.closing = set()
        self.highest = self.step = 0
        self.now = 0.
        self.history = [None] * STEPS
        self.births = {}

    def motion(self, ttl):
        if ttl not in self.births:
            self.births[ttl] = _Motion(self)
        return self.births[ttl]

    def event(self, row):
        if len(row) < 8:
            raise ValueError("Incomplete EXHAUST command")
        op, key = row[6], int(row[7])
        if op == "START" and len(row) == 16:
            if key <= self.highest or len(self.trails) >= SOURCES:
                raise ValueError("EXHAUST source ID out of order or source limit exceeded")
            self.highest = key
            self.trails[key] = _Trail(row)
            return
        trail = self.trails.get(key)
        if trail is None or trail.stopped is not None:
            raise ValueError("Inactive EXHAUST emitter")
        if op == "POINT" and len(row) == 13:
            trail.point(self, *_numbers(row[8:]))
        elif op in ("BREAK", "STOP") and len(row) == 8:
            trail.close(self, op == "STOP")
            if op == "STOP":
                self.closing.add(key)
        else:
            raise ValueError("Invalid EXHAUST command")

    def advance(self, now):
        if not math.isfinite(now) or now < self.now:
            raise ValueError("Invalid EXHAUST time")
        if now > self.now:
            self.step += 1
            self.history[self.step % STEPS] = now, now - self.now
            self.now = now
        self.births.clear()
        for key in tuple(self.closing):
            trail = self.trails[key]
            trail.trim(self)
            if len(trail.points) < 2:
                del self.trails[key]
                self.closing.remove(key)

    def frame(self):
        strips = []
        for trail in self.trails.values():
            trail.trim(self)
            for strip in trail.strips(self):
                strips.append(strip)
                if len(strips) == SEGMENTS:
                    return Frame(tuple(strips))
        return Frame(tuple(strips))
