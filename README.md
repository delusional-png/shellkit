# ShellKit

Standalone Android (`arm64-v8a`) Switch Profile & Shader Extractor for [Peanuts Native](https://github.com/igawa6/peanuts-native).

ShellKit lets you extract shaders and generate PR-ready `dm/games/<TID>/` game profiles directly on Android from your own `.nsp` or `.xci` dumps + `prod.keys`—without needing a PC or Termux + Ubuntu (`proot-distro`).

> **Disclaimer:** ShellKit contains no encryption keys, firmware, or copyrighted game files and never downloads any. Bring your own `prod.keys` and legally dumped Switch 1 games. Not affiliated with Nintendo.

---

## Features

### 1. Fast Zero-Copy Profile & Shader Extraction
- **Streaming RomFS Extraction:** Reads encrypted Program NCA RomFS & ExeFS directly in place from `.nsp` and `.xci` dumps (plus optional Update dumps) without unpacking the full ROM to storage.
- **Dump Integrity Verification:** Validates `.nsp` (PFS0 NCA SHA-256) and `.xci` (`HEAD`) before extraction so corrupt dumps are caught immediately.
- **Selectable Extraction Speed (Workers):** Choose **Safe (`J=1`)**, **Balanced (`J=2`)**, or **Fast (`J=4`)** worker threads backed by native `arm64-v8a` Oodle & Yaz0 decompression (`libunoodle.so`), parallel `ThreadLocal` AES-CTR decryption, and Bink 1/2 + media magic fast-skips.
- **Complete Peanuts Native Profile Output:** Generates all standard `dm/games/<TID>/` tables:
  - `game.tsv` (automatically preserves existing upstream flags when updating a supported game)
  - `shader_map.tsv`
  - `shader_facts.tsv`
  - `shader_pairs.tsv`
  - `pso_pairs.tsv`
  - `shader_files.tsv` (enables fast targeted splits on-device in Peanuts Native)
- **Dual Export:** Saves flat TSVs to `/storage/emulated/0/Download/ShellKit_Profiles/<TID>/` and packs a verified `<TID>-<ver>-profile.zip` in History.
- **Low-Storage Cache Tracker:** Tracks temporary scratch space in real time and auto-cleans after export (exported profiles, `prod.keys`, and custom shader fixes are never deleted by Clear Cache).

### 2. One-Click Termux Git / PR Handoff
- Tap **Push in Termux** on any finished profile to send a command to Termux (`com.termux.RUN_COMMAND`, with automatic clipboard fallback) that copies `dm/games/<TID>/` into your Peanuts Native fork (configurable in **Storage → Termux Git Fork Repo**) on branch `new-game-<tid>` and pushes it to GitHub—no Ubuntu required.

### 3. Built-in NativeForge Tools (Tools Tab)
- **Upstream Profile & PR Search:** Search `igawa6/peanuts-native` (`dev` branch) for existing game profiles or open PRs, and load an existing `game.tsv` to update a game while preserving upstream flags.
- **Playtest Log Analyzer & PR Summary:** Parse Peanuts Native `.log` files for FPS, peak RAM, audio underruns, memory leaks, and crashes, and copy a formatted `## Checked` Markdown PR summary.
- **Prewarm `.keys` Inspector & Zipper:** Validate `vk_pipelines.keys` (`NXVKPW2` header & key count) and zip it for GitHub PR attachment.
- **Profile Inspector (`.zip`):** Inspect any extracted profile `.zip` for shader counts, pairs, compute facts, `shader_files.tsv`, and `game.tsv`.
- **AI Fix Prompt & Issue Reporting:** One-tap **Copy AI Fix Prompt** packages sanitized logs + ShellKit's exact override `.zip` spec so you can generate a drop-in shader fix with any AI, or report unsupported formats/bugs directly on GitHub.

### 4. Extensible Shader Container Readers (Shaders Tab)
- Bundles **49** container readers (`peanuts_packer/formats/ssr_*.py`) and **44** core packer modules (`uepak.py` with Pak v5/v12 & UE5 IoStore support, `nso_syms.py`, `shader_split.py`, etc.), including first-class **Nintendo NVN / SARC / Yaz0 (`.szs`, `.sarc`, `.bfres`, `.bfsha`, `.zs`)** extraction accelerated by native C Yaz0 decompression in `libunoodle.so`.
- Drop in a custom `.py` file or `.zip` fix via **Shaders → Add Shader Fix** to add or patch shader container readers immediately without rebuilding the APK.

### 5. Build Kits Exporter (Kits Tab)
- Export and self-verify both official Peanuts Native **Unsigned Build Kits** (`kit-<TID>-unsigned.zip`) and **`.pnk` v1 Kits** (`<TID>-<ver>.pnk`) directly from any extracted profile.

---

## Workflow: After Your Profile Is Ready
1. **Push in Termux** (one click) to push `dm/games/<TID>/` to your Peanuts Native fork (`new-game-<tid>`), triggering a GitHub Actions APK build or letting you open a PR to `igawa6/peanuts-native`.
2. **Or Share `.zip`** to move `<TID>-<ver>-profile.zip` to a PC or attach it to a GitHub PR.
3. Install the updated Peanuts Native APK and build the game normally—your extracted shaders are now included.

---

## Building from Source
GitHub Actions builds the signed `arm64-v8a` APK automatically via `.github/workflows/build-apk.yml`.
- **Android UI & Streaming Reader:** Kotlin + Jetpack Compose + Material 3 (`app/src/main/java/dev/shellkit/app/`)
- **Embedded Python Runtime:** Chaquopy Python 3.12 (`app/src/main/python/`)
- **Native Oodle & Yaz0 Decoder:** `libunoodle.so` (`arm64-v8a`)

---

## Credits & Third-Party Licenses
See [NOTICE](NOTICE) for full license attribution.
- **[Peanuts Native](https://github.com/igawa6/peanuts-native)** (`igawa6`, `davdxpx`, and contributors) — GPL-3.0 (original MIT notice preserved): upstream `dm/games/<TID>/` profile format and bundled `peanuts_packer/` Python shader extraction toolchain (`shader_split.py`, `formats/ssr_*.py`, `uepak.py`, `nso_syms.py`, etc.).
- **Banana Native / nx2android** — MIT: foundational Switch native shader tooling acknowledged upstream in Peanuts Native's `NOTICE`.
- **[Chaquopy](https://github.com/chaquo/chaquopy)** — MIT: embedded Python 3.12 runtime for Android.
- **Jetpack Compose & Material 3 (AndroidX)** — Apache-2.0: Android UI framework.
- **[Termux](https://github.com/termux/termux-app)** — GPL-3.0: optional external `com.termux.RUN_COMMAND` intent handoff (not bundled in ShellKit).
