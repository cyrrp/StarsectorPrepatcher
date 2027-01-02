#!/usr/bin/env python3
"""Emit the C++ command identifiers and argument decoder in the recorder's wire order."""
import re
from collections import defaultdict
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[1] / "com/starsector/prepatcher/headless/core/PanelOp.java"
TYPES = {"Z": "uint8_t", "B": "uint8_t", "S": "int16_t", "I": "int32_t", "D": "double", "F": "float"}


def schema():
    enum = SOURCE.read_text(encoding="utf-8").split("enum PanelOp {", 1)[1].split("static {", 1)[0]
    enum = re.sub(r"//[^\n]*", "", enum).strip()
    while enum:
        item = re.match(r'(\w+)\((?:\d+, )?"([ZBSIFD]*)(?:Ljava/nio/(\w+)Buffer;)?"'
                        r'(?:, (?:"\w+"|null, ""), (-?\d+))?\)[,;]\s*', enum)
        if not item:
            raise ValueError(f"Unrecognized PanelOp declaration at {enum[:70]}")
        name, args, array, count = item.groups()
        count = int(count or 0)
        if count > 0:
            args += {"Float": "F", "Int": "I", "Double": "D"}[array] * count
        if bool(count) != bool(array) or count < -1 or len(args) > 16:
            raise ValueError(f"Invalid panel arguments for {name}")
        yield name, args, count == -1
        enum = enum[item.end():]


if __name__ == "__main__":
    ops = list(schema())
    if not 0 < len(ops) <= 256:
        raise ValueError("Panel opcodes must fit a byte")
    print("enum class Op : uint8_t {")
    groups = defaultdict(list)
    for name, args, data in ops:
        print(f"    {name},")
        groups[args, data].append(name)
    print("};\ninline Args arguments(Op op, Reader &in) {\n    switch (op) {")
    for (args, data), names in groups.items():
        for name in names:
            print(f"    case Op::{name}:")
        values = ", ".join(f"double(in.get<{TYPES[t]}>())" for t in args)
        print("        return {{" + values + "}" + (", in.buffer()" if data else "") + "};")
    print('    }\n    throw std::runtime_error("Unknown panel opcode");\n}')
