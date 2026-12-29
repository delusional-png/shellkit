import pathlib
import struct
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "app/src/main/python"))

from shellkit_py import runner


def make_minimal_nso(imports, extra_rodata=b""):
    text = bytearray(0x1000)
    struct.pack_into("<I", text, 4, 0x1000)

    dynstr = bytearray(b"\x00")
    sym_offsets = []
    for name in imports:
        sym_offsets.append(len(dynstr))
        dynstr += name.encode("ascii") + b"\x00"

    dynsym = bytearray(24)  # STN_UNDEF
    for off in sym_offsets:
        dynsym += struct.pack("<IBBHQQ", off, 0x12, 0, 0, 0, 0)

    ro = bytearray(0x1000)
    dyn_off = 0x20
    sym_off = 0x80
    str_off = sym_off + len(dynsym)
    struct.pack_into("<4siiiiii", ro, 0, b"MOD0", dyn_off, 0, 0, 0, 0, 0)
    struct.pack_into("<qQ", ro, dyn_off + 0, 5, 0x1000 + str_off)   # DT_STRTAB
    struct.pack_into("<qQ", ro, dyn_off + 16, 6, 0x1000 + sym_off)  # DT_SYMTAB
    struct.pack_into("<qQ", ro, dyn_off + 32, 10, len(dynstr))      # DT_STRSZ
    struct.pack_into("<qQ", ro, dyn_off + 48, 0, 0)                 # DT_NULL
    ro[sym_off:sym_off + len(dynsym)] = dynsym
    ro[str_off:str_off + len(dynstr)] = dynstr
    ro[0x400:0x400 + len(extra_rodata)] = extra_rodata

    data = bytearray(0x1000)
    hdr = bytearray(0x100)
    hdr[0:4] = b"NSO0"
    struct.pack_into("<IIII", hdr, 0x10, 0x100, 0x0, 0x1000, 0)
    struct.pack_into("<IIII", hdr, 0x20, 0x1100, 0x1000, 0x1000, 0)
    struct.pack_into("<IIII", hdr, 0x30, 0x2100, 0x2000, 0x1000, 0)
    struct.pack_into("<III", hdr, 0x60, 0x1000, 0x1000, 0x1000)
    return bytes(hdr + text + ro + data)


def main():
    with tempfile.TemporaryDirectory() as td:
        td = pathlib.Path(td)

        # 1. GameMaker Studio 2 (EGL + glShaderSource + game.win, no NVN) -> gl
        gm_main = td / "main"
        gm_main.write_bytes(make_minimal_nso(["eglGetProcAddress", "eglCreateWindowSurface"], b"glShaderSource\x00"))
        api, reason = runner._detect_no_nvn_graphics(str(gm_main), ["game.win", "fonts/a.ttf"])
        assert api == "gl", f"Expected gl, got {api} ({reason})"

        # 2. NVN game that also links EGL unused (like Absolum) -> None
        nvn_main = td / "main_nvn"
        nvn_main.write_bytes(make_minimal_nso(["nvnBootstrapLoader", "eglCreateWindowSurface"], b"glShaderSource\x00"))
        api2, _ = runner._detect_no_nvn_graphics(str(nvn_main), ["game.win"])
        assert api2 is None, f"Expected None for NVN game, got {api2}"

        # 3. Pure Vulkan game (no NVN) -> vulkan
        vk_main = td / "main_vk"
        vk_main.write_bytes(make_minimal_nso(["vkCreateInstance", "vkCreateDevice"]))
        api3, _ = runner._detect_no_nvn_graphics(str(vk_main), ["data.pak"])
        assert api3 == "vulkan", f"Expected vulkan, got {api3}"

        # 4. SDL game with only vkGetInstanceProcAddr -> None
        sdl_main = td / "main_sdl"
        sdl_main.write_bytes(make_minimal_nso(["vkGetInstanceProcAddr"]))
        api4, _ = runner._detect_no_nvn_graphics(str(sdl_main), ["data.pak"])
        assert api4 is None, f"Expected None for vkGetInstanceProcAddr-only, got {api4}"

        # 4b. EGL without glShaderSource + non-matching basename (minigame.win) -> None
        egl_only = td / "main_egl_only"
        egl_only.write_bytes(make_minimal_nso(["eglGetProcAddress"]))
        api4b, _ = runner._detect_no_nvn_graphics(str(egl_only), ["sub/minigame.win"])
        assert api4b is None, f"Expected None for minigame.win false match, got {api4b}"

        # 5. GPU driver subsdk exclusion (subsdk0=NintendoSDK_OpenGL, subsdk1=NintendoSDK_movie, subsdk2=NintendoSDK_Vulkan)
        (td / "subsdk0").write_bytes(make_minimal_nso([], b"NintendoSDK_OpenGL-22_2_0\x00"))
        (td / "subsdk1").write_bytes(make_minimal_nso([], b"NintendoSDK_movie-22_2_0\x00"))
        (td / "subsdk2").write_bytes(make_minimal_nso([], b"NintendoSDK_Vulkan-22_2_0\x00"))
        excl = runner._find_gpu_driver_subsdks(str(gm_main))
        assert excl == ["subsdk0", "subsdk2"], f"Expected ['subsdk0', 'subsdk2'], got {excl}"

    print("test_no_nvn_graphics: OK")


if __name__ == "__main__":
    main()
