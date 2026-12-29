# ShellKit

[![Discord](https://img.shields.io/badge/Discord-Join%20Community-5865F2?logo=discord&logoColor=white)](https://discord.gg/pd3ETevFWq)

**Experimental, unofficial** standalone Android (`arm64-v8a`) Switch `.pnk` kit & shader extractor for [Peanuts Native](https://github.com/igawa6/peanuts-native).

ShellKit lets you extract shaders and build `.pnk` kits directly on Android from your own `.nsp` or `.xci` dumps + `prod.keys` — no PC required.

> [!WARNING]
> **Experimental & Unofficial Notice:**
> ShellKit is an **unofficial community project** and is **not affiliated with the official Peanuts Native team or Nintendo**.
> - It can build `.pnk` kits so you can **try games earlier on your own** before official Peanuts Native support arrives, **but it does not guarantee that any game will boot, run smoothly, or be playable**.
> - **Expect bugs:** you may hit errors while building a `.pnk`, while building/preparing the game, or in-game crashes and visual glitches.
> - **What to report where:**
>   - **Report here (`delusional-png/shellkit`):** shader format support, extraction errors, or `.pnk` building bugs (use **Report Issue on GitHub** / **Request Support** in the app).
>   - **Need engine or shader-tool fixes?** If a game crashes or glitches because it needs an engine, graphics, audio, or shader-tool change inside Peanuts Native itself, ShellKit cannot fix that — you can wait for an official Peanuts Native update, or try **[Peanuts Native — PNK Maker (`peanuts-native-stray`)](https://github.com/delusional-png/peanuts-native-stray)** where those runtime and shader-tool fixes can be added and tested directly.
> - **No copyrighted files:** ShellKit contains no encryption keys, firmware, or game files and never downloads any. Bring your own `prod.keys` and legally dumped Switch 1 games.

---

## ShellKit vs. Peanuts Native (PNK Maker)
- **Use ShellKit** if you want to stay on the **official Peanuts Native** release with your existing APK and game library, and generate `.pnk` kits/shaders for unsupported titles without switching apps. Keep in mind that ShellKit alone cannot guarantee playability when a game needs upstream engine or shader-tool changes.
- **Use [Peanuts Native — PNK Maker (`peanuts-native-stray`)](https://github.com/delusional-png/peanuts-native-stray)** if a game needs runtime, graphics, or shader-tool fixes to actually become playable. That fork is built for faster bug diagnosis, isolated per-game tool overlays, and quick engine-side fixes so new game support can be added directly.

---

## Community & Reports
Join the **[ShellKits Discord Server](https://discord.gg/pd3ETevFWq)** for game compatibility reports, bug reports, clean `.pnk` profiles, and format requests *(strictly no ROMs, game dumps, or keys)*.

---

## Editions
- **ShellKit PNK (`dev.shellkit.app.pnk`):** Streamlined edition focused on extracting games and building/exporting `.pnk` kits directly on your device.
- **ShellKit Full (`dev.shellkit.app`):** Includes full `dm/games/<TID>/` profile export and extra profile/log inspection tools.

---

## Features

### 1. Direct `.pnk` v1 Kit Building & Export
- Extracts shaders and packs verified `<TID>-<ver>.pnk` kits (canonical ZIP layout, `min_app = 0.2.3`) with automatic Unreal/Unity/Switch memory layout detection, ready to import into Peanuts Native.
- Save or export `.pnk` files directly from the main screen or Build History.

### 2. Zero-Copy Streaming NSP / XCI & Update Extraction
- **Streaming RomFS & ExeFS:** Reads encrypted Program NCAs directly in place from `.nsp` and `.xci` dumps — including **BKTR updates**, **sparse base NCAs**, and **LZ4-compressed RomFS** — without unpacking the full ROM to storage.
- **Low-RAM Optimizations & Fast-Paths:** Bounded 16 MiB LZ4 RomFS block cache, 16 MiB worker split chunks, selectable worker count (**Safe `J=1`**, **Balanced `J=2`**, **Fast `J=4`**), native `arm64-v8a` Oodle & Yaz0 decompression (`libunoodle.so`), parallel `ThreadLocal` AES-CTR decryption, loose `.FXBNVN` / GLSLC RomFS fast-path for huge games, and instant header skips for non-shader media (`Bink 1/2`, `PNG`, `DDS`, `WAV`, `IFF0`).
- **Optional Dump Integrity Verification:** Optional pre-extract `.nsp` (PFS0 NCA SHA-256) and `.xci` (`HEAD`) check in Settings (can be toggled off for repacked/modified-header dumps or faster runs on trusted dumps).
- **Low-Storage Cache Tracker:** Tracks temporary scratch space in real time and auto-cleans after export (exported kits/profiles, `prod.keys`, and custom shader fixes are never deleted by Clear Cache).

### 3. In-App Updater (No Manual GitHub Downloads)
- Checks GitHub Releases directly inside ShellKit so you can download and install updates in-app without manually visiting GitHub every time.
- **Active-Build Guard:** Automatically prevents updates from running while an extraction or `.pnk` build is active so your progress is never interrupted.

### 4. Built-In Crash, Native Fault & OOM Diagnostics
- Automatically records unexpected app crashes, Python/native faults, and Android OS low-memory / kill exit reasons (`ApplicationExitInfo`) directly into Build Logs so failures are easy to share and diagnose.
- One-tap **Report Issue on GitHub** and **Request Support** buttons package sanitized logs (never including keys or personal file paths).

### 5. Extensible Shader Container Readers (Shaders Tab)
- Bundles **49** container readers (`peanuts_packer/formats/ssr_*.py`) and **44** core packer modules (`uepak.py` with Pak v5/v12 & UE5 IoStore support, `nso_syms.py`, `shader_split.py`, etc.), including **Nintendo NVN / SARC / Yaz0 (`.szs`, `.sarc`, `.bfres`, `.bfsha`, `.zs`)** accelerated by native C Yaz0 decompression in `libunoodle.so`.
- Drop in a custom `.py` file or `.zip` fix via **Shaders → Add Shader Fix** to add or patch shader container readers immediately without rebuilding the APK.

### 6. Full Profile & Inspector Tools (Full Edition)
- Generates complete `dm/games/<TID>/` profile tables (`game.tsv`, `shader_map.tsv`, `shader_facts.tsv`, `shader_pairs.tsv`, `pso_pairs.tsv`, `shader_files.tsv`) and exports `<TID>-<ver>-profile.zip` or unsigned build kits (`kit-<TID>-unsigned.zip`).
- Includes upstream profile/PR search, Peanuts Native playtest log analyzer, prewarm `vk_pipelines.keys` inspector/zipper, and profile `.zip` inspector.

---

## Quick Workflow
1. Load your `prod.keys` once in ShellKit.
2. Select your base `.nsp` / `.xci` dump (and optional update dump).
3. Build and export your `<TID>-<ver>.pnk` kit.
4. Import the `.pnk` into Peanuts Native and test the game.
5. When a new ShellKit version comes out, update directly inside the app — no need to re-download manually from GitHub.

---

## Building from Source
GitHub Actions builds signed `arm64-v8a` APKs automatically via `.github/workflows/build-apk.yml`.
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
