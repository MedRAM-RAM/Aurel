#!/usr/bin/env bash
# Builds qbittorrent-nox for Android (bionic, arm64, API 26) as ONE static-Qt binary, no GUI.
# Why: the static musl build from userdocs has no DNS on Android (no /etc/resolv.conf), and Termux's own
# qbittorrent-nox pulls ~600 MB of Qt/Mesa/LLVM. This one links Qt, OpenSSL and libtorrent statically.
# Run by .github/workflows/qbit-android.yml; needs ANDROID_NDK_HOME, cmake, ninja, perl, curl, JDK.
set -euxo pipefail

QT=6.8.3; QBT=5.3.1; LT=2.0.11; SSL=3.0.15; BOOST=1.86.0
API=26
ABI=${ABI:-arm64-v8a}   # x86_64 is built only for the emulator test (qbit-android.yml)
case $ABI in arm64-v8a) SSLT=android-arm64; TRIPLE=aarch64-linux-android; SFX="";;
  x86_64) SSLT=android-x86_64; TRIPLE=x86_64-linux-android; SFX="-x86_64";; esac
W=${WORK:-$PWD/work}; OUT=${OUT:-$PWD/out}; JOBS=$(nproc)
NDK=${ANDROID_NDK_HOME:?}; TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
export PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$NDK
mkdir -p "$W" "$OUT"; cd "$W"
PFX=$W/prefix$SFX; HOSTQT=$W/hostqt; mkdir -p "$PFX"

fetch() { [ -f "$2" ] || curl -fL --retry 4 -o "$2" "$1"; }
fetch https://download.qt.io/archive/qt/${QT%.*}/$QT/submodules/qtbase-everywhere-src-$QT.tar.xz qt.tar.xz
fetch https://github.com/qbittorrent/qBittorrent/archive/refs/tags/release-$QBT.tar.gz qbt.tar.gz
fetch https://github.com/arvidn/libtorrent/releases/download/v$LT/libtorrent-rasterbar-$LT.tar.gz lt.tar.gz
fetch https://github.com/openssl/openssl/releases/download/openssl-$SSL/openssl-$SSL.tar.gz ssl.tar.gz
fetch https://archives.boost.io/release/$BOOST/source/boost_${BOOST//./_}.tar.bz2 boost.tar.bz2
for f in qt.tar.xz qbt.tar.gz lt.tar.gz ssl.tar.gz boost.tar.bz2; do d=${f%%.*}; [ -d src-$d ] || { mkdir src-$d; tar xf $f -C src-$d --strip-components=1; }; done

# 1. Qt for the build machine: only moc, rcc, cmake tools (no GUI, static).
if [ ! -d "$HOSTQT/lib" ]; then
  cmake -S src-qt -B build-qt-host -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$HOSTQT" \
    -DBUILD_SHARED_LIBS=OFF -DFEATURE_gui=OFF -DFEATURE_widgets=OFF -DFEATURE_dbus=OFF -DFEATURE_testlib=OFF \
    -DFEATURE_printsupport=OFF -DFEATURE_opengl=OFF -DFEATURE_sql=OFF -DFEATURE_network=OFF -DFEATURE_xml=ON \
    -DFEATURE_icu=OFF -DFEATURE_openssl=OFF -DQT_BUILD_EXAMPLES=OFF -DQT_BUILD_TESTS=OFF
  cmake --build build-qt-host -j"$JOBS" && cmake --install build-qt-host
fi

# 2. OpenSSL (static).
if [ ! -f "$PFX/lib/libssl.a" ]; then
  ( cd src-ssl && { make distclean >/dev/null 2>&1 || true; } && PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$NDK ./Configure $SSLT -D__ANDROID_API__=$API \
      no-shared no-tests --prefix="$PFX" --openssldir="$PFX/ssl" && make -j"$JOBS" build_libs && make install_dev )
fi

# 3. Boost (headers only are enough for libtorrent 2.x).
mkdir -p "$PFX/include" && [ -d "$PFX/include/boost" ] || cp -r src-boost/boost "$PFX/include/"

