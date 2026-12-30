import base64
import hashlib
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

import pack_library as packer

PNG = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=')


def advance(number):
    rom = bytearray(512)
    rom[3], rom[0xb2], rom[-1] = 0xea, 0x96, number
    rom[0xbd] = (-sum(rom[0xa0:0xbd]) - 25) & 255
    return rom


def jpeg(width, height):
    # One gray component; the comment contains an unrelated thumbnail marker.
    table = b'\x01' + bytes(16)
    return (b'\xff\xd8\xff\xfe\x00\x06\xff\xc0\x00\x00'
            + b'\xff\xdb\x00\x43\x00' + b'\x01' * 64
            + b'\xff\xc0\x00\x0b\x08' + height.to_bytes(2, 'big') + width.to_bytes(2, 'big')
            + b'\x01\x01\x11\x00\xff\xc4\x00\x26\x00' + table + b'\x10' + table
            + b'\xff\xda\x00\x08\x01\x01\x00\x00\x3f\x00\x3f\xff\xd9')


def pocket(flag):
    rom = bytearray(32768)
    rom[0x104:0x108] = b'\xce\xed\x66\x66'
    rom[0x143] = flag
    rom[0x14d] = (-25 - flag) & 255
    rom[0x14e:0x150] = sum(rom).to_bytes(2, 'big')
    return rom


class PackTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name).resolve()
        self.roms, self.labels, self.output = root / 'roms', root / 'art', root / 'library.zip'
        for folder in (self.roms, self.labels):
            for system in packer.SYSTEMS:
                (folder / system).mkdir(parents=True)
        (self.roms / 'GBA/ROM Hacks').mkdir()
        (self.roms / 'GBA/ROM Hacks/Series 2, The - A.gba').write_bytes(advance(2))
        (self.roms / 'GBA/Series 10.gba').write_bytes(advance(10))
        (self.roms / 'GBC/É.gbc').write_bytes(pocket(0xc0))
        (self.roms / 'GB/B.gb').write_bytes(pocket(0x80))

    def pack(self):
        packer.pack(self.roms, self.output, labels=self.labels)

    def test_cli_single_shelf_without_art_or_implicit_shells(self):
        root = self.output.parent / 'single'
        (root / 'GB').mkdir(parents=True)
        data = pocket(0)
        (root / 'GB/One.gb').write_bytes(data)
        (root / 'cart_shell.txt').write_text('invalid')
        subprocess.run([sys.executable, Path(packer.__file__).resolve(), root, self.output],
                       cwd=root, check=True, capture_output=True)
        digest = hashlib.sha256(data).hexdigest()
        with ZipFile(self.output) as archive:
            self.assertEqual(archive.read('catalog.tsv'), f'GB\t{digest}\tOne\n'.encode())
            self.assertEqual(archive.read('roms/' + digest), data)
            self.assertEqual(set(archive.namelist()), {'catalog.tsv', 'roms/' + digest})

    def test_missing_art_directories_and_boxes_without_labels(self):
        boxes = self.output.parent / 'boxes'
        (boxes / 'GB').mkdir(parents=True)
        (boxes / 'GB/B.png').write_bytes(PNG)
        packer.pack(self.roms, self.output, boxes=boxes)
        with ZipFile(self.output) as archive:
            self.assertEqual(archive.read('boxes/' + hashlib.sha256(pocket(0x80)).hexdigest()), PNG)
        other = self.output.with_name('again.zip')
        packer.pack(self.roms, other, labels=self.labels / 'missing', boxes=boxes)
        self.assertEqual(self.output.read_bytes(), other.read_bytes())

    def test_missing_or_empty_root_never_publishes(self):
        root = self.output.parent / 'empty'
        self.assertRaises(FileNotFoundError, packer.pack, root, self.output)
        (root / 'GBC').mkdir(parents=True)
        self.assertRaises(ValueError, packer.pack, root, self.output)
        self.assertFalse(self.output.exists())

    def test_limit_spans_all_shelves(self):
        # Four existing cartridges plus 509 more exceed the combined limit.
        for index in range(509):
            (self.roms / f'GB/{index}.gb').touch()
        with self.assertRaisesRegex(ValueError, '512'):
            self.pack()
        self.assertFalse(self.output.exists())

    def test_output_must_be_private_and_outside_inputs(self):
        shared = self.output.parent / 'shared'
        shared.mkdir()
        shared.chmod(0o755)
        self.assertRaises(ValueError, packer.pack, self.roms, shared / 'library.zip')
        self.roms.chmod(0o700)
        self.assertRaises(ValueError, packer.pack, self.roms, self.roms / 'library.zip')
        self.assertRaises(ValueError, packer.pack, self.roms / 'GB/..', self.output)
        self.assertFalse(self.output.exists())

    def test_concurrent_output_is_not_overwritten(self):
        with self.assertRaises(FileExistsError):
            with packer.new_zip(self.output) as archive:
                archive.writestr('catalog.tsv', b'new')
                self.output.write_bytes(b'existing')
        self.assertEqual(self.output.read_bytes(), b'existing')
        self.assertFalse(list(self.output.parent.glob('.library-*')))

    def test_oversize_cartridge_and_art_are_not_published(self):
        for path, limit in ((self.roms / 'GB/Large.gb', 32), (self.labels / 'GB/B.png', 4)):
            with path.open('wb') as stream:
                stream.truncate(limit * packer.MIB + 1)
            with self.assertRaisesRegex(ValueError, 'size'):
                self.pack()
            self.assertFalse(self.output.exists())
            path.unlink()

    def test_round_trip_with_hack_and_dual_mode(self):
        self.pack()
        rows = []
        with ZipFile(self.output) as archive:
            for shelf, data, title in [('GBA', advance(10), 'Series 10'),
                                       ('GBA', advance(2), 'The Series 2 - A'),
                                       ('GBC', pocket(0xc0), 'É'), ('GB', pocket(0x80), 'B')]:
                digest = hashlib.sha256(data).hexdigest()
                self.assertEqual(archive.read('roms/' + digest), data)
                rows.append(f'{shelf}\t{digest}\t{title}\n')
            self.assertEqual(archive.read('catalog.tsv'), ''.join(rows).encode())
            self.assertEqual(len(archive.namelist()), 5)
        self.assertEqual(self.output.stat().st_mode & 0o777, 0o600)
        self.assertRaises(FileExistsError, self.pack)

    def test_label_is_unchanged_and_shell_follows_rom_not_header_or_display_title(self):
        (self.labels / 'GBA/Series 2, The - A.png').write_bytes(PNG)
        (self.labels / 'cart_shell.txt').write_text('Series 2, The - A = auto 511a84 glitter\n')
        self.pack()
        with ZipFile(self.output) as z:
            key = hashlib.sha256(advance(2)).hexdigest()
            self.assertEqual(z.read('labels/' + key + '.png'), PNG)
            rows = z.read('catalog.tsv').decode().splitlines()
            self.assertEqual(rows[0].split('\t')[2:], ['Series 10'])
            self.assertEqual(rows[1].split('\t')[2:], ['The Series 2 - A', 'auto 511a84 glitter'])

    def test_natural_order_groups_moved_articles_with_displayed_initial(self):
        for number, name in [(1, 'Series 1'), (3, 'Series 3'), (4, 'Tower')]:
            (self.roms / f'GBA/{name}.gba').write_bytes(advance(number))
        self.pack()
        with ZipFile(self.output) as archive:
            rows = archive.read('catalog.tsv').decode().splitlines()
            self.assertEqual([row.split('\t')[2] for row in rows if row.startswith('GBA\t')],
                             ['Series 1', 'Series 3', 'Series 10', 'The Series 2 - A', 'Tower'])

    def test_jpeg_bounds_and_reproducible_pack(self):
        boxes = self.output.parent / 'boxes'
        for system in packer.SYSTEMS:
            (boxes / system).mkdir(parents=True)
        cover = boxes / 'GB/B.jpeg'
        for data in (jpeg(2049, 1), jpeg(1, 2049), jpeg(0, 1), b'\xff\xd8\xff\xe1\xff\xff\xff\xd9'):
            cover.write_bytes(data)
            self.assertRaises(ValueError, packer.pack, self.roms, self.output, labels=self.labels, boxes=boxes)
            self.assertFalse(self.output.exists())
        cover.write_bytes(jpeg(1, 1))
        (self.labels / 'GB/B.png').write_bytes(PNG)
        packer.pack(self.roms, self.output, labels=self.labels, boxes=boxes)
        other = self.output.with_name('again.zip')
        packer.pack(self.roms, other, labels=self.labels, boxes=boxes)
        self.assertEqual(self.output.read_bytes(), other.read_bytes())
        with ZipFile(self.output) as archive:
            self.assertEqual(archive.read('boxes/' + hashlib.sha256(pocket(0x80)).hexdigest()), jpeg(1, 1))
            self.assertEqual({entry.date_time for entry in archive.infolist()}, {(1980, 1, 1, 0, 0, 0)})

    def test_box_follows_its_game_not_the_label_or_display_name(self):
        boxes = self.output.parent / 'boxes'
        for system in packer.SYSTEMS:
            (boxes / system).mkdir(parents=True)
        (boxes / 'GBC/E\u0301.png').write_bytes(PNG)
        (self.labels / 'GB/B.png').write_bytes(PNG)
        packer.pack(self.roms, self.output, labels=self.labels, boxes=boxes)
        color = hashlib.sha256(pocket(0xc0)).hexdigest()
        mono = hashlib.sha256(pocket(0x80)).hexdigest()
        with ZipFile(self.output) as z:
            self.assertEqual(z.read('boxes/' + color), PNG)
            self.assertNotIn('labels/' + color + '.png', z.namelist())
            self.assertNotIn('boxes/' + mono, z.namelist())

    def test_bad_shell_or_oversized_art_cannot_replace_the_pack(self):
        config = self.labels / 'cart_shell.txt'
        config.write_text('Series 10 = auto notrgb glitter\n')
        self.assertRaises(ValueError, self.pack)
        config.write_text('Series 10 = auto\n')
        (self.labels / 'GBA/Series 10.png').write_bytes(b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR'
            + b'\xff\xff\xff\xff\x00\x00\x00\x01' + bytes(10) + b'\x00\x00\x00\x00IEND\xaeB`\x82')
        self.assertRaises(ValueError, self.pack)
        self.assertFalse(self.output.exists())

    def test_only_unambiguous_reversible_labels(self):
        cart = Path('É.gba')
        damaged = Path('E\u0301'.encode().decode('cp437') + '.png')
        self.assertEqual(packer.match_labels([cart], [damaged]), {cart: damaged})
        self.assertEqual(packer.match_labels([cart], [damaged, Path('É.png')]), {})
        self.assertEqual(packer.match_labels([cart, Path('other/É.gba')], [damaged]), {})
        self.assertEqual(packer.match_labels([cart], [Path('E.png')]), {})

    def test_bad_cart_does_not_publish_partial_library(self):
        invalid = pocket(0x80)
        invalid[-1] = 1
        for data in (invalid, pocket(0xc0), pocket(0x80)[:-1]):
            (self.roms / 'GB/B.gb').write_bytes(data)
            self.assertRaises(ValueError, self.pack)
            self.assertFalse(self.output.exists())
        broken = advance(2)
        broken[0xbd] ^= 1
        self.assertRaises(ValueError, packer.validate, 'GBA', broken)

    def test_duplicate_or_symlink_aborts(self):
        other = self.roms / 'GBA/A.gba'
        other.write_bytes(advance(2))
        self.assertRaises(ValueError, self.pack)
        other.unlink()
        other.symlink_to('Series 10.gba')
        self.assertRaises(OSError, self.pack)
        other.unlink()
        (self.labels / 'GB').rmdir()
        (self.labels / 'GB').symlink_to('GBC')
        self.assertRaises(OSError, self.pack)
        self.assertFalse(self.output.exists())
