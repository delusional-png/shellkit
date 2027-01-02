# Ubisoft UbiArt Framework .ipk archives (Rayman Legends: Definitive Edition bundle_nn.ipk,
# Child of Light, Valiant Hearts, Just Dance): big-endian header (magic 0x50EC12BA) + entry table
# + raw / zlib / LZMA payloads. Streams only shader-relevant entries (skipping enginedata/shaders_dev/
# and media/texture/audio assets) so multi-GB .ipk bundles scan in <1s with tiny RAM usage.
# A reader of shader_split.py: shader_readers.py has the contract and the order.
import lzma
import os
import struct
import zlib

IPK_MAGIC = b'\x50\xec\x12\xba'
MAGICS = ((0, IPK_MAGIC),)
JOB = None

_GLSLC_MAGIC = b'\x91\x68\x86\x19'
_MAX_INDEX_BYTES = 64 * 1024 * 1024
_MAX_ENTRY_BYTES = 64 * 1024 * 1024
_MAX_ENTRIES = 500_000

_SHADER_EXTS = (
    '.fxb', '.fxb.ckd', '.bnsh', '.bnsh.ckd', '.sharc', '.sharcb',
    '.glslc', '.spv', '.nvn', '.shd', '.shd.ckd', '.fx', '.fx.ckd',
)
_SKIP_EXTS = (
    '.tga', '.dds', '.png', '.jpg', '.jpeg', '.bmp', '.webp',
    '.wav', '.ogg', '.opus', '.mp3', '.mp4', '.webm', '.bik', '.bk2',
    '.txt', '.xml', '.json', '.lua', '.csv', '.tsv', '.loc8',
    '.act', '.anm', '.isc', '.frz', '.gmt', '.pbk', '.tpl', '.msh',
)


def _join_ipk_path(s1, s2):
    a = s1.replace('\\', '/').lstrip('/')
    b = s2.replace('\\', '/').lstrip('/')
    if a.endswith('/') or ('/' in a and '/' not in b):
        full = a + b
    elif b.endswith('/') or ('/' in b and '/' not in a):
        full = b + a
    elif a and b:
        full = a + '/' + b
    else:
        full = a or b
    while '//' in full:
        full = full.replace('//', '/')
    return full.lstrip('/')


def _decode_name(raw):
    raw = raw.rstrip(b'\x00')
    if b'\x00' in raw:
        return None
    try:
        s = raw.decode('utf-8')
    except UnicodeDecodeError:
        return None
    if any(ord(ch) < 0x20 for ch in s):
        return None
    return s


def _try_parse_entries(tbl, start, num_files, base_offset, file_size):
    if num_files == 0:
        return (start, []) if start == base_offset else None
    if num_files < 0 or num_files > _MAX_ENTRIES or start > base_offset:
        return None
    pos = start
    entries = []
    for _ in range(num_files):
        if pos + 20 > base_offset:
            return None
        num_offsets, size, zsize = struct.unpack_from('>3I', tbl, pos)
        pos += 12
        if not (1 <= num_offsets <= 16):
            return None
        # timestamp (u64) + num_offsets * offset (u64)
        need = 8 + 8 * num_offsets + 4
        if pos + need > base_offset:
            return None
        pos += 8  # timestamp
        first_off = struct.unpack_from('>Q', tbl, pos)[0]
        pos += 8 * num_offsets
        s1_len = struct.unpack_from('>I', tbl, pos)[0]
        pos += 4
        if s1_len > 1024 or pos + s1_len + 4 > base_offset:
            return None
        s1 = _decode_name(tbl[pos:pos + s1_len])
        if s1 is None:
            return None
        pos += s1_len
        s2_len = struct.unpack_from('>I', tbl, pos)[0]
        pos += 4
        if s2_len > 1024 or pos + s2_len + 8 > base_offset:
            return None
        s2 = _decode_name(tbl[pos:pos + s2_len])
        if s2 is None:
            return None
        pos += s2_len
        pos += 8  # checksum (u32) + flags (u32)
        stored = zsize if zsize > 0 else size
        abs_off = base_offset + first_off
        if abs_off + stored > file_size:
            return None
        entries.append((_join_ipk_path(s1, s2), abs_off, size, zsize))
    return pos, entries


