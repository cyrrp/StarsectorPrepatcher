"""Lay out selected CPU sprite decodes in a single TXR1 upload. Filenames in scenes are metadata only."""
import math
from pathlib import Path
import struct
from typing import NamedTuple


class Surface(NamedTuple):
    texture: int
    u: float
    v: float
    du: float
    dv: float


def texture_extent(size):
    # RC10 computes UVs on the filtered raster, before the physical upload dimensions are selected.
    return max(2, 1 << (size - 1).bit_length())


def layout(images, width):
    """Place decoded extents without POT padding. The sampler uses nearest filtering."""
    rows = []
    height = 0
    bounds = {}
    for key, w, h, *_ in sorted(images, key=lambda a: (-a[2], -a[1], a[0])):
        for shelf in rows:
            if shelf[0] + w <= width:
                break
        else:
            shelf = [0, height]
            height += h
            rows.append(shelf)
        bounds[key] = (shelf[0], shelf[1], w, h)
        shelf[0] += w
    return width * height, width, height, bounds


class CapturedAtlas:
    def __init__(self, directory, *, startup=False):
        root = Path(directory)
        images = []
        seen = set()
        self.resources = {}
        self.missing_magic = set()
        self.missing = set()
        self.name = 1
        total = 0
        # Older complete recordings only have the final index. A running
        # producer publishes live-index atomically before its first snapshot.
        index_file = root / "live-index.tsv" if startup else root / "index.tsv"
        if startup and not index_file.exists():
            index_file = root / "index.tsv"
        with index_file.open(encoding="utf-8") as index:
            for line in index:
                key, width, height, resource = line.rstrip("\r\n").split("\t")
                key, width, height = int(key), int(width), int(height)
                if key in seen or len(seen) >= 256 or not (0 < key < 2**31) or min(width, height) <= 0:
                    raise ValueError(f"Invalid surface {key}")
                seen.add(key)
                # Numeric SURFACE references stay unambiguous. For name-only events never
                # guess between multiple decodes of the same resource or open a scene path.
                if resource:
                    self.resources[resource] = None if resource in self.resources else key
                path = root / f"{key}.txr"
                length = path.stat().st_size
                total += length
                if total > (64 << 20) or length < 16 or path.is_symlink() or not path.is_file():
                    raise ValueError(f"Invalid capture file {key}")
                with path.open("rb") as source:
                    magic, stored, sw, sh = struct.unpack("<4sIII", source.read(16))
                if (magic != b"TXR1" or stored != key or length != 16 + sw * sh * 4
                        or sw < width or sh < height or max(width, height) > 16384):
                    raise ValueError(f"Incorrect TXR1 storage for {key}")
                images.append((key, width, height, sw, path))
        if not images and startup:
            # Vulkan requires a valid sampled image even when no logical texture
            # is bound. Every ship in this stream uses procedural geometry.
            self.width = self.height = 1
            self.bounds = {}
            self.data = struct.pack("<4sIIII", b"TXR1", self.name, 1, 1, 0)
            return
        if not images:
            raise ValueError("The simulation captured none of the requested textures. Check missing.txt")
        # Try the widest natural row and POT alternatives, rejecting unsuitable aspect ratios.
        widths = {max(item[1] for item in images)}
        w = texture_extent(next(iter(widths)))
        while w <= 16384:
            widths.add(w)
            w *= 2
        fits = (plan for plan in (layout(images, w) for w in widths) if plan[2] <= 16384)
        plan = min(fits, default=None, key=lambda item: (item[0], max(item[1:3]), item[1]))
        if plan is None or plan[0] > 32 << 20:
            raise ValueError("Selected sprites exceed one 128 MiB atlas")
        size, self.width, self.height, self.bounds = plan
        data = bytearray(16 + size * 4)
        struct.pack_into("<4sIII", data, 0, b"TXR1", self.name, self.width, self.height)
        for key, width, height, stride, path in images:
            x, y, _, _ = self.bounds[key]
            with path.open("rb") as source:
                source.seek(16)
                for j in range(height):
                    at = 16 + ((y + j) * self.width + x) * 4
                    target = memoryview(data)[at:at + width * 4]
                    if source.readinto(target) != len(target):
                        raise ValueError(f"Incomplete TXR1 {key}")
                    source.seek((stride - width) * 4, 1)
        self.data = bytes(data)

    def lookup_magic(self, resource, u, v, du, dv):
        key = self.resources.get(resource)
        if key is None:
            self.missing_magic.add(resource)
            return None
        return self.lookup(Surface(key, u, v, du, dv))

    def lookup(self, surface):
        if not isinstance(surface, Surface):
            raise ValueError("Missing surface binding. Use a scene recorded with --texture")
        if surface.texture not in self.bounds:
            self.missing.add(surface.texture)
            return None
        x, y, width, height = self.bounds[surface.texture]
        tw, th = texture_extent(width), texture_extent(height)
        # Shader UVs are top-down. Retain the sign of a mirrored sprite's UV deltas.
        left, right = surface.u * tw, (surface.u + surface.du) * tw
        top, bottom = height - (surface.v + surface.dv) * th, height - surface.v * th
        if not all(math.isfinite(v) and -.001 <= v <= limit + .001
                   for v, limit in ((left, width), (right, width), (top, height), (bottom, height))):
            raise ValueError(f"Region exceeds decoded image {surface.texture}")
        return ((x + left) / self.width, (y + top) / self.height,
                (x + right) / self.width, (y + bottom) / self.height)
