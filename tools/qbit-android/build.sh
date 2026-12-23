#!/usr/bin/env bash
# Builds qbittorrent-nox for Android (bionic, arm64, API 26) as ONE static-Qt binary, no GUI, no Java.
# Why: the static musl build from userdocs has no DNS on Android (no /etc/resolv.conf), and Termux's own
# qbittorrent-nox pulls ~600 MB of Qt/Mesa/LLVM. This one links Qt, OpenSSL and libtorrent statically.
# Run by .github/workflows/qbit-android.yml; needs ANDROID_NDK_HOME, cmake, ninja, perl, curl, JDK.
set -euxo pipefail

QT=6.8.3; QBT=5.3.1; LT=2.0.16; SSL=3.0.15; BOOST=1.86.0
API=26
ABI=${ABI:-arm64-v8a}   # x86_64 is built only for the emulator test (qbit-android.yml)
case $ABI in arm64-v8a) SSLT=android-arm64; TRIPLE=aarch64-linux-android; SFX="";;
  x86_64) SSLT=android-x86_64; TRIPLE=x86_64-linux-android; SFX="-x86_64";; esac
HERE=$(cd "$(dirname "$0")" && pwd)
W=${WORK:-$PWD/work}; OUT=${OUT:-$PWD/out}; JOBS=$(nproc)
NDK=${ANDROID_NDK_HOME:?}; TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
export PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$NDK WORK=$W
mkdir -p "$W" "$OUT"; cd "$W"
PFX=$W/prefix-linux$SFX; HOSTQT=$W/hostqt; mkdir -p "$PFX"

# The work folder is kept between runs: for another libtorrent, it and what was built on it start anew.
if [ "$(cat .libtorrent 2>/dev/null)" != "$LT" ]; then
  rm -rf lt.tar.gz src-lt build-lt* src-qbt build-qbt* prefix-linux*/lib/libtorrent-rasterbar.a prefix-linux*/include/libtorrent
  echo "$LT" > .libtorrent
fi

fetch() { # url file sha256
  [ -f "$2" ] || curl -fL --retry 4 -o "$2" "$1"
  echo "$3  $2" | sha256sum -c -
}
fetch https://download.qt.io/archive/qt/${QT%.*}/$QT/submodules/qtbase-everywhere-src-$QT.tar.xz qt.tar.xz 56001b905601bb9023d399f3ba780d7fa940f3e4861e496a7c490331f49e0b80
fetch https://github.com/qbittorrent/qBittorrent/archive/refs/tags/release-$QBT.tar.gz qbt.tar.gz 5b97c28f890a86788288cbcdf2b1f587e4804c8383f97e0f7aa8c5f2f4e2af68
fetch https://github.com/arvidn/libtorrent/releases/download/v$LT/libtorrent-rasterbar-$LT.tar.gz lt.tar.gz 8463b8d786141c3923dbf54ab34e5c3312af9913b591239cb0e30f66ead34b9b
fetch https://github.com/openssl/openssl/releases/download/openssl-$SSL/openssl-$SSL.tar.gz ssl.tar.gz 23c666d0edf20f14249b3d8f0368acaee9ab585b09e1de82107c66e1f3ec9533
fetch https://archives.boost.io/release/$BOOST/source/boost_${BOOST//./_}.tar.bz2 boost.tar.bz2 1bed88e40401b2cb7a1f76d4bab499e352fa4d0c5f31c0dbae64e24d34d7513b
for f in qt.tar.xz qbt.tar.gz lt.tar.gz ssl.tar.gz boost.tar.bz2; do d=${f%%.*}; [ -d src-$d ] || { mkdir src-$d; tar xf $f -C src-$d --strip-components=1; }; done

