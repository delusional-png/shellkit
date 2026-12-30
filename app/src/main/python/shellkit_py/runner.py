import ctypes
import importlib
import importlib.abc
import importlib.util
import io
import json
import re
import os
import pathlib
import sys
import threading
import traceback
import zipfile

SHADER_EXTS = (".shbin", ".bnsh", ".ushaderbytecode", ".shader", ".glsl", ".hlsl")

_UNOODLE_LIB = None
_UNOODLE_TRIED = False
_META_FINDER_INSTALLED = False

_TOOL_PACK_DIRS: list[pathlib.Path] = []
_OVERRIDE_FINDER_INSTALLED = False


class _ToolPackOverrideFinder(importlib.abc.MetaPathFinder):
    """Highest-priority finder (sys.meta_path[0]) for user-imported Tool Packs and
    GitHub extractor overrides. Runs BEFORE Chaquopy's AssetFinder, PathFinder, and
    any sys.path.insert(0, HERE) inside built-in packer scripts so in-app shader fixes
    always win cleanly.
    """

    def find_spec(self, fullname, path, target=None):
        if "." in fullname or not _TOOL_PACK_DIRS:
            return None
        if fullname.startswith(("peanuts_packer", "shellkit_py", "java", "javax", "android")):
            return None
        mod_file = f"{fullname}.py"
        for d in _TOOL_PACK_DIRS:
            cand = d / mod_file
            if cand.is_file():
                return importlib.util.spec_from_file_location(fullname, str(cand))
        return None


def _install_override_finder():
    global _OVERRIDE_FINDER_INSTALLED
    if _OVERRIDE_FINDER_INSTALLED:
        return
    sys.meta_path.insert(0, _ToolPackOverrideFinder())
    _OVERRIDE_FINDER_INSTALLED = True



class _PeanutsPackerFinder(importlib.abc.MetaPathFinder):
    """Maps top-level Peanuts Native module names (romfs, shader_split, ssr_*, ...)
    into `peanuts_packer.*` and `peanuts_packer.formats.*` so they work seamlessly
    inside Chaquopy's AssetFinder (zip-like importer) without requiring a real directory
    on sys.path. Registered at the end of sys.meta_path so hot-loaded Tool Packs on
    sys.path always take precedence.
    """

    def __init__(self):
        self._in_lookup = set()

    def find_spec(self, fullname, path, target=None):
        if "." in fullname or fullname in self._in_lookup:
            return None
        if fullname.startswith(("peanuts_packer", "shellkit_py", "java", "javax", "android")):
            return None
        self._in_lookup.add(fullname)
        try:
            for prefix in ("peanuts_packer.", "peanuts_packer.formats."):
                aliased = prefix + fullname
                try:
                    spec = importlib.util.find_spec(aliased)
                except Exception:
                    spec = None
                if spec is not None and spec.loader is not None:
                    # Wrap loader so module executes under the requested top-level `fullname`
                    orig_loader = spec.loader
                    new_spec = importlib.util.spec_from_loader(
                        fullname,
                        _AliasLoader(orig_loader, aliased, spec.origin),
                        origin=spec.origin,
                        is_package=(spec.submodule_search_locations is not None),
                    )
                    if new_spec is not None and spec.origin:
                        new_spec.has_location = True
                    if spec.submodule_search_locations is not None and new_spec is not None:
                        new_spec.submodule_search_locations = list(spec.submodule_search_locations)
                    return new_spec
            return None
        finally:
            self._in_lookup.discard(fullname)


class _AliasLoader(importlib.abc.Loader):
    def __init__(self, orig_loader, aliased_name, origin=None):
        self._orig = orig_loader
        self._aliased = aliased_name
        self._origin = origin

    def create_module(self, spec):
        if hasattr(self._orig, "create_module"):
            return self._orig.create_module(spec)
        return None

    def exec_module(self, module):
        if self._origin and not getattr(module, "__file__", None):
            module.__file__ = self._origin
        # Load source/code from the underlying Chaquopy/zip/file loader and exec into `module`
        if hasattr(self._orig, "get_code"):
            code = self._orig.get_code(self._aliased)
            if code is not None:
                exec(code, module.__dict__)
                return
        if hasattr(self._orig, "get_source"):
            src = self._orig.get_source(self._aliased)
            if src is not None:
                exec(compile(src, getattr(module, "__file__", self._aliased), "exec"), module.__dict__)
                return
        self._orig.exec_module(module)


def _install_packer_meta_finder():
    global _META_FINDER_INSTALLED
    if _META_FINDER_INSTALLED:
        return
    # Append at the end of sys.meta_path so real filesystem Tool Packs on sys.path win first
    sys.meta_path.append(_PeanutsPackerFinder())
    _META_FINDER_INSTALLED = True


def runtime_info() -> str:
    return f"python-{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}"


def unoodle_info(native_lib_dir: str = "") -> str:
    lib = _load_unoodle(native_lib_dir)
    if lib is None:
        return "unoodle-unavailable"
    try:
        lib.unoodle_version.restype = ctypes.c_char_p
        v = lib.unoodle_version()
        return v.decode("utf-8", errors="replace") if v else "unoodle-ready"
    except Exception:
        return "unoodle-ready"


