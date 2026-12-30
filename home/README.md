# Home for the X900H

This is a separate Android TV launcher, based on [Gathin’s CleanYourTV launcher](https://github.com/Gathin23/cleanyourtv/tree/e48b61303a96f5b1af30b9b879355d3d8863c72a). This source is based on Home 3.8.8-local (52). Android installs it as `dev.tvworkbench.home`; it does not update or import any other launcher’s settings.

- The Home clock shows the time in a large face. It is separate from the optional idle clock and from Sony’s screen-off policy.
- Use the D-pad to move and tap OK to launch. Hold OK on a tile for move or removal options; removal hides a shortcut, not its app.
- Tap the grid button for **App library**. Tap cards individually to pin or unpin; focus advances so the next tap can pin the next app. Hold OK on the grid button to switch between four and five columns when the app count allows it; a full row may lock the width. Changes apply without restarting Home.
- The grid uses installed app icons or neutral utility glyphs; no commercial logos ship in the app. The shelf and remote helper are separate installs. Neither is required.

Try the Home tile without replacing your current launcher. See [Try Home after CleanMyTV and switch back](../docs/after-cleanmytv.md) before changing the default. The normal grid does not need Accessibility, location, or a secure-settings grant. Leave the upstream opt-in helpers off; the stock Settings, input picker and remote are independent of this launcher. Without a location grant Home may not show the Wi-Fi network name.

## Build and sign locally

Use JDK 25, an Android SDK with `platforms;android-37.0`, `build-tools;36.0.0` and `platform-tools`, and set `JAVA_HOME` and `ANDROID_HOME`. Run from `home/`. The wrapper verifies Gradle 9.5.1; AGP is 9.2.0. No TV, other project or profile export is needed.

```sh
./gradlew :app:assembleRelease

# Once: create and keep a release keystore outside the checkout; enter passwords when prompted.
KEYSTORE="$HOME/tvworkbench-release.p12"
keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 \
  -alias tvworkbench -keyalg RSA -keysize 3072 -validity 3650

# Every build: sign the unsigned release and inspect its signer.
APKSIGNER="$ANDROID_HOME/build-tools/36.0.0/apksigner"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-key-alias tvworkbench \
  --out app/build/outputs/apk/release/home-release.apk \
  app/build/outputs/apk/release/app-release-unsigned.apk
"$APKSIGNER" verify --verbose --print-certs app/build/outputs/apk/release/home-release.apk
```

Re-use the same release signer for updates and for any companion features requiring a shared signer. Do not distribute or install a debug-signed APK as a release. Keep the included licenses with redistributed builds. The [upstream MIT notice](LICENSE), [Outfit font notice](FONT-LICENSE-OFL.txt), [Phosphor icon notice](app/src/main/assets/phosphor-icons-LICENSE.txt) and [Gradle license](gradle/LICENSE) ship with this source.

## Disposable Android TV guest

For an ordinary tile smoke check, use `./gradlew :app:assembleDebug`, install `app/build/outputs/apk/debug/app-debug.apk` on a disposable guest and open **Home** through the TV’s app list. Alternatively start its explicit component with `adb -s "${GUEST:?select the emulator}" shell am start -n dev.tvworkbench.home/com.gathin.tvhome.MainActivity`. Do not grant privileges or change HOME to run the tests below. Return to stock Home by pressing HOME.

```sh
./gradlew :app:testDebugUnitTest \
  --tests '*GridNavigationTest' --tests '*DockSlotsTest' --tests '*MotionTest' \
  --tests '*LibraryAppsTest' --tests '*LibraryLoadsTest' --tests '*TileFitTest'

# On an isolated English (US) Android TV guest at 1920×1080, keep stock as HOME.
case "${GUEST:?set GUEST to an emulator serial}" in emulator-*) ;; *) exit 1;; esac
./gradlew -Ppreview :app:assembleDebug :app:assembleDebugAndroidTest
adb -s "$GUEST" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$GUEST" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# Optional fixtures for tests that drive the real installed-app Library, and for demo frames.
FIXTURES=$(mktemp -d)
bash app/src/androidTest/fixtures/build.sh "$FIXTURES"
for apk in "$FIXTURES"/fixture.demo.*.apk; do adb -s "$GUEST" install "$apk"; done

# Run one method at a time; only the disposable preview profile may be reset.
adb -s "$GUEST" shell pm clear dev.tvworkbench.home.preview
adb -s "$GUEST" shell am instrument -w \
  -e class 'com.gathin.tvhome.PopupConfirmTest#rapidLibraryTapsKeepTheNewWidthWhenTheCountPassesFive' \
  dev.tvworkbench.home.preview.test/androidx.test.runner.AndroidJUnitRunner
```

Substitute `completeRowsChooseAndLockColumnsButAnIncompleteRowStillToggles`, `separateOkTapsPinToTheRightThenLeftWithoutUnpinningTheLastCard`, `homeRemovalFadesOnceAndNeverDrawsUnreadyOrTravelingTiles`, `homeClockShowsOnlyTimeWithRaisedColonAndLeavesTheIdleClockAlone`, `appNamesMatchAcrossHomeAndLibrary` or `neutralRemoteHasShortUpperSpeakerSlits`. Reset the preview profile before each method. The tests refuse to run on `dev.tvworkbench.home`.

To capture real UI frames with only the fictional tiles, use `capturePublicHomeAndLibrary` with the fixtures installed. Before clearing the profile again, copy out the unmodified PNGs and inspect them:

```sh
adb -s "$GUEST" exec-out run-as dev.tvworkbench.home.preview cat cache/public-home.png > public-home.png
adb -s "$GUEST" exec-out run-as dev.tvworkbench.home.preview cat cache/public-library.png > public-library.png
```

Keep generated APKs and temporary captures out of the source tree. Guest results are not evidence of physical HOME routing, HDMI, audio, standby or recovery on an X900H.
