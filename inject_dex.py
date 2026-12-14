#!/usr/bin/env python3
"""Inject classes.dex (and optional local arm64-v8a .so libs) into an APK idempotently.

Rewrites the APK instead of appending: a plain append would duplicate entries if run twice.
Optional flags:
  --libs-dir <dir>      pack local native libraries under lib/arm64-v8a/ uncompressed
                        (ZIP_STORED) for clean zipalign -p alignment.
  --second-dex <file>   inject as classes2.dex (raw bytecode)
  --third-dex <file>    inject as classes3.dex (raw bytecode)
  --fourth-dex <file>   inject as classes4.dex (raw bytecode)
  --fifth-dex <file>    inject as classes5.dex (raw bytecode)
"""
import os
import sys
import tempfile
import zipfile

args = sys.argv[1:]
if len(args) < 2:
    sys.exit("usage: inject_dex.py <apk> <dex> [--libs-dir <dir>] [--second-dex <f>] [--third-dex <f>] [--fourth-dex <f>] [--fifth-dex <f>]")
apk, dex = args[0], args[1]
libs_dir = None
second_dex = None
third_dex = None
fourth_dex = None
fifth_dex = None
for flag, store in (("--libs-dir", "libs_dir"), ("--second-dex", "second_dex"),
                    ("--third-dex", "third_dex"), ("--fourth-dex", "fourth_dex"),
                    ("--fifth-dex", "fifth_dex")):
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
            if info.filename in ("classes.dex", "classes2.dex", "classes3.dex",
                                 "classes4.dex", "classes5.dex"):
                continue
            if libs_dir and info.filename.startswith("lib/arm64-v8a/"):
                continue
            dst.writestr(info, src.read(info.filename))
        dst.write(dex, "classes.dex")
        if second_dex and os.path.isfile(second_dex):
            dst.write(second_dex, "classes2.dex", compress_type=zipfile.ZIP_STORED)
        if third_dex and os.path.isfile(third_dex):
            dst.write(third_dex, "classes3.dex", compress_type=zipfile.ZIP_STORED)
        if fourth_dex and os.path.isfile(fourth_dex):
            dst.write(fourth_dex, "classes4.dex", compress_type=zipfile.ZIP_STORED)
        if fifth_dex and os.path.isfile(fifth_dex):
            dst.write(fifth_dex, "classes5.dex", compress_type=zipfile.ZIP_STORED)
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
print("injected", dex, "2/3/4/5:", second_dex is not None, third_dex is not None,
      fourth_dex is not None, fifth_dex is not None, "->", apk)