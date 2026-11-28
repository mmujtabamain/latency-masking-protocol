#!/usr/bin/env python3
"""Align a Mach-O string table for dyld.

Apple's ld (ld-27106 on macOS 27) can emit a dylib whose LC_SYMTAB string
pool starts at an address that is not 8-byte aligned. dyld rejects such a
library with "mis-aligned LINKEDIT string pool", even though the file was
produced by the platform linker.

This tool inserts zero padding before the string pool, updates the affected
load-command offsets and the __LINKEDIT segment size, and leaves the file
ready to be ad-hoc signed.
"""

from __future__ import annotations

import pathlib
import struct
import sys

LC_SEGMENT_64 = 0x19
LC_SYMTAB = 0x2
LC_CODE_SIGNATURE = 0x1D
LC_DYLD_INFO = 0x22
LC_DYLD_INFO_ONLY = 0x80000022
LC_DYLD_EXPORTS_TRIE = 0x80000033
LC_DYLD_CHAINED_FIXUPS = 0x80000034

MACH_HEADER_64 = struct.Struct("<IiiIIIII")


def align8(value: int) -> int:
    return (value + 7) & ~7


def main() -> int:
    if len(sys.argv) != 3:
        print(f"usage: {sys.argv[0]} <input.dylib> <output.dylib>", file=sys.stderr)
        return 2

    source = pathlib.Path(sys.argv[1])
    target = pathlib.Path(sys.argv[2])
    data = bytearray(source.read_bytes())

    if len(data) < MACH_HEADER_64.size:
        print("not a Mach-O file", file=sys.stderr)
        return 1

    _, _, _, filetype, ncmds, _, _, _ = MACH_HEADER_64.unpack_from(data, 0)
    if filetype != 6:
        print("expected a dylib (MH_DYLIB)", file=sys.stderr)
        return 1

    symtab_offset = None
    linkedit_offset = None
    linkedit_filesize_field = None
    codesig_offset = None

    offset = MACH_HEADER_64.size
    for _ in range(ncmds):
        cmd, cmdsize = struct.unpack_from("<II", data, offset)
        if cmd == LC_SYMTAB:
            symtab_offset = offset
        elif cmd == LC_SEGMENT_64:
            name = bytes(data[offset + 8 : offset + 24]).split(b"\0", 1)[0]
            if name == b"__LINKEDIT":
                linkedit_offset = offset
                linkedit_filesize_field = offset + 48
        elif cmd == LC_CODE_SIGNATURE:
            codesig_offset = offset
        elif cmd in (LC_DYLD_INFO, LC_DYLD_INFO_ONLY):
            # rebase/bind/lazy/export offsets precede the string pool; nothing to do.
            pass
        elif cmd in (LC_DYLD_EXPORTS_TRIE, LC_DYLD_CHAINED_FIXUPS):
            pass
        offset += cmdsize

    if symtab_offset is None:
        print("no LC_SYMTAB", file=sys.stderr)
        return 1
    if linkedit_offset is None or linkedit_filesize_field is None:
        print("no __LINKEDIT segment", file=sys.stderr)
        return 1

    _, nsyms, stroff, strsize = struct.unpack_from("<IIII", data, symtab_offset + 8)
    aligned = align8(stroff)
    padding = aligned - stroff
    if padding == 0:
        target.write_bytes(data)
        print(f"{target}: string pool already aligned at {stroff:#x}")
        return 0

    if stroff + strsize != len(data):
        print(
            "refusing to patch: string pool is not the final region "
            f"(end={stroff + strsize:#x}, file={len(data):#x})",
            file=sys.stderr,
        )
        return 1

    data[stroff:stroff] = b"\0" * padding
    struct.pack_into("<I", data, symtab_offset + 16, aligned)

    if codesig_offset is not None:
        dataoff, _ = struct.unpack_from("<II", data, codesig_offset + 8)
        if dataoff >= stroff:
            struct.pack_into("<I", data, codesig_offset + 8, dataoff + padding)

    filesize = struct.unpack_from("<Q", data, linkedit_filesize_field)[0]
    struct.pack_into("<Q", data, linkedit_filesize_field, filesize + padding)

    target.write_bytes(data)
    print(
        f"{target}: padded string pool by {padding} byte(s) "
        f"({stroff:#x} -> {aligned:#x})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
