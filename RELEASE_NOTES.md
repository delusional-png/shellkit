### ShellKit PNK-Only (`v0.1.16-beta-pnk`) — What's New
- **Fixed `.nsp` ticket titlekey decryption (`SwitchContainerReader`):**
  - Supports RSA-2048, RSA-4096, and ECDSA ticket headers properly and resolves Program NCA titlekeys by preferring the NCA's own key generation with automatic fallback across ticket/rightsId keygen revisions and loaded `titlekek_XX` keys—verified directly against decrypted `PFS0`/RomFS headers.
  - Fixes games like *Outlast 2* where a mismatched ticket keygen byte caused Program NCA ExeFS/RomFS decryption to silently fail.
- **No false Logo `modules` & clearer decryption diagnostics:**
  - Unencrypted boot Logo partitions (`NintendoLogo.png`, `StartupMovie.gif`) are no longer mistaken for ExeFS code modules.
  - If a Program NCA fails to decrypt, ShellKit now reports a clear `prod.keys` / `titlekek` diagnostic instead of `"No built-in archive reader matched"`.
