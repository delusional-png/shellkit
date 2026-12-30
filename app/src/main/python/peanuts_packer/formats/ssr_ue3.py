# An Unreal Engine 3 global shader cache (BMSG) or package (ue3_body, ue3_shaders: Batman: Arkham Knight;
# LZ4-compressed NVN [code][ctl] records: Outlast 2).
# A reader of shader_split.py: shader_readers.py has the contract and the order
import re
import struct

MAGICS = ((0, b'BMSG'), (0, bytes.fromhex('c1832a9e')))
JOB = None

_ZERO44 = b'\x00' * 44
_CS_0C05_RE = re.compile(rb'\x0c\x05.{4}\x00.{5}\x00\x00', re.DOTALL)


def _try_lz4_nvn_fast(d, hit, ctl_m):
    """Fast native-C LZ4 decode via the UE3 [0x0c][stage][comp_total:u32][ncode:u16][nctl:u16] header (releases GIL)."""
    try:
        import lz4.block as _lz4b
    except Exception:
        return None
    n = len(d)
    for back in (1, 2, 3, 4):
        s = hit - back
        if s < 14:
            continue
        hi = d[s] >> 4
        if back == 1 and not (4 <= hi < 15):
            continue
        if back > 1 and hi != 15:
            continue
        lo = max(0, s - 64)
        for h in range(s - 14, lo - 1, -1):
            if d[h] != 0x0c or d[h + 1] > 5:
                continue
            comp8, ncode, nctl = struct.unpack_from('<IHH', d, h + 2)
            if not (0x80 <= ncode <= 0xf000) or (ncode & 0xff) != 0:
                continue
            if not (0x760 <= nctl <= 0xffff):
                continue
            c_len = comp8 - (s - (h + 6))
            if not (0x10 <= c_len <= 0x40000) or s + c_len > n:
                continue
            try:
                dec = _lz4b.decompress(d[s:s + c_len], uncompressed_size=ncode + nctl)
            except Exception:
                continue
            if len(dec) == ncode + nctl and dec[ncode:ncode + 4] == ctl_m:
                return dec[:ncode], dec[ncode:]
    return None


def _lz4_decode_nvn_record(src, start, gfx_m, cs_m, ctl_m, max_out=0x40000):
    """Decode just enough LZ4 bytes to extract one complete [code][ctl] NVN shader record."""
    out = bytearray()
    i = start
    n = len(src)
    hdr_checked = False
    target_len = max_out
    ctl_pos = -1
    search_from = 0x34
    next_check = 0x800

    while i < n and len(out) < target_len:
        tok = src[i]
        i += 1
        lit = tok >> 4
        if lit == 15:
            while i < n:
                b = src[i]
                i += 1
                lit += b
                if b != 255:
                    break
        if i + lit > n:
            break
        out.extend(src[i:i + lit])
        i += lit

        lo = len(out)
        if not hdr_checked and lo >= 48:
            hdr_checked = True
            if out[:4] == gfx_m:
                if out[4:48] != _ZERO44:
                    return None
            elif out[:4] != cs_m:
                return None

        if lo >= next_check:
            if ctl_pos < 0:
                c = out.find(ctl_m, search_from)
                if c >= 0:
                    ctl_pos = c
                    next_check = c + 0x708
                    if target_len > c + 0x10000:
                        target_len = c + 0x10000
                else:
                    search_from = max(0x34, lo - 4)
                    next_check = lo + 0x800
            if ctl_pos >= 0 and lo >= ctl_pos + 0x708:
                ncode = struct.unpack_from('<I', out, ctl_pos + 0x704)[0]
                nctl = struct.unpack_from('<I', out, ctl_pos + 0x20)[0]
                if ncode != ctl_pos or not (0x760 <= nctl <= 0x10000):
                    return None
                exact_end = ctl_pos + nctl
                if exact_end < target_len:
                    target_len = exact_end
                next_check = exact_end
                if lo >= exact_end:
                    return bytes(out[:ncode]), bytes(out[ctl_pos:exact_end])

        if lo >= target_len or i + 2 > n:
            break
        off = src[i] | (src[i + 1] << 8)
        i += 2
        if off == 0 or off > lo:
            break
        mlen = (tok & 0x0F) + 4
        if (tok & 0x0F) == 15:
            while i < n:
                b = src[i]
                i += 1
                mlen += b
                if b != 255:
                    break
        if lo + mlen > target_len:
            mlen = target_len - lo
        if off == 1:
            out.extend(bytes([out[-1]]) * mlen)
        elif off >= mlen:
            base = lo - off
            out.extend(out[base:base + mlen])
        else:
            chunk = out[-off:]
            reps, rem = divmod(mlen, off)
            if reps:
                out.extend(chunk * reps)
            if rem:
                out.extend(chunk[:rem])

        lo = len(out)
        if not hdr_checked and lo >= 48:
            hdr_checked = True
            if out[:4] == gfx_m:
                if out[4:48] != _ZERO44:
                    return None
            elif out[:4] != cs_m:
                return None

        if lo >= next_check:
            if ctl_pos < 0:
                c = out.find(ctl_m, search_from)
                if c >= 0:
                    ctl_pos = c
                    next_check = c + 0x708
                    if target_len > c + 0x10000:
                        target_len = c + 0x10000
                else:
                    search_from = max(0x34, lo - 4)
                    next_check = lo + 0x800
            if ctl_pos >= 0 and lo >= ctl_pos + 0x708:
                ncode = struct.unpack_from('<I', out, ctl_pos + 0x704)[0]
                nctl = struct.unpack_from('<I', out, ctl_pos + 0x20)[0]
                if ncode != ctl_pos or not (0x760 <= nctl <= 0x10000):
                    return None
                exact_end = ctl_pos + nctl
                if exact_end < target_len:
                    target_len = exact_end
                next_check = exact_end
                if lo >= exact_end:
                    return bytes(out[:ncode]), bytes(out[ctl_pos:exact_end])

    if ctl_pos < 0 and len(out) >= 0x38:
        ctl_pos = out.find(ctl_m, search_from)
    if ctl_pos >= 0 and len(out) >= ctl_pos + 0x708:
        ncode = struct.unpack_from('<I', out, ctl_pos + 0x704)[0]
        nctl = struct.unpack_from('<I', out, ctl_pos + 0x20)[0]
        if ncode == ctl_pos and 0x760 <= nctl <= 0x10000 and len(out) >= ctl_pos + nctl:
            return bytes(out[:ncode]), bytes(out[ctl_pos:ctl_pos + nctl])
    return None


