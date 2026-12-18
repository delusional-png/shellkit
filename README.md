# ShellKit

Standalone Android (`arm64-v8a`) `.pnk` v1 build kit creator for Peanuts Native (`0.3.0-core.1.5+`).

## Features
- **Streaming ROM Dump Integrity Verifier:** Checks `.nsp` (PFS0 NCA SHA-256), `.xci` (`HEAD`), and `.nup` archives in place with zero extra temp storage.
- **Low-Storage Pipeline:** Automated 6-step pipeline with depth animations, procedural UI sounds, Foreground Service notifications, and one-tap `.pnk` share/export.
- **Cache & Storage Tracker:** Live byte breakdown per bucket with one-tap clear and optional auto-clean after export (exported `.pnk` kits and custom Tool Packs are never deleted by Clear Cache).
- **Hardened `.pnk` v1 Output:** `kit.toml` uncompressed at ZIP entry 0, LF line endings, SHA-256 `[modules]` digests, and strict zero-game-data verification.
- **Extensible Tool Packs:** Drop in a custom `.py` archive reader or `.sktool.zip` bundle from the **Tools** tab without rebuilding the APK.

## Writing a Custom `.py` Reader Tool Pack
Import any `.py` file exposing `extract_shaders(nup_path: str, engine_family: str) -> dict`:

```python
def extract_shaders(nup_path, engine_family):
    if engine_family != "tiger":
        return {"handled": False}
    return {
        "handled": True,
        "shader_count": 1,
        "index_tsv": "path\tsize\tengine\nPriority0.001.tiger\t0\ttiger\n",
        "notes": "Extracted via custom tiger reader",
    }
```