# 1. Qt for the build machine: only moc, rcc, cmake tools (no GUI, static).
if [ ! -d "$HOSTQT/lib" ]; then
  cmake -S src-qt -B build-qt-host -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$HOSTQT" \
    -DBUILD_SHARED_LIBS=OFF -DFEATURE_gui=OFF -DFEATURE_widgets=OFF -DFEATURE_dbus=OFF -DFEATURE_testlib=OFF \
    -DFEATURE_printsupport=OFF -DFEATURE_opengl=OFF -DFEATURE_sql=OFF -DFEATURE_network=OFF -DFEATURE_xml=ON \
    -DFEATURE_icu=OFF -DFEATURE_openssl=OFF -DQT_BUILD_EXAMPLES=OFF -DQT_BUILD_TESTS=OFF -DBUILD_WITH_PCH=OFF -DFEATURE_precompile_header=OFF
  cmake --build build-qt-host -j"$JOBS"; cmake --install build-qt-host
fi

# 2. OpenSSL (static).
if [ ! -f "$PFX/lib/libssl.a" ]; then
  ( cd src-ssl && { make distclean >/dev/null 2>&1 || true; } && PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$NDK ./Configure $SSLT -D__ANDROID_API__=$API \
      no-shared no-tests --prefix="$PFX" --openssldir="$PFX/ssl" && make -j"$JOBS" build_libs && make install_dev )
fi

# 3. Boost (headers only are enough for libtorrent 2.x).
mkdir -p "$PFX/include" && [ -d "$PFX/include/boost" ] || cp -r src-boost/boost "$PFX/include/"

# Qt, libtorrent and qBittorrent are built as plain Linux programs with the NDK's compiler (bionic), the way Termux
# builds Qt. A Qt "for Android" build calls Java (JNI) from QCoreApplication, time zones, standard paths and TLS
# certificates; a command-line process has no Java VM, so it crashed at start (SIGSEGV in QJniEnvironment).
case $ABI in arm64-v8a) PROC=aarch64;; x86_64) PROC=x86_64;; esac
TCF=$W/linux-$ABI.cmake
cat > "$TCF" <<CM
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR $PROC)
set(CMAKE_C_COMPILER $TC/bin/$TRIPLE$API-clang)
set(CMAKE_CXX_COMPILER $TC/bin/$TRIPLE$API-clang++)
set(CMAKE_AR $TC/bin/llvm-ar CACHE FILEPATH "")
set(CMAKE_RANLIB $TC/bin/llvm-ranlib CACHE FILEPATH "")
set(CMAKE_STRIP $TC/bin/llvm-strip CACHE FILEPATH "")
set(CMAKE_SYSROOT $TC/sysroot)
set(CMAKE_FIND_ROOT_PATH $PFX $TC/sysroot)
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE ONLY)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(ZLIB_LIBRARY $TC/sysroot/usr/lib/$TRIPLE/$API/libz.so CACHE FILEPATH "")
set(ZLIB_INCLUDE_DIR $TC/sysroot/usr/include CACHE PATH "")
CM
export PKG_CONFIG_LIBDIR="$PFX/lib/pkgconfig" PKG_CONFIG_PATH=""
CM_ANDROID=(-DCMAKE_TOOLCHAIN_FILE="$TCF" -DCMAKE_BUILD_TYPE=Release -DCMAKE_PREFIX_PATH="$PFX")

# Qt sources: no Q_OS_ANDROID (so no JNI); keep the bionic workarounds Qt applies on Android by keying them on
# __ANDROID__ instead (no statx, no hard links, no pthread_cancel, flock); Android's CA store for TLS.
if [ ! -f src-qt/.linux-bionic ]; then
  sed -i 's/#  define Q_OS_ANDROID$/#  define Q_OS_ANDROID_EMBEDDED/' src-qt/src/corelib/global/qsystemdetection.h
  grep -q "Q_OS_ANDROID_EMBEDDED" src-qt/src/corelib/global/qsystemdetection.h
  for f in io/qfilesystemengine_unix.cpp thread/qthread_unix.cpp io/qstorageinfo_unix.cpp io/qstorageinfo_p.h io/qlockfile_unix.cpp; do
    sed -i -e 's/defined(Q_OS_ANDROID)/defined(__ANDROID__)/g' -e 's/^#ifdef Q_OS_ANDROID$/#if defined(__ANDROID__)/' src-qt/src/corelib/$f
  done
  sed -i '0,/^#if defined(Q_OS_ANDROID)$/s//#if defined(__ANDROID__)/' src-qt/src/corelib/io/qstorageinfo_linux.cpp
  sed -i 's/^#if defined(Q_OS_LINUX) && QT_CONFIG(linkat)$/& \&\& !defined(__ANDROID__)/' src-qt/src/corelib/io/qtemporaryfile_p.h
  grep -q 'linkat) && !defined(__ANDROID__)' src-qt/src/corelib/io/qtemporaryfile_p.h
  touch src-qt/.linux-bionic
