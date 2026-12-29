# Bloody Vacuum (Android)

Controls a Xiaomi H50 Pro through the relay of this repository. Android 10+, arm64 and armv7, English and Spanish.
Screens are plain Java; reading the state and map, choosing buttons and building requests are Blood (`core/`,
operations listed in `core/door.blood`). Pairing scans the QR code of `relay pair` with the app's own decoder
(`core/qr.blood`); the camera permission is asked only then, and typing the values works without it. No libraries. In the background there is only the job that asks for
news (`Notices.java`). `common/` and `tools/` come from Bloody Fran Suite.

```sh
tools/test.sh     # Blood tests, 64 vs 32 bit, QR pictures (needs qrencode and ImageMagick), app logic vs a fake relay
tools/build.sh    # APKs in out/, signed with a debug key unless BLOODY_KEYSTORE and BLOODY_KEY_FILE are set
```

Needs the Android SDK and NDK and Blood 0.0.26 (see `tools/env.sh`).

To try it without a robot: `python3 ../tests/fake_relay.py --host 0.0.0.0 --advertise ADDRESS` prints a pairing link.

`tools/emulator.sh` starts its own Android 10 emulator (emulator-5590) and `tools/shot.sh OUT.png` captures it; build for
it with `EMULATOR=1 tools/build.sh`.
