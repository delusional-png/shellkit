### ShellKit PNK (`v0.1.39-beta-pnk`) — What's New
- **Added streaming UbiArt `.ipk` archive reader (*Rayman Legends: Definitive Edition* & UbiArt games):**
  - Recognizes Ubisoft UbiArt Framework `.ipk` archives (`0x50EC12BA`, v3/v4/v5/v7/v8) and streams only shader-relevant entries (such as compiled `.fxb` GLSLC effect files) instead of skipping multi-GB `.ipk` bundles like `bundle_nn.ipk` at the 512 MiB raw-file cap.
  - Supports raw, zlib, raw-deflate, and LZMA compressed entries while skipping `enginedata/shaders_dev/` and non-shader media/texture/audio assets for fast, low-memory scanning.

### ShellKit PNK (`v0.1.38-beta-pnk`) — What's New
- **Fixed PNK tab Refresh keeping deleted profiles:**
  - Deleting a game from **History** now removes its private extracted profile folder when no other History entry remains for that Title ID and refreshes the PNK tab immediately.
  - Tapping **Refresh** on the PNK tab now cleans up any previously deleted leftover profile folders automatically (while leaving manually placed folders in `Downloads/ShellKit_Profiles/` and all exported `.pnk` files untouched).
- **Auto-saved Author handle:**
  - Your optional **Author (GitHub handle)** under **Kit Options** is now remembered automatically across restarts so you only have to enter it once.

### ShellKit PNK (`v0.1.37-beta-pnk`) — What's New
- **PR-ready `.pnk` exports (`kitctl` / `pnk-profile` v1.1.0 alignment):**
  - `kit.toml` now uses canonical `peanuts/<title_id>` IDs, defaults `source` to the `peanuts-kits` repo path for that title, and removes placeholder branding strings from `kit.toml` and `profile/game.tsv`.
  - Added an optional **Author (GitHub handle)** field under **Kit Options** (supports single or comma-separated handles; leave blank to omit `authors`).
  - `profile/runtime.toml` now matches `pnk-profile` v1.1.0 defaults: updated engine family/preset names (`ue3_v1`, `ue4_v1`, `ue5_v1`, `unity_modern` / `unity_modern_v1`, `nintendo_sead_v1`, `custom_v1`), `mem_map_limit = true`, `baseline = 0` (keeping `min_app = "0.2.3"` valid), single-escaped `\t` build tokens, `shader_note`, trailing `[metadata]` arrays, and `[legacy_env]`.
  - Multi-version kits with an update build now include both base and update entries in `profile/runtime.toml`.

### ShellKit PNK (`v0.1.35-beta-pnk`) — What's New
- **Fixed *Mortal Kombat 11* final shader-save crash (`the control magic appears in the code area`):**
  - `ue3_shaders()` now checks **control-before-code** (MK11 / NetherRealm UE3) before the loose code-before-control fallback, preventing adjacent shader records from stealing a neighbor's code area or slicing across a neighboring control header.
  - Validates `record_problem(ctl, code) is None` before accepting any UE3 shader record so a bad/overlapping record can never abort saving the rest of the shaders.
- **Note for building *Mortal Kombat 11* `.pnk` profiles:** Pair with **Peanuts PNK Maker v0.1.15+** for the matching fix.

### ShellKit PNK (`v0.1.34-beta-pnk`) — What's New
- **Fixed *Mortal Kombat 11* & NetherRealm UE3 shader extraction (6,200+ shaders verified):**
  - `ue3_body()` now skips small unsupported Oodle `0x02` header/import chunks inside 64-bit UE3 `.xxx` packages instead of aborting before decoding the Oodle Kraken `ShaderCache` chunks.
  - `ue3_shaders()` now supports **control-before-code** NVN shader records alongside the classic code-before-control layout, extracting *Mortal Kombat 11* vertex and pixel shaders cleanly.
- **Note for building *Mortal Kombat 11* `.pnk` profiles:** Pair with **Peanuts PNK Maker v0.1.14+** so the on-device shader split uses the matching MK11 UE3 layout.

