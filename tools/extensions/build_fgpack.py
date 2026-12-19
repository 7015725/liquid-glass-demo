#!/usr/bin/env python3
"""Build a verified Flowglass `.fgpack` extension archive (manifest.json + files + 16KB ELF check)."""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / ".github" / "scripts"))
from check_apk_elf_alignment import parse_min_pt_load_align  # noqa: E402


def build_pack(
    src_dir: Path,
    out_file: Path,
    pack_id: str,
    display_name: str,
    version: str,
    entry_class: str,
    min_app_version_code: int,
    abi: str,
    signature_file: Path | None,
) -> None:
    files_sha: dict[str, str] = {}
    total_size = 0
    collected: list[tuple[str, bytes]] = []

    for path in sorted(src_dir.rglob("*")):
        if not path.is_file():
            continue
        rel = path.relative_to(src_dir).as_posix()
        if rel in ("manifest.json", "manifest.sig"):
            continue
        raw = path.read_bytes()
        if rel.endswith(".so"):
            align = parse_min_pt_load_align(raw)
            if align < 16384 or (align % 16384 != 0):
                raise SystemExit(f"[FAIL] {rel} is not 16 KB ELF aligned (align={align})")
        files_sha[rel] = hashlib.sha256(raw).hexdigest()
        total_size += len(raw)
        collected.append((rel, raw))

    manifest = {
        "packId": pack_id,
        "displayName": display_name,
        "version": version,
        "minAppVersionCode": min_app_version_code,
        "abi": abi,
        "entryClass": entry_class,
        "sizeBytes": total_size,
        "files": files_sha,
    }
    manifest_bytes = json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8")
    sig_bytes = signature_file.read_bytes() if signature_file and signature_file.is_file() else b""

    out_file.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_file, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", manifest_bytes)
        zf.writestr("manifest.sig", sig_bytes)
        for rel, raw in collected:
            zf.writestr(rel, raw)
    print(f"[OK] Built {out_file} ({len(collected)} files, {total_size} bytes)")


def main() -> int:
    parser = argparse.ArgumentParser(description="Package a Flowglass .fgpack extension archive.")
    parser.add_argument("--src", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--pack-id", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--entry-class", required=True)
    parser.add_argument("--min-app-version", type=int, default=324)
    parser.add_argument("--abi", default="arm64-v8a")
    parser.add_argument("--signature", type=Path, default=None)
    args = parser.parse_args()
    build_pack(
        src_dir=args.src,
        out_file=args.out,
        pack_id=args.pack_id,
        display_name=args.name,
        version=args.version,
        entry_class=args.entry_class,
        min_app_version_code=args.min_app_version,
        abi=args.abi,
        signature_file=args.signature,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
