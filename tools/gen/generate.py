#!/usr/bin/env python3
"""Generate C3 semantic constants and primitive style methods.

The native host is the authority. This script reads the pinned generated Rust
semantic module rather than copying numeric IDs into hand-written C3.
"""

from __future__ import annotations

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
SEMANTIC = ROOT / "common/vendor/gpui-dotnet/crates/gpui-dotnet/src/semantic.g.rs"
CONSTANTS = ROOT / "common/bindings/gpui/abi/generated/constants.c3"
STYLE_OPS = ROOT / "common/bindings/gpui/api/generated/style_ops.c3"

PATTERN = re.compile(
    r"^pub const (?P<name>[A-Z][A-Z0-9_]*): (?P<type>u16|u32|u64) = (?P<value>0x[0-9A-Fa-f]+|\d+);$"
)

OP_CALL_KINDS = {
    "op_none": "None",
    "op_f32": "F32",
    "op_u32": "U32",
    "op_f32x2": "F32x2",
    "op_data": "Data",
    "op_u64": "U64",
}

# Curated primitive operations. Composition helpers stay hand-written in
# common/bindings/gpui/api/style.c3.
PRIMITIVE_OPS: list[tuple[str, str, str, list[tuple[str, str]]]] = [
    ("width", "OP_WIDTH_PX", "op_f32", [("float", "value")]),
    ("height", "OP_HEIGHT_PX", "op_f32", [("float", "value")]),
    ("width_percent", "OP_WIDTH_PERCENT", "op_f32", [("float", "value")]),
    ("height_percent", "OP_HEIGHT_PERCENT", "op_f32", [("float", "value")]),
    ("min_width", "OP_MIN_WIDTH_PX", "op_f32", [("float", "value")]),
    ("max_width", "OP_MAX_WIDTH_PX", "op_f32", [("float", "value")]),
    ("min_height", "OP_MIN_HEIGHT_PX", "op_f32", [("float", "value")]),
    ("max_height", "OP_MAX_HEIGHT_PX", "op_f32", [("float", "value")]),
    ("min_width_percent", "OP_MIN_WIDTH_PERCENT", "op_f32", [("float", "value")]),
    ("max_width_percent", "OP_MAX_WIDTH_PERCENT", "op_f32", [("float", "value")]),
    ("min_height_percent", "OP_MIN_HEIGHT_PERCENT", "op_f32", [("float", "value")]),
    ("max_height_percent", "OP_MAX_HEIGHT_PERCENT", "op_f32", [("float", "value")]),
    ("flex", "OP_FLEX", "op_none", []),
    ("flex_row", "OP_FLEX", "op_none", []),
    ("flex_col", "OP_V_STACK", "op_none", []),
    ("flex_grow", "OP_FLEX_GROW", "op_f32", [("float", "value")]),
    ("flex_shrink", "OP_FLEX_SHRINK", "op_f32", [("float", "value")]),
    ("flex_basis_percent", "OP_FLEX_BASIS_PERCENT", "op_f32", [("float", "value")]),
    ("flex_basis_px", "OP_FLEX_BASIS_PX", "op_f32", [("float", "value")]),
    ("flex_wrap", "OP_FLEX_WRAP", "op_u32", [("uint", "mode")]),
    ("items_center", "OP_ITEMS_CENTER", "op_none", []),
    ("items_start", "OP_ITEMS_START", "op_none", []),
    ("items_end", "OP_ITEMS_END", "op_none", []),
    ("items_stretch", "OP_ITEMS_STRETCH", "op_none", []),
    ("items_baseline", "OP_ITEMS_BASELINE", "op_none", []),
    ("justify_center", "OP_JUSTIFY_CENTER", "op_none", []),
    ("justify_start", "OP_JUSTIFY_START", "op_none", []),
    ("justify_end", "OP_JUSTIFY_END", "op_none", []),
    ("justify_between", "OP_JUSTIFY_BETWEEN", "op_none", []),
    ("gap", "OP_GAP_PX", "op_f32", [("float", "value")]),
    ("gap_x", "OP_GAP_X_PX", "op_f32", [("float", "value")]),
    ("gap_y", "OP_GAP_Y_PX", "op_f32", [("float", "value")]),
    ("padding", "OP_PADDING_PX", "op_f32", [("float", "value")]),
    ("padding_x", "OP_PADDING_X_PX", "op_f32", [("float", "value")]),
    ("padding_y", "OP_PADDING_Y_PX", "op_f32", [("float", "value")]),
    ("padding_top", "OP_PADDING_TOP_PX", "op_f32", [("float", "value")]),
    ("padding_bottom", "OP_PADDING_BOTTOM_PX", "op_f32", [("float", "value")]),
    ("padding_left", "OP_PADDING_LEFT_PX", "op_f32", [("float", "value")]),
    ("padding_right", "OP_PADDING_RIGHT_PX", "op_f32", [("float", "value")]),
    ("margin", "OP_MARGIN_PX", "op_f32", [("float", "value")]),
    ("margin_x", "OP_MARGIN_X_PX", "op_f32", [("float", "value")]),
    ("margin_y", "OP_MARGIN_Y_PX", "op_f32", [("float", "value")]),
    ("margin_top", "OP_MARGIN_TOP_PX", "op_f32", [("float", "value")]),
    ("margin_bottom", "OP_MARGIN_BOTTOM_PX", "op_f32", [("float", "value")]),
    ("margin_left", "OP_MARGIN_LEFT_PX", "op_f32", [("float", "value")]),
    ("margin_right", "OP_MARGIN_RIGHT_PX", "op_f32", [("float", "value")]),
    ("bg", "OP_BACKGROUND_RGBA", "op_u32", [("uint", "color")]),
    ("text_color", "OP_TEXT_RGBA", "op_u32", [("uint", "color")]),
    ("border", "OP_BORDER_WIDTH_PX", "op_f32", [("float", "width")]),
    ("border_color", "OP_BORDER_RGBA", "op_u32", [("uint", "color")]),
    ("hover_bg", "OP_HOVER_BACKGROUND_RGBA", "op_u32", [("uint", "color")]),
    ("hover_text_color", "OP_HOVER_TEXT_RGBA", "op_u32", [("uint", "color")]),
    ("hover_border_color", "OP_HOVER_BORDER_RGBA", "op_u32", [("uint", "color")]),
    ("active_bg", "OP_ACTIVE_BACKGROUND_RGBA", "op_u32", [("uint", "color")]),
    ("active_text_color", "OP_ACTIVE_TEXT_RGBA", "op_u32", [("uint", "color")]),
    ("active_border_color", "OP_ACTIVE_BORDER_RGBA", "op_u32", [("uint", "color")]),
    ("rounded", "OP_RADIUS_PX", "op_f32", [("float", "radius")]),
    ("rounded_tl", "OP_RADIUS_TOP_LEFT_PX", "op_f32", [("float", "radius")]),
    ("rounded_tr", "OP_RADIUS_TOP_RIGHT_PX", "op_f32", [("float", "radius")]),
    ("rounded_bl", "OP_RADIUS_BOTTOM_LEFT_PX", "op_f32", [("float", "radius")]),
    ("rounded_br", "OP_RADIUS_BOTTOM_RIGHT_PX", "op_f32", [("float", "radius")]),
    ("opacity", "OP_OPACITY", "op_f32", [("float", "value")]),
    ("overflow_hidden", "OP_OVERFLOW_HIDDEN", "op_none", []),
    ("absolute", "OP_ABSOLUTE", "op_none", []),
    ("relative", "OP_RELATIVE", "op_none", []),
    ("text_size", "OP_FONT_SIZE_PX", "op_f32", [("float", "value")]),
    ("text_weight", "OP_FONT_WEIGHT", "op_f32", [("float", "value")]),
]


