import io
import lzma
import os
import struct
import sys
import tempfile
import unittest
import zlib
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2] / "main" / "python"
PACKER = ROOT / "peanuts_packer"
sys.path[:0] = [str(ROOT), str(PACKER), str(PACKER / "formats")]

import shader_readers as sr
import ssr_ipk


def _build_ipk(entries, *, version=5, header_size=48, count_at_2c=False, swap_name_path=False, align_base=0):
    """Build a synthetic UbiArt .ipk archive.
    entries: list of (folder, filename, raw_bytes, compress_mode, num_offsets)
      compress_mode: None (raw), 'zlib', or 'lzma'
    """
    payloads = []
    rel_off = 0
    entry_meta = []
    for folder, name, data, mode, num_offsets in entries:
        if mode == "zlib":
            blob = zlib.compress(data)
            zsize = len(blob)
        elif mode == "lzma":
            blob = lzma.compress(data)
            zsize = len(blob)
        else:
            blob = data
            zsize = 0
        payloads.append(blob)
        entry_meta.append((folder, name, len(data), zsize, rel_off, num_offsets))
        rel_off += len(blob)

    tbl = bytearray()
    for folder, name, size, zsize, off, num_offsets in entry_meta:
        s1 = (name if swap_name_path else folder).encode("utf-8")
        s2 = (folder if swap_name_path else name).encode("utf-8")
        tbl += struct.pack(">3I", num_offsets, size, zsize)
        tbl += struct.pack(">Q", 0x12345678)
        for _ in range(num_offsets):
            tbl += struct.pack(">Q", off)
        tbl += struct.pack(">I", len(s1)) + s1
        tbl += struct.pack(">I", len(s2)) + s2
        tbl += struct.pack(">2I", 0xAABBCCDD, 0)

    base_offset = header_size + len(tbl)
    if align_base and base_offset % align_base:
        pad = align_base - (base_offset % align_base)
        tbl += b"\x00" * pad
        base_offset += pad

    hdr = bytearray(header_size)
    hdr[0:4] = ssr_ipk.IPK_MAGIC
    struct.pack_into(">I", hdr, 4, version)
    struct.pack_into(">I", hdr, 8, 11)  # platform
    struct.pack_into(">I", hdr, 12, base_offset)
    if count_at_2c and header_size >= 48:
        struct.pack_into(">I", hdr, 16, 0)
        struct.pack_into(">I", hdr, 44, len(entries))
    else:
        struct.pack_into(">I", hdr, 16, len(entries))

    return bytes(hdr) + bytes(tbl) + b"".join(payloads)


