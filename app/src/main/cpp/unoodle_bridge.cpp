// SPDX-FileCopyrightText: Copyright 2026 ShellKit & Peanuts Native contributors
// SPDX-License-Identifier: GPL-3.0-or-later
//
// In-process arm64-v8a Oodle (Kraken / Mermaid / Selkie / Leviathan) + LZ4 block
// decompressor shared library for ShellKit's Chaquopy shader extraction engine.

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef unsigned char byte;

// Defined in ooz/kraken.cpp
int Kraken_Decompress(const byte *src, size_t src_len, byte *dst, size_t dst_len);

// LZNA and Bitknit are intentionally omitted (matches Peanuts Native unoodle.cpp).
struct LznaState;
struct BitknitState;
int LZNA_DecodeQuantum(byte *, byte *, byte *, const byte *, const byte *, struct LznaState *) { return -1; }
void LZNA_InitLookup(struct LznaState *) {}
void BitknitState_Init(struct BitknitState *) {}
size_t Bitknit_Decode(const byte *, const byte *, byte *, byte *, byte *, struct BitknitState *) { return (size_t)-1; }

static const size_t OOZ_SLACK = 64;
static const size_t OOZ_LIMIT = (size_t)256 << 20; // 256 MiB cap (keeps dual padded buffers within Android RAM limits)

extern "C" {

__attribute__((visibility("default")))
const char *unoodle_version(void) {
    return "ooz-arm64-neon-shellkit-1.1+yaz0";
}

__attribute__((visibility("default")))
int unoodle_decompress(const uint8_t *src, size_t src_len, uint8_t *dst, size_t dst_len) {
    if (!src || !dst || src_len == 0 || dst_len == 0) return -1;
    if (src_len > OOZ_LIMIT || dst_len > OOZ_LIMIT) return -1;

    byte *src_pad = (byte *)calloc(1, src_len + OOZ_SLACK);
    byte *dst_pad = (byte *)calloc(1, dst_len + OOZ_SLACK);
    if (!src_pad || !dst_pad) {
        free(src_pad);
        free(dst_pad);
        return -1;
    }

    memcpy(src_pad, src, src_len);
    int res = Kraken_Decompress(src_pad, src_len, dst_pad, dst_len);
    if (res == (int)dst_len) {
        memcpy(dst, dst_pad, dst_len);
    } else {
        res = -1;
    }

    free(src_pad);
    free(dst_pad);
    return res;
}

__attribute__((visibility("default")))
int lz4_decompress_block(const uint8_t *src, int src_len, uint8_t *dst, int dst_cap) {
    if (!src || !dst || src_len < 0 || dst_cap < 0) return -1;
    const uint8_t *ip = src;
    const uint8_t *const iend = src + src_len;
    uint8_t *op = dst;
    uint8_t *const oend = dst + dst_cap;

    while (ip < iend) {
        unsigned token = *ip++;
        size_t lit_len = token >> 4;
        if (lit_len == 15) {
            unsigned s;
            do {
                if (ip >= iend) return -1;
                s = *ip++;
                lit_len += s;
            } while (s == 255);
        }
        if (ip + lit_len > iend || op + lit_len > oend) return -1;
        if (lit_len > 0) {
            memcpy(op, ip, lit_len);
            ip += lit_len;
            op += lit_len;
        }
        if (ip >= iend) break;

        if (ip + 2 > iend) return -1;
        unsigned offset = (unsigned)ip[0] | ((unsigned)ip[1] << 8);
        ip += 2;
        if (offset == 0 || offset > (size_t)(op - dst)) return -1;

        size_t match_len = (token & 0x0F) + 4;
        if ((token & 0x0F) == 15) {
            unsigned s;
            do {
                if (ip >= iend) return -1;
                s = *ip++;
                match_len += s;
            } while (s == 255);
        }
        if (op + match_len > oend) return -1;

        const uint8_t *match = op - offset;
        for (size_t i = 0; i < match_len; ++i) {
            *op++ = match[i];
        }
    }
    return (int)(op - dst);
}


__attribute__((visibility("default")))
int yaz0_decompress(const uint8_t *src, size_t src_len, uint8_t *dst, size_t dst_len) {
    if (!src || src_len < 16 || dst_len > OOZ_LIMIT || (dst_len > 0 && !dst)) return -1;
    if (src[0] != 'Y' || src[1] != 'a' || src[2] != 'z' || src[3] != '0') return -1;
    size_t o = 0, si = 16;
    while (o < dst_len) {
        if (si >= src_len) return -1;
        unsigned h = src[si++];
        for (int b = 0; b < 8 && o < dst_len; b++, h <<= 1) {
            if (h & 0x80) {
                if (si >= src_len) return -1;
                dst[o++] = src[si++];
                continue;
            }
            if (src_len - si < 2) return -1;
            unsigned b1 = src[si], b2 = src[si + 1];
            si += 2;
            size_t dist = ((size_t)(b1 & 15) << 8 | b2) + 1;
            size_t ln = b1 >> 4;
            if (ln) {
                ln += 2;
            } else {
                if (si >= src_len) return -1;
                ln = (size_t)src[si++] + 0x12;
            }
            if (dist > o) return -1;
            if (ln > dst_len - o) ln = dst_len - o;
            uint8_t *d = dst + o;
            const uint8_t *f = d - dist;
            if (dist >= 8 && dst_len - o >= ln + 8) {
                for (size_t i = 0; i < ln; i += 8) memcpy(d + i, f + i, 8);
            } else if (dist == 1) {
                memset(d, f[0], ln);
            } else if (dist >= ln) {
                memcpy(d, f, ln);
            } else {
                for (size_t i = 0; i < ln; i++) d[i] = f[i];
            }
            o += ln;
        }
    }
    return 0;
}

} // extern "C"
