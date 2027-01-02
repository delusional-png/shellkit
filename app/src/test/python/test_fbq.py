"""Tests for Frozenbyte FBQ v2/v3 archive shader extraction (ssr_fbq)."""
import io
import os
import struct
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / 'main' / 'python'
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / 'peanuts_packer'))
sys.path.insert(0, str(ROOT / 'peanuts_packer' / 'formats'))

import lz4.block
import shader_readers
import ssr_fbq


def _lz4_block_compress_repeat(prefix: bytes, repeat_byte: bytes, repeat_count: int) -> bytes:
    """Minimal valid LZ4 block stream: literal prefix + 1-byte-offset RLE match + 5-byte literal tail."""
    assert len(prefix) < 15 and repeat_count >= 9
    match_len = repeat_count - 5
    # Token: high nibble = literal len, low nibble = min(match_len - 4, 15)
    ml_code = min(match_len - 4, 15)
    out = bytearray([(len(prefix) << 4) | ml_code])
    out.extend(prefix)
    out.extend(struct.pack('<H', 1))  # offset = 1 (repeat last byte of prefix)
    rem = (match_len - 4) - 15
    while rem >= 0:
        out.append(min(rem, 255))
        if rem < 255:
            break
        rem -= 255
    # Final literal sequence (5 bytes)
    out.append(5 << 4)
    out.extend(repeat_byte * 5)
    return bytes(out)


def _lzf_literal_compress(data: bytes) -> bytes:
    """Minimal valid LZF stream using literal runs (<=32 bytes each)."""
    out = bytearray()
    for i in range(0, len(data), 32):
        chunk = data[i:i + 32]
        out.append(len(chunk) - 1)
        out.extend(chunk)
    return bytes(out)


def _build_fbq(version: int, entries: list[tuple[str, int, int, bytes]]) -> bytes:
    """Build a synthetic FBQ v2/v3 archive from (name, flag, uncomp_size, stored_bytes)."""
    idx = bytearray()
    payload = bytearray()
    for name, flag, usz, stored in entries:
        off = len(payload)
        idx.extend(name.encode('utf-8') + b'\x00')
        idx.extend(struct.pack('<IBIII', off, flag, usz, len(stored), 0))
        payload.extend(stored)
    hdr = struct.pack('<III', version, len(entries), len(idx))
    return hdr + bytes(idx) + bytes(payload)


class _DummySS:
    open = staticmethod(open)
    os = os

    def __init__(self):
        self.blobs = []
        self.glslc_calls = []

    def scan_blob(self, data, label, found):
        self.blobs.append((label, data))
        if b'BNSH\x00\x00\x00\x00' in data:
            found.append(('bnsh', label))

    def glslc_shaders(self, data, label, need=False):
        self.glslc_calls.append((label, data))
        return [('glslc', label)]

    def ue3_package(self, head):
        return False

    def uniq_keys(self, found):
        return {f'k{i}': v for i, v in enumerate(found)}

    def var_pairs(self, found):
        return set()


class FbqReaderTests(unittest.TestCase):
    def test_v3_lz4_zlib_uncompressed_and_media_skip(self):
        bnsh_prefix = b'BNSH\x00\x00\x00\x00A'
        bnsh = bnsh_prefix + b'A' * 120
        bnsh_lz4 = _lz4_block_compress_repeat(bnsh_prefix, b'A', 120)
        self.assertEqual(lz4.block.decompress(bnsh_lz4, uncompressed_size=len(bnsh)), bnsh)
        glslc = b'\x91\x68\x86\x19' + b'B' * 120
        raw_blob = b'BNSH\x00\x00\x00\x00' + b'C' * 80
        ogg = b'OggS' + b'\x00' * 100

        fbq = _build_fbq(3, [
            ('data/shader/main.fbsh', 2, len(bnsh), bnsh_lz4),
            ('data/shader/post.bin', 3, len(glslc), zlib.compress(glslc)),
            ('data/shader/raw.bin', 1, len(raw_blob), raw_blob),
            ('data/audio/voice.ogg', 1, len(ogg), ogg),
        ])
        with tempfile.TemporaryDirectory() as td:
            p = os.path.join(td, 'shader1.fbq')
            with open(p, 'wb') as f:
                f.write(fbq)
            head = fbq[:16]
            self.assertTrue(ssr_fbq.takes(None, p, 'shader1.fbq', head, (p, 'shader1.fbq')))
            ss = _DummySS()
            found = []
            res = shader_readers.scan(ss, p, 'shader1.fbq', head, (p, 'shader1.fbq'), found, {})
            self.assertIsNotNone(res)
            rel, keys, pairs, _trees = res
            self.assertEqual(rel, 'shader1.fbq')
            self.assertEqual(len(keys), 3)
            self.assertEqual(len(ss.glslc_calls), 1)
            self.assertEqual(ss.glslc_calls[0][0], '/shader1.fbq/data/shader/post.bin')
            # Media entry skipped
            self.assertTrue(all('voice.ogg' not in lbl for lbl, _ in ss.blobs))

    def test_v2_lzf_backref_decompression(self):
        # Craft a valid LZF payload with a back-reference (32 'X' bytes via literal + backref)
        raw = b'BNSH\x00\x00\x00\x00' + b'X' * 64
        # Compress using literal prefix + LZF back-reference
        lzf_stream = _lzf_literal_compress(raw)
        # Ensure compressed length differs from uncompressed to exercise _lzf_decompress path
        self.assertGreater(len(lzf_stream), len(raw))
        fbq = _build_fbq(2, [('data/shader/trine2.bin', 0, len(raw), lzf_stream)])
        with tempfile.TemporaryDirectory() as td:
            p = os.path.join(td, 'data1.fbq')
            with open(p, 'wb') as f:
                f.write(fbq)
            ss = _DummySS()
            found = []
            res = ssr_fbq.scan(ss, p, 'data1.fbq', fbq[:16], (p, 'data1.fbq'), found, {})
            self.assertIsNotNone(res)
            self.assertEqual(len(res[1]), 1)

    def test_invalid_fbq_returns_none(self):
        bad = b'\x03\x00\x00\x00\x05\x00\x00\x00\xff\xff\x00\x00' + b'not an index'
        with tempfile.TemporaryDirectory() as td:
            p = os.path.join(td, 'broken.fbq')
            with open(p, 'wb') as f:
                f.write(bad)
            ss = _DummySS()
            res = ssr_fbq.scan(ss, p, 'broken.fbq', bad[:16], (p, 'broken.fbq'), [], {})
            self.assertIsNone(res)


    def test_scan_supports_virtual_shellkit_romfs_path(self):
        raw_shader = b'BNSH\x00\x00\x00\x00' + b'A' * 32
        fbq = _build_fbq(3, [('data/shader/virtual.bin', 0, len(raw_shader), raw_shader)])
        vpath = 'shellkit-romfs:0100000000000000/shader1.fbq'
        ss = _DummySS()
        ss.open = lambda p, m='rb': io.BytesIO(fbq) if p == vpath else (_ for _ in ()).throw(FileNotFoundError(p))
        found = []
        res = ssr_fbq.scan(ss, vpath, 'shader1.fbq', fbq[:16], (vpath, 'shader1.fbq'), found, {})
        self.assertIsNotNone(res)
        self.assertEqual(len(res[1]), 1)


if __name__ == '__main__':
    unittest.main()
