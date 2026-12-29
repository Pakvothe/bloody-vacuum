#!/usr/bin/env bash
# build.sh: signed APKs in out/, one for 64-bit phones (arm64) and one for 32-bit (armv7).
# EMULATOR=1 adds one for x86_64 emulators, with the same core as the 32-bit one.
# Signs with BLOODY_KEYSTORE and the password in BLOODY_KEY_FILE when both are set; otherwise with a debug key.
set -euo pipefail
. "$(dirname "$0")/env.sh"; A=vacuum; D=$ROOT
CORE_OPT=3   # app.conf may set it: z for the smallest core, 3 for the fastest
. "$D/app.conf"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; J=$ROOT/common/jni; O=$ROOT/out; mkdir -p "$O" "$T"/{gen,classes,dex,arm64/lib/arm64-v8a,armv7/lib/armeabi-v7a}
CFLAGS="-shared -fPIC -O2 -Wall -Wno-unused-function -Wl,-z,max-page-size=16384 -Wl,--gc-sections -s"

( set -e; mkdir "$T/direct"
  cd "$D/core"; env -u BLOOD_CC -u LD_LIBRARY_PATH nice "$BLOOD" build "$A" --emit cdylib --target android-arm64 --opt "$CORE_OPT" --emit-header "$T/direct/blood_core.h" -o "$T/arm64/lib/arm64-v8a/libcore.so"
  "$NDKBIN/aarch64-linux-android29-clang" $CFLAGS -I"$T/direct" -I"$J" "$J/bridge.c" "$J/core_direct.c" \
    -L"$T/arm64/lib/arm64-v8a" -lcore -o "$T/arm64/lib/arm64-v8a/libbridge.so" ) > "$T/arm64.log" 2>&1 & P1=$!
( set -e; mkdir "$T/wasm"; core_wasm "$A" "$T/wasm"
  wasm_lib() { "$NDKBIN/$1-clang" $CFLAGS ${3:-} $WASM_FLAGS -I"$T/wasm" -I"$J" "$J/bridge.c" "$J/core_wasm.c" \
    "$T/wasm/blood_core_wasm.c" $WASM_SOURCES -lm -o "$2/libbridge.so"; }
  wasm_lib armv7a-linux-androideabi29 "$T/armv7/lib/armeabi-v7a" -mthumb
  if [ "${EMULATOR:-}" ]; then mkdir -p "$T/x86_64/lib/x86_64"; wasm_lib x86_64-linux-android29 "$T/x86_64/lib/x86_64"; fi ) > "$T/armv7.log" 2>&1 & P2=$!
( set -e
  "$TOOLS/aapt2" compile --dir "$ROOT/common/res" -o "$T/common.zip"
  "$TOOLS/aapt2" compile --dir "$D/res" -o "$T/app.zip"
  # An app's assets/, if any. Fonts stay uncompressed so that they are mapped, not copied.
  assets=(); if [ -d "$D/assets" ]; then assets=(-A "$D/assets" -0 ttf); fi
  for abi in arm64:2 armv7:1 ${EMULATOR:+x86_64:3}; do
    "$TOOLS/aapt2" link -I "$PLATFORM" --manifest "$D/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 36 \
      --version-code $((VERSION_CODE * 10 + ${abi#*:})) --version-name "$VERSION_NAME" --auto-add-overlay --java "$T/gen" \
      --extra-packages ar.fran.bloody --proguard "$T/manifest.pro" "${assets[@]}" -o "$T/${abi%:*}.apk" "$T/common.zip" "$T/app.zip"
  done
  "$JDK/bin/javac" --release 17 -Xlint:-options -nowarn -d "$T/classes" -cp "$PLATFORM" \
    $(find "$ROOT/common/java" "$D/java" "$T/gen" -name '*.java')
  "$JDK/bin/jar" cf "$T/classes.jar" -C "$T/classes" .
  "$JDK/bin/java" -cp "$TOOLS/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 29 --lib "$PLATFORM" \
    --pg-conf "$ROOT/common/keep.pro" --pg-conf "$T/manifest.pro" --output "$T/dex" "$T/classes.jar" ) > "$T/java.log" 2>&1 & P3=$!
bad=0; wait $P1 || bad=1; wait $P2 || bad=1; wait $P3 || bad=1
grep -hvE "^ok: built|deprecat|^Note:|^warning: ignoring" "$T"/*.log || true
[ $bad = 0 ] || exit 1

# A release key only when it is named; otherwise a throwaway debug key of this checkout.
KEY=${BLOODY_KEYSTORE:-}; PASS=${BLOODY_KEY_FILE:-}
if [ -z "$KEY" ] || [ -z "$PASS" ]; then
  KEY=$ROOT/.cache/debug.jks; PASS=$ROOT/.cache/debug.pass; echo "signing with a debug key"
  if [ ! -f "$KEY" ]; then mkdir -p "$ROOT/.cache"; echo debugdebug > "$PASS"; "$JDK/bin/keytool" -genkeypair -keystore "$KEY" -storepass:file "$PASS" -alias bloody -keyalg EC -groupname secp256r1 -validity 10000 -dname CN=debug 2>/dev/null; fi
fi
for abi in arm64 armv7 ${EMULATOR:+x86_64}; do
  (cd "$T/dex" && zip -q "$T/$abi.apk" classes*.dex); (cd "$T/$abi" && zip -q -0 -r "$T/$abi.apk" lib)
  "$TOOLS/zipalign" -f -P 16 4 "$T/$abi.apk" "$T/$abi-aligned.apk"
  out=$O/bloody-$A-$VERSION_NAME-$abi.apk
  "$TOOLS/apksigner" sign --ks "$KEY" --ks-pass "file:$PASS" --v1-signing-enabled false --v4-signing-enabled false --out "$out" "$T/$abi-aligned.apk"
  "$TOOLS/apksigner" verify --min-sdk-version 29 "$out"
  echo "$(( $(stat -c %s "$out") / 1024 )) KB  $out"
done
