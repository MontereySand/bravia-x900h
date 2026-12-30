import io
import unittest
import xml.etree.ElementTree as ET
from zipfile import ZipFile

import verify_release as release
from verify_release import A, GAME, REMOTE


TILE = '''<activity android:name="{}" android:exported="true">
    <intent-filter><action android:name="android.intent.action.MAIN"/>
    <category android:name="android.intent.category.LEANBACK_LAUNCHER"/></intent-filter>
</activity>'''
REMOTE_MANIFEST = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="dev.tvworkbench.remote" android:versionCode="16" android:versionName="2.6">
    <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="37"/>
    <permission android:name="dev.tvworkbench.remote.SEND_APPS" android:protectionLevel="signature"/>
    <uses-permission android:name="dev.tvworkbench.remote.SEND_APPS"/>
    <queries>
        <package android:name="dev.tvworkbench.game"/>
        <intent><action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.HOME"/></intent>
        <intent><action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LEANBACK_LAUNCHER"/></intent>
        <intent><action android:name="android.media.tv.TvInputService"/></intent>
    </queries>
    <application android:allowBackup="false" android:usesCleartextTraffic="false">
        %s
        <service android:name="dev.tvworkbench.remote.RemoteService" android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter><action android:name="android.accessibilityservice.AccessibilityService"/></intent-filter>
            <meta-data android:name="android.accessibilityservice" android:resource="@xml/remote"/>
        </service>
    </application>
</manifest>''' % TILE.format('dev.tvworkbench.remote.Setup')
TABLE = '''  type xml id=0x04 entryCount=1
    resource 0x7f040000 xml/remote
      () (file) res/aB.xml type=XML