def _decode_at_hit(ss, d, label, hit, is_cs):
    gfx_m, cs_m, ctl_m = ss.GFX_MAGIC, ss.CS_MAGIC, ss.CTL_MAGIC
    fast = _try_lz4_nvn_fast(d, hit, ctl_m)
    if fast is not None:
        code, ctl = fast
        if ctl_m not in code:
            st = 'cs' if code[:4] == cs_m else ss.sph_stage(code)
            if st and ss.check(label, st, ctl, code) is None:
                return f'{label}#UE3LZ4@{hit:x}', st, ctl, code
    max_out = 0x10000 if is_cs else 0x40000
    for back in (1, 2, 3, 4):
        s = hit - back
        if s < 0:
            continue
        hi = d[s] >> 4
        if back == 1 and not (4 <= hi < 15):
            continue
        if back > 1 and hi != 15:
            continue
        pair = _lz4_decode_nvn_record(d, s, gfx_m, cs_m, ctl_m, max_out=max_out)
        if pair is None:
            continue
        code, ctl = pair
        if ctl_m in code:
            continue
        st = 'cs' if code[:4] == cs_m else ss.sph_stage(code)
        if st and ss.check(label, st, ctl, code) is None:
            return f'{label}#UE3LZ4@{hit:x}', st, ctl, code
    return None


def _decode_lz4_cs_at(ss, d, label, hit):
    """Decode one UE3 headerless LZ4 compute shader record ([0x0c][0x05][comp+8:u32][ncode:u16][nctl:u32][pad:u16==0][lz4])."""
    if hit + 14 > len(d) or d[hit:hit + 2] != b'\x0c\x05':
        return None
    comp8 = struct.unpack_from('<I', d, hit + 2)[0]
    ncode = struct.unpack_from('<H', d, hit + 6)[0]
    nctl = struct.unpack_from('<I', d, hit + 8)[0]
    pad = struct.unpack_from('<H', d, hit + 12)[0]
    c_len = comp8 - 8
    if pad != 0 or not (0x10 <= c_len <= 0x40000) or not (0x80 <= ncode <= 0xf000) or (ncode & 0xff) != 0:
        return None
    if not (0x760 <= nctl <= 0x10000) or hit + 14 + c_len > len(d):
        return None
    try:
        import lz4.block as _lz4b
        dec = _lz4b.decompress(d[hit + 14:hit + 14 + c_len], uncompressed_size=ncode + nctl)
    except Exception:
        return None
    if len(dec) != ncode + nctl or dec[ncode:ncode + 4] != ss.CTL_MAGIC:
        return None
    code, ctl = dec[:ncode], dec[ncode:]
    if ss.CTL_MAGIC in code:
        return None
    if ss.check(label, 'cs', ctl, code) is None:
        return f'{label}#UE3LZ4@{hit:x}', 'cs', ctl, code
    return None


def _extract_lz4_nvn(ss, d, label):
    out = []
    gfx_m, cs_m = ss.GFX_MAGIC, ss.CS_MAGIC
    g = d.find(gfx_m, 0)
    cg = d.find(cs_m, 0)
    while g >= 0 or cg >= 0:
        if g < 0 or (0 <= cg < g):
            hit = cg
            is_cs = True
            cg = d.find(cs_m, hit + 4)
        else:
            hit = g
            is_cs = False
            g = d.find(gfx_m, hit + 4)
        rec = _decode_at_hit(ss, d, label, hit, is_cs)
        if rec is not None:
            out.append(rec)
    # Also scan for headerless LZ4 compute shaders (e.g. Outlast 2 GlobalShaderCache-Switch.bin)
    for m in _CS_0C05_RE.finditer(d):
        rec = _decode_lz4_cs_at(ss, d, label, m.start())
        if rec is not None:
            out.append(rec)
    return out


