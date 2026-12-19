import struct
import tempfile
import unittest
import zipfile
from pathlib import Path

import check_apk_elf_alignment as checker


def build_synthetic_elf64(p_align: int) -> bytes:
    """Build a minimal valid little-endian ELF64 with one PT_LOAD segment of p_align."""
    e_ident = b"\x7fELF\x02\x01\x01" + b"\x00" * 9
    e_phoff = 64
    e_phentsize = 56
    e_phnum = 1
    ehdr = e_ident + struct.pack(
        "<HHIQQQIHHHHHH",
        3,           # ET_DYN
        183,         # EM_AARCH64
        1,           # EV_CURRENT
        0,           # e_entry
        e_phoff,
        0,           # e_shoff
        0,           # e_flags
        64,          # e_ehsize
        e_phentsize,
        e_phnum,
        0, 0, 0,
    )
    phdr = struct.pack(
        "<IIQQQQQQ",
        1,        # PT_LOAD
        5,        # PF_R | PF_X
        0,        # p_offset
        0,        # p_vaddr
        0,        # p_paddr
        4096,     # p_filesz
        4096,     # p_memsz
        p_align,  # p_align
    )
    return ehdr + phdr


class ApkElfAlignmentTest(unittest.TestCase):
    def test_accepts_16kb_aligned_arm64_so(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "ok.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libdemo.so", build_synthetic_elf64(16384))
            results = checker.check_apk(apk, require_so=True)
            self.assertEqual(1, len(results))
            self.assertTrue(results[0].ok)
            self.assertEqual(16384, results[0].min_pt_load_align)

    def test_rejects_4kb_aligned_so(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "bad4k.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/liblegacy.so", build_synthetic_elf64(4096))
            results = checker.check_apk(apk, require_so=True)
            self.assertEqual(1, len(results))
            self.assertFalse(results[0].ok)
            self.assertIn("4096", results[0].reason)

    def test_rejects_disallowed_abi(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "badabi.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("lib/armeabi-v7a/libdemo.so", build_synthetic_elf64(16384))
            results = checker.check_apk(apk, require_so=True)
            self.assertEqual(1, len(results))
            self.assertFalse(results[0].ok)
            self.assertIn("armeabi-v7a", results[0].reason)

    def test_require_so_fails_when_empty(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "empty.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("classes.dex", b"dex")
            results = checker.check_apk(apk, require_so=True)
            self.assertFalse(results[0].ok)


if __name__ == "__main__":
    unittest.main()
