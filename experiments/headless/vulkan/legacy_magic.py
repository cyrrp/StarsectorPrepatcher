"""Client-side MagicLib 1.6.4 samples. Only committed scene time advances the local effect state."""
from collections import namedtuple
import math
import random
from typing import NamedTuple

# The wire format stores cumulative phase boundaries for sprites and separate durations for beams.
_Sprite = namedtuple("_Sprite", """
    kind layer position texture width height cx cy angle argb alpha src dst u v du dv x y vx vy gx gy
    ax ay relative spin parent death fade_in full fade_out facing spread tilt jx jy jz flicker median
    delayed minimum maximum interval elapsed
""")
_Beam = namedtuple("_Beam", "kind duration fade width x y angle length core fringe")
_LAYERS = """BELOW_PLANETS PLANET_LAYER ABOVE_PLANETS CLOUD_LAYER BELOW_SHIPS_LAYER UNDER_SHIPS_LAYER
ASTEROIDS_LAYER CAPITAL_SHIPS_LAYER CRUISERS_LAYER DESTROYERS_LAYER FRIGATES_LAYER BELOW_PHASED_SHIPS_LAYER
PHASED_SHIPS_LAYER STATION_WEAPONS_LAYER CONTRAILS_LAYER FIGHTERS_LAYER BELOW_INDICATORS_LAYER
FF_INDICATORS_LAYER ABOVE_SHIPS_LAYER ABOVE_SHIPS_AND_MISSILES_LAYER ABOVE_PARTICLES_LOWER
ABOVE_PARTICLES JUST_BELOW_WIDGETS""".split()
_ORDER = {name: i for i, name in enumerate(_LAYERS)}
_KINDS = ("BATTLE", "OBJECT", "SCREEN", "SINGLE", "BEAM")
# MagicLib 1.6.4 uses these corner offsets, including its nonstandard LOW_RIGHT and UP_LEFT.
_CORNERS = {"CENTER": (0, 0), "LOW_LEFT": (-1, -1), "LOW_RIGHT": (-1, 1),
            "UP_LEFT": (1, -1), "UP_RIGHT": (1, 1)}
_FULL = ("STRETCH_TO_FULLSCREEN", "FULLSCREEN_MAINTAIN_RATIO")


class MagicFrame(NamedTuple):
    below: tuple
    above: tuple


def _parse(event):
    fields = event[6:]
    if not fields or fields[0] not in _KINDS:
        raise ValueError("Unknown MAGIC effect")
    beam = fields[0] == "BEAM"
    if len(fields) != (10 if beam else 45):
        raise ValueError("Incorrect MAGIC payload length")
    start = 1 if beam else 4
    numbers = tuple(map(float, fields[start:]))
    if not all(map(math.isfinite, numbers)):
        raise ValueError("Nonfinite MAGIC sample")
    if beam:
        return _Beam(fields[0], *numbers[:7], *map(int, fields[8:]))
    spec = _Sprite(*fields[:4], *numbers)._replace(argb=int(fields[9]))
    if any(v not in (0, 1) for v in (spec.parent, spec.death, spec.delayed)):
        raise ValueError("Incorrect MAGIC flag")
    if spec.kind == "SCREEN" and spec.position not in _CORNERS and spec.position not in _FULL:
        raise ValueError("Unknown MagicRender screen position")
    return spec


def _turn(x, y, angle):
    radians = math.radians(angle)
    c, s = math.cos(radians), math.sin(radians)
    return c*x - s*y, s*x + c*y


def _tint(argb, opacity):
    r, g, b, a = (((argb >> shift) & 255) / 255 for shift in (16, 8, 0, 24))
    return r, g, b, a * min(1., max(0., opacity))


def _fade(spec, age):
    if age < spec.fade_in:
        return age / spec.fade_in
    if age > spec.full and spec.fade_out > spec.full:
        return (spec.fade_out - age) / (spec.fade_out - spec.full)
    return 1.