def _extract_lz4_nvn_direct(ss, d, label, offsets):
    """Direct-scan counterpart of _extract_lz4_nvn: decode only recorded #UE3LZ4@<hex> offsets."""
    out = []
    gfx_m, cs_m = ss.GFX_MAGIC, ss.CS_MAGIC
    for hit in offsets:
        if d[hit:hit + 2] == b'\x0c\x05':
            rec = _decode_lz4_cs_at(ss, d, label, hit)
            if rec is not None:
                out.append(rec)
            continue
        magic = d[hit:hit + 4]
        if magic not in (gfx_m, cs_m):
            continue
        rec = _decode_at_hit(ss, d, label, hit, magic == cs_m)
        if rec is not None:
            out.append(rec)
    return out


def takes(ss, path, rel, head, args):
    return head[:4] == b'BMSG' or ss.ue3_package(head)   # a package: the tag and a positive file version (UE3)


import threading

_UE3_DIAG_LOCK = threading.Lock()
_UE3_DIAG_SEEN = 0
_OODLE_HDRS = (b'\x8c\x06', b'\x8c\x0a', b'\x8c\x0c', b'\x8c\x05', b'\xcc\x06', b'\xcc\x0a', b'\xcc\x0c')


def scan(ss, path, rel, head, args, found, trees):
    global _UE3_DIAG_SEEN
    with ss.open(path, 'rb') as f: d = f.read()
    body = d
    body_err = None
    if d[:4] == ss.UE3_TAG:
        try: body = ss.ue3_body(d, '/' + rel)
        except (SystemExit, Exception) as e:
            body_err = f'{type(e).__name__}:{e}'
            body = d
    res = ss.ue3_shaders(body, '/' + rel)
    if not res and (ss.GFX_MAGIC in body or ss.CS_MAGIC in body or b'\x0c\x05' in body):
        res = _extract_lz4_nvn(ss, body, '/' + rel)
    if not res and b'LSLG' in body:
        try: res = ss.glslc_shaders(body, '/' + rel, need=False)
        except (SystemExit, Exception): res = []
    if not res and b'BNSH' in body:
        try: res = ss.bnsh_shaders(body, 0, '/' + rel)
        except (SystemExit, Exception): res = []
    if not res and ('shader' in rel.lower() or body_err is not None):
        emit_diag = False
        with _UE3_DIAG_LOCK:
            if _UE3_DIAG_SEEN < 3:
                _UE3_DIAG_SEEN += 1
                emit_diag = True
        if emit_diag:
            name = rel.rsplit('/', 1)[-1][:44]
            err_s = (str(body_err)[:36] if body_err is not None else 'None')
            c_ctl = body.count(ss.CTL_MAGIC)
            c_gfx = body.count(ss.GFX_MAGIC)
            c_cs = body.count(ss.CS_MAGIC)
            c_lslg = body.count(b'LSLG')
            c_bnsh = body.count(b'BNSH')
            c_dnbc = body.count(b'DNBC')
            c_dksh = body.count(b'DKSH')
            c_spv = body.count(b'\x03\x02\x23\x07')
            line1 = (
                f'[diag] ue3 {name}: raw={len(d)} body={len(body)} err={err_s} '
                f'ctl={c_ctl} gfx={c_gfx} cs={c_cs} lslg={c_lslg} '
                f'bnsh={c_bnsh} dnbc={c_dnbc} dksh={c_dksh} spv={c_spv}'
            )
            c_zlib = body.count(b'\x78\x9c') + body.count(b'\x78\xda')
            c_zstd = body.count(b'\x28\xb5\x2f\xfd')
            c_ood = sum(body.count(m) for m in _OODLE_HDRS)
            c_nvn = body.count(b'NVN') + body.count(b'nvn')
            c_glsl = body.count(b'#version') + body.count(b'GLSL')
            hit_lbl = 'head32'
            snip = body[:32]
            for pat, tag, start_at in (
                (ss.CTL_MAGIC, 'ctl', 0),
                (ss.GFX_MAGIC, 'gfx', 0),
                (b'LSLG', 'lslg', 0),
                (b'BNSH', 'bnsh', 0),
                (b'DNBC', 'dnbc', 0),
                (b'NVN', 'nvn', 0),
                (b'#version', 'glsl', 0),
                (b'Shader', 'shdr', 256),
                (b'Material', 'mat', 256),
            ):
                o = body.find(pat, start_at)
                if o >= 0:
                    s0 = max(0, o - 12)
                    snip = body[s0:s0 + 48]
                    hit_lbl = f'{tag}@{o:#x}'
                    break
            line2 = (
                f'[diag] ue3+ zlib={c_zlib} zstd={c_zstd} ood={c_ood} '
                f'nvn={c_nvn} glsl={c_glsl} {hit_lbl}={snip.hex()}'
            )
            with _UE3_DIAG_LOCK:
                print(line1, flush=True)
                print(line2, flush=True)
    found += res
    return rel, ss.uniq_keys(found), ss.var_pairs(found), trees
