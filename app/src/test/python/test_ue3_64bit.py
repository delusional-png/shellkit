import os
import struct
import sys
import types
import unittest
import zlib
from pathlib import Path

PACKER_DIR = Path(__file__).resolve().parents[2] / "main" / "python" / "peanuts_packer"
sys.path.insert(0, str(PACKER_DIR))


def _load_shader_split():
    import game as _game
    orig_load = _game.load
    _game.load = lambda *a, **kw: types.SimpleNamespace(
        title_id="0100F2200C984000",
        name="Mortal Kombat 11",
        shader_groups=[("/", "romfs")],
        shader_note="test",
        pairs=lambda *pa, **pk: [("/", "romfs")],
        get=lambda k, d="": d,
    )
    try:
        import shader_split as ss
        return ss
    finally:
        _game.load = orig_load


class TestUe3Chunk64(unittest.TestCase):
    def test_ue3_body_64bit_chunk(self):
        ss = _load_shader_split()
        # Simulate NetherRealm / MK11 .xxx header: tag + ver 0x0300 + licensee 0x009d + padding
        header = ss.UE3_TAG + struct.pack("<HH", 0x0300, 0x009D) + b"\x00" * 32
        payload = b"TEST_SHADER_PAYLOAD_" * 500
        comp = zlib.compress(payload)
        chunk64 = (
            ss.UE3_TAG
            + b"\x00\x00\x00\x00"
            + struct.pack("<QQQ", 0x20000, len(comp), len(payload))
            + struct.pack("<QQ", len(comp), len(payload))
            + comp
        )
        raw = header + chunk64
        self.assertTrue(ss.ue3_package(raw[:16]))
        body = ss.ue3_body(raw, "/Asset/TEST_shaders.xxx")
        self.assertEqual(body, header + payload)

    def test_ue3_body_32bit_chunk_unchanged(self):
        ss = _load_shader_split()
        header = ss.UE3_TAG + struct.pack("<HH", 0x0360, 0x0000) + b"\x00" * 24
        payload = b"ARKHAM_PAYLOAD_" * 300
        comp = zlib.compress(payload)
        chunk32 = (
            ss.UE3_TAG
            + struct.pack("<III", 0x20000, len(comp), len(payload))
            + struct.pack("<II", len(comp), len(payload))
            + comp
        )
        raw = header + chunk32
        body = ss.ue3_body(raw, "/CombinedShaderCache-Switch.xxx")
        self.assertEqual(body, header + payload)

    def test_ue3_body_64bit_nonzero_footer_and_gap(self):
        ss = _load_shader_split()
        header = ss.UE3_TAG + struct.pack("<HH", 0x0300, 0x009D) + b"\x00" * 32
        p1 = b"CHUNK_ONE_SHADER_DATA_" * 200
        p2 = b"CHUNK_TWO_SHADER_DATA_" * 200
        c1, c2 = zlib.compress(p1), zlib.compress(p2)
        chunk1 = (
            ss.UE3_TAG + b"\x00\x00\x00\x00"
            + struct.pack("<QQQ", 0x20000, len(c1), len(p1))
            + struct.pack("<QQ", len(c1), len(p1))
            + c1
        )
        chunk2 = (
            ss.UE3_TAG + b"\x00\x00\x00\x00"
            + struct.pack("<QQQ", 0x20000, len(c2), len(p2))
            + struct.pack("<QQ", len(c2), len(p2))
            + c2
        )
        gap = b"\xAA\xBB\xCC\xDD" * 4
        footer = bytes.fromhex("6d6b6f004f0000000000000000000000")  # MK11 mko\0 footer
        raw = header + chunk1 + gap + chunk2 + footer
        body = ss.ue3_body(raw, "/Asset/BGND_CYBERLINKUEIASSEMBLY_ScriptAssets.xxx")
        self.assertEqual(body, header + p1 + p2)

    def test_ue3_block_decode_oodle_fastpath(self):
        ss = _load_shader_split()
        orig_oodle = ss.oodle
        called = []
        def fake_oodle(blk, u):
            called.append((blk[:2], u))
            return b"Z" * u
        ss.oodle = fake_oodle
        try:
            out = ss._ue3_block_decode(b"\x8c\x06FAKE_OODLE_STREAM", 64)
            self.assertEqual(out, b"Z" * 64)
            self.assertEqual(called, [(b"\x8c\x06", 64)])
        finally:
            ss.oodle = orig_oodle


    def test_ue3_body_64bit_skips_unsupported_codec02_chunk(self):
        ss = _load_shader_split()
        orig_oodle = ss.oodle
        def fake_oodle(blk, u):
            if blk[:2] == b"\x8c\x02":
                raise SystemExit("[RED] Oodle- or LZ5-compressed game files: unsupported codec 0x02")
            if blk[:2] == b"\x8c\x06":
                return b"MK11_KRAKEN_SHADER_BODY_" * 4
            return b"X" * u
        ss.oodle = fake_oodle
        try:
            header = ss.UE3_TAG + struct.pack("<HH", 0x0300, 0x009D) + b"\x00" * 32
            b0 = b"\x8c\x02" + b"\x00" * 30
            b1 = b"\x8c\x06" + b"\x00" * 30
            chunk0 = (
                ss.UE3_TAG + b"\x00\x00\x00\x00"
                + struct.pack("<QQQ", 0x20000, len(b0), 64)
                + struct.pack("<QQ", len(b0), 64)
                + b0
            )
            chunk1 = (
                ss.UE3_TAG + b"\x00\x00\x00\x00"
                + struct.pack("<QQQ", 0x20000, len(b1), 96)
                + struct.pack("<QQ", len(b1), 96)
                + b1
            )
            body = ss.ue3_body(header + chunk0 + chunk1, "/Asset/LiuKang_B_Fatality_shaders.xxx")
            self.assertEqual(body, header + (b"MK11_KRAKEN_SHADER_BODY_" * 4))
        finally:
            ss.oodle = orig_oodle


if __name__ == "__main__":
    unittest.main()
