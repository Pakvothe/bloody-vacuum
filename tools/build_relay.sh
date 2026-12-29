#!/usr/bin/env bash
# Builds out/relay (and out/reltool for the tests) with the pinned Blood and the NDK clang.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
BLOOD=${BLOOD:-$HOME/.blood/toolchains/v0.0.26/blood}
# Never the system clang: it miscompiles some loops.
export BLOOD_CC=${BLOOD_CC:-${ANDROID_NDK_HOME:-$HOME/Android/Sdk/ndk/30.0.16248370}/toolchains/llvm/prebuilt/linux-x86_64/bin/clang}
mkdir -p "$ROOT/out"
cd "$ROOT/relay"
"$BLOOD" build relay.main -o ../out/relay
"$BLOOD" build relay.tool.main -o ../out/reltool