fi

# TLS roots: Android names its CA files with OpenSSL's old hash, so OpenSSL 3 cannot look them up in the folder on
# demand. Read every file of the Android store (and $SSL_CERT_FILE) into Qt's CA list at start instead.
if [ ! -f src-qt/.cacerts ]; then
  sed -i '/ba("\/system\/etc\/security\/cacerts\/"), \/\/ Android/d' src-qt/src/network/ssl/qsslsocket.cpp
  python3 - src-qt/src/plugins/tls/openssl/qtlsbackend_openssl.cpp <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
old = """        for (const QString& file : std::as_const(certFiles))
            systemCerts.append(QSslCertificate::fromPath(file, QSsl::Pem));"""
new = """        for (const auto &store : {u"/apex/com.android.conscrypt/cacerts"_s, u"/system/etc/security/cacerts"_s}) {
            for (const auto &dirEntry : QDirListing(store, QDirListing::IteratorFlag::FilesOnly))
                certFiles.insert(dirEntry.filePath());
        }
        if (const QByteArray bundle = qgetenv("SSL_CERT_FILE"); !bundle.isEmpty())
            certFiles.insert(QString::fromLocal8Bit(bundle));
""" + old
assert s.count(old) == 1
open(p, "w").write(s.replace(old, new))
PY
  touch src-qt/.cacerts
fi

# 4. Qt (Linux on bionic): Core, Network, Sql (sqlite), Xml. Static, no GUI.
if ! ls "$PFX"/lib/libQt6Core*.a >/dev/null 2>&1 || [ src-qt/.cacerts -nt "$PFX/.qt-built" ]; then
  cmake -S src-qt -B build-qt$SFX -G Ninja "${CM_ANDROID[@]}" -DCMAKE_INSTALL_PREFIX="$PFX" -DQT_HOST_PATH="$HOSTQT" \
    -DQT_HOST_PATH_CMAKE_DIR="$HOSTQT/lib/cmake" \
    -DBUILD_SHARED_LIBS=OFF -DFEATURE_gui=OFF -DFEATURE_widgets=OFF -DFEATURE_dbus=OFF -DFEATURE_testlib=OFF \
    -DFEATURE_printsupport=OFF -DFEATURE_opengl=OFF -DFEATURE_sql=ON -DFEATURE_sql_sqlite=ON -DFEATURE_system_sqlite=OFF \
    -DFEATURE_network=ON -DFEATURE_xml=ON -DFEATURE_icu=OFF -DFEATURE_openssl=ON -DFEATURE_openssl_linked=ON \
    -DFEATURE_system_zlib=ON -DFEATURE_concurrent=ON -DFEATURE_glib=OFF -DFEATURE_libudev=OFF -DFEATURE_journald=OFF \
    -DFEATURE_zstd=OFF -DFEATURE_brotli=OFF -DFEATURE_libproxy=OFF -DFEATURE_gssapi=OFF -DFEATURE_system_pcre2=OFF \
    -DFEATURE_system_doubleconversion=OFF -DFEATURE_system_libb2=OFF -DFEATURE_backtrace=OFF -DFEATURE_slog2=OFF \
    -DFEATURE_sharedmemory=OFF -DFEATURE_systemsemaphore=OFF -DFEATURE_sysv_sem=OFF -DFEATURE_sysv_shm=OFF \
    -DFEATURE_ipc_posix=OFF -DFEATURE_forkfd_pidfd=OFF -DFEATURE_renameat2=OFF -DFEATURE_getentropy=OFF -DFEATURE_linkat=OFF \
    -DOPENSSL_ROOT_DIR="$PFX" -DOPENSSL_USE_STATIC_LIBS=ON -DQT_BUILD_EXAMPLES=OFF -DQT_BUILD_TESTS=OFF -DBUILD_WITH_PCH=OFF -DFEATURE_precompile_header=OFF
  cmake --build build-qt$SFX -j"$JOBS"; cmake --install build-qt$SFX; touch "$PFX/.qt-built"
