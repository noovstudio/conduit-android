#!/usr/bin/env python3
"""Gives an older APK a newer version code, so a phone accepts it over the newer app and keeps its data.
Usage: rollback.py OLD.apk OLD_CODE NEW_CODE OUT.apk   (OUT still has to be aligned and signed)"""
import re, struct, sys, zipfile

old, old_code, new_code, out = sys.argv[1:]
typed = lambda code: b"\x08\0\0\x10" + struct.pack("<I", int(code))  # a decimal number in binary XML
with zipfile.ZipFile(old) as source, zipfile.ZipFile(out, "w") as target:
    for item in source.infolist():
        data = source.read(item)
        if re.fullmatch(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|EC|DSA))", item.filename):
            continue
        if item.filename == "AndroidManifest.xml":
            if data.count(typed(old_code)) != 1:
                sys.exit("the version code is not in the manifest exactly once")
            data = data.replace(typed(old_code), typed(new_code))
        item.extra = b""
        target.writestr(item, data)
