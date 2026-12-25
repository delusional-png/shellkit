### What's New
- **Fixed native crash (`SIGABRT`) on multi-GB raw game data files:** Games that ship multi-gigabyte raw asset archives (such as *Tales of Berseria Remastered*'s 4.1 GB `TLFILE.TLDAT`) no longer crash the app when scanning for shaders.
- **Safer Android memory handling:** Added a 512 MiB whole-file read cap and out-of-memory guard for unregistered raw blobs while keeping streaming `UnityFS` bundle extraction untouched.
