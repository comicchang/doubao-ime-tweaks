#!/usr/bin/env python3
"""Inject classes.dex (and optional local arm64-v8a .so libs) into an APK idempotently.

Rewrites the APK instead of appending: a plain append would duplicate entries if run twice.
Optional: pass `--libs-dir <dir>` to pack local native libraries under `lib/arm64-v8a/`
uncompressed (ZIP_STORED) for clean zipalign -p alignment.
"""
import os
import sys
import tempfile
import zipfile

apk, dex = sys.argv[1], sys.argv[2]
libs_dir = None
if len(sys.argv) >= 5 and sys.argv[3] == "--libs-dir":
    libs_dir = sys.argv[4]

fd, tmp = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(apk)),
                           suffix=".apk.tmp")
os.close(fd)
try:
    with zipfile.ZipFile(apk) as src, \
            zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as dst:
        for info in src.infolist():
            if info.filename == "classes.dex":
                continue
            if libs_dir and info.filename.startswith("lib/arm64-v8a/"):
                continue
            dst.writestr(info, src.read(info.filename))
        dst.write(dex, "classes.dex")
        if libs_dir and os.path.isdir(libs_dir):
            for name in sorted(os.listdir(libs_dir)):
                if not name.endswith(".so"):
                    continue
                full = os.path.join(libs_dir, name)
                if os.path.isfile(full):
                    dst.write(full, f"lib/arm64-v8a/{name}", compress_type=zipfile.ZIP_STORED)
    os.replace(tmp, apk)
finally:
    if os.path.exists(tmp):
        os.remove(tmp)
print("injected", dex, "->", apk)
