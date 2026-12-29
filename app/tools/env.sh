# Tools shared by the scripts. BLOOD_ENV may point to a script that puts clang on the PATH.
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
NDK=${ANDROID_NDK_HOME:-$SDK/ndk/30.0.16248370}
export ANDROID_HOME=$SDK ANDROID_NDK_HOME=$NDK
NDKBIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
TOOLS=$SDK/build-tools/36.0.0
PLATFORM=$SDK/platforms/android-36/android.jar
JDK=${JAVA_HOME:-$SDK/jdk}
export JAVA_HOME=$JDK PATH=$JDK/bin:$PATH
BLOOD_VERSION=0.0.26
BLOOD=${BLOOD:-$HOME/.blood/toolchains/v$BLOOD_VERSION/blood}
if [ -n "${BLOOD_ENV:-}" ]; then . "$BLOOD_ENV"; fi
# Always the NDK compiler: system Clang 23.1.5 miscompiles some loops.
export BLOOD_CC=$NDKBIN/clang
export BLOOD_WASM_LD=${BLOOD_WASM_LD:-$NDKBIN/wasm-ld}

# wasm2c, for the 32-bit builds.
WABT_VERSION=1.0.42
WABT=$ROOT/.cache/wabt-$WABT_VERSION
if [ ! -x "$WABT/bin/wasm2c" ]; then
  mkdir -p "$ROOT/.cache"
  curl -fsSL "https://github.com/WebAssembly/wabt/releases/download/$WABT_VERSION/wabt-$WABT_VERSION-linux-x64.tar.gz" -o "$ROOT/.cache/wabt.tgz"
  echo "84895407a6bbb80e918f33b16b2fb2206021c150b6bc9ff6f761263a745ab131  $ROOT/.cache/wabt.tgz" | sha256sum -c --quiet
  tar xzf "$ROOT/.cache/wabt.tgz" -C "$ROOT/.cache"; rm "$ROOT/.cache/wabt.tgz"
fi
WASM_C="$WABT/share/wabt/wasm2c"

# core_wasm APP DIR: DIR/blood_core_wasm.{c,h} from the Blood core.
core_wasm() {
  (cd "$ROOT/core" && BLOOD_CPU=-mno-simd128 nice "$BLOOD" build "$1" --emit cdylib --target wasm32-unknown --opt "${CORE_OPT:-3}" -o "$2/core.wasm")
  env -u LD_LIBRARY_PATH "$WABT/bin/wasm2c" "$2/core.wasm" -n core -o "$2/blood_core_wasm.c"
}
WASM_FLAGS="-DWASM_RT_MEMCHECK_BOUNDS_CHECK=1 -I$WABT/include -I$WASM_C"
WASM_SOURCES="$WASM_C/wasm-rt-impl.c $WASM_C/wasm-rt-mem-impl.c $WASM_C/wasm-rt-exceptions-impl.c"
HOSTCC=${HOSTCC:-$BLOOD_CC}
