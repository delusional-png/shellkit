## Summary
<!-- Briefly describe what this PR fixes or adds and why. -->

## Flavors Affected
- [ ] `full` (`dev.shellkit.app`)
- [ ] `pnk` (`dev.shellkit.app.pnk`)
- [ ] Both (shared `main` code — verified no features were accidentally removed from either flavor)

## Verification
- [ ] `python3 -m py_compile` passes for all Python modules
- [ ] `gradle testFullDebugUnitTest testPnkDebugUnitTest --no-daemon` passes
- [ ] `gradle assembleFullDebug assemblePnkDebug --no-daemon` succeeds
- [ ] Tested on-device (if UI, extraction, or `.pnk` behavior changed)

## Safety & Privacy Checklist
- [ ] No `prod.keys`, `title.keys`, keystores, tokens, or copyrighted game dumps included
- [ ] No unredacted personal paths or logs included
- [ ] Existing `.pnk` v1 / TSV compatibility preserved
