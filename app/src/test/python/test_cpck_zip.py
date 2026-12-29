#!/usr/bin/env python3
"""Unit tests for CryEngine CPCK v10 (.fxcb) shader extraction and ZIP member error isolation."""
import os
import pathlib
import struct
import sys
import tempfile
import zipfile
import zlib

ROOT = pathlib.Path(__file__).resolve().parents[3]
PY_ROOT = ROOT / "src" / "main" / "python"
PACKER_ROOT = PY_ROOT / "peanuts_packer"
FORMATS_ROOT = PACKER_ROOT / "formats"

for p in (str(FORMATS_ROOT), str(PACKER_ROOT), str(PY_ROOT)):
    if p not in sys.path:
        sys.path.insert(0, p)


def _build_nvn_gfx_code(stage: str, payload: bytes = b"\x2a" * 16) -> bytes:
    # 0x30 header (GFX_MAGIC at +0) + 0x50 SPH (stage in word 0 bits 10..13) + instructions
    sph_type = {"vs": 1, "ps": 5}[stage]
    code = bytearray(0x30 + 0x50 + max(0x10, len(payload)))
    code[0:4] = bytes.fromhex("78563412")  # GFX_MAGIC
    sph_word0 = (sph_type << 10) | (3 << 5) | 1  # version=3, type=1
    struct.pack_into("<I", code, 0x30, sph_word0)
    if stage == "ps":
        code[0x48] = 0xFF  # generic input attr 0 read (for separable_pairs test)
    code[0x80 : 0x80 + len(payload)] = payload
    return bytes(code)


def _build_nvn_ctl(code_len: int) -> bytes:
    ctl = bytearray(0x880)
    ctl[0:4] = bytes.fromhex("34127698")  # CTL_MAGIC
    struct.pack_into("<I", ctl, 0x20, 0x880)
    struct.pack_into("<I", ctl, 0x704, code_len)
    return bytes(ctl)


def _build_cpck_cache(stage: str) -> bytes:
    code = _build_nvn_gfx_code(stage)
    ctl = _build_nvn_ctl(len(code))
    record = bytearray(0x65)
    record[1] = 1 if stage == "ps" else 0
    # Descriptor starts at offset 5 inside record
    struct.pack_into("<I", record, 5 + 0x10, 0x60 + len(code) + len(ctl))
    struct.pack_into("<I", record, 5 + 0x54, len(code))
    struct.pack_into("<I", record, 5 + 0x58, len(ctl))
    struct.pack_into("<I", record, 5 + 0x5C, 0x60 + len(code))
    record.extend(code)
    record.extend(ctl)

    b = bytearray(b"CPCK" + b"\x00" * 16)
    struct.pack_into("<I", b, 4, 10)  # version 10
    struct.pack_into("<I", b, 8, 2)   # 2 directory entries pointing to same payload (dedup test)
    struct.pack_into("<I", b, 16, len(record))
    for i in range(0, len(record), 8):
        b.append(0xFF)
        b.extend(record[i : i + 8])

    dir_off = len(b)
    struct.pack_into("<I", b, 12, dir_off)
    b.extend(b"\x00" * 24)
    packed = 0x8C000000 | (dir_off - 16)
    for row in (dir_off, dir_off + 12):
        struct.pack_into("<I", b, row + 4, packed)
        struct.pack_into("<I", b, row + 8, 16)
    return bytes(b)