class _Active:
    def __init__(self, event, tick):
        e = self.spec = _parse(event)
        self.ship, self.tick = event[2], tick
        self.age = 0.
        layer = _ORDER.get(getattr(e, "layer", ""), len(_LAYERS))
        self.order = layer, _KINDS.index(e.kind)
        if e.kind == "BEAM":
            return
        # An OBJECT whose known parent disappeared before the first sample retains its
        # own angle. Untracked anchors have only the initial position/facing on the wire.
        self.anchor = (e.x, e.y, None if e.kind == "OBJECT" and self.ship != "0" else e.facing)
        self.single = e.kind == "SINGLE" or (e.kind == "SCREEN" and e.fade_out < 0)
        self.dx = self.dy = self.turn = 0.
        self.alpha = e.alpha
        self.interval, self.elapsed = e.interval, e.elapsed
        # Dragon afterimages have a fixed interval but zero jitter. No RNG state for those.
        self.rng = None
        if e.delayed and (e.spread or e.tilt or e.flicker or e.maximum != e.minimum):
            self.rng = random.Random(int(event[4]) & ((1 << 64) - 1))

    def advance(self, tick, dt, ships):
        e = self.spec
        if e.kind == "BEAM":
            # Fake beams decrement FULL after sampling. Sprites increment TIME before sampling.
            age = self.age
            self.age += dt
            if age >= e.duration + e.fade:
                return None
            return e, age
        if self.single:
            if tick != self.tick:
                return None
        else:
            self.age += dt
            if self.age > e.fade_out and not (e.kind == "SCREEN" and e.fade_out == 0):
                return None
            if not e.delayed:
                self.alpha = _fade(e, self.age)
            else:
                self.elapsed += dt
                if self.elapsed >= self.interval:
                    self.elapsed, self.interval = 0., e.minimum
                    self.alpha = _fade(e, self.age)
                    if self.rng is not None:
                        draw = self.rng.uniform
                        if e.spread or e.tilt:
                            self.dx = draw(-e.spread, e.spread) - e.jx
                            self.dy = draw(-e.spread, e.spread) - e.jy
                            self.turn = draw(-e.tilt, e.tilt) - e.jz
                        if e.flicker > 0:
                            self.alpha *= min(1., max(0., draw(e.median-e.flicker, e.median+e.flicker)))
                        if e.minimum != e.maximum:
                            self.interval = draw(e.minimum, e.maximum)
        attached = e.kind == "OBJECT" or self.ship != "0"
        if self.ship != "0":
            if self.ship in ships:
                self.anchor = ships[self.ship]
            elif e.kind == "OBJECT":
                if e.death:
                    return None
                attached = False
        # Keep immutable coordinates, never a reference to a later SHIP row or to a live effect.
        return e, self.age, self.anchor, attached, self.dx, self.dy, self.turn, self.alpha


class Timeline:
    """One per stream. Call commit after validating END, even when skipping the output for this tick."""
    def __init__(self):
        self.live = []
        self.previous = 0.

    def commit(self, tick, time, events, objects):
        if not math.isfinite(time) or time < self.previous:
            raise ValueError("Invalid MAGIC time")
        dt, self.previous = time - self.previous, time
        new = [_Active(e, tick) for e in events if e[5] == "MAGIC"]
        if new:
            self.live.extend(new)
            self.live.sort(key=lambda effect: effect.order)
        if not self.live:
            return []
        ships = {r[1]: (float(r[4]), float(r[5]), float(r[8])) for r in objects if r[0] == "SHIP"}
        keep, below, above = [], [], []
        for effect in self.live:
            sample = effect.advance(tick, dt, ships)
            if sample is not None:
                keep.append(effect)
                group = below if effect.order[0] < _ORDER["CAPITAL_SHIPS_LAYER"] else above
                group.append(sample)
        self.live = keep
        return [(0., MagicFrame(tuple(below), tuple(above)))] if keep else []


