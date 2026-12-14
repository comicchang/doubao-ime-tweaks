#!/usr/bin/env python3
"""Inject classes.dex (and optional local arm64-v8a .so libs) into an APK idempotently.

Rewrites the APK instead of appending: a plain append would duplicate entries if run twice.
Optional flags:
  --libs-dir <dir>      pack local native libraries under lib/arm64-v8a/ uncompressed
                        (ZIP_STORED) for clean zipalign -p alignment.
  --second-dex <file>   additionally inject as classes2.dex (raw bytecode, e.g. 豆包
                        classes3.dex 提供 vmsdk VLog/VmSdkMonitor 供 libquick JNI_OnLoad).
"""
import os
import sys
import tempfile
import zipfile

args = sys.argv[1:]
if len(args) < 2:
    sys.exit("usage: inject_dex.py <apk> <dex> [--libs-dir <dir>] [--second-dex <file>]")
apk, dex = args[0], args[1]
libs_dir = None
second_dex = None
for flag, store in (("--libs-dir", "libs_dir"), ("--second-dex", "second_dex")):
    if flag in args:
        idx = args.index(flag)
        if len(args) > idx + 1:
            locals()[store] = args[idx + 1]

fd, tmp = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(apk)),
                           suffix=".apk.tmp")
os.close(fd)
try:
    with zipfile.ZipFile(apk) as src, \
            zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as dst:
        for info in src.infolist():
            if info.filename in ("classes.dex", "classes2.dex"):
                continue
            if libs_dir and info.filename.startswith("lib/arm64-v8a/"):
                continue
            dst.writestr(info, src.read(info.filename))
        dst.write(dex, "classes.dex")
        if second_dex and os.path.isfile(second_dex):
            dst.write(second_dex, "classes2.dex", compress_type=zipfile.ZIP_STORED)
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
print("injected", dex, "second=", second_dex or "-", "->", apk)