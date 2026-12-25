### ShellKit Full — What's New
- **Convert `.pnk` to Build Kit (`.zip`):** Added an option in the Kits tab to convert any `.pnk` kit (exported or picked from storage) into an unsigned Build Kit (`.zip`) for Peanuts Native `0.2.2` without modifying the original `.pnk`. Includes an upfront heads-up and automatic `kit.toml` warnings for third-party `.pnk` kits or kits built for higher versions (`pnk/2+` or Peanuts Native `> 0.2.3`).
- **Improved diagnostics in logs:** Run logs and crash logs now automatically record the ShellKit app version, edition, and device details.
- **Fixed native crash (`SIGABRT`) on multi-GB raw game files:** Added a 512 MiB whole-file read cap and out-of-memory guard for unregistered raw archives (such as *Tales of Berseria Remastered*'s 4.1 GB `TLFILE.TLDAT`) while keeping streaming `UnityFS` extraction untouched.

### ShellKit PNK-Only — What's New
- **Improved diagnostics in logs:** Run logs and crash logs now automatically record the ShellKit app version, edition, and device details.
- **Fixed native crash (`SIGABRT`) on multi-GB raw game files:** Added a 512 MiB whole-file read cap and out-of-memory guard for unregistered raw archives (such as *Tales of Berseria Remastered*'s 4.1 GB `TLFILE.TLDAT`) while keeping streaming `UnityFS` extraction untouched.