def semantic_entries() -> list[tuple[str, str, str]]:
    entries: list[tuple[str, str, str]] = []
    seen: set[str] = set()
    for line in SEMANTIC.read_text(encoding="utf-8").splitlines():
        match = PATTERN.match(line)
        if not match:
            continue
        name, type_name, value = match.group("name", "type", "value")
        if name in seen:
            continue
        seen.add(name)
        entries.append((name, type_name, value))
    return entries


def semantic_kinds(text: str) -> dict[str, str]:
    ids = {
        match.group(1): int(match.group(2))
        for match in re.finditer(r"pub const (OP_[A-Z0-9_]+): u16 = (\d+);", text)
    }
    kinds: dict[str, str] = {}
    for match in re.finditer(
        r"OperationMetadata \{\s*id: (OP_[A-Z0-9_]+),\s*name: \"[^\"]*\","
        r"\s*value_kind: ValueKind::(\w+)",
        text,
    ):
        kinds[ids[match.group(1)]] = match.group(2)
    return kinds


def write_constants(entries: list[tuple[str, str, str]]) -> None:
    lines = [
        "module gpui::abi;",
        "",
        "// @generated by tools/gen/generate.py from",
        "// common/vendor/gpui-dotnet/crates/gpui-dotnet/src/semantic.g.rs.",
        "// Do not edit by hand.",
        "",
    ]
    width = max(len(name) for name, _, _ in entries)
    for name, _, value in entries:
        lines.append(f"const {name.ljust(width)} = {value};")

    CONSTANTS.parent.mkdir(parents=True, exist_ok=True)
    CONSTANTS.write_text("\n".join(lines), encoding="utf-8")
    print(f"wrote {CONSTANTS.relative_to(ROOT)} ({len(entries)} constants)")