def parse_ipk(f, file_size):
    """Parse UbiArt IPK header and entry table across versions 3/4/5/7/8.
    Returns list of (path, abs_offset, uncomp_size, comp_size) or None if invalid."""
    if file_size < 44:
        return None
    f.seek(0)
    hdr = f.read(min(56, file_size))
    if len(hdr) < 44 or hdr[:4] != IPK_MAGIC:
        return None
    _version, _platform, base_offset, count_10 = struct.unpack_from('>4I', hdr, 4)
    if base_offset < 44 or base_offset > file_size or base_offset > _MAX_INDEX_BYTES:
        return None

    f.seek(0)
    tbl = f.read(base_offset)
    if len(tbl) < base_offset:
        return None

    candidates = []
    if len(hdr) >= 48:
        candidates.append((48, count_10))
        count_2c = struct.unpack_from('>I', hdr, 44)[0]
        if count_2c != count_10:
            candidates.append((48, count_2c))
    candidates.append((44, count_10))
    if len(hdr) >= 52:
        candidates.append((52, count_10))
        count_30 = struct.unpack_from('>I', hdr, 48)[0]
        if count_30 != count_10:
            candidates.append((52, count_30))

    best = None
    best_slack = None
    seen = set()
    for start, n in candidates:
        if (start, n) in seen:
            continue
        seen.add((start, n))
        res = _try_parse_entries(tbl, start, n, base_offset, file_size)
        if res is None:
            continue
        end_pos, entries = res
        slack = base_offset - end_pos
        if slack == 0:
            return entries
        if best is None or slack < best_slack:
            best = entries
            best_slack = slack
    return best


def _want_entry(inner_path):
    low = inner_path.lower()
    if '/shaders_dev/' in low or low.startswith('shaders_dev/'):
        return False
    if low.endswith(_SHADER_EXTS):
        return True
    if '/shaders/' in low or low.startswith('shaders/'):
        base = low[:-4] if low.endswith('.ckd') else low
        if not base.endswith(_SKIP_EXTS):
            return True
    return False


def _decompress_entry(raw, size, zsize):
    if zsize == 0:
        return raw
    try:
        return zlib.decompress(raw)
    except zlib.error:
        pass
    try:
        return zlib.decompress(raw, -15)
    except zlib.error:
        pass
    try:
        return lzma.decompress(raw)
    except lzma.LZMAError:
        return None


def iter_ipk_shader_members(f, file_size):
    entries = parse_ipk(f, file_size)
    if entries is None:
        return None

    def _gen():
        for inner_path, abs_off, size, zsize in entries:
            if not _want_entry(inner_path):
                continue
            stored = zsize if zsize > 0 else size
            if stored <= 0 or stored > _MAX_ENTRY_BYTES or size > _MAX_ENTRY_BYTES:
                continue
            f.seek(abs_off)
            raw = f.read(stored)
            if len(raw) < stored:
                continue
            data = _decompress_entry(raw, size, zsize)
            if data:
                yield inner_path, data

    return _gen()


def scan(ss, path, rel, head, args, found, trees):
    with ss.open(path, 'rb') as f:
        f.seek(0, os.SEEK_END)
        file_size = f.tell()
        members = iter_ipk_shader_members(f, file_size)
        if members is None:
            return None
        for inner_path, data in members:
            member_label = f'/{rel}/{inner_path}'
            before = len(found)
            ss.scan_blob(data, member_label, found)
            if len(found) == before and _GLSLC_MAGIC in data:
                found += ss.glslc_shaders(data, member_label, need=False)
    return rel, ss.uniq_keys(found), ss.var_pairs(found), trees