### ShellKit PNK (`v0.1.33-beta-pnk`) — What's New
- **Fixed stale update NSP carrying over when switching games:**
  - Picking a new Base NSP (or tapping **Next Game**) now automatically clears any previously selected Update NSP so an update from an earlier game can never stay attached by mistake.
- **Show game title on the Ready card:**
  - The **Verified Game Profile Ready** card now displays the game's actual title next to its Title ID (for example, `Game Name (0100...)`) so you can verify the exact game before exporting.
- **Includes the `v0.1.32-beta-pnk` native ARM64 Oodle LZNA & BitKnit fix (*Mortal Kombat 11*).**
- **What to watch out for:**
  - **Double-check the game title** on the green Ready card before saving/importing a `.pnk` if you have multiple games or seasons in the same folder.
  - ***Mortal Kombat 11* / UE3 `.xxx`:** Native LZNA & BitKnit decompression is now active; if a UE3 `.xxx` title still reports 0 shaders after decompression, tap **Save Log (`.txt`)** and share it so we can check its decoded shader wrapper.

### ShellKit PNK (`v0.1.32-beta-pnk`) — What's New
- **Added native ARM64 Oodle LZNA & BitKnit decompression (*Mortal Kombat 11*):**
  - Compiled `ooz`'s `lzna.cpp` and `bitknit.cpp` directly into `libunoodle.so` (`ooz-arm64-neon-shellkit-1.2+lzna+bitknit+yaz0`) with full ARM64 NEON intrinsics, replacing the previous stubbed-out LZNA/BitKnit hooks that caused *Mortal Kombat 11* `.xxx` chunks (`27 → 272`, `740 → 1783`) to fail decompression.
  - Verified bit-exact decompression across Kraken, LZNA, and BitKnit on ARM64.

### ShellKit PNK (`v0.1.31-beta-pnk`) — What's New
- **Fixed 64-bit UE3 `.xxx` chunk decoding (*Mortal Kombat 11* / NetherRealm UE3):**
  - `ue3_body()` now handles non-zero trailing footers (e.g. `mko\0...`) and inter-chunk gaps cleanly instead of aborting and discarding decompressed chunks, and tightens chunk bounds checks.
  - Fast-pathed Oodle-compressed UE3 blocks (`0x8C` / `0xCC`) directly to `unoodle` before probing LZ4 for faster, cleaner decompression across large `.xxx` sets.
  - Added compact `[diag] ue3` diagnostics (capped to 3 zero-shader `*_shaders.xxx` files) to surface decoded sizes and shader magic hits in saved `.txt` logs.

### ShellKit PNK (`v0.1.30-beta-pnk`) — What's New
- **Fixed Log Sharing & One-Tap Save Log (`.txt`):**
  - **Share Logs** (and sharing saved logs in History) now exports and shares a real `.txt` file attachment instead of raw text, so Discord and other apps accept full build logs without hitting message length limits.
  - Added a one-tap **Save Log (`.txt`)** download button next to Share in the top bar that saves directly to **`Downloads/ShellKit_Logs/`** on Android 9–17 (works even on stock Android / Pixel phones without a third-party file manager).
- **Added 64-bit UE3 `.xxx` chunk decompression (*Mortal Kombat 11* / NetherRealm UE3):**
  - `ue3_body()` now decodes 64-bit UE3 compressed chunk headers (`u64` tag + `u64` block/compressed/uncompressed sizes) used by *Mortal Kombat 11* (`*_shaders.xxx`) and similar UE3 titles, with expanded NVN control-length and `GLSLC`/`BNSH` fallbacks on decompressed `.xxx` packages.
- **Improved `mem_used` headroom for large multi-module games:**
  - Auto-sized `mem_used` in generated `.pnk` kits now adds an 8 MiB cushion over ExeFS mapped module sizes to prevent `SetHeapSize > app pool` boot crashes on large 3-module games.

