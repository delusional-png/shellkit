"""Lightweight lz4.block implementation backed by libunoodle.so with pure-Python fallback."""

import ctypes
import os
import struct

class LZ4BlockError(ValueError):
    pass


_LIB = None
_LIB_TRIED = False


def _load_native():
    global _LIB, _LIB_TRIED
    if _LIB_TRIED:
        return _LIB
    _LIB_TRIED = True
    cands = []
    env_lib = os.environ.get("SHELLKIT_UNOODLE_LIB", "").strip()
    if env_lib:
        cands.append(env_lib)
    cands.append("libunoodle.so")
    for cand in cands:
        try:
            lib = ctypes.CDLL(cand)
            lib.lz4_decompress_block.restype = ctypes.c_int
            lib.lz4_decompress_block.argtypes = [
                ctypes.c_char_p,
                ctypes.c_int,
                ctypes.c_char_p,
                ctypes.c_int,
            ]
            _LIB = lib
            return lib
        except OSError:
            continue
    return None


def _py_decompress(src: bytes, cap: int) -> bytes:
    ip = 0
    n = len(src)
    out = bytearray()
    while ip < n:
        token = src[ip]
        ip += 1
        lit_len = token >> 4
        if lit_len == 15:
            while True:
                if ip >= n:
                    raise LZ4BlockError("Truncated LZ4 literal length")
                s = src[ip]
                ip += 1
                lit_len += s
                if s != 255:
                    break
        if ip + lit_len > n:
            raise LZ4BlockError("Truncated LZ4 literals")
        if lit_len:
            out.extend(src[ip : ip + lit_len])
            ip += lit_len
        if ip >= n:
            break
        if ip + 2 > n:
            raise LZ4BlockError("Truncated LZ4 offset")
        offset = src[ip] | (src[ip + 1] << 8)
        ip += 2
        if offset == 0 or offset > len(out):
            raise LZ4BlockError(f"Invalid LZ4 match offset {offset}")
        match_len = (token & 0x0F) + 4
        if (token & 0x0F) == 15:
            while True:
                if ip >= n:
                    raise LZ4BlockError("Truncated LZ4 match length")
                s = src[ip]
                ip += 1
                match_len += s
                if s != 255:
                    break
        start = len(out) - offset
        for i in range(match_len):
            out.append(out[start + i])
        if cap > 0 and len(out) > cap:
            raise LZ4BlockError("LZ4 output exceeded uncompressed_size")
    return bytes(out)


def decompress(source, uncompressed_size: int = -1, return_bytearray: bool = False):
    data = bytes(source)
    if uncompressed_size < 0:
        if len(data) < 4:
            raise LZ4BlockError("LZ4 block missing prepended size")
        uncompressed_size = struct.unpack_from("<I", data, 0)[0]
        data = data[4:]
    if uncompressed_size == 0:
        return bytearray() if return_bytearray else b""

    lib = _load_native()
    if lib is not None:
        buf = ctypes.create_string_buffer(uncompressed_size)
        got = lib.lz4_decompress_block(data, len(data), buf, uncompressed_size)
        if got < 0:
            raise LZ4BlockError(f"LZ4 native decompression failed (src={len(data)}, cap={uncompressed_size})")
        res = buf.raw[:got]
        return bytearray(res) if return_bytearray else res

    res = _py_decompress(data, uncompressed_size)
    return bytearray(res) if return_bytearray else res