def _make_zip_with_backslash_local(files: list[tuple[str, bytes]], deflate: bool) -> bytes:
    buf = bytearray()
    cdir = bytearray()
    for name, data in files:
        comp = zlib.compress(data)[2:-4] if deflate else data
        crc = zlib.crc32(data) & 0xFFFFFFFF
        local_name = name.replace("/", "\\").encode("ascii")
        cd_name = name.encode("ascii")
        method = 8 if deflate else 0
        lh = struct.pack(
            "<4sHHHHHIIIHH",
            b"PK\x03\x04", 20, 0, method, 0, 0, crc, len(comp), len(data), len(local_name), 0
        )
        cd = struct.pack(
            "<4sHHHHHHIIIHHHHHII",
            b"PK\x01\x02", 20, 20, 0, method, 0, 0, crc, len(comp), len(data),
            len(cd_name), 0, 0, 0, 0, 0, len(buf)
        )
        buf.extend(lh)
        buf.extend(local_name)
        buf.extend(comp)
        cdir.extend(cd)
        cdir.extend(cd_name)
    eocd = struct.pack(
        "<4sHHHHIIH",
        b"PK\x05\x06", 0, 0, len(files), len(files), len(cdir), len(buf), 0
    )
    buf.extend(cdir)
    buf.extend(eocd)
    return bytes(buf)