### ShellKit PNK (`v0.1.29-beta-pnk`) — What's New
- **Moved Legacy Build Kits (Peanuts Native 0.2.2) to the bottom of the PNK tab:**
  - The collapsed **Legacy Build Kits (0.2.2)** card is now at the very bottom of the **PNK** tab (tap **Show** to expand) so it's reachable in ShellKit PNK while staying completely out of the way on the main Extract screen.
  - Supports target index width (`54 cols (0.2.x)` / `57 cols (dev)`), `profile.bin` schema (`0.2.2.1 (stable)` / `0.2.3 / dev`), **Frame Rate Options** (`Game owned` / `Up to 60 / 90 / 120 fps`), creating unsigned Build Kits (`.zip`) from extracted profiles, and converting any `.pnk` / completed `.pnk` kit.

### ShellKit PNK (`v0.1.28-beta-pnk`) — What's New
- **Legacy Build Kits (Peanuts Native 0.2.2) in Tools:**
  - Added a collapsed-by-default **Legacy Build Kits (0.2.2)** card at the bottom of the **Tools** tab so it stays out of the way of normal users on the main screen and PNK tab.
  - Users still on Peanuts Native 0.2.2 can choose target index width (`54 cols (0.2.x)` / `57 cols (dev)`), `profile.bin` schema (`0.2.2.1 (stable)` / `0.2.3 / dev`), and **Frame Rate Options** (`Game owned` / `Up to 60 / 90 / 120 fps`), then create unsigned Build Kits (`.zip`) from extracted profiles or convert any `.pnk` / completed `.pnk` kit into a Build Kit.
- **Frozenbyte `.fbq` v2/v3 shader extraction:**
  - Added native Frozenbyte `.fbq` shader archive support (e.g. *Trine 3*) to the shader extraction pipeline.

### ShellKit PNK (`v0.1.26-beta-pnk`) — What's New
- **Opt-in Frame Rate Options (`Game owned` / `Up to 60 fps` / `Up to 90 fps` / `Up to 120 fps`):**
  - Added a **Frame Rate Options** selector in the **PNK** tab before exporting a `.pnk` kit.
  - **`Game owned`** stays the safe default (leaving `game.tsv` untouched so games whose logic is tied to frame count never speed up or slow down).
  - Choosing **Up to 60 / 90 / 120 fps** writes the safe present-paced keys (`fps_limit_present 1`, `fps_limit_max`, `fps_owned_default 1`) so both main Peanuts Native and Peanuts Native Stray unlock `Game owned` + `60 / 45 / 40 / 30 / 20` (and `90 / 120` on high-Hz displays) for delta-time games like *Little Kitty, Big City*.
- **Peanuts Native `core-0.1.7` `.pnk` compatibility:**
  - Automatically preserves optional per-build `tune.tsv` / `pnk_tune.tsv` tables as `profile/tune.tsv` inside exported `.pnk` v1 kits while remaining fully compatible with older Peanuts Native builds.
- **Clearer PNK UI labels:**
  - Updated the main action button and pipeline headings in ShellKit PNK to **`Build PNK Kit`**, **`PNK Kit Pipeline`**, **`Validate PNK Kit`**, and **`Build & Save PNK Kit`**.

### ShellKit PNK (`v0.1.25-beta-pnk`) — What's New
- **Added GameMaker Studio 2 / OpenGL ES & Vulkan (`no NVN shaders`) profile support:**
  - Switch GameMaker Studio 2 games (such as *Star of Providence* `010077001CCE8000` and *Well Dweller*) render through OpenGL ES (EGL) and compile GLSL shaders at runtime instead of shipping precompiled NVN shader binaries.
  - When `shader_split` finds 0 NVN shaders, ShellKit now inspects `main`'s NSO imports to verify whether the game renders purely via OpenGL ES (EGL) or Vulkan (without `nvnBootstrapLoader`) and exports a valid Peanuts Native profile with `"no NVN shaders"` in `game.tsv` (`shader_note`) and `/=romfs` in `shader_groups`. Broken NVN extractions still refuse as before.
  - Automatically scans sibling `subsdk*` modules and strips NVIDIA's Switch GPU drivers (`NintendoSDK_OpenGL` / `NintendoSDK_Vulkan`, typically `subsdk0`) from `game.tsv` `modules` while keeping helper modules like `subsdk1` intact.
  - Added exact basename recognition for Switch's `game.win` container alongside `data.win` / `game.unx`, clearing the false *"Unrecognized container (.ogg)"* pre-check warning.
