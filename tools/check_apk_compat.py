"""Fail before publication if a DEX references a missing desugared ConcurrentHashMap method."""
import re
import struct
import sys
import zipfile


def check_dex(data):
    # Standard DEX header table entries are (count, offset). We only read ASCII JVM names.
    _, strings = struct.unpack_from("<II", data, 56)
    _, types = struct.unpack_from("<II", data, 64)
    count, methods = struct.unpack_from("<II", data, 88)

    def name(index):
        offset, = struct.unpack_from("<I", data, strings + index * 4)
        while data[offset] & 0x80:  # Skip the ULEB128 length prefix.
            offset += 1
        return data[offset + 1:data.index(b"\0", offset + 1)]

    owners = set()
    for index in range(count):
        owner, _, method = struct.unpack_from("<HHI", data, methods + index * 8)
        if name(method) == b"newKeySet":
            descriptor, = struct.unpack_from("<I", data, types + owner * 4)
            owners.add(name(descriptor))
    if b"Lj$/util/concurrent/ConcurrentHashMap;" in owners:
        raise ValueError("Unavailable on Android: j$.util.concurrent.ConcurrentHashMap.newKeySet")


def check_apk(path):
    with zipfile.ZipFile(path) as apk:
        files = [n for n in apk.namelist() if re.fullmatch(r"classes[0-9]*\.dex", n)]
        if not files:
            raise ValueError(f"{path}: no DEX files")
        for file in files:
            check_dex(apk.read(file))
        print(f"{path}: checked {len(files)} DEX files")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: check_apk_compat.py APK [APK ...]")
    for arg in sys.argv[1:]:
        check_apk(arg)
