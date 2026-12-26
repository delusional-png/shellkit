# Contributing to ShellKit

Contributions that improve **shader container reader coverage**, **archive unpackers**, **extraction speed**, **bug fixes**, or **Android UI/UX** are welcome!

## Branch & Flavor Strategy
- **`main`**: Single source of truth for both product flavors:
  - **`full`** (`dev.shellkit.app`): Full ShellKit edition with all tools and build-kit utilities.
  - **`pnk`** (`dev.shellkit.app.pnk`, `BuildConfig.PNK_ONLY = true`): Streamlined PNK-Only edition.
- **Flavor parity rule**: Fixes and core improvements must work in **both** `full` and `pnk` flavors. Keep flavor-specific features cleanly isolated behind `BuildConfig.PNK_ONLY` or flavor source sets (`app/src/full/`, `app/src/pnk/`), and never remove features from `full` when tuning `pnk` (or vice versa).
- Open all Pull Requests directly against **`main`** from a feature branch (e.g. `feat/ssr-<format>` or `fix/<issue-short-name>`).

> **Tip:** If your shader reader fix also helps upstream [Peanuts Native](https://github.com/igawa6/peanuts-native), consider opening a matching PR against `igawa6/peanuts-native` (`dev` branch) so Peanuts Native's own on-device builder benefits too.

## Terminology
- **Shader Container Reader (`peanuts_packer/formats/ssr_<format>.py`):** A Python module that scans a specific game engine's archive format (e.g., `ssr_tiger.py`, `ssr_unity.py`, `ssr_cri.py`) and yields raw NVN/DKSH/GLSLC shader blobs.
- **Core Unpacker Module (`peanuts_packer/<module>.py`):** Shared archive/binary parsers such as `uepak.py` (Unreal Pak v5–v12 / IoStore), `nso_syms.py` (ExeFS NSO symbol/build-ID scanner), and `shader_split.py` (the main extraction driver).
- **Drop-In Shader Fix (`.zip` or `.py`):** A lightweight override package loaded at runtime by ShellKit's override finder via **Shaders → Add Shader Fix**, allowing quick testing without rebuilding the APK.

## How to Add a New Shader / Archive Reader

### 1. Test Quickly with a Drop-In Fix `.zip`
You don't need to recompile the APK to test a new reader:
1. Create a `.zip` containing only your new or patched `.py` files matching the internal package paths:
   ```text
   peanuts_packer/formats/ssr_<format>.py
   peanuts_packer/shader_split.py   # only if hooking a new reader into shader_split
   ```
2. Open ShellKit → **Shaders** → **Add Shader Fix** and import your `.zip` or `.py`.
3. Run **Extract Profile** on the target `.nsp` / `.xci` and verify:
   - `shader_map.tsv` has > 0 valid shader rows.
   - `shader_facts.tsv`, `shader_pairs.tsv`, `pso_pairs.tsv`, and `shader_files.tsv` validate cleanly.
   - Temp storage stays minimal (no full-ROM unpacking).

### 2. Rules for Shader Readers & Unpackers
- **Zero-Copy Streaming Only:** Always read through the provided RomFS file-like / `RomFsDir` interface. Never unpack an entire ROM or giant `.pak` to disk.
- **No External `pip` Dependencies:** Use Python 3.12 standard library + ShellKit's bundled native `unoodle` (`libunoodle.so`) module only.
- **Thread-Safe (`J=1/2/4`):** Avoid mutating shared global state without locks so multi-worker runs stay safe.
- **Upstream Compatible:** Keep output TSV schemas and `.pnk` v1 archives compatible with `igawa6/peanuts-native`.
- **No Copyrighted or Sensitive Data:** Never commit `prod.keys`, `title.keys`, keystores, ROM files, or copyrighted game assets.

## Local Verification Before Opening a PR
Run all three checks locally (CI runs the same checks on every PR):

```bash
# 1. Python syntax check
python3 -m py_compile \
  app/src/main/python/shellkit_py/*.py \
  app/src/main/python/peanuts_packer/*.py \
  app/src/main/python/peanuts_packer/formats/*.py

# 2. JVM unit tests for BOTH flavors
gradle testFullDebugUnitTest testPnkDebugUnitTest --no-daemon

# 3. Debug APK assembly for BOTH flavors
gradle assembleFullDebug assemblePnkDebug --no-daemon
```

## Reporting an Unsupported Game or Bug
If you don't code, you can still help expand game and shader support:
1. Tap **Report Issue on GitHub** or **Request Support** in ShellKit to open a pre-filled issue at `https://github.com/delusional-png/shellkit/issues/new` with your sanitized build log.
2. If your `.pnk` built cleanly with shaders but the game crashes or glitches in-game due to a missing engine or graphics fix, wait for an upstream Peanuts Native runtime update.
