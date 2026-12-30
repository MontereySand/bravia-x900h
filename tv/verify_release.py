"""Check our final, signed TV APK before transfer. Does not sign, install or contact a TV."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile

GAME = 'dev.tvworkbench.game'
REMOTE = 'dev.tvworkbench.remote'
PACKAGES = {'game': GAME, 'remote': REMOTE}
VERSIONS = {GAME: ('2.17', '32'), REMOTE: ('2.6', '16')}
A = '{http://schemas.android.com/apk/res/android}'
NATIVE = {'lib/armeabi-v7a/libhandheld.so', 'lib/arm64-v8a/libhandheld.so'}
GAME_NOTICES = {'assets/licenses/' + name + '.txt'
                for name in ('NOTICE', 'inih', 'libretro', 'mgba', 'slot-gpl3')}
BASE_FILES = {'AndroidManifest.xml', 'resources.arsc', 'classes.dex',
              'META-INF/com/android/build/gradle/app-metadata.properties'}
APK_FILES = re.compile(r'(?:classes[2-9]\d*\.dex|classes1\d+\.dex|res/(?:[\w-]+/)*[\w.-]+\.xml|'
                       r'kotlin/(?:[a-z]+/)*[a-z]+\.kotlin_builtins|'
                       r'META-INF/(?:MANIFEST\.MF|[A-Z0-9_-]{1,8}\.(?:SF|RSA|DSA|EC)|'
                       r'kotlin-stdlib(?:-jdk[78])?\.kotlin_module))')


def require(ok, message):
    if not ok:
        raise SystemExit('Rejected: ' + message)


def check_identity(root, package, output, certificate):
    signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: (\w+)$', output, re.M)
    require(signers == [certificate], 'signer is not the expected single certificate')
    require('CN=Android Debug' not in output, 'Android debug certificate')
    require(root.get('package') == package, 'wrong package')
    code = int(root.get(A + 'versionCode', '0'))
    major = int(root.get(A + 'versionCodeMajor', '0'))
    require(0 < code < 2**31 and 0 <= major < 2**31, 'invalid version code')
    return (major << 32) | code


def flag(value, name, number):
    return value in (name, str(number)) or re.fullmatch(f'0x0*{number:x}', value or '')


def remote_resource(root, app):
    queries = root.findall('queries')
    require(len(queries) == 1 and len(queries[0]) == 4 and
            [p.get(A + 'name') for p in queries[0].findall('package')] == [GAME],
            'unexpected package visibility')
    main = ('action', 'android.intent.action.MAIN')
    intents = {tuple(sorted((e.tag, e.get(A + 'name', '')) for e in intent))
               for intent in queries[0].findall('intent')}
    require(intents == {(main, ('category', 'android.intent.category.HOME')),
                        (main, ('category', 'android.intent.category.LEANBACK_LAUNCHER')),
                        (('action', 'android.media.tv.TvInputService'),)},
            'unexpected TV intent visibility')
    declared = root.findall('permission')
    require(len(declared) == 1 and declared[0].get(A + 'name') == REMOTE + '.SEND_APPS' and
            flag(declared[0].get(A + 'protectionLevel'), 'signature', 2), 'SEND_APPS must be signature-only')
    services = app.findall('service')
    require(len(services) == 1, 'expected one accessibility service')
    service = services[0]
    require(service.get(A + 'name') == REMOTE + '.RemoteService' and service.get(A + 'exported') == 'true' and
            service.get(A + 'permission') == 'android.permission.BIND_ACCESSIBILITY_SERVICE',
            'unexpected accessibility service or binding permission')
    filters = service.findall('intent-filter')
    require(len(filters) == 1 and len(filters[0]) == 1 and filters[0][0].tag == 'action' and
            filters[0][0].get(A + 'name') == 'android.accessibilityservice.AccessibilityService',
            'unexpected accessibility service filter')
    metadata = service.findall('meta-data')
    require(len(metadata) == 1 and metadata[0].get(A + 'name') == 'android.accessibilityservice' and
            metadata[0].get(A + 'resource') and A + 'value' not in metadata[0].attrib,
            'missing accessibility service XML')
    return metadata[0].get(A + 'resource')


def service_path(reference, resources):
    # Release resource shrinking can rename the ZIP entry. Follow the compiled table,
    # and reject alternate configurations rather than verifying just the default.
    paths = []
    selected = False
    for line in resources.splitlines():
        line = line.strip()
        if line.startswith(('resource ', 'type ', 'Package ')):
            match = re.fullmatch(r'resource (0x[0-9a-fA-F]+) xml/remote(?: .*)?', line)
            selected = match is not None
            if selected:
                ident = match.group(1)
                require(reference in ('@xml/remote', '@' + ident, '@ref/' + ident),
                        'wrong accessibility service XML reference')
        elif selected and line:
            entry = re.fullmatch(r'\(\) \(file\) (res/\S+\.xml)(?: .*)?', line)
            require(entry, 'unexpected accessibility XML configuration')
            paths.append(entry.group(1))
    require(len(paths) == 1, 'expected one packaged accessibility XML')
    return paths[0]


def check_service_xml(xml):
    allowed = {A + key for key in ('description', 'settingsActivity', 'accessibilityFeedbackType',
                                   'accessibilityEventTypes', 'canRequestFilterKeyEvents', 'canRetrieveWindowContent')}
    require(xml.tag == 'accessibility-service' and not len(xml) and xml.attrib.keys() <= allowed and
            flag(xml.get(A + 'accessibilityEventTypes'), 'typeWindowStateChanged', 32) and
            xml.get(A + 'canRequestFilterKeyEvents') == 'true' and xml.get(A + 'canRetrieveWindowContent') == 'false',
            'unexpected accessibility events or capabilities')


def check_manifest(root, package):
    version, code = VERSIONS[package]
    require(root.get(A + 'versionName') == version and root.get(A + 'versionCode') == code and
            root.get(A + 'versionCodeMajor', '0') == '0', f'expected {package} {version} ({code})')
    sdk_tag = root.find('uses-sdk')
    minimum = '29' if package == REMOTE else '26'
    require(sdk_tag is not None and sdk_tag.get(A + 'minSdkVersion') == minimum and
            sdk_tag.get(A + 'targetSdkVersion') == '37', 'SDK range changed')
    app = root.find('application')
    require(app is not None, 'missing application')
    require('split' not in root.attrib and 'configForSplit' not in root.attrib and A + 'configForSplit' not in root.attrib and
            root.get(A + 'isFeatureSplit', 'false') == 'false' and root.find('uses-split') is None and
            all(tag.get(A + 'isSplitRequired', 'false') == 'false' and A + 'requiredSplitTypes' not in tag.attrib
                for tag in (root, app)) and
            all(m.get(A + 'value') == 'false' for m in app.findall('meta-data')
                if m.get(A + 'name') == 'com.android.vending.splits.required'), 'split or split-required APK')
    for key in ('debuggable', 'testOnly', 'allowBackup', 'usesCleartextTraffic'):
        default = 'true' if key in ('allowBackup', 'usesCleartextTraffic') else 'false'
        require(app.get(A + key, default) == 'false', key)
    require((package == REMOTE or app.find('service') is None) and
            not any(child.tag in ('receiver', 'activity-alias', 'profileable') for child in app),
            'unexpected component or profiling')
    require(not any(p.get(A + 'exported') != 'false' for p in app.findall('provider')), 'exported content provider')
    expected = {REMOTE + '.SEND_APPS'} if package == REMOTE else set()
    permissions = {p.get(A + 'name') for p in root if p.tag.startswith('uses-permission')}
    require(permissions == expected, f'unexpected permissions: {permissions ^ expected}')
    activities = app.findall('activity')
    require(len(activities) == (2 if package == GAME else 1) and
            all(a.get(A + 'exported') == 'true' for a in activities), 'unexpected activities')
    entry = GAME + '.ShelfActivity' if package == GAME else REMOTE + '.Setup'
    tile = next((a for a in activities if a.get(A + 'name') == entry), None)
    require(tile is not None and tile.get(A + 'permission') is None, 'missing TV tile')
    filters = tile.findall('intent-filter')
    require(len(filters) == 1 and
            {(e.tag, e.get(A + 'name')) for e in filters[0]} == {
                ('action', 'android.intent.action.MAIN'), ('category', 'android.intent.category.LEANBACK_LAUNCHER')},
            'expected an ordinary TV tile only')
    if package == REMOTE:
        return remote_resource(root, app)
    activity = next(a for a in activities if a is not tile)
    declared = root.findall('permission')
    require(activity.get(A + 'name') == GAME + '.GameActivity' and not activity.findall('intent-filter') and
            activity.get(A + 'permission') == GAME + '.PLAY' and len(declared) == 1 and
            declared[0].get(A + 'name') == GAME + '.PLAY' and
            flag(declared[0].get(A + 'protectionLevel'), 'signature', 2), 'game must be signature-only')
    queries = root.findall('queries')
    require(len(queries) == 1 and len(queries[0]) == 2 and
            {p.get(A + 'name') for p in queries[0].findall('package')} == {REMOTE, 'dev.tvworkbench.home'},
            'unexpected game package visibility')


def check_contents(apk, package):
    names = apk.namelist()
    paths = set(names)
    require(len(paths) == len(names), 'duplicate APK entry')
    app_files = NATIVE | GAME_NOTICES if package == GAME else set()
    require({'AndroidManifest.xml', 'classes.dex', 'resources.arsc'} | app_files <= paths, 'missing APK entry')
    for name in names:
        require(name in BASE_FILES or name in app_files or APK_FILES.fullmatch(name),
                f'unexpected APK entry: {name}')
        if name.startswith('res/'):
            with apk.open(name) as stream:
                require(stream.read(4) == b'\x03\x00\x08\x00', f'expected compiled XML: {name}')
    if package == GAME:
        for abi, elf_class, machine, size in (('armeabi-v7a', 1, 40, 52), ('arm64-v8a', 2, 183, 64)):
            name = f'lib/{abi}/libhandheld.so'
            with apk.open(name) as stream:
                header = stream.read(size)
            # ELF class, little-endian, current version; then ET_DYN and e_machine.
            require(len(header) == size and header[:7] == b'\x7fELF' + bytes((elf_class, 1, 1)) and
                    header[16:20] == bytes((3, 0, machine, 0)), f'wrong ELF architecture or type: {name}')


def verify(path, package, certificate, sdk, *, previous=False):
    tools = sdk / 'build-tools/36.0.0'
    analyzer = sdk / 'cmdline-tools/latest/bin/apkanalyzer'
    path = path.resolve(strict=True)
    output = subprocess.check_output([tools / 'apksigner', 'verify', '--print-certs', path], text=True)
    root = ET.fromstring(subprocess.check_output([analyzer, 'manifest', 'print', path]))
    code = check_identity(root, package, output, certificate)
    if previous:
        return code
    subprocess.run([tools / 'zipalign', '-c', '-P', '16', '4', path], check=True)
    reference = check_manifest(root, package)
    if package == REMOTE:
        resources = subprocess.check_output([tools / 'aapt2', 'dump', 'resources', path], text=True)
        xml = subprocess.check_output([analyzer, 'resources', 'xml', '--file', service_path(reference, resources), path])
        check_service_xml(ET.fromstring(xml))
    with zipfile.ZipFile(path) as apk:
        check_contents(apk, package)
    digest = hashlib.sha256()
    with path.open('rb') as f:
        for block in iter(lambda: f.read(1024 * 1024), b''):
            digest.update(block)
    print(package, root.get(A + 'versionName'), f'code={code}', f'bytes={path.stat().st_size}', 'SHA256=' + digest.hexdigest())
    return code


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--variant', choices=PACKAGES, required=True)
    parser.add_argument('--certificate', required=True, help='SHA-256 from your independent signing record')
    parser.add_argument('--after', type=Path, help='previously installed signed release APK')
    args = parser.parse_args()
    fingerprint = args.certificate.replace(':', '').lower()
    require(re.fullmatch('[0-9a-f]{64}', fingerprint), 'expected a SHA-256 certificate fingerprint')
    require(os.environ.get('ANDROID_HOME'), 'set ANDROID_HOME to the SDK folder')
    checks = PACKAGES[args.variant], fingerprint, Path(os.environ['ANDROID_HOME'])
    try:
        previous = verify(args.after, *checks, previous=True) if args.after else 0
        require(verify(args.apk, *checks) > previous, 'update must have a higher version code')
    except (OSError, ValueError, subprocess.CalledProcessError, ET.ParseError, zipfile.BadZipFile) as error:
        raise SystemExit(f'Release check failed: {error}') from error
    print('Verified signer SHA256=' + fingerprint)
