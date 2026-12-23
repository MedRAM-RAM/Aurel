#!/usr/bin/env bash
# Python for qBittorrent's search plugins, unpacked beside it as lib/qbittorrent/python (no phone has a Python).
# The official Python for Android (PEP 738, Android 7+, 16 KB pages) is a library to embed in an app, so two things are
# built here: the python3 program itself and _multiprocessing, which qBittorrent's search needs (python/named_ipc.h).
# Run by build.sh: python.sh <arm64-v8a|x86_64> <target dir>; needs ANDROID_NDK_HOME, WORK.
set -euxo pipefail

ABI=$1; DEST=$2
PY=3.14.11; V=${PY%.*}
SRC_SHA=700b6544c39dab58dcde2d9358e77a3408995aa1bf9fa6eb51105432fe4e6335
case $ABI in
  arm64-v8a) A=aarch64; LIB_SHA=7d4ee7897a964d7045a4f0938d19491583a5e747165d69ad25dfa038189e8ab4;;
  x86_64) A=x86_64; LIB_SHA=01b813a6500a0408a5294883dec293ccd8aff1c8a906e4701aa097176c4b0cd0;;
esac
HERE=$(cd "$(dirname "$0")/python" && pwd)
W=${WORK:-$PWD/work}; mkdir -p "$W"; cd "$W"
CC=${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin/$A-linux-android26-clang
BASE=https://www.python.org/ftp/python/$PY

fetch() { # url file sha256 folder
  [ -f "$2" ] || curl -fL --retry 4 -o "$2" "$1"
  echo "$3  $2" | sha256sum -c -
  [ -d "$4" ] || { mkdir "$4"; tar xf "$2" -C "$4"; }
}
fetch "$BASE/Python-$PY.tar.xz" "python-$PY.tar.xz" $SRC_SHA "src-python-$PY"
fetch "$BASE/python-$PY-$A-linux-android.tar.gz" "python-$PY-$A.tar.gz" $LIB_SHA "python-$PY-$A"
SRC=$W/src-python-$PY/Python-$PY; LIB=$W/python-$PY-$A/prefix

# The same Python for this machine: only it can compile the library's .pyc files for exactly this version.
HOST=$W/python-$PY-host
if [ ! -f "$HOST/.done" ]; then
  mkdir -p "$HOST"; ( export PATH=/usr/local/bin:/usr/bin:/bin; cd "$HOST" && "$SRC/configure" -q --disable-test-modules && make -s -j"$(nproc)" >make.log 2>&1 || { tail -40 make.log; exit 1; } )
  touch "$HOST/.done"
fi

rm -rf "$DEST"; STD=$DEST/lib/python$V; mkdir -p "$DEST/bin" "$STD"
cp "$LIB/lib/libpython$V.so" "$LIB"/lib/lib{ssl,crypto,sqlite3}_python.so "$DEST/lib/"
# Everything a search plugin may import. Left out: Python's own tests, the graphical and the packaging tools.
tar cf - -C "$LIB/lib/python$V" --exclude=./{test,idlelib,tkinter,turtledemo,turtle.py,ensurepip,venv,pydoc_data,__phello__,site-packages} \
  --exclude=__pycache__ --exclude='config-*' --exclude='./lib-dynload/_*test*' --exclude='./lib-dynload/xx*' . | tar xf - -C "$STD"
( cd "$STD/lib-dynload" && for f in *.cpython-*.so; do mv "$f" "${f%%.*}.so"; done )

FLAGS=(-O2 -Wall -Werror -I"$LIB/include/python$V" -L"$LIB/lib" -Wl,-z,max-page-size=16384 -Wl,--build-id=none -s)
# Linked with every library of the package, so the modules find them however the program is started.
"$CC" "${FLAGS[@]}" -fPIE -pie "$HERE/python3.c" -o "$DEST/bin/python3" -Wl,-rpath,'$ORIGIN/../lib' \
  -Wl,--no-as-needed "-lpython$V" -lssl_python -lcrypto_python -lsqlite3_python
M=$SRC/Modules/_multiprocessing
"$CC" "${FLAGS[@]}" -fPIC -shared -include "$HERE/named_ipc.h" -I"$LIB/include/python$V/internal" -I"$M" \
  "$M/multiprocessing.c" "$M/semaphore.c" -o "$STD/lib-dynload/_multiprocessing.so" "-lpython$V"
"$CC" "${FLAGS[@]}" -fPIC -shared -include "$HERE/named_ipc.h" "$M/posixshmem.c" -o "$STD/lib-dynload/_posixshmem.so" "-lpython$V"

# Compiled ahead: a phone would spend seconds on it at every search, in every process at once.
"$HOST/python" -I -m compileall -q -b -j0 --invalidation-mode unchecked-hash -s "$STD" -p "python$V" "$STD"
find "$STD" -name '*.py' -delete
find "$DEST" -type f -exec chmod 644 {} +; chmod 755 "$DEST/bin/python3"
du -sh "$DEST"
