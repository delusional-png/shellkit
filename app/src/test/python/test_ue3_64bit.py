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


if __name__ == "__main__":
    unittest.main()