- **What to Watch:**
  - **In ShellKit logs:** Look for `[diag] graphics=gl no_nvn_shaders=True exclude_modules=['subsdk0']` and `Excluded Switch GPU driver module(s) from game.tsv: subsdk0` to confirm NVIDIA's Switch GL driver was stripped cleanly.
  - **In Peanuts Native Android:** Prepare should pass the 0-shader split check automatically thanks to `"no NVN shaders"` in `game.tsv`. If a GameMaker title shows a black screen or crashes at launch, share the boot log so any runtime NRO (such as `.nrr/YYSwitchOutputLib.nrs`) or GLES extension mismatch can be checked.
  - **Testing unsupported games on-device:** You can also check out [Peanuts Native Stray](https://github.com/delusional-png/peanuts-native-stray/releases) (experimental fork with an in-app `.pnk` maker and extra runtime fixes for unsupported games).

### ShellKit PNK (`v0.1.24-beta-pnk`) — What's New
- **Fixed merged SuperXCI (`Base + Update + DLC`) & sparse-base BKTR RomFS survey:**
  - `SwitchContainerReader.inspectContainer()` now automatically runs the BKTR (`cryptoType == 4`) RomFS fallback whenever a single merged `.xci`/`.nsp` has a sparse base and its RomFS lives inside an embedded update NCA (fixing false *"Unsupported title (custom)"* rejections on 96-NCA merged SuperXCIs such as *BlazBlue Entropy Effect X* `01003DA0254A4000`).
  - Paired each BKTR update NCA with its exact matching base Title ID (`expectedBaseTid`) during survey so multi-program SuperXCIs don't mismatch bases, and guarded separate Base + Update inspection so it never runs duplicate BKTR passes or logs stale diagnostics.
- **What to Watch:**
  - **Newer Switch firmware keys (`prod.keys`):** For late-2025/2026 titles (such as *BlazBlue Entropy Effect X* `~ion20250925.31`), make sure your `prod.keys` includes the latest `master_key` / `titlekek` entries. If an embedded BKTR update NCA can't be decrypted, ShellKit will now log the exact `updKey=missing(rights=...,gen=...)` or `sec(...)` diagnostic in the run log instead of failing silently as `custom`.
  - **Unity shader extraction:** Once the merged SuperXCI RomFS decrypts, Unity games like *BlazBlue Entropy Effect X* will proceed straight into standard Unity shader extraction automatically.
  - **Testing unsupported games on-device:** You can also check out [Peanuts Native Stray](https://github.com/delusional-png/peanuts-native-stray/releases) (experimental fork with a built-in in-app `.pnk` maker and extra runtime fixes for unsupported games).

### ShellKit PNK (`v0.1.23-beta-pnk`) — What's New
- **Fixed compressed & decompressed files not showing up in Downloads (Android 10–16 Scoped Storage):**
  - On Android 10+ devices, the **Compress** tab now publishes finished `.nsp`, `.xci`, `.nsz`, and `.xcz` outputs directly to public `Downloads/ShellKit_Compressed/` via Android `MediaStore.Downloads` (with live saving progress and automatic cleanup of the internal staging file) so files appear immediately in file managers, Peanuts Native, and other apps without needing extra storage permissions.
  - On older devices with direct Downloads write access, ShellKit now triggers `MediaScannerConnection` right after completion so newly written files are indexed immediately.
  - Fixed **Share Output** on the Compress result card to share the published `MediaStore` URI directly and added `compressed/` to `FileProvider` paths so fallback sharing never fails.

### ShellKit PNK (`v0.1.22-beta-pnk`) — What's New
- **Built-in CryEngine shader extraction (`CPCK` v10 `.fxcb` caches):**
  - Added a built-in CryEngine `CPCK` v10 LZSS `.fxcb` shader cache reader to `shader_split.py` (fixing 0 RomFS shader extraction on *Crysis Remastered* and other CryEngine Switch titles) and wired `#CPCK@` single-stage pairing into `SINGLE_STAGE`.
  - Listed CryEngine (`.pak` / `CPCK` v10 `.fxcb`) in the **Shaders** tab's built-in formats.
- **Resilient & faster ZIP `.pak` scanning:**
  - `zip_shaders()` now skips non-shader media files and CryEngine `terraintexture.pak` `.raw` tiles, and isolates per-member ZIP/CRC errors so a single damaged entry never discards neighbouring shaders in the same `.pak`.
- **Multi-program SuperXCI (`1G+1U`) & `.ncso` shader support:**
  - Fixed `SwitchContainerReader` on multi-title collections and merged `(1G+1U)` SuperXCIs (such as *GRANDIA HD Collection*) so BKTR update NCAs pair with their exact matching base Title ID and `openProgramRomfsSession()` / `surveyContainer()` select the primary game Program NCA instead of locking onto a tiny menu launcher stub.
  - Added a built-in control-first NVN `.ncso` shader object reader (`[u32 ctl_len][NVN control][code]`, `#NCSO`) to `shader_split.py` and listed it in the **Shaders** tab.
- **Clearer runtime-GLSLC (`glslcCompile`) guidance:**
  - When a game has 0 precompiled shaders because it compiles GLSL at runtime via `glslcCompile` (such as *Shovel Knight: Treasure Trove*), ShellKit now explains this directly instead of showing a generic 0-shader error, and points to [Peanuts Native Stray](https://github.com/delusional-png/peanuts-native-stray) for testing unsupported games.
- **Built-in Switch Game Compressor & Decompressor (`.nsp` ↔ `.nsz`, `.xci` ↔ `.xcz`) kept:**
  - Restored and kept the isolated **Compress** tab and NSZ/XCZ compression & decompression engine in `v0.1.22-beta-pnk`.

### ShellKit PNK (`v0.1.21-beta-pnk`) — What's New
- **Built-in Switch Game Compressor & Decompressor (`.nsp` ↔ `.nsz`, `.xci` ↔ `.xcz`) — Beta / Experimental:**
  - ⚠️ **Experimental feature:** This first release of the compressor/decompressor may still have bugs or edge cases on certain games. Original game files are never modified, and bug reports (especially with the saved run log attached) are always welcome on the [ShellKit GitHub repo](https://github.com/delusional-png/shellkit/issues)!
  - Added a dedicated, isolated **Compress** tab so existing `.pnk` and shader extraction paths remain completely untouched.
  - Auto-detects whether a picked file needs compressing or decompressing; decompressing `.nsz`/`.xcz` works even without `prod.keys`.
  - Supports both **Solid** (smallest files, works with all installers) and **Block** (`NCZBLOCK` 1 MiB random-access blocks for emulators), with a zstd level slider (`1–18`, default `3`), native `zstd-jni` (16 KB page-size aligned for Android 15/16), and hardware AES-CTR.
  - Writes safely to a `.tmp` file before finalizing so original game files are never modified, with optional **SHA-256 verification** on every NCA and foreground-service progress notifications for large games.
- **Full Compression & Decompression Run Logging:**
  - Automatically records detailed per-NCA compression ratios, throughput (MB/s), section counts, verification timings, and passthrough reasons into **History → Saved Logs**, with a one-tap **Share Log** button right on the result card.
- **Updated First-Run Quick Tour:**
  - Added a **Compress & Decompress Games** walkthrough slide to the first-run Quick Tour.

### ShellKit PNK-Only (`v0.1.20-beta-pnk`) — What's New
- **3.2×–7.3× faster Unreal Engine 3 LZ4 shader extraction (cooler & true multi-core scaling):**
  - Added a native C `lz4.block.decompress` fast path (`_try_lz4_nvn_fast`) and C regex `0x0c 0x05` compute-shader scan in `ssr_ue3.py` (with automatic fallback to the pure-Python decompressor when needed).
  - Releases the Python GIL during decompression so parallel `J=4` builds actually scale across CPU cores instead of pegging a single core and heating up the device, while producing 100% bit-for-bit identical shaders.
- **Streamlined CI builds:**
  - Paused Full-edition APK compilation on default pushes/PRs and `-pnk` tags so releases build only the PNK-only APK by default, while keeping Full unit tests running on every commit and Full builds available on demand.

### ShellKit PNK-Only (`v0.1.19-beta-pnk`) — What's New
- **Complete Unreal Engine 3 shader extraction (512 KB chunks + headerless compute shaders):**
  - Added `0x80000` (512 KB) and `0x100000` (1 MB) whole-file compressed UE3 package support in `shader_split.py`, unlocking thousands of previously skipped core/character shaders (e.g. `OLGame.xxx`, `Startup.xxx`, `Engine.xxx` in Outlast 2).
  - Added headerless LZ4 compute shader extraction (`0x0c 0x05` records) in `ssr_ue3.py` for both full scans and direct-offset `#UE3LZ4@` scans (e.g. `GlobalShaderCache-Switch.bin` compute shaders).
- **Updated `.pnk` runtime baseline & GPU policy defaults:**
  - Aligned `KitExporter` and `PnkPacker` `profile/runtime.toml` output to `baseline = 4` (matching `engine_baseline = 4`), lean engine presets (`ue4_lean_v1`, `ue5_lean_v1`, `unity_default_v1`, `nintendo_sead_v1`), and full `[policies.gpu]` / `[policies.nvn]` / `[policies.host]` / `[policies.power]` defaults so Peanuts Native 0.2.3+ epoch-2–4 Vulkan fixes stay active.
- **Visible runtime `glslcCompile` warning:**
  - Fixed single-NSO (`main`-only) `glslcCompile` detection in `shader_split.py` and surfaced the runtime-shader warning directly in the status banner as well as the completion card so games with runtime-compiled GLSL shaders no longer appear as silent green builds.

### ShellKit PNK-Only (`v0.1.18-beta-pnk`) — What's New
- **Built-in Unreal Engine 3 LZ4 shader support (no extra pack needed):**
  - Added native fast O(N) early-exit LZ4 NVN shader extraction (`#UE3LZ4@`) and safe fallback handling for non-chunked `.xxx` packages right into `ssr_ue3.py`, plus direct-offset support in `shader_split.py`.
  - Listed Unreal Engine 3 (`.xxx` / `BMSG` / LZ4) in the **Shaders** tab's built-in formats.
- **Much faster RomFS shader scanning & smoother progress:**
  - Upgraded RomFS file reads to 4 MiB chunks in `direct_romfs.py` (dramatically reducing JNI and AES-CTR overhead on large game files).
  - Pre-filtered obvious non-shader media/audio/video assets before scanning so large RomFS dumps skip thousands of irrelevant files automatically.
  - Reduced worker progress batch size on smaller file lists (`<2,000` files) so the progress bar updates smoothly instead of appearing stalled.
- **Instant Pause / Discard reset & unified dark OLED theme:**
  - Pausing a build or discarding a saved checkpoint now immediately stops the running step spinner/timer and resets the pipeline state cleanly.
  - Unified status banner, active step, History, and PNK card surfaces with the dark OLED theme.

### ShellKit PNK-Only (`v0.1.17-beta-pnk`) — What's New
- **Fixed UI theme & surface color mismatch (phone & tablet):**
  - Restored seamless `background` / `surface` / `outline` colors across the scrolled top bar, tablet navigation rail, phone bottom bar, and cards so all surfaces match cleanly while keeping every Phase 2–4 layout upgrade intact.
  - Added a subtle ring track to the top-bar update spinner so it reads clearly while checking for updates.
- **Faster parallel `J=2` / `J=4` RomFS reads:**
  - Removed 4 redundant `synchronized` locks around positional `FileChannel.read(buf, pos)` in `SwitchContainerReader`, allowing multi-worker shader extraction to read in parallel without lock contention.
- **Fixed Pause / Resume zombie worker & bouncing progress bar:**
  - Tapping **Pause / Stop Build** now signals cooperative cancellation (`KeyboardInterrupt`) to the active Python `shader_split` workers and guards progress updates by run ID so a stopped build can never keep running in the background or overwrite a resumed build's progress.
- **Cleaner crash log filtering:**
  - Routine Android background RAM cleanup (`REASON_LOW_MEMORY` while idle/cached) is no longer reported as an active build crash; real foreground or active-build OOM exits are still captured with process importance metadata.
