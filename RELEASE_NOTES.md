### ShellKit PNK-Only (`v0.1.14-beta-pnk`) — What's New
- **Automatic `mem_used` sizing for large-module games:**
  - Measures the total uncompressed size of all ExeFS code modules (`main`, `subsdk*`, `sdk`, `rtld`) and automatically increases `mem_used` when a game exceeds Horizon's 64 MB default—fixing `SetHeapSize > app_pool` startup crashes on large-module games (such as *A.O.T. 2*) with zero change for standard games.
- **GLSLC runtime shader heads-up notice:**
  - When a game imports `glslcCompile` to compile shaders at runtime, ShellKit now displays a clear amber notice on the completed profile card so testers know only precompiled shaders could be extracted offline.
- **Smoother Step 4 startup progress:**
  - Removed leftover static initial progress values before shader scanning begins so the animated progress bar runs smoothly from the start of Step 4.
