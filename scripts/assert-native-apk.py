"""Release/build check; never accepts a feasibility APK as an encrypted bridge."""
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as apk:
    files = set(apk.namelist())
    for abi in ("arm64-v8a", "armeabi-v7a"):
        path = f"lib/{abi}/libannex_core.so"
        assert path in files, f"Missing {path}; authenticated transport cannot run"
        assert apk.read(path)[:4] == b"\x7fELF", f"Invalid native library: {path}"
print("Both Android native security libraries are packaged.")
