# DRPF archives (New Pokémon Snap, drp.py) and Bandai Namco version-4 DRP archives (Pokkén Tournament DX, drp.shader_members).
# A reader of shader_split.py: shader_readers.py has the contract and the order

DRPF_MAGIC = bytes.fromhex('59530e7f')
MAGICS = ((0, DRPF_MAGIC),)
JOB = None


def takes(ss, path, rel, head, args):
    return head[:4] == DRPF_MAGIC or rel.lower().endswith('.drp')


def scan(ss, path, rel, head, args, found, trees):
    import drp
    if head[:4] == DRPF_MAGIC:
        from romfs import mmap
        with ss.open(path, 'rb') as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as d:
            for nm, m in drp.entries(d, '/' + rel, ss.oodle):
                n = len(found)
                ss.scan_blob(m, f'/{rel}#{nm}', found)
                if len(found) == n and b'\x91\x68\x86\x19' in m: found += ss.glslc_shaders(m, f'/{rel}#{nm}', need=False)   # a nushdb holds GLSLC outputs, as Smash's data.arc's do
        return rel, ss.uniq_keys(found), ss.var_pairs(found), trees
    with ss.open(path, 'rb') as f:
        prefix = f.read(2 * drp.V4_HEADER_SIZE)
        is_v4, has_shader = drp.is_v4_header(prefix)
        if not is_v4:
            return None
        if not has_shader:
            return rel, {}, set(), trees
        f.seek(0)
        for nm, data in drp.shader_members(f):
            found += ss.glslc_shaders(data, f'/{rel}#{nm}', need=False)
    return rel, ss.uniq_keys(found), ss.var_pairs(found), trees
