# Contributing to ShellKit

Contributions that improve **shader container reader coverage**, **archive unpackers**, **extraction speed**, or **Android UX** are welcome!

## Branch Strategy
- **`main`**: Stable releases and verified CI APK builds.
- **`shader-support`** (development branch): All new shader container readers (`formats/ssr_*.py`), archive unpacker fixes (`uepak.py`, `nso_syms.py`, `shader_split.py`), and extraction improvements land here first, get tested on-device via CI APK or Fix `.zip`, and then merge into `main`.

> **Tip:** If your shader reader fix also helps upstream [Peanuts Native](https://github.com/igawa6/peanuts-native), consider opening a matching PR against `igawa6/peanuts-native` (`dev` branch) so Peanuts Native's own on-device builder supports the game too!

---

## Right Terminology
- **Shader Container Reader (`peanuts_packer/formats/ssr_<format>.py`):** A Python module that knows how to scan a specific game engine's archive format (e.g., `ssr_tiger.py`, `ssr_unity.py`, `ssr_cri.py`) and yield raw NVN/DKSH/GLSLC shader blobs.
- **Core Unpacker Module (`peanuts_packer/<module>.py`):** Shared archive/binary parsers such as `uepak.py` (Unreal Pak v5–v12 / IoStore), `nso_syms.py` (ExeFS NSO symbol/build-ID scanner), and `shader_split.py` (the main extraction driver).
- **Drop-In Shader Fix (`.zip` or `.py`):** A lightweight override package loaded at runtime by ShellKit's `_ToolPackOverrideFinder` (`sys.meta_path[0]`) via **Shaders → Add Shader Fix**, allowing instant testing without rebuilding the APK.

---

## How to Add Support for a New Shader / Archive Format

### 1. Test Locally with a Drop-In Fix `.zip` (Fastest)
You don't need to recompile the Android APK to test a new reader:
1. Create a `.zip` containing only your new or patched Python files matching the internal package paths:
   ```text
   peanuts_packer/formats/ssr_<format>.py
   peanuts_packer/shader_split.py   # only if hooking a new reader into shader_split
   ```
   *(Or import a single `.py` file directly if patching one module.)*
2. Open ShellKit → **Shaders** → **Add Shader Fix** and pick your `.zip` or `.py`.
3. Run **Extract Profile** on the target `.nsp` / `.xci` and verify that:
   - `shader_map.tsv` has > 0 valid shader rows.
   - `shader_facts.tsv`, `shader_pairs.tsv`, `pso_pairs.tsv`, and `shader_files.tsv` validate cleanly in Step 5.
   - Temp storage stays minimal (no full-ROM unpacking).

### 2. Rules for Shader Readers & Unpackers
- **Zero-Copy Streaming Only:** Always read through the provided RomFS file-like / `RomFsDir` interface. Never unpack an entire ROM or giant `.pak` to disk.
- **No External `pip` Dependencies:** Use Python 3.12 standard library + ShellKit's bundled native `unoodle` (`libunoodle.so`) module only.
- **Thread-Safe (`J=1/2/4`):** Avoid mutating shared global state without locks so `Balanced (J=2)` and `Fast (J=4)` `ThreadPoolExecutor` runs stay safe.
- **Upstream Compatible:** Keep output TSV schemas 100% compatible with `igawa6/peanuts-native` (`dm/games/<TID>/`).
- **No Copyrighted Data:** Never commit `prod.keys`, ROM files, game assets, or copyrighted binaries.

### 3. Submitting a Pull Request
1. Branch off `shader-support`:
   ```bash
   git checkout shader-support
   git checkout -b feat/ssr-<format-name>
   ```
2. Add your reader under `app/src/main/python/peanuts_packer/formats/` (and any hook in `shader_split.py`).
3. Verify Python syntax cleanly:
   ```bash
   python3 -m py_compile app/src/main/python/peanuts_packer/shader_split.py app/src/main/python/peanuts_packer/formats/ssr_<format>.py
   ```
4. Open a PR targeting `shader-support` with:
   - The engine/container format name and magic bytes/version.
   - A sanitized ShellKit extraction log (no keys or file paths) showing shader count and extraction time.

---

## Reporting an Unsupported Game or Bug
If you don't code, you can still help expand shader support:
1. **Report here (`delusional-png/shellkit`)** for unsupported shader formats, extraction errors, or `.pnk` building bugs:
   - Tap **Report Issue on GitHub** or **Request Support** in the app to open a pre-filled issue at `https://github.com/delusional-png/shellkit/issues/new` with your sanitized build log (or tap **Copy AI Fix Prompt** to test a Fix `.zip` right away).
2. **Wait for official Peanuts Native** if your `.pnk` built cleanly but the game crashes or glitches in-game due to a missing engine, graphics, or runtime fix inside the Peanuts Native app itself.
