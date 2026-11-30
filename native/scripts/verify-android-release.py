"""Check production APK assets and absence of plaintext personal credentials.

Windows release verification only. Reads the private DPAPI build file in memory;
never emits the credential, matching bytes or full binary content.
"""
import base64
import ctypes
from ctypes import wintypes
import hashlib
import json
import os
from pathlib import Path
import sys
import zipfile


class Blob(ctypes.Structure):
    _fields_ = [("size", wintypes.DWORD), ("data", ctypes.POINTER(ctypes.c_ubyte))]


def key_bytes():
    encrypted = (Path(os.environ["LOCALAPPDATA"]) / "ChiikawizatorBuild/polza.dpapi").read_bytes()
    buffer = (ctypes.c_ubyte * len(encrypted)).from_buffer_copy(encrypted)
    original = Blob(len(encrypted), buffer)
    output = Blob()
    crypt = ctypes.WinDLL("crypt32", use_last_error=True)
    crypt.CryptUnprotectData.argtypes = [ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.c_void_p,
                                       ctypes.c_void_p, ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(Blob)]
    crypt.CryptUnprotectData.restype = wintypes.BOOL
    if not crypt.CryptUnprotectData(ctypes.byref(original), None, None, None, None, 1, ctypes.byref(output)):
        raise RuntimeError("Private build credential cannot be opened")
    try:
        return ctypes.string_at(output.data, output.size)
    finally:
        ctypes.memset(output.data, 0, output.size)
        kernel = ctypes.WinDLL("kernel32")
        kernel.LocalFree.argtypes = [ctypes.c_void_p]
        kernel.LocalFree(output.data)


def verify(path):
    key = key_bytes()
    patterns = [key, key.decode("utf-8").encode("utf-16le"), base64.b64encode(key)]
    leaked = []
    obsolete = []
    with zipfile.ZipFile(path) as archive:
        names = set(archive.namelist())
        expected = ["assets/ui/index.html", "assets/ui/app.js", "assets/ui/styles.css",
                    "assets/ui/i18n.js", "assets/ui/vendor/anime.esm.min.js",
                    "assets/ui/assets/fonts/ChiikawaKawaii-Regular.ttf",
                    "assets/ui/assets/fonts/ChiikawaKawaiiJP-Regular.ttf"]
        missing = [name for name in expected if name not in names]
        fixtures = [name for name in names if name.startswith("assets/ui/tests/")]
        for name in names:
            data = archive.read(name)
            if any(pattern in data for pattern in patterns):
                leaked.append(name)
            if any(pattern in data for pattern in [b"elyum.ai", b"ELYUM_MCP_KEY", b"ek_mcp_"]):
                obsolete.append(name)
    passed = not (leaked or obsolete or missing or fixtures)
    return {"passed": passed, "file": str(path.resolve()), "bytes": path.stat().st_size,
            "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
            "entriesScanned": len(names), "plaintextCredentialMatches": leaked,
            "obsoleteProviderMatches": obsolete, "missingAssets": missing, "testFixtures": fixtures}


if __name__ == "__main__":
    result = verify(Path(sys.argv[1]))
    print(json.dumps(result, indent=2))
    sys.exit(0 if result["passed"] else 1)