def _load_unoodle(native_lib_dir: str = ""):
    global _UNOODLE_LIB, _UNOODLE_TRIED
    if _UNOODLE_LIB is not None:
        return _UNOODLE_LIB
    cands = []
    if native_lib_dir:
        cands.append(os.path.join(native_lib_dir, "libunoodle.so"))
    env_lib = os.environ.get("SHELLKIT_UNOODLE_LIB", "").strip()
    if env_lib:
        cands.append(env_lib)
    cands.append("libunoodle.so")
    for cand in cands:
        try:
            lib = ctypes.CDLL(cand)
            lib.unoodle_decompress.restype = ctypes.c_int
            lib.unoodle_decompress.argtypes = [
                ctypes.c_char_p,
                ctypes.c_size_t,
                ctypes.c_char_p,
                ctypes.c_size_t,
            ]
            if hasattr(lib, "yaz0_decompress"):
                lib.yaz0_decompress.restype = ctypes.c_int
                lib.yaz0_decompress.argtypes = [
                    ctypes.c_char_p,
                    ctypes.c_size_t,
                    ctypes.c_char_p,
                    ctypes.c_size_t,
                ]
            os.environ["SHELLKIT_UNOODLE_LIB"] = cand
            _UNOODLE_LIB = lib
            _UNOODLE_TRIED = True
            return lib
        except OSError:
            continue
    _UNOODLE_TRIED = True
    return None


_OOZ_LIMIT = 256 << 20  # 256 MiB safety cap (matches unoodle_bridge.cpp OOZ_LIMIT)
_YAZ0_LIMIT = 256 << 20  # 256 MiB safety cap


def _inprocess_oodle_decode(comp: bytes, raw_len: int, native_lib_dir: str = ""):
    lib = _load_unoodle(native_lib_dir)
    if lib is None or not comp or raw_len <= 0 or raw_len > _OOZ_LIMIT:
        return None
    try:
        out = ctypes.create_string_buffer(raw_len)
    except MemoryError:
        return None
    got = lib.unoodle_decompress(comp, len(comp), out, raw_len)
    if got != raw_len:
        return None
    return out.raw[:raw_len]


