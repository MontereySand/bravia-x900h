# Optional TV companions

| App | Public package | Build in this tree |
| --- | --- | --- |
| [Game Boy shelf](game/README.md) | `dev.tvworkbench.game` | 2.17 (32) |
| [TV Remote](remote/README.md) | `dev.tvworkbench.remote` | 2.6 (16) |

Both are ordinary app tiles. Neither is needed to try Home or keep your current launcher. These package IDs are separate installs, not updates for private builds. Android won't carry their settings, cartridge copies or saves across. There are no APKs, ROMs, BIOS files, private libraries or bundled game artwork here.

## Build and check locally

Work in a clean copy outside the review tree. Use JDK 25, Python 3.9+, `curl`, and an Android SDK with `platforms;android-37.0`, `build-tools;36.0.0`, `platform-tools` and `cmdline-tools;latest`. For the shelf also install `ndk;28.2.13676358` and `cmake;3.31.6`. Set `JAVA_HOME` and `ANDROID_HOME`. The wrapper checks the Gradle 9.4.1 distribution; the build uses AGP 9.2.0. Setup and the first build need network access.

From the disposable copy's `tv/` directory:

```sh
set -eu
: "${JAVA_HOME:?set JAVA_HOME}" "${ANDROID_HOME:?set ANDROID_HOME}"
WORK=$(mktemp -d)
curl -fL https://codeload.github.com/libretro/mgba/tar.gz/0756cfb071bf1031b60777cfa02efa360a015c32 \
  -o "$WORK/mgba.tar.gz"
python3 game/prepare_source.py "$WORK/mgba.tar.gz"
sh gradlew :game:testDebugUnitTest :game:assembleRelease
sh gradlew :remote:testDebugUnitTest :remote:assembleRelease
python3 -B -m unittest test_verify_release
(cd game && python3 -B -m unittest test_pack_library)
```

For Remote alone, skip the download, preparation, shelf Gradle tasks and packer test. Don't use a different mGBA archive if either hash fails. Generated native source and build output stay in the disposable copy. The shelf APK builds `libhandheld.so` for `armeabi-v7a` and `arm64-v8a`; Android's reported ABI, not the TV's marketed CPU, tells you what it can run.

### Guest checks

Use a disposable Android TV emulator with no accounts or library. The Kotlin tests cover save integrity, held controls, art budgeting, Apps key pairing and wake policy. For a focused instrumented guest run, generate the original Orbit diagnostics **only in the disposable copy**; output goes to `game/src/debug/assets`, never `main` or the release APK:

```sh
python3 game/probe/make.py
sh gradlew :game:assembleDebug :game:assembleDebugAndroidTest
: "${GUEST:?select the authorized disposable guest}"
adb -s "$GUEST" install game/build/outputs/apk/debug/game-debug.apk
adb -s "$GUEST" install game/build/outputs/apk/androidTest/debug/game-debug-androidTest.apk
adb -s "$GUEST" shell am instrument -w \
  -e class 'dev.tvworkbench.game.CartridgeTest#shelfHoldIgnoresBackUntilRestoredAndAllowsPauseAndReinsert,dev.tvworkbench.game.CartridgeTest#artworkUsesMeasuredCapsAndKeepsOriginalSmallSources' \
  dev.tvworkbench.game.test/androidx.test.runner.AndroidJUnitRunner
```

Use the guest matching your ABI; on compatible guests, repeat for 32-bit Android. Never sign a release with the debug key or distribute the generated fixtures and captures. Accessibility, a physical Sony Apps key and actual standby still need their own checks.

## Sign and verify the release

Unsigned output is `game/build/outputs/apk/release/game-release-unsigned.apk` or `remote/build/outputs/apk/release/remote-release-unsigned.apk`. Keep the keystore, credentials, public certificate record and APK outputs outside this checkout. Only for a new signing identity, use a new private keystore path and run `keytool -genkeypair -keystore "$KEYSTORE" -alias release -keyalg RSA -keysize 3072 -validity 10000`. Save the SHA-256 fingerprint independently, for example from `keytool -list -v -keystore "$KEYSTORE" -alias release`. Never put the password in a command or report.

Set `VARIANT` to `game` or `remote`, `KEYSTORE` to your private key file, `APK` to a new output path and `CERT_SHA256` to the recorded fingerprint. Use the **same signer** for the shelf and any cooperating Home or Remote build. Sign and check before any installation:

```sh
: "${VARIANT:?game or remote}" "${KEYSTORE:?}" "${APK:?}" "${CERT_SHA256:?}"
TOOLS="$ANDROID_HOME/build-tools/36.0.0"
RAW="$VARIANT/build/outputs/apk/release/$VARIANT-release-unsigned.apk"
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias release --out "$APK" "$RAW"
python3 verify_release.py --variant "$VARIANT" --certificate "$CERT_SHA256" "$APK"
```

The verifier checks the expected package, version, signer, alignment, manifest and ZIP entries, including both native ABIs for the shelf. Add `--after "$PRIOR_APK"` when comparing with an earlier signed release for the same public package. Stop on a mismatch or when Android reports a conflicting signer; do not uninstall or clear data to force an update. A later release needs a higher version code and its matching verifier expectations.

To try a verified APK on an authorized set, use CleanMyTV's **Install an app**, or explicitly select the authorized TV and use `adb -s "${TV:?select the authorized TV}" install "$APK"` for a first install. Open the tile before changing features. The app guides below describe what to leave alone and how to undo setup.

## Notices

The [shelf notice](game/src/main/assets/licenses/NOTICE.txt) identifies the GPLv3 Slot-derived frontend and MPL-2.0 mGBA core, plus the native notices. The pinned source, source manifest, preparation script and CMake patches comprise the documented core build recipe. If distributing a shelf build, provide the corresponding GPLv3 frontend source and build scripts and make the matching MPL-2.0 core source and modifications available under their terms. Keep the [Gradle wrapper license](gradle/wrapper/LICENSE) and [notice](gradle/wrapper/NOTICE). Original Remote and TV tooling follow the [project license](../LICENSE); this does not relicense the shelf frontend or the native core.
