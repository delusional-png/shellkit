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
