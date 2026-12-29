#!/usr/bin/env bash
# test.sh: Blood tests, then core/samples.txt through the 64-bit and the 32-bit core, which must answer the same.
# Each line of samples.txt is `OP|input`; an input `hex:...` is a binary request (see host.c).
# Then pictures of QR codes (test/qr_images.py, needs qrencode and ImageMagick) through both cores.
# Then test/HostTest.java runs the app's logic on the PC against ../tests/fake_relay.py.
# test/HostileTest.java runs it again against test/hostile_relay.py.
set -euo pipefail
. "$(dirname "$0")/env.sh"; A=vacuum; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; J=$ROOT/common/jni
# The same optimization as the released core.
CORE_OPT=3; . "$ROOT/app.conf"
# Independent steps run at the same time.
(cd "$ROOT/core" && nice "$BLOOD" test) > "$T/test.log" 2>&1 & P1=$!
( (cd "$ROOT/core" && nice "$BLOOD" build "$A" --emit cdylib --opt "$CORE_OPT" --emit-header "$T/blood_core.h" -o "$T/libcore.so")
  "$HOSTCC" -O1 -Wall -Werror -I"$T" -I"$J" "$J/host.c" "$J/core_direct.c" -L"$T" -lcore -Wl,-rpath,"$T" -o "$T/direct"
) > "$T/direct.log" 2>&1 & P2=$!
( core_wasm "$A" "$T"
  "$HOSTCC" -O1 $WASM_FLAGS -I"$T" -I"$J" "$J/host.c" "$J/core_wasm.c" "$T/blood_core_wasm.c" $WASM_SOURCES -lm -lpthread -o "$T/wasm"
) > "$T/wasm.log" 2>&1 & P3=$!
QR=; if command -v qrencode > /dev/null && command -v magick > /dev/null; then QR=1; fi
( if [ "$QR" ]; then nice python3 "$ROOT/test/qr_images.py" "$T/qr"; fi ) > "$T/qr.log" 2>&1 & P4=$!
bad=0
wait $P4 || bad=1
wait $P1 || bad=1; wait $P2 || bad=1; wait $P3 || bad=1
grep -hvE "^(query-v2|ok: built)" "$T"/*.log || true
[ $bad = 0 ] || exit 1
for op in $(cut -d'|' -f1 "$ROOT/core/samples.txt" | sort -un); do
  grep "^$op|" "$ROOT/core/samples.txt" | cut -d'|' -f2- > "$T/in"
  "$T/direct" "$op" < "$T/in" > "$T/a"; "$T/wasm" "$op" < "$T/in" > "$T/b"
  diff "$T/a" "$T/b" || { echo "$A: 64 and 32-bit differ (op $op)"; exit 1; }
  if [ "${SHOW:-}" ]; then cat "$T/a"; fi
done
if [ "$QR" ]; then
  "$T/direct" 14 < "$T/qr/list" > "$T/a" & Q1=$!
  "$T/wasm" 14 < "$T/qr/list" > "$T/b" & Q2=$!
  wait $Q1; wait $Q2
  cmp "$T/a" "$T/b" || { echo "$A: 64 and 32-bit differ on the QR pictures"; exit 1; }
  python3 "$ROOT/test/qr_check.py" "$T/qr" "$T/a"
else
  echo "qr: pictures not tried, qrencode or ImageMagick is missing"
fi
# The same core behind the same JNI bridge, for the PC's Java.
"$HOSTCC" -shared -fPIC -O2 -I"$T" -I"$J" -I"$JDK/include" -I"$JDK/include/linux" "$J/bridge.c" "$J/core_direct.c" -L"$T" -lcore -Wl,-rpath,"$T" -o "$T/libbridge.so"
P=$ROOT/java/ar/fran/bloody/vacuum
"$JDK/bin/javac" -nowarn -d "$T/java" "$ROOT/common/java/ar/fran/bloody/NativeCore.java" "$P"/{Core,State,Relay,MapData,Session,Draft}.java "$ROOT/test/HostTest.java" "$ROOT/test/HostileTest.java"
python3 "$ROOT/../tests/fake_relay.py" --port 0 > "$T/link" & FAKE=$!
trap 'kill $FAKE 2>/dev/null; rm -rf "$T"' EXIT
for _ in $(seq 50); do [ -s "$T/link" ] && break; sleep 0.1; done
mkdir -p "$T/cache" "$ROOT/out"
timeout 120 "$JDK/bin/java" -Djava.library.path="$T" -cp "$T/java" ar.fran.bloody.vacuum.HostTest "$(head -1 "$T/link")" "$T/cache" "$ROOT/out/map-preview.png"
# The same against a broken and hostile relay. STRICT=1 also fails on the problems it already knows about.
python3 "$ROOT/test/hostile_relay.py" > "$T/hostile" & BAD=$!
trap 'kill $FAKE $BAD 2>/dev/null; rm -rf "$T"' EXIT
for _ in $(seq 50); do [ -s "$T/hostile" ] && break; sleep 0.1; done
timeout 120 "$JDK/bin/java" -Djava.library.path="$T" -cp "$T/java" ar.fran.bloody.vacuum.HostileTest "$(head -1 "$T/hostile")" "$T/hostile-cache"
echo "$A: ok, $(wc -l < "$ROOT/core/samples.txt") samples match in 64 and 32 bits"