def main() -> None:
    with tempfile.TemporaryDirectory(prefix="shellkit_cpck_") as tmp:
        tid = "0100E66010ADE000"
        game_dir = pathlib.Path(tmp) / tid
        game_dir.mkdir(parents=True, exist_ok=True)
        (game_dir / "game.tsv").write_text(
            f"title_id\t{tid}\nname\tCrysisTest\nromfs_marker\ttest.pak\nshader_note\ttest\n",
            encoding="utf-8",
        )
        os.environ["DM_GAMES_DIR"] = tmp
        os.environ["DM_GAME"] = tid

        import shader_split as ss

        # 1. LZSS exact + overlapping + rejection tests (mirrors upstream cpck.rs)
        lzss_sample = bytes([7, 0, 0, 0, 1, ord("x"), 0xEE, 0xF3])
        assert ss.cpck_lzss_decode(lzss_sample, 7) == b"xxxxxxx"
        assert ss.cpck_lzss_decode(lzss_sample, 6) is None
        assert ss.cpck_lzss_decode(lzss_sample + b"\x00", 7) is None
        assert ss.cpck_lzss_decode(bytes([3, 0, 0, 0, 0, 0, 0]), 3) == b"   "
        assert ss.cpck_lzss_decode(bytes([2, 0, 0, 0, 0, 0, 0]), 3) is None

        # 2. Loose .FXCB (case-insensitive) + SINGLE_STAGE tag
        vs_cache = _build_cpck_cache("vs")
        ps_cache = _build_cpck_cache("ps")
        assert "#CPCK@" in ss.SINGLE_STAGE

        out = ss.Shaders()
        ss.scan_blob(vs_cache, "/Engine/Shaders/a.FXCB", out)
        assert len(out) == 1, f"expected 1 shader, got {len(out)}"
        assert out.seen[0][1] == "vs"
        assert "#CPCK@" in out.seen[0][0]

        # Non-.fxcb CPCK file must be ignored (unrelated lookup tables)
        out_other = ss.Shaders()
        ss.scan_blob(vs_cache, "/Engine/lookup.cpck", out_other)
        assert len(out_other) == 0

        # 3. Malformed CPCK must raise SystemExit (via red())
        for flip_idx in (4, 8, 12, 16, 21 + 1, len(vs_cache) - 8, len(vs_cache) - 4):
            bad = bytearray(vs_cache)
            bad[flip_idx] ^= 1
            raised = False
            try:
                ss.scan_blob(bytes(bad), "/a.fxcb", ss.Shaders())
            except SystemExit:
                raised = True
            assert raised, f"corrupt CPCK at byte {flip_idx} should have been rejected"

        # 4. ZIP (.pak) with backslash local names, stored + Deflate, bad CRC neighbor, and corrupt .fxcb neighbor
        for deflate in (False, True):
            pak_bytes = bytearray(
                _make_zip_with_backslash_local(
                    [
                        ("shaders/a.fxcb", vs_cache),
                        ("broken.bin", b"broken-payload"),
                        ("shaders/bad.fxcb", b"CPCK"),
                        ("textures/tile1_1.raw", b"raw-terrain-bytes"),
                        ("shaders/b.fxcb", ps_cache),
                    ],
                    deflate=deflate,
                )
            )
            if not deflate:
                # Corrupt stored 'broken-payload' in place to trigger BadZipFile CRC-32 error
                pos = pak_bytes.find(b"broken-payload")
                assert pos >= 0
                pak_bytes[pos] ^= 1

            pak_path = pathlib.Path(tmp) / f"test_{int(deflate)}.pak"
            pak_path.write_bytes(bytes(pak_bytes))

            out_zip = ss.Shaders()
            with zipfile.ZipFile(pak_path) as zf:
                names = [i.filename for i in zf.infolist()]
            ss.zip_shaders(str(pak_path), "gamec1c/shadercache.pak", names, out_zip)
            stages = sorted(s for _, s, _ in out_zip.seen)
            assert stages == ["ps", "vs"], f"deflate={deflate}: expected ['ps', 'vs'], got {stages}"
            keys = ss.uniq_keys(out_zip)
            pairs, cover = ss.separable_pairs(keys)
            assert len(keys) == 2 and len(cover) == 1 and len(pairs) == 1, f"expected 1 vs/ps pair, got keys={len(keys)} cover={len(cover)} pairs={len(pairs)}"

        # 5. terraintexture.pak skips .raw without even raising CRC errors
        tt_bytes = bytearray(
            _make_zip_with_backslash_local([("tile5_6.raw", b"broken-terrain")], deflate=False)
        )
        tpos = tt_bytes.find(b"broken-terrain")
        tt_bytes[tpos] ^= 1
        tt_path = pathlib.Path(tmp) / "terraintexture.pak"
        tt_path.write_bytes(bytes(tt_bytes))
        out_tt = ss.Shaders()
        ss.zip_shaders(str(tt_path), "gamec1c/levels/harbor/terraintexture.pak", ["tile5_6.raw"], out_tt)
        assert len(out_tt) == 0

        # 6. Control-first .ncso standalone NVN shader objects (GRANDIA HD Collection layout)
        vs_code = _build_nvn_gfx_code("vs", b"\x11" * 0x180)
        ps_code = _build_nvn_gfx_code("ps", b"\x22" * 0x180)
        vs_ctl = _build_nvn_ctl(len(vs_code))
        ps_ctl = _build_nvn_ctl(len(ps_code))
        # Layout A: [u32 nctl][ctl][u32 ncode][code]
        ncso_vs_a = struct.pack("<I", len(vs_ctl)) + vs_ctl + struct.pack("<I", len(vs_code)) + vs_code
        ncso_ps_a = struct.pack("<I", len(ps_ctl)) + ps_ctl + struct.pack("<I", len(ps_code)) + ps_code
        out_ncso = ss.Shaders()
        ss.scan_blob(ncso_vs_a, "/shader_v.ncso", out_ncso)
        ss.scan_blob(ncso_ps_a, "/shader_p.ncso", out_ncso)
        assert len(out_ncso) == 2
        assert sorted(s for _, s, _ in out_ncso.seen) == ["ps", "vs"]
        assert all(w.endswith("#NCSO") for w, _, _ in out_ncso.seen)
        ncso_keys = ss.uniq_keys(out_ncso)
        ncso_pairs, ncso_cover = ss.separable_pairs(ncso_keys)
        assert len(ncso_keys) == 2 and len(ncso_cover) == 1 and len(ncso_pairs) == 1

        # Layout B: [u32 nctl][ctl][code] (no u32 ncode prefix)
        ncso_vs_b = struct.pack("<I", len(vs_ctl)) + vs_ctl + vs_code
        out_ncso_b = ss.Shaders()
        ss.scan_blob(ncso_vs_b, "/shader_v_raw.ncso", out_ncso_b)
        assert len(out_ncso_b) == 1 and out_ncso_b.seen[0][1] == "vs"

        # Negative test: truncated .ncso must return 0 shaders without raising
        out_ncso_bad = ss.Shaders()
        ss.scan_blob(ncso_vs_a[:-16], "/bad.ncso", out_ncso_bad)
        assert len(out_ncso_bad) == 0

    print("test_cpck_zip: OK")


if __name__ == "__main__":
    main()