CM_ANDROID=(-DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=$ABI
  -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_shared -DCMAKE_BUILD_TYPE=Release
  -DCMAKE_PREFIX_PATH="$PFX" -DCMAKE_FIND_ROOT_PATH="$PFX")

# 4. Qt for Android: Core, Network, Sql (sqlite), Xml. Static, no GUI.
if ! ls "$PFX"/lib/libQt6Core*.a >/dev/null 2>&1; then
  cmake -S src-qt -B build-qt$SFX -G Ninja "${CM_ANDROID[@]}" -DCMAKE_INSTALL_PREFIX="$PFX" -DQT_HOST_PATH="$HOSTQT" \
    -DQT_HOST_PATH_CMAKE_DIR="$HOSTQT/lib/cmake" -DANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}" \
    -DBUILD_SHARED_LIBS=OFF -DFEATURE_gui=OFF -DFEATURE_widgets=OFF -DFEATURE_dbus=OFF -DFEATURE_testlib=OFF \
    -DFEATURE_printsupport=OFF -DFEATURE_opengl=OFF -DFEATURE_sql=ON -DFEATURE_sql_sqlite=ON -DFEATURE_system_sqlite=OFF \
    -DFEATURE_network=ON -DFEATURE_xml=ON -DFEATURE_icu=OFF -DFEATURE_openssl=ON -DFEATURE_openssl_linked=ON \
    -DFEATURE_system_zlib=ON -DFEATURE_concurrent=ON -DFEATURE_androiddeployqt=OFF \
    -DOPENSSL_ROOT_DIR="$PFX" -DOPENSSL_USE_STATIC_LIBS=ON -DQT_BUILD_EXAMPLES=OFF -DQT_BUILD_TESTS=OFF
  cmake --build build-qt$SFX -j"$JOBS" && cmake --install build-qt$SFX
fi

# 5. libtorrent-rasterbar (static).
if [ ! -f "$PFX/lib/libtorrent-rasterbar.a" ]; then
  cmake -S src-lt -B build-lt$SFX -G Ninja "${CM_ANDROID[@]}" -DCMAKE_INSTALL_PREFIX="$PFX" -DBUILD_SHARED_LIBS=OFF \
    -Dstatic_runtime=OFF -Ddeprecated-functions=OFF -Dbuild_tests=OFF -Dbuild_examples=OFF -Dbuild_tools=OFF \
    -Dpython-bindings=OFF -DBOOST_ROOT="$PFX" -DBoost_INCLUDE_DIR="$PFX/include" -DOPENSSL_ROOT_DIR="$PFX" \
    -DOPENSSL_USE_STATIC_LIBS=ON -DCMAKE_CXX_STANDARD=17
  cmake --build build-lt$SFX -j"$JOBS" && cmake --install build-lt$SFX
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
# Qt on Android needs the shared C++ runtime: ship libc++_shared.so beside the binary (RPATH finds it).
PK=$W/pack$SFX; rm -rf "$PK"; mkdir -p "$PK/bin" "$PK/lib/qbittorrent"
"$TC/bin/llvm-strip" "$BIN" -o "$PK/bin/qbittorrent-nox"
cp "$TC/sysroot/usr/lib/$TRIPLE/libc++_shared.so" "$PK/lib/qbittorrent/"
patchelf --set-rpath '$ORIGIN/../lib/qbittorrent' "$PK/bin/qbittorrent-nox"
readelf -d "$PK/bin/qbittorrent-nox" | grep -E "NEEDED|RPATH|RUNPATH"
tar czf "$OUT/qbittorrent-nox-android-${ABI%%-*}.tar.gz" -C "$PK" bin lib
( cd "$OUT" && sha256sum qbittorrent-nox-android-${ABI%%-*}.tar.gz | tee qbittorrent-nox-android-${ABI%%-*}.tar.gz.sha256 && ls -l )