def _screen(e, age, dx, dy, camera):
    x, y, height = camera
    width, scale = height * 1024 / 640, height / 640
    if e.position == "FULLSCREEN_MAINTAIN_RATIO":
        return x, y, width * e.ax, height * e.ay
    if e.position == "STRETCH_TO_FULLSCREEN":
        return x, y, width, height
    sx, sy = _CORNERS[e.position]
    x += width * sx / 2 + scale * (e.x + e.vx * age + dx)
    y += height * sy / 2 + scale * (e.y + e.vy * age + dy)
    if e.fade_out < 0:
        return x, y, e.width, e.height
    return x, y, scale * (e.ax + age * e.gx), scale * (e.ay + age * e.gy)


def _quad(sample, camera):
    e, age, (x, y, facing), attached, dx, dy, turn, alpha = sample
    w, h = e.width + age * e.gx, e.height + age * e.gy
    angle = e.angle + e.spin * age + turn
    if e.kind == "SCREEN":
        x, y, w, h = _screen(e, age, dx, dy, camera)
        if e.position in _FULL:
            angle = e.angle + turn
    elif e.kind == "OBJECT":
        ox, oy = e.ax + age * e.vx + dx, e.ay + age * e.vy + dy
        if e.parent and facing is not None:
            # On detachment MagicRender retains the last angle but stops rotating the offset.
            if attached:
                ox, oy = _turn(ox, oy, facing)
            angle = facing + 90 + e.relative + e.spin * age
        x, y = x + ox, y + oy
    elif e.kind == "BATTLE" and not attached:
        # A tracked Plague Expulsion already moved the ship in simulation. Never integrate it twice.
        x, y = x + age * e.vx + dx, y + age * e.vy + dy
    if e.cx != -1 and e.cy != -1:
        px, py = _turn(w/2 - e.cx, h/2 - e.cy, angle)
        x, y = x + px, y + py
    return x, y, w, h, angle, _tint(e.argb, alpha)


def instances(frame, group, sprite, *, atlas=None, camera=(0, 0, 3000)):
    """Sample an immutable frame, retaining layer order across changes of blend mode."""
    if frame is None:
        return
    if group not in ("below", "above"):
        raise ValueError("Expected below or above")
    for sample in getattr(frame, group):
        e, age = sample[:2]
        if e.kind == "BEAM":
            opacity = 1 if age <= e.duration else 1 - (age - e.duration) / e.fade
            dx, dy = _turn(e.length / 2, 0, e.angle)
            # MagicFakeBeamPlugin.render calls setAdditiveBlend on both sprites, core first.
            for color, level, width in ((e.core, 2 * opacity - 1, .52), (e.fringe, opacity, 1)):
                if level > 0:
                    yield sprite(e.x+dx, e.y+dy, e.length, e.width*width*opacity, e.angle, _tint(color, level),
                                 additive=True)
            continue
        x, y, w, h, angle, tint = _quad(sample, camera)
        if w <= 0 or h <= 0 or tint[3] <= 0:
            continue
        uv = None
        if atlas is not None:
            lookup = getattr(atlas, "lookup_magic", None)
            uv = lookup(e.texture, e.u, e.v, e.du, e.dv) if lookup else atlas.lookup(e.texture)
        # RC10 Sprite.setAdditiveBlend selects GL_SRC_ALPHA and GL_ONE. Unknown (including
        # the lazy SpriteAPI sentinel -1) and other blend pairs retain normal alpha.
        additive = e.src == 770 and e.dst == 1
        if uv is not None:
            yield sprite(x, y, w, h, angle, tint, 5, additive=additive) + tuple(uv)
        elif e.texture.startswith("graphics/ships/"):
            yield sprite(x, y, h, w, angle + 90, tint, 1, additive=additive)
        else:
            yield sprite(x, y, w, h, angle, tint, 4, additive=additive)
