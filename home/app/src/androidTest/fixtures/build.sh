#!/usr/bin/env bash
# Build unbranded, code-free tiles for the disposable guest. Never installs anything.
set -euo pipefail
out=${1:?usage: bash build.sh OUTPUT_DIRECTORY}
sdk=${ANDROID_HOME:?set ANDROID_HOME to the Android SDK directory}
tools="$sdk/build-tools/${BUILD_TOOLS_VERSION:-36.0.0}"
platform="$sdk/platforms/android-37.0/android.jar"
key=${DEBUG_KEYSTORE:-"$HOME/.android/debug.keystore"}
[ -f "$key" ] || { echo 'Build the debug Home APK first to create a local debug keystore.' >&2; exit 1; }
mkdir -p "$out"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/res/drawable"

while IFS='|' read -r id label plate glyph; do
    pkg="fixture.demo.$id"
    cat > "$work/AndroidManifest.xml" <<EOF
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg">
    <uses-feature android:name="android.hardware.touchscreen" android:required="false" />
    <application android:hasCode="false" android:allowBackup="false" android:icon="@drawable/fixture_icon"
        android:label="$label" android:theme="@android:style/Theme.Material.NoActionBar">
        <activity android:name="android.app.Activity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF
    cat > "$work/res/drawable/fixture_icon.xml" <<EOF
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">
    <path android:fillColor="$plate" android:pathData="M9,0H55Q64,0 64,9V55Q64,64 55,64H9Q0,64 0,55V9Q0,0 9,0Z" />
    <path android:fillColor="#F4F7FF" android:fillType="evenOdd" android:pathData="$glyph" />
</vector>
EOF
    "$tools/aapt2" compile --dir "$work/res" -o "$work/resources.zip"
    "$tools/aapt2" link -I "$platform" --manifest "$work/AndroidManifest.xml" \
        --min-sdk-version 26 --target-sdk-version 34 -o "$work/unsigned.apk" "$work/resources.zip"
    "$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"
    "$tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android \
        --out "$out/$pkg.apk" "$work/aligned.apk"
done <<'EOF'
aurora|Aurora Radio|#6736B2|M11,28H17V36H11Z M21,20H27V44H21Z M29,13H35V51H29Z M37,20H43V44H37Z M47,25H53V39H47Z
cloud|Cloud Cinema|#265B86|M22,15L48,32L22,49Z
daylight|Daylight Photos|#AD4D58|M10,46L24,25L34,37L42,27L54,46Z M42,18a4,4 0,1 1,8 0a4,4 0,1 1,-8 0Z
evening|Evening News|#146B65|M15,15H49V20H15Z M15,27H49V31H15Z M15,36H49V40H15Z M15,45H39V49H15Z
field|Field Notes|#3D733C|M15,14H49V48H15Z M22,21V26H42V21Z M22,31V36H38V31Z
moon|Moon Calendar|#414A82|M40,14a20,20 0,1 0,11 30a18,18 0,0 1,-11 -30Z
orbit|Orbit Player|#69367B|M49,32a17,17 0,1 1,-34 0a17,17 0,1 1,34 0Z M29,22V42L42,32Z
trail|Trail Weather|#984D30|M12,46L32,16L52,46Z M27,36H37L32,28Z
EOF
