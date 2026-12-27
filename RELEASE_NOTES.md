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
