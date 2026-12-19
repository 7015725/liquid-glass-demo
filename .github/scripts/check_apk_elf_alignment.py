#!/usr/bin/env python3
"""Verify that every shared library (.so) inside an APK satisfies 16 KB ELF page alignment
and matches the allowed ABI set (default: arm64-v8a).

Pure Python standard-library ELF32/ELF64 parser (no readelf/objdump required, works identically
on Linux CI and Windows hosts).
"""

from __future__ import annotations

import argparse
import struct
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path

ELF_MAGIC = b"\x7fELF"
PT_LOAD = 1
DEFAULT_MIN_ALIGN = 16384
DEFAULT_ALLOWED_ABIS = ("arm64-v8a",)


@dataclass(frozen=True)
class ElfCheckResult:
    entry: str
    abi: str
    min_pt_load_align: int
    ok: bool
    reason: str = ""


def parse_min_pt_load_align(data: bytes) -> int:
    """Return the minimum p_align across all PT_LOAD segments in an ELF binary."""
    if len(data) < 52 or data[:4] != ELF_MAGIC:
        raise ValueError("not a valid ELF binary")

    ei_class = data[4]  # 1 = ELF32, 2 = ELF64
    ei_data = data[5]   # 1 = little endian, 2 = big endian
    if ei_data == 1:
        endian = "<"
    elif ei_data == 2:
        endian = ">"
    else:
        raise ValueError(f"unsupported ELF endianness: {ei_data}")

    if ei_class == 2:
        if len(data) < 64:
            raise ValueError("truncated ELF64 header")
        e_phoff, = struct.unpack_from(f"{endian}Q", data, 32)
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 54)
        min_align: int | None = None
        for idx in range(e_phnum):
            off = e_phoff + idx * e_phentsize
            if off + 56 > len(data):
                raise ValueError("truncated ELF64 program header")
            p_type, _p_flags, _p_offset, _p_vaddr, _p_paddr, _p_filesz, _p_memsz, p_align = (
                struct.unpack_from(f"{endian}IIQQQQQQ", data, off)
            )
            if p_type == PT_LOAD:
                min_align = p_align if min_align is None else min(min_align, p_align)
    elif ei_class == 1:
        e_phoff, = struct.unpack_from(f"{endian}I", data, 28)
        e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 42)
        min_align = None
        for idx in range(e_phnum):
            off = e_phoff + idx * e_phentsize
            if off + 32 > len(data):
                raise ValueError("truncated ELF32 program header")
            p_type, _p_offset, _p_vaddr, _p_paddr, _p_filesz, _p_memsz, _p_flags, p_align = (
                struct.unpack_from(f"{endian}IIIIIIII", data, off)
            )
            if p_type == PT_LOAD:
                min_align = p_align if min_align is None else min(min_align, p_align)
    else:
        raise ValueError(f"unsupported ELF class: {ei_class}")

    if min_align is None:
        raise ValueError("ELF binary has no PT_LOAD segments")
    return min_align


def check_apk(
    apk_path: Path,
    allowed_abis: tuple[str, ...] = DEFAULT_ALLOWED_ABIS,
    min_align: int = DEFAULT_MIN_ALIGN,
    require_so: bool = False,
) -> list[ElfCheckResult]:
    results: list[ElfCheckResult] = []
    with zipfile.ZipFile(apk_path, "r") as zf:
        so_entries = sorted(
            info.filename
            for info in zf.infolist()
            if info.filename.startswith("lib/") and info.filename.endswith(".so")
        )
        if require_so and not so_entries:
            results.append(
                ElfCheckResult(
                    entry="<apk>",
                    abi="",
                    min_pt_load_align=0,
                    ok=False,
                    reason="APK contains no .so libraries under lib/",
                )
            )
            return results

        for entry in so_entries:
            parts = entry.split("/")
            abi = parts[1] if len(parts) >= 3 else ""
            if allowed_abis and abi not in allowed_abis:
                results.append(
                    ElfCheckResult(
                        entry=entry,
                        abi=abi,
                        min_pt_load_align=0,
                        ok=False,
                        reason=f"disallowed ABI '{abi}' (allowed: {', '.join(allowed_abis)})",
                    )
                )
                continue
            try:
                align = parse_min_pt_load_align(zf.read(entry))
            except ValueError as exc:
                results.append(
                    ElfCheckResult(
                        entry=entry,
                        abi=abi,
                        min_pt_load_align=0,
                        ok=False,
                        reason=str(exc),
                    )
                )
                continue
            ok = align >= min_align and (align % min_align == 0)
            reason = "" if ok else f"PT_LOAD p_align={align} < {min_align}"
            results.append(ElfCheckResult(entry=entry, abi=abi, min_pt_load_align=align, ok=ok, reason=reason))
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check 16 KB ELF alignment and ABI policy for APK .so files.")
    parser.add_argument("apk", type=Path, help="Path to APK (or .fgpack ZIP)")
    parser.add_argument(
        "--allowed-abis",
        default=",".join(DEFAULT_ALLOWED_ABIS),
        help="Comma-separated allowed ABIs under lib/ (default: arm64-v8a)",
    )
    parser.add_argument(
        "--min-align",
        type=int,
        default=DEFAULT_MIN_ALIGN,
        help="Minimum PT_LOAD p_align in bytes (default: 16384)",
    )
    parser.add_argument(
        "--require-so",
        action="store_true",
        help="Fail if the archive contains zero .so entries",
    )
    args = parser.parse_args(argv)
    if not args.apk.is_file():
        print(f"[FAIL] Archive not found: {args.apk}", file=sys.stderr)
        return 2

    allowed = tuple(a.strip() for a in args.allowed_abis.split(",") if a.strip())
    results = check_apk(args.apk, allowed_abis=allowed, min_align=args.min_align, require_so=args.require_so)
    failed = [r for r in results if not r.ok]
    for r in results:
        tag = "OK" if r.ok else "FAIL"
        detail = f"align={r.min_pt_load_align}" if r.ok else r.reason
        print(f"[{tag}] {r.entry} ({detail})")
    if failed:
        print(f"ELF 16KB/ABI check failed: {len(failed)}/{len(results)} issue(s).", file=sys.stderr)
        return 1
    print(f"ELF 16KB/ABI check passed: {len(results)} shared library(ies) verified.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
