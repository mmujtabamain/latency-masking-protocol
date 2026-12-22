#!/usr/bin/env python3
"""Check that C3 operation calls agree with the pinned semantic schema."""

from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
SEMANTIC = ROOT / "common/vendor/gpui-dotnet/crates/gpui-dotnet/src/semantic.g.rs"
SOURCES = [
    ROOT / "common/bindings/gpui/api/generated/style_ops.c3",
    ROOT / "common/bindings/gpui/api/style.c3",
    ROOT / "common/bindings/gpui/api/element.c3",
    ROOT / "common/bindings/gpui/components/button.c3",
    ROOT / "common/bindings/gpui/components/image.c3",
    ROOT / "common/bindings/gpui/components/input.c3",
    ROOT / "common/bindings/gpui/components/list.c3",
    ROOT / "common/bindings/gpui/components/scroll.c3",
]

EXPECTED = {
    "op_none": "None",
    "op_f32": "F32",
    "op_u32": "U32",
    "op_f32x2": "F32x2",
    "op_data": "Data",
    "op_u64": "U64",
    "op_callback": "Callback",
    "op": None,
}


def main() -> int:
    semantic = SEMANTIC.read_text(encoding="utf-8")
    ids = {
        match.group(1): int(match.group(2))
        for match in re.finditer(r"pub const (OP_[A-Z0-9_]+): u16 = (\d+);", semantic)
    }
    kinds = {
        ids[match.group(1)]: match.group(2)
        for match in re.finditer(
            r"OperationMetadata \{\s*id: (OP_[A-Z0-9_]+),\s*name: \"[^\"]*\","
            r"\s*value_kind: ValueKind::(\w+)",
            semantic,
        )
    }

    problems: list[str] = []
    checked = 0
    for source in SOURCES:
        text = source.read_text(encoding="utf-8")
        for match in re.finditer(r"protocol::(op_\w+)\((?:self|element), abi::(OP_[A-Z0-9_]+)", text):
            function, name = match.group(1), match.group(2)
            if name not in ids:
                problems.append(f"{source.name}: unknown operation {name}")
                continue
            expected = EXPECTED.get(function)
            if expected is None:
                continue
            actual = kinds.get(ids[name])
            checked += 1
            if actual != expected:
                problems.append(
                    f"{source.name}: {name} uses {function} but schema says {actual}"
                )

    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1

    print(f"checked {checked} operation calls against the semantic schema")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