fi

# When the phone uploads as fast as its network takes it, uTP connections wait for the UDP socket to take more. If that
# socket is closed meanwhile (a stop, another network), libtorrent never told them, and the end of the session waited for
# them for ever: qBittorrent stayed in memory until it was killed, and a new one could not start.
if [ ! -f src-lt/.utp-released ]; then
  python3 - src-lt/src/session_impl.cpp <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
head = '\t\tCOMPLETE_ASYNC("session_impl::on_udp_writeable");\n'
assert s.count(head + "\t\tif (ec) return;\n") == 1
open(p, "w").write(s.replace(head + "\t\tif (ec) return;\n", head + """\t\tif (ec)
\t\t{
\t\t\tm_utp_socket_manager.writable();
#ifdef TORRENT_SSL_PEERS
\t\t\tm_ssl_utp_socket_manager.writable();
#endif
\t\t\treturn;
\t\t}
"""))
PY
  touch src-lt/.utp-released
fi

# 5. libtorrent-rasterbar (static).
if [ ! -f "$PFX/lib/libtorrent-rasterbar.a" ] || [ src-lt/.utp-released -nt "$PFX/lib/libtorrent-rasterbar.a" ]; then
  cmake -S src-lt -B build-lt$SFX -G Ninja "${CM_ANDROID[@]}" -DCMAKE_INSTALL_PREFIX="$PFX" -DBUILD_SHARED_LIBS=OFF \
    -Dstatic_runtime=OFF -Ddeprecated-functions=OFF -Dbuild_tests=OFF -Dbuild_examples=OFF -Dbuild_tools=OFF \
    -Dpython-bindings=OFF -DBOOST_ROOT="$PFX" -DBoost_INCLUDE_DIR="$PFX/include" -DOPENSSL_ROOT_DIR="$PFX" \
    -DOPENSSL_USE_STATIC_LIBS=ON -DCMAKE_CXX_STANDARD=17
  cmake --build build-lt$SFX -j"$JOBS"; cmake --install build-lt$SFX
fi

# By the time exec() returns, everything is saved and closed. A normal return would still wait for the name lookups that are
# open, and Android's resolver can take minutes over one when the network's DNS server does not answer: end there. Only stdout
# is flushed: a lookup keeps the stream it reads its answer from locked, and flushing them all would wait for it too.
if [ ! -f src-qbt/.ends-at-once ]; then
  python3 - src-qbt/src/app/main.cpp <<'PY'
import sys
p = sys.argv[1]; s = open(p).read()
old = "        return app->exec();\n"
assert s.count(old) == 1
open(p, "w").write(s.replace(old, "        const int exitCode = app->exec();\n        ::fflush(stdout);\n        ::_exit(exitCode);\n"))
PY
  touch src-qbt/.ends-at-once
fi

# 6. qBittorrent-nox. Translations need Qt's LinguistTools (qttools, a GUI-side package): the nox build skips them.
grep -rn -E "LinguistTools|add_subdirectory\(.*lang|lrelease|add_translation|qt_add_translations|lang\.qrc" src-qbt --include=CMakeLists.txt --include=*.cmake || true
cat > "$W/stub.cmake" <<'CM'
# nox build without LinguistTools: no translations, so lupdate / qt_add_translation do nothing.
if(NOT TARGET Qt::lupdate)
  add_executable(Qt::lupdate IMPORTED GLOBAL)
  set_target_properties(Qt::lupdate PROPERTIES IMPORTED_LOCATION /bin/true)
