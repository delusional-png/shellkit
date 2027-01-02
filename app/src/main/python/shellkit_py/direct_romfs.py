"""Zero-copy virtual RomFS image backed by ShellKit's Kotlin SwitchContainerReader.RomfsSession."""

import errno
import io
from types import SimpleNamespace


class _SessionRawFile(io.RawIOBase):
    copies_on_fileno = True
    def __init__(self, session, rel_path: str, size: int):
        self._session = session
        self._rel_path = rel_path
        self._size = int(size)
        self._pos = 0

    def readable(self) -> bool:
        return True

    def seekable(self) -> bool:
        return True

    def tell(self) -> int:
        return self._pos

    def seek(self, offset: int, whence: int = 0) -> int:
        if whence == 0:
            pos = offset
        elif whence == 1:
            pos = self._pos + offset
        elif whence == 2:
            pos = self._size + offset
        else:
            raise ValueError(f"invalid whence: {whence}")
        if pos < 0:
            raise ValueError("negative seek position")
        self._pos = pos
        return self._pos

    MAX_JVM_CHUNK = 4 * 1024 * 1024  # 4 MiB cap per JNI readRange to prevent Android JVM OOM on large .uexp files

    def readall(self) -> bytes:
        rem = self._size - self._pos
        if rem <= 0:
            return b""
        if rem <= self.MAX_JVM_CHUNK:
            chunk = self._session.readRange(self._rel_path, self._pos, rem)
            if not chunk:
                return b""
            data = bytes(chunk)
            self._pos += len(data)
            return data
        out = bytearray()
        while self._pos < self._size:
            want = min(self._size - self._pos, self.MAX_JVM_CHUNK)
            chunk = self._session.readRange(self._rel_path, self._pos, want)
            if not chunk:
                break
            data = bytes(chunk)
            out.extend(data)
            self._pos += len(data)
        return bytes(out)

    def read(self, size: int = -1) -> bytes:
        if size is None or size < 0:
            return self.readall()
        rem = self._size - self._pos
        if rem <= 0 or size == 0:
            return b""
        want = min(size, rem)
        if want <= self.MAX_JVM_CHUNK:
            chunk = self._session.readRange(self._rel_path, self._pos, want)
            if not chunk:
                return b""
            data = bytes(chunk)
            self._pos += len(data)
            return data
        out = bytearray()
        left = want
        while left > 0 and self._pos < self._size:
            step = min(left, self._size - self._pos, self.MAX_JVM_CHUNK)
            chunk = self._session.readRange(self._rel_path, self._pos, step)
            if not chunk:
                break
            data = bytes(chunk)
            out.extend(data)
            self._pos += len(data)
            left -= len(data)
        return bytes(out)

    def readinto(self, buffer) -> int:
        rem = self._size - self._pos
        if rem <= 0:
            return 0
        want = min(len(buffer), rem, self.MAX_JVM_CHUNK)
        chunk = self._session.readRange(self._rel_path, self._pos, want)
        if chunk is None:
            return 0
        data = bytes(chunk)
        n = len(data)
        buffer[:n] = data
        self._pos += n
        return n


class DirectRomfsImage:
    """Implements the exact image interface expected by peanuts_packer/romfs.py."""

    _ARCHIVE_EXTS = (
        ".pak", ".utoc", ".ucas", ".arc", ".cpk", ".zip", ".bdt", ".pkz",
        ".trpfs", ".pdat", ".mvgl", ".tiger", ".resources", ".vfs", ".sarc", ".szs", ".drp", ".ipk", ".fbq",
    )
    _LOOSE_SHADER_EXTS = (
        ".fxbnvn", ".nvn", ".glsl", ".shbin", ".bnsh", ".bahs", ".sharc",
        ".sharcb", ".bfsha", ".tec", ".fpo", ".vpo", ".shader", ".cache",
    )

    def __init__(self, session, root_token: str = "shellkit-romfs:root"):
        self._session = session
        self.path = root_token
        self.fast_path_note = ""
        self.stat = SimpleNamespace(
            st_dev=1,
            st_mtime=0.0,
            st_mtime_ns=0,
            st_ctime=0.0,
            st_ctime_ns=0,
            st_atime=0.0,
            st_atime_ns=0,
        )
        # Build a fast in-memory tree of nodes: node_id -> (is_file, size, rel_path)
        self._nodes = [(False, 0, "")]  # 0 = root dir
        self._children = {0: {}}  # node_id -> {child_name: child_node_id}
        self._path_to_node = {"": 0}

        file_paths = list(session.listFiles())
        total_raw = len(file_paths)
        # Fast-path huge loose-file RomFS dumps (e.g. MLB The Show 26: 86k+ files, 456 .FXBNVN shaders)
        # so Android doesn't burn minutes and RAM brute-force reading tens of thousands of 3D models/audio.
        if total_raw > 5000:
            lower_paths = [(p, str(p).replace("\\", "/").strip("/").lower()) for p in file_paths]
            has_fxbnvn = any(lp.endswith(".fxbnvn") for _, lp in lower_paths)
            has_archives = any(lp.endswith(self._ARCHIVE_EXTS) for _, lp in lower_paths)
            if has_fxbnvn and not has_archives:
                filtered = [
                    orig for orig, lp in lower_paths
                    if lp.endswith(self._LOOSE_SHADER_EXTS) or "shader" in lp
                ]
                if filtered:
                    file_paths = filtered
                    self.fast_path_note = (
                        f"fast-path: loose .FXBNVN shader RomFS ({len(filtered):,} shader files "
                        f"selected out of {total_raw:,} total; skipping non-shader assets)"
                    )

        for raw_path in file_paths:
            rel = str(raw_path).replace("\\", "/").strip("/")
            if not rel:
                continue
            size = int(session.fileSize(rel))
            parts = rel.split("/")
            cur = 0
            acc = []
            for idx, part in enumerate(parts):
                acc.append(part)
                cur_rel = "/".join(acc)
                is_last = idx == len(parts) - 1
                existing = self._children[cur].get(part)
                if existing is None:
                    nid = len(self._nodes)
                    self._nodes.append((is_last, size if is_last else 0, cur_rel))
                    self._children[cur][part] = nid
                    self._path_to_node[cur_rel] = nid
                    if not is_last:
                        self._children[nid] = {}
                    cur = nid
                else:
                    cur = existing

    def find(self, relative: str) -> int:
        rel = (relative or "").replace("\\", "/").strip("/")
        nid = self._path_to_node.get(rel)
        if nid is None:
            raise FileNotFoundError(errno.ENOENT, "No such file in RomFS", rel)
        return nid

    def entry(self, k: int):
        is_file, size, _ = self._nodes[k]
        # (offset, size, _, _, is_file, _)
        return (0, size, 0, 0, is_file, 0)

    def children(self, k: int):
        kids = self._children.get(k)
        if kids is None:
            raise NotADirectoryError(errno.ENOTDIR, "Not a directory", self._nodes[k][2])
        return sorted(kids.items(), key=lambda item: item[0])

    def ino(self, k: int) -> int:
        return k + 1

    def open_raw(self, k: int):
        is_file, size, rel = self._nodes[k]
        if not is_file:
            raise IsADirectoryError(errno.EISDIR, "Is a directory", rel)
        return _SessionRawFile(self._session, rel, size)
