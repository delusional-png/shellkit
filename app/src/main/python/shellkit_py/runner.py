import ctypes
import importlib
import importlib.util
import json
import os
import pathlib
import sys
import traceback
import zipfile

SHADER_EXTS = (".shbin", ".bnsh", ".ushaderbytecode", ".shader", ".glsl", ".hlsl")

_UNOODLE_LIB = None
_UNOODLE_TRIED = False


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
            os.environ["SHELLKIT_UNOODLE_LIB"] = cand
            _UNOODLE_LIB = lib
            _UNOODLE_TRIED = True
            return lib
        except OSError:
            continue
    _UNOODLE_TRIED = True
    return None


def _inprocess_oodle_decode(comp: bytes, raw_len: int, native_lib_dir: str = ""):
    lib = _load_unoodle(native_lib_dir)
    if lib is None or not comp or raw_len <= 0:
        return None
    out = ctypes.create_string_buffer(raw_len)
    got = lib.unoodle_decompress(comp, len(comp), out, raw_len)
    if got != raw_len:
        return None
    return out.raw[:raw_len]


def _configure_packer_sys_path(tool_packs_dir: str, active_ids: list[str]) -> list[str]:
    """Prepend enabled tool packs (including GitHub extractor updates) ahead of built-in peanuts_packer."""
    added = []
    here = pathlib.Path(__file__).resolve().parent.parent
    builtin_packer = here / "peanuts_packer"
    builtin_formats = builtin_packer / "formats"

    # Put built-in packer + formats on sys.path first, then prepend active tool packs so overrides win.
    for base_dir in (builtin_formats, builtin_packer):
        s = str(base_dir)
        if base_dir.is_dir() and s not in sys.path:
            sys.path.insert(0, s)

    root = pathlib.Path(tool_packs_dir) if tool_packs_dir else None
    if root and root.is_dir():
        for pack_id in active_ids:
            target = root / pack_id
            if target.is_dir():
                for candidate in (target / "formats", target / "packer" / "formats", target / "packer", target):
                    if candidate.is_dir():
                        cs = str(candidate)
                        if cs in sys.path:
                            sys.path.remove(cs)
                        sys.path.insert(0, cs)
                        added.append(pack_id)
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
            # Skip full peanuts_packer overrides (loaded via sys.path instead of custom extract_shaders hook)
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
        # Skip header row if present
        if s.startswith("key\t") or s.startswith("hash\t") or s.startswith("path\t"):
            continue
        count += 1
    return count


def run_real_shader_split(
    romfs_session,
    main_nso_path: str,
    work_dir: str,
    title_id: str,
    game_tsv_content: str,
    native_lib_dir: str,
    tool_packs_dir: str,
    active_ids_json: str,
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

    # Configure sys.path so updated Tool Packs override built-in peanuts_packer modules.
    overridden_packs = _configure_packer_sys_path(tool_packs_dir, active_ids)

    # Ensure libunoodle.so is loaded before importing lz4/shader_split.
    unoodle_lib = _load_unoodle(native_lib_dir)

    # Environment for single-process Android-safe shader_split execution.
    os.environ["DM_GAMES_DIR"] = str(games_dir)
    os.environ["DM_GAMES_FIRST"] = "1"
    os.environ["DM_GAME"] = title_id.upper()
    os.environ["J"] = "1"
    os.environ["DM_UE_DECODE"] = str(work / "ue_decode")

    # Reload romfs, uepak, ooz_split, shader_split cleanly so overrides take effect.
    for mod_name in ("romfs", "ooz_split", "uepak", "shader_split"):
        if mod_name in sys.modules:
            try:
                importlib.reload(sys.modules[mod_name])
            except Exception:
                pass

    import romfs
    import ooz_split
    import uepak
    import shader_split
    from shellkit_py.direct_romfs import DirectRomfsImage

    # 1. Hook romfs._resolve for our zero-copy Kotlin RomfsSession.
    session_token = f"shellkit-romfs:{title_id.upper()}"
    virtual_image = DirectRomfsImage(romfs_session, root_token=session_token)
    orig_resolve = romfs._resolve

    def _shellkit_resolve(path):
        s = os.fsdecode(path).replace("\\", "/")
        if session_token in s:
            tail = s.split(session_token, 1)[1].lstrip("/")
            return virtual_image, tail
        return orig_resolve(path)

    romfs._resolve = _shellkit_resolve

    # 2. Hook in-process libunoodle.so for BOTH shader_split.oodle_ask AND uepak.OodleHost.
    orig_oodle_ask = shader_split.oodle_ask
    orig_oodle_host = uepak.OodleHost
    orig_ooz_begin = ooz_split.begin
    orig_ooz_argv = ooz_split.argv

    class _InProcessOodleHost:
        def __init__(self, host=None, modules=None, env=None):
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
        shader_split.oodle_ask = _shellkit_oodle_ask
        uepak.OodleHost = _InProcessOodleHost
        ooz_split.begin = lambda *a, **kw: True
        ooz_split.argv = lambda: ["inprocess-unoodle"]

    map_path = out_dir / "shader_map.tsv"
    facts_path = out_dir / "shader_facts.tsv"
    pairs_path = out_dir / "shader_pairs.tsv"
    pso_path = out_dir / "pso_pairs.tsv"

    orig_argv = list(sys.argv)
    try:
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
        shader_split.main()
    except SystemExit as se:
        code = se.code if isinstance(se.code, int) else 1
        if code != 0:
            return json.dumps({
                "ok": False,
                "error": f"shader_split exited with code {code}",
                "unoodle": unoodle_info(native_lib_dir),
            })
    except Exception as exc:
        return json.dumps({
            "ok": False,
            "error": f"{type(exc).__name__}: {exc}",
            "traceback": traceback.format_exc()[-1500:],
            "unoodle": unoodle_info(native_lib_dir),
        })
    finally:
        sys.argv = orig_argv
        romfs._resolve = orig_resolve
        shader_split.oodle_ask = orig_oodle_ask
        uepak.OodleHost = orig_oodle_host
        ooz_split.begin = orig_ooz_begin
        ooz_split.argv = orig_ooz_argv

    shader_map = map_path.read_text(encoding="utf-8", errors="replace") if map_path.is_file() else ""
    shader_facts = facts_path.read_text(encoding="utf-8", errors="replace") if facts_path.is_file() else ""
    shader_pairs = pairs_path.read_text(encoding="utf-8", errors="replace") if pairs_path.is_file() else ""
    pso_pairs = pso_path.read_text(encoding="utf-8", errors="replace") if pso_path.is_file() else ""

    shader_count = _count_shader_rows(shader_map)
    if shader_count <= 0:
        return json.dumps({
            "ok": False,
            "shader_count": 0,
            "error": "0 real shaders were extracted from this game's RomFS/ExeFS. ShellKit refuses to build an empty .pnk.",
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
        "unoodle": unoodle_info(native_lib_dir),
        "notes": f"Extracted {shader_count} real shaders via shader_split + {unoodle_info(native_lib_dir)}{override_note}.",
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