def _inprocess_yaz0_decode(data, native_lib_dir: str = ""):
    lib = _load_unoodle(native_lib_dir)
    if lib is None or not hasattr(lib, "yaz0_decompress"):
        return None
    if not isinstance(data, (bytes, bytearray, memoryview)):
        return None
    src_len = len(data)
    if src_len < 16 or bytes(data[:4]) != b"Yaz0":
        return None
    n = int.from_bytes(data[4:8], "big")
    if n > (src_len // 25) * 2184 + 2184 or n > _YAZ0_LIMIT:
        return None
    if n == 0:
        return b""
    src = data if isinstance(data, bytes) else bytes(data)
    try:
        out = ctypes.create_string_buffer(n)
    except MemoryError:
        return None
    if lib.yaz0_decompress(src, src_len, out, n) != 0:
        return None
    return out.raw


class _InProcessYaz0:
    def __init__(self, native_lib_dir: str = ""):
        self._native_lib_dir = native_lib_dir

    def decode(self, data):
        return _inprocess_yaz0_decode(data, self._native_lib_dir)


def _configure_packer_sys_path(tool_packs_dir: str, active_ids: list[str]) -> list[str]:
    """Install highest-priority override finder for active Tool Packs and Chaquopy-safe
    fallback finder for built-in peanuts_packer.
    """
    _install_override_finder()
    _install_packer_meta_finder()
    for prev_dir in list(_TOOL_PACK_DIRS):
        ps = str(prev_dir)
        while ps in sys.path:
            sys.path.remove(ps)
    _TOOL_PACK_DIRS.clear()
    added = []
    here = pathlib.Path(__file__).resolve().parent.parent
    builtin_packer = here / "peanuts_packer"
    builtin_formats = builtin_packer / "formats"

    # Also add filesystem paths if running outside Chaquopy (e.g. desktop tests)
    for base_dir in (builtin_formats, builtin_packer):
        s = str(base_dir)
        if base_dir.is_dir() and s not in sys.path:
            sys.path.insert(0, s)

    root = pathlib.Path(tool_packs_dir) if tool_packs_dir else None
    if root and root.is_dir():
        for pack_id in active_ids:
            target = root / pack_id
            if target.is_dir():
                for candidate in (target, target / "packer", target / "formats", target / "packer" / "formats"):
                    if candidate.is_dir():
                        _TOOL_PACK_DIRS.append(candidate)
                        cs = str(candidate)
                        if cs in sys.path:
                            sys.path.remove(cs)
                        sys.path.insert(0, cs)
                        added.append(pack_id)
            elif target.is_file() and target.suffix.lower() == ".py":
                _TOOL_PACK_DIRS.append(root)
                added.append(pack_id)
    importlib.invalidate_caches()
    return sorted(set(added))


def _load_custom_modules(tool_packs_dir: str, active_ids: list[str]):
    loaded = []
    root = pathlib.Path(tool_packs_dir)
    if not root.exists():
        return loaded
    for pack_id in active_ids:
        target = root / pack_id
        py_files = []
        if target.is_file() and target.suffix.lower() == ".py":
            py_files.append(target)
        elif target.is_dir():
            py_files.extend(sorted(target.rglob("*.py")))
        for py_file in py_files:
            if py_file.name in ("shader_split.py", "uepak.py", "unityfs.py", "romfs.py", "nso.py", "game.py"):
                continue
            try:
                spec = importlib.util.spec_from_file_location(f"sk_pack_{py_file.stem}", str(py_file))
                if spec and spec.loader:
                    mod = importlib.util.module_from_spec(spec)
                    spec.loader.exec_module(mod)
                    loaded.append((py_file.name, mod))
            except Exception as exc:
                loaded.append((py_file.name, exc))
    return loaded


def _count_shader_rows(tsv_text: str) -> int:
    count = 0
    for line in (tsv_text or "").splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        if s.startswith(("package\t", "key\t", "hash\t", "path\t")):
            continue
        count += 1
    return count


_GEN_LOCK = threading.Lock()
_RUN_GEN = 0


def request_cancel() -> int:
    global _RUN_GEN
    with _GEN_LOCK:
        _RUN_GEN += 1
        return _RUN_GEN


def _next_run_gen() -> int:
    return request_cancel()


class _CancellableRomfsSession:
    def __init__(self, inner, run_gen: int):
        self._inner = inner
        self._gen = run_gen

    def readRange(self, path, offset, length):
        if _RUN_GEN != self._gen:
            raise KeyboardInterrupt("Build cancelled")
        return self._inner.readRange(path, offset, length)

    def __getattr__(self, name):
        return getattr(self._inner, name)


class _LiveLogStream(io.TextIOBase):
    def __init__(self, sink_list, progress_cb=None, run_gen: int | None = None):
        self._sink = sink_list
        self._cb = progress_cb
        self._gen = run_gen
        self._buf = ""
        self._prog_re = re.compile(r"progress:\s*(\d+)\s*/\s*(\d+)")
        self._ue_re = re.compile(r"ue:\s*decoded\s*([\d,]+)\s*of\s*([\d,]+)")

    def write(self, s):
        if self._gen is not None and _RUN_GEN != self._gen:
            raise KeyboardInterrupt("Build cancelled")
        if not s:
            return 0
        self._buf += s
        while "\n" in self._buf:
            line, self._buf = self._buf.split("\n", 1)
            self._handle_line(line.strip())
        return len(s)

    def flush(self):
        if self._buf.strip():
            self._handle_line(self._buf.strip())
            self._buf = ""

    def _handle_line(self, line: str):
        if not line:
            return
        if not line.startswith("progress:") and len(self._sink) < 160:
            self._sink.append(line)
        if self._cb is None:
            return
        try:
            pct = -1.0
            m = self._prog_re.search(line)
            if m:
                cur, tot = int(m.group(1)), max(1, int(m.group(2)))
                pct = min(0.95, 0.25 + 0.70 * (cur / tot))
            else:
                m2 = self._ue_re.search(line)
                if m2:
                    cur = int(m2.group(1).replace(",", ""))
                    tot = max(1, int(m2.group(2).replace(",", "")))
                    pct = min(0.90, 0.20 + 0.65 * (cur / tot))
                elif line.startswith("stage: "):
                    pct = -1.0
            if line.startswith(("[diag]", "stage:", "progress:", "ue:", "split:", "shaders:", "[RED]")):
                self._cb.onProgress(float(pct), line[:220])
        except Exception:
            pass


def _detect_no_nvn_graphics(main_nso_path: str, romfs_entries=None):
    """Detect games that render via OpenGL ES (EGL) or Vulkan without NVN (e.g. GameMaker Studio 2).

    Mirrors Peanuts Native's profile_guess.py `shader_sources()` rules:
    - Never returns True if `main` imports `nvnBootstrapLoader` (protects NVN games like Absolum that link EGL unused).
    - OpenGL ES (`gl`): imports `eglCreateWindowSurface` or `eglGetProcAddress` AND either references `glShaderSource`
      in `main` or ships a GameMaker container (`game.win`, `data.win`, `game.unx`).
    - Vulkan (`vulkan`): imports Vulkan functions (`vk[A-Z]*` other than `vkGetInstanceProcAddr`) without NVN.
    Returns `(graphics_api, reason)` where `graphics_api` is `"gl"`, `"vulkan"`, or `None`.
    """
    import re
    try:
        from peanuts_packer import nso as _nso, nso_syms as _nso_syms
        if not main_nso_path or not os.path.isfile(main_nso_path):
            return None, ""
        m = _nso.load(pathlib.Path(main_nso_path).read_bytes(), str(main_nso_path))
        img = bytes(m.image)
        syms = _nso_syms.dynsyms(img)
        imports = {s for s, defined, _ in syms if not defined}
        if "nvnBootstrapLoader" in imports:
            return None, ""
        vk_count = sum(1 for s in imports if re.match(r"vk[A-Z]", s) and s != "vkGetInstanceProcAddr")
        if vk_count > 0:
            return "vulkan", f"main imports {vk_count} Vulkan functions and no nvnBootstrapLoader"
        has_egl = ("eglCreateWindowSurface" in imports) or ("eglGetProcAddress" in imports)
        if has_egl:
            has_gl_shader = (b"glShaderSource" in img)
            has_gm = any(
                str(e).replace("\\", "/").rsplit("/", 1)[-1].lower() in ("game.win", "data.win", "game.unx")
                for e in (romfs_entries or ())
            )
            if has_gl_shader or has_gm:
                tag = "GameMaker Studio / OpenGL ES" if has_gm else "OpenGL ES / EGL"
                return "gl", f"{tag}: main imports EGL without nvnBootstrapLoader (no NVN shaders)"
        return None, ""
    except Exception as exc:
        return None, f"probe error: {type(exc).__name__}: {exc}"


def _find_gpu_driver_subsdks(main_nso_path: str):
    """Return sibling subsdk* module names that are NVIDIA Switch GPU drivers (NintendoSDK_OpenGL / NintendoSDK_Vulkan).

    Peanuts Native's profile_guess.py (`GPU_DRIVERS`) never loads these because they talk to NvRm,
    which the Android host does not implement.
    """
    import re
    excluded = []
    try:
        from peanuts_packer import nso as _nso
        if not main_nso_path or not os.path.isfile(main_nso_path):
            return excluded
        parent = pathlib.Path(main_nso_path).parent
        for p in sorted(parent.iterdir()):
            if not p.is_file() or not p.name.startswith("subsdk"):
                continue
            try:
                m = _nso.load(p.read_bytes(), str(p))
                if re.search(rb"NintendoSDK_(?:OpenGL|Vulkan)-[0-9_]+", bytes(m.image)):
                    excluded.append(p.name)
            except Exception:
                continue
    except Exception:
        pass
    return excluded



def _write_diag_zip(
    work: pathlib.Path,
    title_id: str,
    romfs_session,
    main_nso_path: str,
    native_lib_dir: str,
    captured_lines: list,
    gfx_api,
    gfx_reason: str,
):
    """Bundle manifest, full scan log, extension stats, and up to 3 small shader sample files into a <=6 MiB zip."""
    import collections
    import time
    import zipfile as _zf

    ts = time.strftime("%Y%m%d_%H%M%S")
    tid = (title_id or "UNKNOWN").upper()
    zip_name = f"ShellKit_Diag_{tid}_{ts}.zip"
    zip_path = work / zip_name

    # List RomFS files + sizes cheaply (no bulk readRange)
    entries = []
    ext_counts = collections.Counter()
    try:
        raw_list = list(romfs_session.listFiles())
    except Exception:
        raw_list = []
    for raw_p in sorted(raw_list):
        rel = str(raw_p).replace("\\", "/").strip("/")
        if not rel:
            continue
        try:
            sz = int(romfs_session.fileSize(rel))
        except Exception:
            sz = -1
        entries.append((rel, sz))
        base = rel.rsplit("/", 1)[-1]
        ext = ("." + base.rsplit(".", 1)[1].lower()) if "." in base else "<noext>"
        ext_counts[ext] += 1

    def _is_interesting(rel: str) -> bool:
        low = rel.lower()
        return any(k in low for k in (
            "shader", "material", ".glsl", ".hlsl", ".bnsh", ".bfsha", ".sharc",
            ".fxbnvn", ".nvn", ".spv", ".dksh", ".dnbc", ".xxx", ".upk", ".pak",
            ".ucas", ".utoc", ".bin", ".zip", ".cache",
        ))

    skip_sample_exts = (
        ".json", ".txt", ".pem", ".md", ".xml", ".png", ".jpg", ".jpeg",
        ".ogg", ".wav", ".mp3", ".mp4", ".bik", ".bk2", ".webm", ".ttf",
        ".otf", ".csv", ".tsv", ".ini", ".cfg",
    )

    # Read 16-byte headers for up to 40 interesting files
    manifest_lines = [f"# ShellKit Diagnostic RomFS Manifest ({tid})", f"# total_files={len(entries)}"]
    hdr_checked = 0
    for rel, sz in entries:
        hdr_hex = ""
        if hdr_checked < 40 and sz > 0 and _is_interesting(rel) and not rel.lower().endswith(skip_sample_exts):
            try:
                b = romfs_session.readRange(rel, 0, min(16, sz))
                hdr_hex = bytes(b).hex() if b else ""
            except Exception as exc:
                hdr_hex = f"ERR:{type(exc).__name__}"
            hdr_checked += 1
        manifest_lines.append(f"{sz:>12d}\t{hdr_hex:<32s}\t{rel}")

    # Pick up to 3 small sample files (<= 2 MiB each) prioritizing shader/material files
    candidates = []
    for rel, sz in entries:
        if sz <= 0 or sz > (2 * 1024 * 1024):
            continue
        low = rel.lower()
        if low.endswith(skip_sample_exts):
            continue
        if "shader" in low or ".material" in low or low.endswith((".glsl", ".bnsh", ".sharc", ".fxbnvn", ".spv", ".dksh", ".dnbc")):
            prio = 0
        elif "material" in low or low.endswith((".xxx", ".upk", ".cache")):
            prio = 1
        elif _is_interesting(low):
            prio = 2
        else:
            continue
        candidates.append((prio, sz, rel))
    candidates.sort()
    chosen = candidates[:3]

    # Check if we can also decompress UE3 *_shaders.xxx samples
    ue3_mod = None
    try:
        import shader_split as _ss_mod
        ue3_mod = _ss_mod
    except Exception:
        ue3_mod = None

    MAX_ZIP_RAW = 6 * 1024 * 1024
    raw_added = 0
    sample_notes = []

    def _read_all(rel: str, sz: int) -> bytes:
        out = bytearray()
        pos = 0
        while pos < sz:
            step = min(sz - pos, 512 * 1024)
            chunk = romfs_session.readRange(rel, pos, step)
            if not chunk:
                break
            data = bytes(chunk)
            out.extend(data)
            pos += len(data)
        return bytes(out)

    # Check main NSO size + glslc/nvn/egl/vk strings briefly
    nso_summary = f"main_nso_path={main_nso_path or 'none'}"
    if main_nso_path and os.path.isfile(main_nso_path):
        try:
            nsz = os.path.getsize(main_nso_path)
            nso_summary = f"main_nso_bytes={nsz}"
        except Exception:
            pass

    report_lines = [
        f"ShellKit Diagnostic Bundle",
        f"title_id={tid}",
        f"timestamp={ts}",
        f"unoodle={unoodle_info(native_lib_dir)}",
        nso_summary,
        f"romfs_files={len(entries)}",
        f"no_nvn_api={gfx_api}",
        f"no_nvn_reason={gfx_reason}",
        "",
        "=== Top Extensions ===",
    ]
    for ext, cnt in ext_counts.most_common(25):
        report_lines.append(f"{ext}: {cnt}")

    report_lines.extend(["", "=== Samples Included ==="])
    try:
        with _zf.ZipFile(zip_path, "w", compression=_zf.ZIP_DEFLATED) as zf:
            for prio, sz, rel in chosen:
                if raw_added + sz > MAX_ZIP_RAW:
                    sample_notes.append(f"SKIPPED (zip cap): {rel} ({sz} B)")
                    continue
                try:
                    data = _read_all(rel, sz)
                    safe_rel = "samples/" + rel.lstrip("/").replace("..", "_")
                    zf.writestr(safe_rel, data)
                    raw_added += len(data)
                    sample_notes.append(f"ADDED: {rel} ({len(data)} B) -> {safe_rel}")
                    # If UE3 package, also dump decompressed body if it fits
                    if ue3_mod is not None and data[:4] == getattr(ue3_mod, "UE3_TAG", b"\xc1\x83\x2a\x9e"):
                        try:
                            body = ue3_mod.ue3_body(data, "/" + rel)
                            if body and len(body) <= (3 * 1024 * 1024) and (raw_added + len(body) <= MAX_ZIP_RAW + (2 * 1024 * 1024)):
                                dec_rel = safe_rel + ".decompressed.bin"
                                zf.writestr(dec_rel, body)
                                raw_added += len(body)
                                sample_notes.append(f"DECOMPRESSED: {rel} ({len(body)} B) -> {dec_rel}")
                        except (SystemExit, Exception) as dex:
                            sample_notes.append(f"DECOMPRESS_ERR: {rel}: {type(dex).__name__}: {dex}")
                except Exception as exc:
                    sample_notes.append(f"READ_ERR: {rel}: {type(exc).__name__}: {exc}")

            if not sample_notes:
                sample_notes.append("(no matching small sample files found)")
            report_lines.extend(sample_notes)
            report_lines.extend(["", "=== Scan Log (last 500 lines) ==="])
            report_lines.extend(captured_lines[-500:])

            zf.writestr("diag_report.txt", "\n".join(report_lines) + "\n")
            zf.writestr("romfs_manifest.txt", "\n".join(manifest_lines) + "\n")
        return str(zip_path)
    except Exception as exc:
        captured_lines.append(f"[diag] failed to write diag zip: {type(exc).__name__}: {exc}")
        return ""

def run_real_shader_split(
    romfs_session,
    main_nso_path: str,
    work_dir: str,
    title_id: str,
    game_tsv_content: str,
    native_lib_dir: str,
    tool_packs_dir: str,
    active_ids_json: str,
    progress_cb=None,
    worker_count: int = 1,
) -> str:
    """Runs Peanuts Native's real shader_split.py in-process with arm64-v8a libunoodle.so."""
    try:
        active_ids = json.loads(active_ids_json) if active_ids_json else []
    except Exception:
        active_ids = []

    work = pathlib.Path(work_dir)
    games_dir = work / "games"
    tid_dir = games_dir / title_id.upper()
    out_dir = work / "split_out"
    pkg_dir = out_dir / "pkg"
    tid_dir.mkdir(parents=True, exist_ok=True)
    out_dir.mkdir(parents=True, exist_ok=True)
    pkg_dir.mkdir(parents=True, exist_ok=True)

    (tid_dir / "game.tsv").write_text(game_tsv_content, encoding="utf-8")

    # Configure Chaquopy-safe meta_path finder + any hot-loaded Tool Pack overrides.
    overridden_packs = _configure_packer_sys_path(tool_packs_dir, active_ids)

    # Ensure libunoodle.so is loaded before importing lz4/shader_split.
    unoodle_lib = _load_unoodle(native_lib_dir)

    # Environment for single-process Android-safe shader_split execution.
    os.environ["DM_GAMES_DIR"] = str(games_dir)
    os.environ["DM_GAMES_FIRST"] = "1"
    workers = max(1, min(8, int(worker_count or 1)))
    os.environ["DM_GAME"] = title_id.upper()
    os.environ["J"] = str(workers)
    os.environ["DM_SPLIT_THREADS"] = "1" if workers > 1 else "0"
    # Keep Android RAM bounded: serialize loose-file reads >= 16 MiB across worker threads.
    os.environ["DM_SPLIT_LARGE"] = str(16 << 20)
    os.environ["DM_UE_DECODE"] = str(work / "ue_decode")
    files_tsv_path = out_dir / "shader_files.tsv"
    os.environ["DM_SPLIT_FILES"] = str(files_tsv_path)

    # Enable C-level crash tracebacks (SIGSEGV/SIGABRT/SIGBUS) to disk for post-crash diagnostics.
    fault_fh = None
    fault_path = None
    try:
        import faulthandler
        logs_dir = work.parent.parent / "build_logs"
        if not logs_dir.is_dir():
            logs_dir = work.parent / "build_logs"
        logs_dir.mkdir(parents=True, exist_ok=True)
        fault_path = logs_dir / "native-fault.tmp"
        fault_fh = open(fault_path, "w", encoding="utf-8")
        faulthandler.enable(file=fault_fh, all_threads=True)
    except Exception:
        fault_fh = None
        fault_path = None

    # Always refresh `game` so DM_GAME / DM_GAMES_DIR reflect the current title,
    # and clear cached packer/format modules whenever override packs are active.
    sys.modules.pop("game", None)
    if overridden_packs:
        evict = {"romfs", "ooz_split", "uepak", "ue_ondevice", "shader_readers", "shader_split"}
        for d in _TOOL_PACK_DIRS:
            for pf in d.rglob("*.py"):
                evict.add(pf.stem)
                evict.add(f"formats.{pf.stem}")
                evict.add(f"games.{pf.stem}")
        for mod_name in list(sys.modules.keys()):
            if mod_name in evict or mod_name.startswith("formats.") or mod_name.startswith("peanuts_packer.formats."):
                sys.modules.pop(mod_name, None)

    try:
        import romfs
        import ooz_split
        import uepak
        import ue_ondevice
        import game as _sk_game
        import shader_split
        shader_split.GAME = _sk_game.load()
        # Reset per-run diagnostic counters in cached format readers (Chaquopy keeps modules alive across runs).
        for _mname, _mod in list(sys.modules.items()):
            if _mod is not None and (_mname == "ssr_ue3" or _mname.endswith(".ssr_ue3")) and hasattr(_mod, "_UE3_DIAG_SEEN"):
                _mod._UE3_DIAG_SEEN = 0
        from shellkit_py.direct_romfs import DirectRomfsImage
    except Exception as exc:
        if fault_fh is not None:
            try:
                import faulthandler
                faulthandler.disable()
            except Exception:
                pass
            try:
                fault_fh.close()
            except Exception:
                pass
        return json.dumps({
            "ok": False,
            "error": f"Import error ({type(exc).__name__}): {exc}",
            "traceback": traceback.format_exc()[-1500:],
            "unoodle": unoodle_info(native_lib_dir),
        })

    # 1. Hook romfs._resolve for our zero-copy Kotlin RomfsSession with cooperative cancellation.
    run_gen = _next_run_gen()
    cancellable_session = _CancellableRomfsSession(romfs_session, run_gen)
    session_token = f"shellkit-romfs:{title_id.upper()}"
    virtual_image = DirectRomfsImage(cancellable_session, root_token=session_token)
    orig_resolve = romfs._resolve

    def _shellkit_resolve(path):
        s = os.fsdecode(path).replace("\\", "/")
        if session_token in s:
            tail = s.split(session_token, 1)[1].lstrip("/")
            return virtual_image, tail
        return orig_resolve(path)

    romfs._resolve = _shellkit_resolve

    # 2. Hook in-process libunoodle.so across shader_split, uepak, ue_ondevice, and ooz_split.
    _MISSING = object()
    orig_oodle_ask = getattr(shader_split, "oodle_ask", _MISSING)
    orig_oodle_said = getattr(shader_split, "oodle_said", _MISSING)
    orig_nxyaz0 = getattr(shader_split, "_nxyaz0", _MISSING)
    orig_oodle_host = getattr(uepak, "OodleHost", _MISSING)
    orig_dev_oodle = getattr(ue_ondevice, "DeviceOodle", _MISSING)
    orig_ooz_worker = getattr(ue_ondevice, "OozWorker", _MISSING)
    orig_ooz_begin = getattr(ooz_split, "begin", _MISSING)
    orig_ooz_argv = getattr(ooz_split, "argv", _MISSING)
    orig_ooz_fallback = getattr(ooz_split, "fallback", _MISSING)
    orig_ooz_name = getattr(ooz_split, "name", _MISSING)
    orig_ooz_mark = getattr(ooz_split, "mark", _MISSING)

    class _InProcessOodleHost:
        def __init__(self, *args, **kwargs):
            self.n = 0

        def __call__(self, comp, n):
            dec = _inprocess_oodle_decode(bytes(comp), int(n), native_lib_dir)
            if dec is None:
                raise ValueError(f"ShellKit unoodle failed on {len(comp)} -> {n} byte Oodle stream")
            self.n += 1
            return dec

        def close(self):
            pass

    def _shellkit_oodle_ask(comp, n):
        dec = _inprocess_oodle_decode(bytes(comp), int(n), native_lib_dir)
        if dec is not None:
            return dec, False
        return None, False

    if unoodle_lib is not None:
        if orig_oodle_ask is not _MISSING:
            shader_split.oodle_ask = _shellkit_oodle_ask
        if hasattr(unoodle_lib, "yaz0_decompress") and orig_nxyaz0 is not _MISSING:
            shader_split._nxyaz0 = _InProcessYaz0(native_lib_dir)
        if orig_oodle_said is not _MISSING:
            shader_split.oodle_said = lambda: ""
        if orig_oodle_host is not _MISSING:
            uepak.OodleHost = _InProcessOodleHost
        if orig_dev_oodle is not _MISSING:
            ue_ondevice.DeviceOodle = _InProcessOodleHost
        if orig_ooz_worker is not _MISSING:
            ue_ondevice.OozWorker = _InProcessOodleHost
        if orig_ooz_begin is not _MISSING:
            ooz_split.begin = lambda *a, **kw: True
        if orig_ooz_argv is not _MISSING:
            ooz_split.argv = lambda: ["inprocess-unoodle"]
        if orig_ooz_fallback is not _MISSING:
            ooz_split.fallback = lambda: False
        if orig_ooz_name is not _MISSING:
            ooz_split.name = lambda: "shellkit-unoodle"
        if orig_ooz_mark is not _MISSING:
            ooz_split.mark = lambda: None

    map_path = out_dir / "shader_map.tsv"
    facts_path = out_dir / "shader_facts.tsv"
    pairs_path = out_dir / "shader_pairs.tsv"
    pso_path = out_dir / "pso_pairs.tsv"

    orig_argv = list(sys.argv)
    orig_stdout, orig_stderr = sys.stdout, sys.stderr
    captured_lines = []
    live_stream = _LiveLogStream(captured_lines, progress_cb=progress_cb, run_gen=run_gen)
    try:
        sys.stdout = live_stream
        sys.stderr = live_stream
        sys.argv = [
            "shader_split.py",
            session_token,
            main_nso_path,
            str(pkg_dir),
            str(map_path),
            str(facts_path),
            str(pairs_path),
            str(pso_path),
        ]
        # Pinpoint diagnostics: log main NSO, RomFS file magics/footers, and uepak probe results
        try:
            nso_sz = os.path.getsize(main_nso_path) if os.path.isfile(main_nso_path) else -1
            nso_head = b""
            if nso_sz > 0:
                with open(main_nso_path, "rb") as nf:
                    nso_head = nf.read(16)
            print(f"[diag] unoodle={unoodle_info(native_lib_dir)} main_nso={nso_sz}B magic={nso_head[:4]!r} overrides={overridden_packs} uepak={getattr(uepak, '__file__', '?')}", flush=True)
            if getattr(virtual_image, "fast_path_note", ""):
                print(f"[diag] {virtual_image.fast_path_note}", flush=True)
            all_files = sorted(romfs_session.listFiles())
            print(f"[diag] romfs_files={len(all_files)}", flush=True)
            for rel in all_files[:25]:
                sz = int(romfs_session.fileSize(rel))
                h8 = bytes(romfs_session.readRange(rel, 0, min(8, sz)) or b"").hex()
                t16_off = max(0, sz - 16)
                t16 = bytes(romfs_session.readRange(rel, t16_off, min(16, sz)) or b"").hex()
                print(f"[diag] file: {rel} ({sz} B) head={h8} tail16={t16}", flush=True)
            paks_found = uepak.paks(session_token)
            print(f"[diag] uepak.paks={len(paks_found)} {paks_found[:5]}", flush=True)
            for pk in paks_found[:5]:
                mne = uepak.magic_near_end(pk)
                try:
                    kobj = uepak.Keys([main_nso_path])
                    k = kobj(pk)
                    k_status = "found" if k else "none"
                except Exception as ke:
                    k = None
                    k_status = f"err:{type(ke).__name__}:{ke}"
                try:
                    inl = uepak.inline_shaders(pk, k)
                    inl_status = repr(inl)
                except Exception as ie:
                    inl_status = f"err:{type(ie).__name__}:{ie}"
                print(f"[diag] pak={pk.split(session_token,1)[-1]} magic_near_end={mne} aes_key={k_status} inline={inl_status}", flush=True)
            tocs = uepak.io_shader_tocs(session_token)
            print(f"[diag] uepak.io_shader_tocs={len(tocs)}", flush=True)
        except Exception as de:
            print(f"[diag] probe_error={type(de).__name__}: {de}", flush=True)

        shader_split.main()
        # If 0 shaders were found and UE4 paks exist, inspect GlobalShaderCache / shader members inside the pak
        _post_map = map_path.read_text(encoding="utf-8", errors="replace") if map_path.is_file() else ""
        if _count_shader_rows(_post_map) <= 0:
            try:
                import zlib as _z
                for pk_path in uepak.paks(session_token)[:2]:
                    k = None
                    try:
                        k = uepak.Keys([main_nso_path])(pk_path)
                    except Exception:
                        pass
                    pk = uepak.Pak(pk_path, k)
                    print(f"[diag] ue_pak ver={pk.version} mount={pk.mount!r} files={len(pk.files)}", flush=True)
                    shader_like = [f for f in pk.files if any(w in f.lower() for w in ("globalshadercache", "shader", "glsl", ".ushaderbytecode"))]
                    print(f"[diag] ue_shader_files={len(shader_like)} sample={shader_like[:10]}", flush=True)
                    for sf in shader_like[:3]:
                        try:
                            blob = pk.read(sf)
                            has_lslg = b"LSLG" in blob
                            has_glsl = b"#version" in blob
                            has_glslc = b"GLSLC" in blob
                            z_sample = ""
                            zi = blob.find(b"\x78\x9c")
                            if zi >= 0:
                                try:
                                    dec = _z.decompress(blob[zi:zi + 65536])
                                    z_sample = f"zlib@{zi:#x}->len={len(dec)} head={dec[:24]!r}"
                                except Exception as ze:
                                    z_sample = f"zlib@{zi:#x}->err:{ze}"
                            print(
                                f"[diag] ue_member={sf} len={len(blob)} head={blob[:24].hex()} "
                                f"LSLG={has_lslg} GLSLC={has_glslc} #version={has_glsl} {z_sample}",
                                flush=True,
                            )
                        except Exception as sfe:
                            print(f"[diag] ue_member={sf} read_err={type(sfe).__name__}:{sfe}", flush=True)
            except Exception as pe:
                print(f"[diag] ue_probe_err={type(pe).__name__}:{pe}", flush=True)
    except KeyboardInterrupt:
        return json.dumps({
            "ok": False,
            "cancelled": True,
            "error": "Build cancelled by user",
            "split_log": "\n".join(captured_lines[-30:]),
            "unoodle": unoodle_info(native_lib_dir),
        })
    except SystemExit as se:
        live_stream.flush()
        code = se.code if isinstance(se.code, int) else 1
        if code != 0:
            msg = str(se.code) if isinstance(se.code, str) and se.code else f"shader_split exited with code {code}"
            return json.dumps({
                "ok": False,
                "error": msg,
                "split_log": "\n".join(captured_lines[-30:]),
                "unoodle": unoodle_info(native_lib_dir),
            })
    except Exception as exc:
        live_stream.flush()
        return json.dumps({
            "ok": False,
            "error": f"{type(exc).__name__}: {exc}",
            "split_log": "\n".join(captured_lines[-30:]),
            "traceback": traceback.format_exc()[-1500:],
            "unoodle": unoodle_info(native_lib_dir),
        })
    finally:
        if _RUN_GEN == run_gen:
            try:
                live_stream.flush()
            except KeyboardInterrupt:
                pass
        sys.stdout, sys.stderr = orig_stdout, orig_stderr
        sys.argv = orig_argv
        romfs._resolve = orig_resolve
        if orig_oodle_ask is not _MISSING:
            shader_split.oodle_ask = orig_oodle_ask
        if orig_oodle_said is not _MISSING:
            shader_split.oodle_said = orig_oodle_said
        if orig_nxyaz0 is not _MISSING:
            shader_split._nxyaz0 = orig_nxyaz0
        if orig_oodle_host is not _MISSING:
            uepak.OodleHost = orig_oodle_host
        if orig_dev_oodle is not _MISSING:
            ue_ondevice.DeviceOodle = orig_dev_oodle
        if orig_ooz_worker is not _MISSING:
            ue_ondevice.OozWorker = orig_ooz_worker
        if orig_ooz_begin is not _MISSING:
            ooz_split.begin = orig_ooz_begin
        if orig_ooz_argv is not _MISSING:
            ooz_split.argv = orig_ooz_argv
        if orig_ooz_fallback is not _MISSING:
            ooz_split.fallback = orig_ooz_fallback
        if orig_ooz_name is not _MISSING:
            ooz_split.name = orig_ooz_name
        if orig_ooz_mark is not _MISSING:
            ooz_split.mark = orig_ooz_mark
        if fault_fh is not None:
            try:
                import faulthandler
                faulthandler.disable()
            except Exception:
                pass
            try:
                fault_fh.close()
            except Exception:
                pass
            try:
                if fault_path is not None and fault_path.is_file() and fault_path.stat().st_size == 0:
                    fault_path.unlink()
            except Exception:
                pass

    shader_map = map_path.read_text(encoding="utf-8", errors="replace") if map_path.is_file() else ""
    shader_facts = facts_path.read_text(encoding="utf-8", errors="replace") if facts_path.is_file() else ""
    shader_pairs = pairs_path.read_text(encoding="utf-8", errors="replace") if pairs_path.is_file() else ""
    pso_pairs = pso_path.read_text(encoding="utf-8", errors="replace") if pso_path.is_file() else ""
    shader_files = files_tsv_path.read_text(encoding="utf-8", errors="replace") if files_tsv_path.is_file() else ""

    shader_count = _count_shader_rows(shader_map)
    if shader_count <= 0:
        romfs_list = list(getattr(virtual_image, "files", {}).keys()) if hasattr(virtual_image, "files") else []
        if not romfs_list:
            try:
                romfs_list = list(romfs_session.listFiles())
            except Exception:
                romfs_list = []
        gfx_api, gfx_reason = _detect_no_nvn_graphics(main_nso_path, romfs_entries=romfs_list)
        if gfx_api is None and gfx_reason:
            captured_lines.append(f"[diag] no-nvn {gfx_reason}")
        if gfx_api in ("gl", "vulkan"):
            excluded_mods = _find_gpu_driver_subsdks(main_nso_path)
            api_label = "OpenGL ES / EGL" if gfx_api == "gl" else "Vulkan"
            if not shader_map.strip():
                shader_map = f"# no NVN shaders ({api_label}; compiled at runtime)\n"
            captured_lines.append(
                f"[diag] graphics={gfx_api} no_nvn_shaders=True exclude_modules={excluded_mods} ({gfx_reason})"
            )
            override_note = f" (overrides: {', '.join(overridden_packs)})" if overridden_packs else ""
            return json.dumps({
                "ok": True,
                "used_reader": "peanuts-shader_split+no-nvn",
                "shader_count": 0,
                "no_nvn_shaders": True,
                "graphics_api": gfx_api,
                "exclude_modules": excluded_mods,
                "shader_map_tsv": shader_map,
                "shader_facts_tsv": shader_facts,
                "shader_pairs_tsv": shader_pairs,
                "pso_pairs_tsv": pso_pairs,
                "shader_files_tsv": shader_files,
                "workers_used": workers,
                "unoodle": unoodle_info(native_lib_dir),
                "split_log": "\n".join(captured_lines[-30:]),
                "notes": f"0 NVN shaders ({api_label} — no NVN shaders; compiled natively at runtime){override_note}.",
            })
        diag_zip = _write_diag_zip(
            work=work,
            title_id=title_id,
            romfs_session=cancellable_session,
            main_nso_path=main_nso_path,
            native_lib_dir=native_lib_dir,
            captured_lines=captured_lines,
            gfx_api=gfx_api,
            gfx_reason=gfx_reason,
        )
        return json.dumps({
            "ok": False,
            "shader_count": 0,
            "error": "0 shaders were extracted from this game's RomFS/ExeFS. ShellKit refuses to export an empty profile.",
            "split_log": "\n".join(captured_lines[-60:]),
            "diag_zip_path": diag_zip,
            "unoodle": unoodle_info(native_lib_dir),
        })

    override_note = f" (overrides: {', '.join(overridden_packs)})" if overridden_packs else ""
    return json.dumps({
        "ok": True,
        "used_reader": "peanuts-shader_split+unoodle",
        "shader_count": shader_count,
        "shader_map_tsv": shader_map,
        "shader_facts_tsv": shader_facts,
        "shader_pairs_tsv": shader_pairs,
        "pso_pairs_tsv": pso_pairs,
        "shader_files_tsv": shader_files,
        "workers_used": workers,
        "unoodle": unoodle_info(native_lib_dir),
        "split_log": "\n".join(captured_lines[-30:]),
        "notes": f"Extracted {shader_count} shaders (J={workers}) via shader_split + {unoodle_info(native_lib_dir)}{override_note}.",
    })


def run_shader_split(nup_path: str, engine_family: str, tool_packs_dir: str, active_ids_json: str) -> str:
    """Legacy/contract .nup scanner + custom .py reader hook."""
    try:
        active_ids = json.loads(active_ids_json) if active_ids_json else []
    except Exception:
        active_ids = []

    custom_notes = []
    for name, mod_or_err in _load_custom_modules(tool_packs_dir, active_ids):
        if isinstance(mod_or_err, Exception):
            custom_notes.append(f"custom reader {name} failed to load: {mod_or_err}")
            continue
        fn = getattr(mod_or_err, "extract_shaders", None)
        if callable(fn):
            try:
                res = fn(nup_path, engine_family)
                if isinstance(res, dict) and res.get("handled"):
                    return json.dumps({
                        "ok": True,
                        "used_reader": name,
                        "shader_count": int(res.get("shader_count", 0)),
                        "index_tsv": str(res.get("index_tsv", "path\tsize\tengine\n")),
                        "notes": str(res.get("notes", f"Extracted via custom reader {name}")),
                    })
            except Exception as exc:
                custom_notes.append(f"custom reader {name} error: {exc}")

    rows = ["path\tsize\tengine"]
    scanned = 0
    matched = 0
    p = pathlib.Path(nup_path)
    if p.exists() and zipfile.is_zipfile(p):
        with zipfile.ZipFile(p, "r") as zf:
            for info in zf.infolist():
                if info.is_dir():
                    continue
                scanned += 1
                low = info.filename.lower()
                if low.endswith(SHADER_EXTS) or ("shader" in low and not low.endswith(".spv")):
                    matched += 1
                    rows.append(f"{info.filename}\t{info.file_size}\t{engine_family}")

    note = f"Python in-place scan: {scanned} entries, {matched} shader refs ({engine_family})."
    if custom_notes:
        note += " " + "; ".join(custom_notes)
    return json.dumps({
        "ok": True,
        "used_reader": "built-in-python",
        "shader_count": matched,
        "index_tsv": "\n".join(rows) + "\n",
        "notes": note,
    })
