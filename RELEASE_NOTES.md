### ShellKit PNK-Only (`v0.1.12-beta-pnk`) — What's New
- **Improved Unity game detection & profile generation (#2):**
  - Detects Unity games packaged with `data.unity3d`, `RuntimeInitializeOnLoads.json`, `unity default resources`, or `Data/boot.config` instead of falling back to `custom`.
  - Reads the declared `address_space` (`36`/`39`-bit) directly from `main.npdm` and enables `mem_map_limit` for Unity titles (defaulting Unity to `39`-bit when undeclared).
  - Prioritizes patch/update Program NCAs for the `main` build ID and `main.npdm` metadata in merged containers.
- **Fault-tolerant Unreal v1 shader archive decoding (#3):**
  - When a single shader in a version 1 `.ushaderbytecode` archive fails zlib decompression, ShellKit now logs its offset, sizes, and header bytes and skips only that shader instead of discarding the entire archive.
- **Better built-in bug reports:**
  - The in-app **Report Game Issue** button and copied template now automatically include the exact **ShellKit Version & Edition** and apply the `bug` / `logs-provided` labels.
