#!/usr/bin/env python3
"""Contract tests for ShellKit's Python packer bridge and monkey-patch hooks.

Prevents upstream peanuts_packer/ syncs or contributor PRs from silently breaking
ShellKit's zero-copy RomFS or in-process Oodle/Yaz0 hooks.
"""
import os
import pathlib
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parents[3]
PY_ROOT = ROOT / "src" / "main" / "python"
PACKER_ROOT = PY_ROOT / "peanuts_packer"
FORMATS_ROOT = PACKER_ROOT / "formats"

for p in (str(FORMATS_ROOT), str(PACKER_ROOT), str(PY_ROOT)):
    if p not in sys.path:
        sys.path.insert(0, p)


def main() -> None:
    with tempfile.TemporaryDirectory(prefix="shellkit_contract_") as tmp:
        tid = "0100000000000000"
        game_dir = pathlib.Path(tmp) / tid
        game_dir.mkdir(parents=True, exist_ok=True)
        (game_dir / "game.tsv").write_text(
            f"title_id\t{tid}\nname\tContractTest\nromfs_marker\ttest.bin\nshader_note\ttest\n",
            encoding="utf-8",
        )
        os.environ["DM_GAMES_DIR"] = tmp
        os.environ["DM_GAME"] = tid

        import inspect
        import romfs
        import ooz_split
        import uepak
        import ue_ondevice
        import shader_split
        from shellkit_py import direct_romfs, runner

        # 1. Zero-copy RomFS + ShellKit low-RAM mmap patch invariants
        assert hasattr(romfs, "_resolve"), "romfs._resolve missing"
        assert hasattr(romfs, "_Mmap"), "romfs._Mmap missing"
        assert hasattr(romfs._Mmap, "whole"), "romfs._Mmap.whole low-RAM patch missing"
        assert "copies_on_fileno" in inspect.getsource(romfs), "romfs.py copies_on_fileno low-RAM patch missing"
        assert hasattr(direct_romfs, "DirectRomfsImage"), "DirectRomfsImage missing"

        # 2. In-process Oodle / ooz_split hooks used by runner.py
        assert callable(getattr(shader_split, "main", None)), "shader_split.main missing"
        assert hasattr(shader_split, "oodle_ask"), "shader_split.oodle_ask missing"
        assert hasattr(shader_split, "oodle_said"), "shader_split.oodle_said missing"
        assert hasattr(uepak, "OodleHost"), "uepak.OodleHost missing"
        assert hasattr(ue_ondevice, "DeviceOodle"), "ue_ondevice.DeviceOodle missing"
        assert hasattr(ue_ondevice, "OozWorker"), "ue_ondevice.OozWorker missing"
        for attr in ("begin", "argv", "fallback", "name", "mark"):
            assert hasattr(ooz_split, attr), f"ooz_split.{attr} missing"

        # 3. Runner entry points expected by Kotlin PythonBridge
        for fn in ("run_real_shader_split", "unoodle_info", "runtime_info"):
            assert callable(getattr(runner, fn, None)), f"runner.{fn} missing"

        # 4. Yaz0 / Oodle safety guards (short buffers, bad magic, cap limits)
        assert runner._OOZ_LIMIT == (256 << 20), "runner._OOZ_LIMIT must be 256 MiB"
        assert runner._YAZ0_LIMIT == (256 << 20), "runner._YAZ0_LIMIT must be 256 MiB"
        assert runner._inprocess_yaz0_decode(b"short") is None, "short Yaz0 input must return None"
        assert runner._inprocess_yaz0_decode(b"NOPE" + b"\x00" * 20) is None, "bad Yaz0 magic must return None"
        assert runner._inprocess_oodle_decode(b"\x00" * 16, runner._OOZ_LIMIT + 1) is None, "oversized Oodle raw_len must return None"

    print("PYTHON_CONTRACT_OK")


if __name__ == "__main__":
    main()