class TestSsrIpk(unittest.TestCase):
    def test_registry_claims_ipk_magic(self):
        r = next((x for x in sr.READERS if x.name == "ipk"), None)
        self.assertIsNotNone(r)
        head = ssr_ipk.IPK_MAGIC + bytes(12)
        dummy_ss = SimpleNamespace(ue3_package=lambda h: False, os=os)
        first = next((x for x in sr.READERS if x.takes(dummy_ss, "/bundle_nn.ipk", "bundle_nn.ipk", head, ("/bundle_nn.ipk", "bundle_nn.ipk"))), None)
        self.assertIs(first, r)
        # Ensure no other reader claims an overlapping magic at offset 0
        for other in sr.READERS:
            if other.name != "ipk":
                for off, mag in other.head:
                    if off == 0:
                        self.assertFalse(mag.startswith(ssr_ipk.IPK_MAGIC[:len(mag)]) and ssr_ipk.IPK_MAGIC.startswith(mag[:len(ssr_ipk.IPK_MAGIC)]),
                                         f"magic overlap with {other.name}: {mag!r}")

    def test_v5_zlib_and_skip_dev_and_media(self):
        fxb_payload = b"FAKEFXB" + ssr_ipk._GLSLC_MAGIC + b"SHADERDATA"
        dev_payload = b"DEVFXB" + ssr_ipk._GLSLC_MAGIC + b"DEVDATA"
        tex_payload = b"TEXTURE_BYTES_NOT_A_SHADER"
        raw = _build_ipk([
            ("enginedata/shaders/compiled/nx/", "renderpct.fxb", fxb_payload, "zlib", 1),
            ("enginedata/shaders_dev/compiled/nx/", "renderpct.fxb", dev_payload, "zlib", 1),
            ("world/textures/", "hero.tga.ckd", tex_payload, "zlib", 1),
        ])
        members = list(ssr_ipk.iter_ipk_shader_members(io.BytesIO(raw), len(raw)))
        self.assertEqual(len(members), 1)
        self.assertEqual(members[0][0], "enginedata/shaders/compiled/nx/renderpct.fxb")
        self.assertEqual(members[0][1], fxb_payload)

    def test_v5_count_at_2c_swapped_names_and_multi_offset(self):
        raw_shd = b"RAWFXB" + ssr_ipk._GLSLC_MAGIC + b"1234"
        lzma_shd = b"LZMAFXB" + ssr_ipk._GLSLC_MAGIC + b"5678"
        raw = _build_ipk([
            ("enginedata/shaders/compiled/nx/", "afterfx.fxb", raw_shd, None, 2),
            ("enginedata/shaders/compiled/nx/", "font.fxb", lzma_shd, "lzma", 1),
        ], count_at_2c=True, swap_name_path=True, align_base=4096)
        members = list(ssr_ipk.iter_ipk_shader_members(io.BytesIO(raw), len(raw)))
        self.assertEqual([m[0] for m in members], [
            "enginedata/shaders/compiled/nx/afterfx.fxb",
            "enginedata/shaders/compiled/nx/font.fxb",
        ])
        self.assertEqual(members[0][1], raw_shd)
        self.assertEqual(members[1][1], lzma_shd)

    def test_v3_and_v8_headers(self):
        payload = b"HDRTEST"
        for ver, hsz in ((3, 44), (8, 52)):
            raw = _build_ipk([("enginedata/shaders/", "movie.fxb", payload, "zlib", 1)], version=ver, header_size=hsz)
            members = list(ssr_ipk.iter_ipk_shader_members(io.BytesIO(raw), len(raw)))
            self.assertEqual(len(members), 1)
            self.assertEqual(members[0], ("enginedata/shaders/movie.fxb", payload))

    def test_corrupt_ipk_returns_none(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "bad.ipk"
            p.write_bytes(ssr_ipk.IPK_MAGIC + b"\xff" * 64)
            fake_ss = SimpleNamespace(
                open=open,
                scan_blob=lambda *a: None,
                glslc_shaders=lambda *a, **kw: [],
                uniq_keys=lambda f: {},
                var_pairs=lambda f: set(),
            )
            res = ssr_ipk.scan(fake_ss, str(p), "bad.ipk", ssr_ipk.IPK_MAGIC + b"\xff" * 12, (str(p), "bad.ipk"), [], {})
            self.assertIsNone(res)

    def test_scan_invokes_glslc_fallback(self):
        fxb_payload = b"HEADER" + ssr_ipk._GLSLC_MAGIC + b"BODY"
        raw = _build_ipk([("enginedata/shaders/compiled/nx/", "renderpct.fxb", fxb_payload, "zlib", 1)])
        seen_labels = []
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "bundle_nn.ipk"
            p.write_bytes(raw)
            fake_ss = SimpleNamespace(
                open=open,
                scan_blob=lambda data, label, out: None,
                glslc_shaders=lambda data, label, need=False: (seen_labels.append(label), [(label + "#GLSLC@0x6", "ps", b"c", b"k")])[1],
                uniq_keys=lambda f: {x[0]: x for x in f},
                var_pairs=lambda f: set(),
            )
            found = []
            rel, keys, pairs, trees = ssr_ipk.scan(fake_ss, str(p), "bundle_nn.ipk", raw[:16], (str(p), "bundle_nn.ipk"), found, {})
            self.assertEqual(rel, "bundle_nn.ipk")
            self.assertEqual(seen_labels, ["/bundle_nn.ipk/enginedata/shaders/compiled/nx/renderpct.fxb"])
            self.assertEqual(len(keys), 1)


    def test_scan_supports_virtual_shellkit_romfs_path(self):
        fxb_payload = b"HEADER" + ssr_ipk._GLSLC_MAGIC + b"BODY"
        raw = _build_ipk([("enginedata/shaders/compiled/nx/", "renderpct.fxb", fxb_payload, "zlib", 1)])
        vpath = "shellkit-romfs:01005FF002E2A000/bundle_nn.ipk"
        seen_labels = []
        fake_ss = SimpleNamespace(
            open=lambda p, m="rb": io.BytesIO(raw) if p == vpath else (_ for _ in ()).throw(FileNotFoundError(p)),
            scan_blob=lambda data, label, out: None,
            glslc_shaders=lambda data, label, need=False: (seen_labels.append(label), [(label + "#GLSLC@0x6", "ps", b"c", b"k")])[1],
            uniq_keys=lambda f: {x[0]: x for x in f},
            var_pairs=lambda f: set(),
        )
        found = []
        rel, keys, pairs, trees = ssr_ipk.scan(fake_ss, vpath, "bundle_nn.ipk", raw[:16], (vpath, "bundle_nn.ipk"), found, {})
        self.assertEqual(rel, "bundle_nn.ipk")
        self.assertEqual(seen_labels, ["/bundle_nn.ipk/enginedata/shaders/compiled/nx/renderpct.fxb"])
        self.assertEqual(len(keys), 1)


if __name__ == "__main__":
    unittest.main()