def write_style_ops(kinds: dict[str, str], op_ids: dict[str, int]) -> None:
    lines = [
        "module gpui;",
        "",
        "// @generated by tools/gen/generate.py from",
        "// common/vendor/gpui-dotnet/crates/gpui-dotnet/src/semantic.g.rs.",
        "// Do not edit by hand.",
        "",
    ]

    for name, op_name, call, params in PRIMITIVE_OPS:
        if op_name not in op_ids:
            raise SystemExit(f"unknown operation {op_name} for {name}")
        expected = OP_CALL_KINDS[call]
        actual = kinds[op_ids[op_name]]
        if actual != expected:
            raise SystemExit(
                f"{op_name} has schema kind {actual}, expected {expected} for {call}"
            )

        signature = "Element self"
        if params:
            signature += ", " + ", ".join(f"{type_name} {param}" for type_name, param in params)
        args = ", ".join(param for _, param in params)
        lines.append(f"fn Element Element.{name}({signature})")
        lines.append("{")
        if args:
            lines.append(f"\tprotocol::{call}(self, abi::{op_name}, {args});")
        else:
            lines.append(f"\tprotocol::{call}(self, abi::{op_name});")
        lines.append("\treturn self;")
        lines.append("}")
        lines.append("")

    STYLE_OPS.parent.mkdir(parents=True, exist_ok=True)
    STYLE_OPS.write_text("\n".join(lines).rstrip("\n"), encoding="utf-8")
    print(f"wrote {STYLE_OPS.relative_to(ROOT)} ({len(PRIMITIVE_OPS)} style methods)")


def main() -> int:
    if not SEMANTIC.is_file():
        print(f"missing pinned semantic source: {SEMANTIC}", file=sys.stderr)
        return 1

    text = SEMANTIC.read_text(encoding="utf-8")
    entries = semantic_entries()
    if not entries:
        print(f"no semantic constants found in {SEMANTIC}", file=sys.stderr)
        return 1

    op_ids = {
        match.group(1): int(match.group(2))
        for match in re.finditer(r"pub const (OP_[A-Z0-9_]+): u16 = (\d+);", text)
    }
    kinds = semantic_kinds(text)

    write_constants(entries)
    write_style_ops(kinds, op_ids)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
