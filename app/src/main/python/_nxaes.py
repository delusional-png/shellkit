"""Android AES-ECB shim for uepak.py (replaces Peanuts Native's C _nxaes extension)."""


def ecb_decrypt(key: bytes, data: bytes) -> bytes:
    if not data:
        return b""
    key_b = bytes(key)
    data_b = bytes(data)
    # Primary path on Android (Chaquopy): Java hardware-accelerated AES/ECB/NoPadding
    try:
        from javax.crypto import Cipher
        from javax.crypto.spec import SecretKeySpec

        cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key_b, "AES"))
        out = cipher.doFinal(data_b)
        return bytes(bytearray(out))
    except ImportError:
        pass

    # Desktop test fallback (OpenSSL / cryptography / pycryptodome if present)
    try:
        from cryptography.hazmat.primitives.ciphers import Cipher as C, algorithms, modes
        dec = C(algorithms.AES(key_b), modes.ECB()).decryptor()
        return dec.update(data_b) + dec.finalize()
    except ImportError:
        pass
    raise ImportError("No AES-ECB backend available (javax.crypto requires Android/Chaquopy)")
