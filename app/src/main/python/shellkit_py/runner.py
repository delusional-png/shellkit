import importlib.util
import json
import pathlib
import zipfile

SHADER_EXTS = (".shbin", ".bnsh", ".ushaderbytecode", ".shader", ".glsl", ".hlsl")


def runtime_info() -> str:
    import sys
    return f"python-{sys.version_info.major}.{sys.version_info.minor}.{sys.version_info.micro}"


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
            try:
                spec = importlib.util.spec_from_file_location(f"sk_pack_{py_file.stem}", str(py_file))
                if spec and spec.loader:
                    mod = importlib.util.module_from_spec(spec)
                    spec.loader.exec_module(mod)
                    loaded.append((py_file.name, mod))
            except Exception as exc:
                loaded.append((py_file.name, exc))
    return loaded


def run_shader_split(nup_path: str, engine_family: str, tool_packs_dir: str, active_ids_json: str) -> str:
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