endif()
function(qt_add_translation)
  # Empty .qm files where the build expects them, so the resource files still link (the UI stays in English).
  foreach(ts IN LISTS ARGN)
    if(ts MATCHES "\\.ts$")
      file(RELATIVE_PATH rel "${qBittorrent_SOURCE_DIR}" "${ts}")
      string(REGEX REPLACE "\\.ts$" ".qm" rel "${rel}")
      file(WRITE "${qBittorrent_BINARY_DIR}/${rel}" "")
    endif()
  endforeach()
endfunction()
CM
printf '<RCC>\n  <qresource prefix="/lang">\n  </qresource>\n</RCC>\n' > src-qbt/src/lang/lang.qrc
grep -rl "LinguistTools" src-qbt --include=CMakeLists.txt --include=*.cmake | xargs -r sed -i 's/\bLinguistTools\b//g' || true
cmake -S src-qbt -B build-qbt$SFX -G Ninja "${CM_ANDROID[@]}" -DCMAKE_INSTALL_PREFIX="$PFX/qbt" -DQT_HOST_PATH="$HOSTQT" \
  -DCMAKE_PROJECT_INCLUDE="$W/stub.cmake" -DGUI=OFF -DWEBUI=ON -DSTACKTRACE=OFF -DSYSTEMD=OFF -DTESTING=OFF -DQT6=ON -DBoost_INCLUDE_DIR="$PFX/include" \
  -DOPENSSL_ROOT_DIR="$PFX" -DOPENSSL_USE_STATIC_LIBS=ON -DCMAKE_EXE_LINKER_FLAGS="-Wl,--gc-sections" \
  -DCMAKE_CXX_FLAGS="-ffunction-sections -fdata-sections"
cmake --build build-qbt$SFX -j"$JOBS"
BIN=$(find build-qbt$SFX -name qbittorrent-nox -type f | head -1)
# The NDK clang++ links the shared C++ runtime: ship libc++_shared.so beside the binary (RPATH finds it).
PK=$W/pack$SFX; Q=$PK/lib/qbittorrent; NAME=qbittorrent-nox-android-${ABI%%-*}
rm -rf "$PK"; mkdir -p "$PK/bin" "$Q"
"$TC/bin/llvm-strip" "$BIN" -o "$PK/bin/qbittorrent-nox"
"$TC/bin/llvm-strip" --strip-unneeded "$TC/sysroot/usr/lib/$TRIPLE/libc++_shared.so" -o "$Q/libc++_shared.so"
patchelf --set-rpath '$ORIGIN/../lib/qbittorrent' "$PK/bin/qbittorrent-nox"
readelf -d "$PK/bin/qbittorrent-nox" | grep -E "NEEDED|RPATH|RUNPATH"

# 7. Python, for the search plugins.
bash "$HERE/python.sh" "$ABI" "$Q/python"

# 8. Mozilla's certificate authorities ($SSL_CERT_FILE of the process): the store of an old Android lacks the newer ones,
# and trackers (libtorrent) and search plugins (Python) cannot read Android's store at all.
fetch https://curl.se/ca/cacert-2026-12-03.pem cacert.pem e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12
cp cacert.pem "$Q/cacert.pem"; chmod 644 "$Q/cacert.pem"

tar czf "$OUT/$NAME.tar.gz" --owner=0 --group=0 -C "$PK" bin lib
gzip -c "$BIN" > "$OUT/$NAME.symbols.gz"   # unstripped: names the functions of a crash in the emulator test
( cd "$OUT" && sha256sum "$NAME.tar.gz" | tee "$NAME.tar.gz.sha256" && ls -l )
