"""Pack one or more GBA, GBC or GB shelves with optional labels and box covers."""
import argparse
import hashlib
import os
import re
import secrets
import stat
import struct
import unicodedata
from collections import Counter, defaultdict
from contextlib import contextmanager
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


SYSTEMS = ('GBA', 'GBC', 'GB')
MIB = 1024 * 1024


@contextmanager
def directory(path):
    if '..' in path.parts:
        raise ValueError('Parent traversal is not supported')
    # O_NOFOLLOW protects only the last component of each open.
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open('.', flags)
    try:
        for part in path.parts:
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def files(folder, *suffixes):
    result = []
    try:
        with directory(folder) as fd, os.scandir(fd) as entries:
            for entry in entries:
                if entry.name.startswith('.'):
                    continue
                if entry.is_symlink():
                    raise OSError('Symlink in shelf')
                ext = Path(entry.name).suffix.lower()
                if ext in suffixes:
                    result.append(folder / entry.name)
                elif ext[1:].upper() in SYSTEMS:
                    raise ValueError('Cartridge on wrong shelf')
    except FileNotFoundError:
        # Individual shelves and art directories are optional.
        return []
    return result


def read_file(path, limit):
    with directory(path.parent) as parent:
        fd = os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
    with os.fdopen(fd, 'rb') as f:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or not 0 < info.st_size <= limit:
            raise ValueError('Invalid input type or size')
        data = f.read(info.st_size)
        if len(data) != info.st_size or f.read(1):
            raise ValueError('Input size changed')
        return data


def validate(system, rom):
    if not 512 <= len(rom) <= 32 * MIB:
        raise ValueError('Invalid cartridge size')
    if system == 'GBA':
        if rom[3] != 0xea or rom[0xb2] != 0x96 or (sum(rom[0xa0:0xbe]) + 25) & 255:
            raise ValueError('Invalid GBA header')
        return
    if rom[0x104:0x108] != b'\xce\xed\x66\x66' or (sum(rom[0x134:0x14e]) + 25) & 255:
        raise ValueError('Invalid GB header')
    flag = rom[0x143]
    if (system == 'GBC' and not flag & 128) or (system == 'GB' and flag & 128 and flag != 0x80):
        raise ValueError('Cartridge on wrong shelf')
    code = rom[0x148]
    banks = 2 << code if code <= 8 else {0x52: 72, 0x53: 80, 0x54: 96}.get(code, 0)
    checksum = rom[0x14e:0x150]
    if len(rom) != 16384 * banks or (sum(rom) - sum(checksum)) & 65535 != int.from_bytes(checksum, 'big'):
        raise ValueError('Invalid GB length or global checksum')


def nfc(text):
    return unicodedata.normalize('NFC', text)


def match_labels(roms, labels):
    by_name = defaultdict(set)
    for label in labels:
        by_name[nfc(label.stem)].add(label)
        # Some ZIP tools decoded UTF-8 filenames as CP437. Undo only a lossless round trip.
        try:
            repaired = label.stem.encode('cp437').decode('utf-8')
        except UnicodeError:
            continue
        by_name[nfc(repaired)].add(label)
    candidates = {rom: by_name[nfc(rom.stem)] for rom in roms}
    uses = Counter(label for options in candidates.values() for label in options)
    return {rom: label for rom, options in candidates.items() if len(options) == 1
            for label in options if uses[label] == 1}


def title(rom):
    text = re.sub(r'^(.+?), (The|An|A)(?= - | \(|$)', r'\2 \1', nfc(rom.stem), count=1)
    if not text.strip() or len(text) > 160 or re.search(r'[\\/\x00-\x1f\x7f-\x9f]', text):
        raise ValueError('Invalid display title')
    return text


def sort_key(named_cart):
    name, rom = named_cart
    parts = re.split(r'(\d+)', name.casefold())
    return name[0].upper(), [int(s) if i % 2 else s for i, s in enumerate(parts)], rom


def jpeg_size(data):
    if not data.startswith(b'\xff\xd8') or not data.endswith(b'\xff\xd9'):
        raise ValueError('Invalid JPEG cover')
    # Skip length-delimited metadata (which can contain a complete thumbnail).
    pos = 2
    end = len(data) - 2
    while pos < end and data[pos] == 0xff:
        while pos < end and data[pos] == 0xff:
            pos += 1
        if pos + 3 > end:
            break
        marker, size = struct.unpack_from('>BH', data, pos)
        pos += 1
        if size < 2 or pos + size > end or marker in (0x00, 0xd8, 0xd9, 0xda):
            break
        if marker in (0xc0, 0xc1, 0xc2):
            if size < 11 or size != 8 + 3 * data[pos + 7]:
                break
            height, width = struct.unpack_from('>HH', data, pos + 3)
            return width, height
        pos += size
    raise ValueError('Invalid JPEG cover')


def image_bytes(path, *, box=False):
    data = read_file(path, 4 * MIB)
    if box and path.suffix.lower() in ('.jpg', '.jpeg'):
        w, h = jpeg_size(data)
    else:
        if (len(data) < 45 or data[:16] != b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
                or data[-12:] != b'\x00\x00\x00\x00IEND\xaeB`\x82'):
            raise ValueError('Invalid PNG artwork')
        w, h = struct.unpack_from('>II', data, 16)
    max_w, max_h = (2048, 2048) if box else (1280, 1024)
    if not 0 < w <= max_w or not 0 < h <= max_h:
        raise ValueError('Artwork exceeds display limits')
    return data