'''


class ReleaseTest(unittest.TestCase):
    def test_previous_release_only_needs_matching_identity_and_version(self):
        old = ET.Element('manifest', {'package': REMOTE, A + 'versionCode': '11'})
        cert = 'ab' * 32
        signer = f'Signer #1 certificate SHA-256 digest: {cert}\n'
        self.assertEqual(release.check_identity(old, REMOTE, signer, cert), 11)
        for package, output in ((GAME, signer), (REMOTE, signer * 2), (REMOTE, signer.replace(cert, '00' * 32))):
            with self.assertRaises(SystemExit):
                release.check_identity(old, package, output, cert)
        old.set(A + 'versionCode', '0')
        with self.assertRaises(SystemExit):
            release.check_identity(old, REMOTE, signer, cert)

    def test_remote_follows_packaged_service_resource(self):
        reference = release.check_manifest(ET.fromstring(REMOTE_MANIFEST), REMOTE)
        self.assertEqual(release.service_path(reference, TABLE), 'res/aB.xml')
        self.assertEqual(release.service_path('@ref/0x7f040000', TABLE), 'res/aB.xml')
        for ref, table in (('@xml/other', TABLE), ('@ref/0x7f040001', TABLE),
                           (reference, TABLE + '      (v29) (file) res/other.xml type=XML\n')):
            with self.assertRaises(SystemExit):
                release.service_path(ref, table)

    def test_remote_rejects_permission_component_and_version_drift(self):
        for old, new in (('"signature"', '"signature|privileged"'), ('"signature"', '"0x12"'),
                         ('SEND_APPS', 'OTHER'), ('BIND_ACCESSIBILITY_SERVICE', 'BIND_OTHER'),
                         ('remote.Setup', 'remote.Other'), ('"29"', '"26"'), ('"37"', '"36"'),
                         ('"16"', '"14"'), ('"2.6"', '"2.4"'), ('</service>', '</service><service/>'),
                         ('</manifest>', '<uses-permission android:name="android.permission.QUERY_ALL_PACKAGES"/></manifest>'),
                         ('</manifest>', '<uses-permission-sdk-23 android:name="android.permission.INTERNET"/></manifest>')):
            with self.subTest(change=new), self.assertRaises(SystemExit):
                release.check_manifest(ET.fromstring(REMOTE_MANIFEST.replace(old, new)), REMOTE)

    def test_remote_rejects_missing_or_broader_visibility(self):
        for old, new in (('dev.tvworkbench.game', 'other.app'), ('category.HOME', 'category.DEFAULT'),
                         ('android.media.tv.TvInputService', '*'),
                         ('</queries>', '<intent><action android:name="other"/></intent></queries>'),
                         ('</queries>', '</queries><queries><package android:name="other"/></queries>')):
            with self.subTest(change=new), self.assertRaisesRegex(SystemExit, 'visibility'):
                release.check_manifest(ET.fromstring(REMOTE_MANIFEST.replace(old, new)), REMOTE)

    def test_split_requirements(self):
        for old, new in (('<manifest ', '<manifest split="config.en" '),
                         ('<manifest ', '<manifest android:requiredSplitTypes="base__abi" '),
                         ('<manifest ', '<manifest android:isFeatureSplit="true" '),
                         ('<application ', '<application android:isSplitRequired="true" '),
                         ('</manifest>', '<uses-split android:name="other"/></manifest>'),
                         ('</application>', '<meta-data android:name="com.android.vending.splits.required" '
                                            'android:value="true"/></application>')):
            with self.subTest(change=new), self.assertRaisesRegex(SystemExit, 'split'):
                release.check_manifest(ET.fromstring(REMOTE_MANIFEST.replace(old, new)), REMOTE)

    def test_only_window_state_and_key_filtering(self):
        xml = ET.Element('accessibility-service', {A + 'accessibilityEventTypes': '0x00000020',
                                                   A + 'canRequestFilterKeyEvents': 'true',
                                                   A + 'canRetrieveWindowContent': 'false'})
        release.check_service_xml(xml)
        for key, value in (('accessibilityEventTypes', '0x21'), ('canRequestFilterKeyEvents', 'false'),
                           ('canRetrieveWindowContent', 'true'), ('canTakeScreenshot', 'true')):
            with self.subTest(key=key), self.assertRaises(SystemExit):
                release.check_service_xml(ET.Element(xml.tag, {**xml.attrib, A + key: value}))

    def test_only_shelf_is_open_to_other_apps(self):
        root = ET.fromstring(REMOTE_MANIFEST)
        root.set('package', GAME)
        root.set(A + 'versionCode', '32')
        root.set(A + 'versionName', '2.17')
        root.find('uses-sdk').set(A + 'minSdkVersion', '26')
        queries = root.find('queries')
        queries.clear()
        for package in (REMOTE, 'dev.tvworkbench.home'):
            ET.SubElement(queries, 'package', {A + 'name': package})
        root.remove(root.find('uses-permission'))
        root.find('permission').set(A + 'name', GAME + '.PLAY')
        app = root.find('application')
        app.remove(app.find('service'))
        app.find('activity').set(A + 'name', GAME + '.ShelfActivity')
        protected = ET.SubElement(app, 'activity', {A + 'name': GAME + '.GameActivity',
            A + 'exported': 'true', A + 'permission': GAME + '.PLAY'})
        release.check_manifest(root, GAME)
        for attr, wrong in (('versionName', '2.9'), ('versionCode', '20'), ('versionCodeMajor', '1')):
            changed = ET.fromstring(ET.tostring(root))
            changed.set(A + attr, wrong)
            with self.subTest(attr=attr), self.assertRaisesRegex(SystemExit, '2.17'):
                release.check_manifest(changed, GAME)
        ET.SubElement(queries, 'package', {A + 'name': 'dev.tvworkbench.home.preview'})
        with self.assertRaisesRegex(SystemExit, 'visibility'):
            release.check_manifest(root, GAME)
        queries.remove(queries[-1])
        del protected.attrib[A + 'permission']
        with self.assertRaises(SystemExit):
            release.check_manifest(root, GAME)

    def test_arm_libraries_must_match_directory_not_just_filename(self):
        def header(bits, machine):
            return b'\x7fELF' + bytes((bits, 1, 1)) + bytes(9) + bytes((3, 0, machine, 0)) + bytes(44)

        def check(arm, arm64, game=None):
            with ZipFile(io.BytesIO(), 'w') as apk:
                entries = {'AndroidManifest.xml', 'classes.dex', 'resources.arsc',
                           'kotlin/concurrent/atomics/atomics.kotlin_builtins'}
                for path in entries | release.GAME_NOTICES:
                    apk.writestr(path, b'fixture')
                apk.writestr('lib/armeabi-v7a/libhandheld.so', arm)
                if arm64 is not None:
                    apk.writestr('lib/arm64-v8a/libhandheld.so', arm64)
                if game:
                    apk.writestr(game, b'fixture')
                release.check_contents(apk, GAME)

        arm, arm64 = header(1, 40), header(2, 183)
        check(arm, arm64)
        for name in ('assets/fixture.GbC', 'assets/library.zip', 'assets/opaque.dat',
                     'META-INF/version-control-info.textproto'):
            with self.assertRaisesRegex(SystemExit, 'unexpected APK entry'):
                check(arm, arm64, name)
        for pair in ((arm64, arm), (arm, None), (arm[:20], arm64), (header(1, 3), arm64), (arm, header(2, 62))):
            with self.assertRaises(SystemExit):
                check(*pair)


if __name__ == '__main__':
    unittest.main()
