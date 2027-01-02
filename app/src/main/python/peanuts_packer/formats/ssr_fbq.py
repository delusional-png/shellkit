# Frozenbyte FBQ v2 / v3 archives (Trine 1–4, Nine Parchments, Shadwen).
# Layout: <III header (version 2 or 3, entry_count, index_size), followed by index_size bytes of
# records (null-terminated path + <IBIII offset/flag/uncomp_size/comp_size/checksum, or 64-bit
# <QBIII offset fallback), followed by member payloads at (12 + index_size + data_offset).
# Members are uncompressed, LZ4 block (Trine 3+), LZF (Trine 1/2), zlib, or Zstandard.
# A reader of shader_split.py: shader_readers.py has the contract and the order
import os
import struct
import zlib

MAGICS = ((0, b'\x02\x00\x00\x00'), (0, b'\x03\x00\x00\x00\x01\x00\x00\x00'))
JOB = None

_SKIP_EXTS = frozenset((
    '.ogg', '.wav', '.wem', '.bnk', '.ttf', '.otf',
    '.png', '.jpg', '.jpeg', '.tga', '.bmp', '.dds',
    '.bik', '.bk2', '.mp4', '.webm', '.avi',
    '.fbr', '.lua', '.lub', '.txt', '.xml', '.json', '.csv',
))
_MAX_INDEX = 64 * 1024 * 1024
_MAX_MEMBER = 64 * 1024 * 1024
_GLSLC_MAGIC = b'\x91\x68\x86\x19'
_ZSTD_MAGIC = b'\x28\xb5\x2f\xfd'


def takes(ss, path, rel, head, args):
    return (
        rel.lower().endswith('.fbq')
        and len(head) >= 12
        and head[:4] in (b'\x02\x00\x00\x00', b'\x03\x00\x00\x00')
    )


def _lzf_decompress(src, expected_len):
    out = bytearray()
    i, n = 0, len(src)
    while i < n:
        ctrl = src[i]
        i += 1
        if ctrl < 32:
            lit = ctrl + 1
            if i + lit > n:
                return None
            out.extend(src[i:i + lit])
            i += lit
        else:
            length = ctrl >> 5
            ref = len(out) - ((ctrl & 0x1F) << 8) - 1
            if length == 7:
                if i >= n:
                    return None
                length += src[i]
                i += 1
            if i >= n:
                return None
            ref -= src[i]
            i += 1
            if ref < 0:
                return None
            length += 2
            for _ in range(length):
                out.append(out[ref])
                ref += 1
        if len(out) > expected_len:
            return None
    return bytes(out) if len(out) == expected_len else None


def _parse_index(buf, count, fmt, tail_size):
    entries = []
    pos, end = 0, len(buf)
    for _ in range(count):
        nul = buf.find(0, pos)
        if nul < 0 or nul + 1 + tail_size > end:
            return None
        name = buf[pos:nul].decode('utf-8', 'replace')
        off, flag, usz, csz, _crc = struct.unpack_from(fmt, buf, nul + 1)
        entries.append((name, off, flag, usz, csz))
        pos = nul + 1 + tail_size
    if pos != end:
        return None
    return entries


def _decompress_member(raw, usz, flag, version):
    if usz == 0:
        return b''
    if len(raw) == usz:
        return raw
    if raw[:4] == _ZSTD_MAGIC:
        try:
            import zstandard
            data = zstandard.ZstdDecompressor().decompress(raw, max_output_size=usz)
            if len(data) == usz:
                return data
        except Exception:
            pass
    try:
        import lz4.block
        data = lz4.block.decompress(raw, uncompressed_size=usz)
        if len(data) == usz:
            return data
    except Exception:
        pass
    if raw[:1] == b'\x78':
        try:
            data = zlib.decompress(raw)
            if len(data) == usz:
                return data
        except Exception:
            pass
    return _lzf_decompress(raw, usz)


def _read_index(f, fsize):
    if fsize < 12:
        return None
    hdr = f.read(12)
    version, count, index_size = struct.unpack('<III', hdr)
    if version not in (2, 3) or index_size == 0 or index_size > _MAX_INDEX or 12 + index_size > fsize:
        return None
    index_buf = f.read(index_size)
    entries = _parse_index(index_buf, count, '<IBIII', 17)
    if entries is None:
        entries = _parse_index(index_buf, count, '<QBIII', 21)
    if entries is None:
        return None
    return version, 12 + index_size, entries


def iter_fbq_members(f, fsize, version, data_base, entries, skip_media=True):
    """Stream (member_name, data) one entry at a time to keep Android worker RAM low."""
    for name, off, flag, usz, csz in entries:
        if usz == 0 or usz > _MAX_MEMBER or csz > _MAX_MEMBER:
            continue
        if skip_media and os.path.splitext(name)[1].lower() in _SKIP_EXTS:
            continue
        if data_base + off + csz > fsize:
            continue
        f.seek(data_base + off)
        raw = f.read(csz)
        if len(raw) != csz:
            continue
        data = _decompress_member(raw, usz, flag, version)
        if data:
            yield name, data


def scan(ss, path, rel, head, args, found, trees):
    with ss.open(path, 'rb') as f:
        f.seek(0, os.SEEK_END)
        fsize = f.tell()
        f.seek(0)
        parsed = _read_index(f, fsize)
        if parsed is None:
            return None
        version, data_base, entries = parsed
        for name, data in iter_fbq_members(f, fsize, version, data_base, entries, skip_media=True):
            member_label = f'/{rel}/{name.lstrip("/")}'
            before = len(found)
            ss.scan_blob(data, member_label, found)
            if len(found) == before and _GLSLC_MAGIC in data:
                found += ss.glslc_shaders(data, member_label, need=False)
    return rel, ss.uniq_keys(found), ss.var_pairs(found), trees