def shell_choices(labels):
    try:
        lines = read_file(labels / 'cart_shell.txt', 256 * 1024).decode('utf-8-sig').splitlines()
    except FileNotFoundError:
        return {}
    choices = {}
    for line in lines:
        if not line.strip() or line.lstrip().startswith(('#', ';')):
            continue
        stem, _, raw = line.rpartition('=')
        key = nfc(stem.strip())
        value = ' '.join(raw.split())
        if not key or not re.fullmatch(r'auto|(?:auto|notched|rounded) [a-fA-F0-9]{6} (?:solid|clear|glitter)', value):
            raise ValueError('Malformed Slot shell choice')
        if value == 'auto':
            choices.pop(key, None)
        else:
            choices[key] = value
    return choices


@contextmanager
def new_zip(output):
    with directory(output.parent) as parent:
        info = os.fstat(parent)
        if info.st_uid != os.geteuid() or info.st_mode & 0o077:
            raise ValueError('Choose an existing private output directory (mode 700)')
        try:
            os.stat(output.name, dir_fd=parent, follow_symlinks=False)
        except FileNotFoundError:
            pass
        else:
            raise FileExistsError('Output already exists')
        temp = '.library-' + secrets.token_hex(12)
        fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=parent)
        try:
            with os.fdopen(fd, 'wb') as f, ZipFile(f, 'w') as archive:
                yield archive
            # link, unlike replace, cannot clobber a destination created during encoding.
            os.link(temp, output.name, src_dir_fd=parent, dst_dir_fd=parent, follow_symlinks=False)
        finally:
            os.unlink(temp, dir_fd=parent)


def pack(roms, output, *, labels=None, boxes=None):
    for source in (roms, labels, boxes):
        if source is not None and source.absolute() in output.absolute().parents:
            raise ValueError('Output must be outside the source trees')
    choices = shell_choices(labels) if labels else {}
    rows = []
    seen = set()
    counts = Counter()
    with directory(roms), new_zip(output) as archive:
        for system in SYSTEMS:
            suffix = '.' + system.lower()
            carts = files(roms / system, suffix)
            if system == 'GBA':
                carts.extend(files(roms / system / 'ROM Hacks', suffix))
            if not carts:
                continue
            if len(rows) + len(carts) > 512:
                raise ValueError('Expected at most 512 cartridges')
            matches = match_labels(carts, files(labels / system, '.png')) if labels else {}
            covers = match_labels(carts, files(boxes / system, '.png', '.jpg', '.jpeg')) if boxes else {}
            named = ((title(cart), cart) for cart in carts)
            for display, cart in sorted(named, key=sort_key):
                data = read_file(cart, 32 * MIB)
                validate(system, data)
                digest = hashlib.sha256(data).hexdigest()
                if digest in seen:
                    raise ValueError('Duplicate cartridge content')
                seen.add(digest)
                choice = choices.get(nfc(cart.stem))
                suffix_field = '\t' + choice if choice else ''
                rows.append(f'{system}\t{digest}\t{display}{suffix_field}\n')
                if choice:
                    counts['shells'] += 1
                # ZipInfo defaults to the ZIP epoch instead of the current local time.
                archive.writestr(ZipInfo(f'roms/{digest}'), data, ZIP_DEFLATED, compresslevel=1)
                counts[system] += 1
                if cart in matches:
                    label = matches[cart]
                    archive.writestr(ZipInfo(f'labels/{digest}.png'), image_bytes(label))
                    counts['exact' if cart.stem == label.stem else 'normalized'] += 1
                else:
                    counts['unmatched'] += 1
                if cart in covers:
                    archive.writestr(ZipInfo(f'boxes/{digest}'), image_bytes(covers[cart], box=True))
                    counts['boxes'] += 1
        if not rows:
            raise ValueError('No cartridges found in GBA, GBC or GB folders')
        archive.writestr(ZipInfo('catalog.tsv'), ''.join(rows).encode('utf-8'))
    return counts


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('roms', type=Path, help='Directory containing GBA, GBC or GB folders')
    parser.add_argument('output', type=Path, help='New library.zip in an existing private directory (mode 700)')
    parser.add_argument('--labels', type=Path, help='Matching folders of PNG labels and optional cart_shell.txt')
    parser.add_argument('--boxes', type=Path, help='Separate GBA/GBC/GB folders of front covers, named like the ROMs')
    args = parser.parse_args()
    try:
        counts = pack(args.roms, args.output, labels=args.labels, boxes=args.boxes)
    except (OSError, ValueError) as exc:
        # Never include source filenames, titles or codec diagnostics in logs.
        parser.exit(1, f'Packing failed: {exc if type(exc) is ValueError else type(exc).__name__}\n')
    print(' '.join(f'{key}={counts[key]}' for key in (*SYSTEMS, 'exact', 'normalized', 'unmatched', 'shells', 'boxes')))
