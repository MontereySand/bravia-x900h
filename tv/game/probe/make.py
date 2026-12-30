"""Generate debug diagnostics with ANDROID_HOME set: python3 tv/game/probe/make.py."""
import hashlib
import os
import platform
import subprocess
import tempfile
from pathlib import Path

here = Path(__file__).resolve().parent
assets = here.parent / 'src/debug/assets'
assets.mkdir(parents=True, exist_ok=True)


def emit(name, rom):
    (assets / name).write_bytes(rom)
    print(hashlib.sha256(rom).hexdigest(), name)


def advance():
    prebuilt = Path(os.environ['ANDROID_HOME']) / 'ndk/28.2.13676358/toolchains/llvm/prebuilt'
    host = platform.system().lower()
    compiler = 'clang.exe' if host == 'windows' else 'clang'
    tools = list(prebuilt.glob(f'{host}-*/bin/{compiler}'))
    if len(tools) != 1:
        raise SystemExit(f'Expected one {host} NDK clang under {prebuilt}')
    with tempfile.TemporaryDirectory() as tmp:
        linker = Path(tmp) / 'cart.ld'
        linker.write_text('SECTIONS { . = 0x08000000; .text : { *(.boot) *(.text*) *(.rodata*) } '
                          '/DISCARD/ : { *(.ARM.exidx*) *(.comment) *(.ARM.attributes) } }')
        cart = Path(tmp) / 'rom.gba'
        subprocess.run([tools[0], '--target=armv4t-none-eabi', '-mcpu=arm7tdmi', '-marm', '-Oz',
                        '-ffreestanding', '-nostdlib', '-fno-builtin', '-fuse-ld=lld', '-Wl,--oformat=binary',
                        f'-Wl,-T,{linker}', here / 'orbit.c', '-o', cart], check=True)
        rom = bytearray(cart.read_bytes())
    assert rom[3] == 0xea and rom[0xb2] == 0x96
    rom[0xbd] = (-sum(rom[0xa0:0xbd]) - 25) & 255
    emit('orbit.gba', rom.ljust(32768, b'\xff'))


# SM83 code and graphics, laid out directly so no external assembler, boot ROM,
# font or logo is required. The four-byte magic is mGBA's file discriminator.
def pocket(color):
    rom = bytearray(32768)
    rom[0x100:0x108] = bytes.fromhex('00 c3 50 01 ce ed 66 66')
    rom[0x134:0x13e] = b'ORBIT DOCK'
    rom[0x143] = 0xc0 if color else 0
    rom[0x147:0x14a] = bytes([0x10, 0, 2])  # MBC3, RTC, 8 KiB SRAM
    rom[0x14d] = (-sum(rom[0x134:0x14d]) - 25) & 255
    font = {
        '0':0o75557, '1':0o26227, '2':0o71747, '3':0o71717, '4':0o55711,
        '5':0o74717, '6':0o74757, '7':0o71111, '8':0o75757, '9':0o75717,
        'A':0o25755, 'B':0o65656, 'C':0o34443, 'D':0o65556, 'E':0o74647,
        'F':0o74644, 'O':0o25552, 'R':0o65655, 'I':0o72227, 'T':0o72222,
        'K':0o55655, 'G':0o34553, 'M':0o57755, 'L':0o44447, 'U':0o55557,
        'S':0o74717, 'V':0o55552, 'N':0o57775,
    }
    tiles = [bytes(16)]
    for word in font.values():
        lines = [0] + [((word >> n) & 7) << 3 for n in (12, 9, 6, 3, 0)] + [0, 0]
        tiles.append(bytes(b for line in lines for b in (line, line)))
    edge = len(tiles)
    tiles.extend((bytes([0x00, 0xff] * 8), bytes([0x7e, 0x00] * 8),
                  bytes.fromhex('183c 3c7e 7eff 7eff 7eff 7eff 3c7e 183c'),
                  bytes.fromhex('183c 187e 18ff ffff ffff 18ff 187e 183c')))
    glyphs = b''.join(tiles)
    rom[0x1000:0x1000+len(glyphs)] = glyphs

    def cell(x, y, tile):
        rom[0x2800 + y*32 + x] = tile

    def text(x, y, label):
        for i, ch in enumerate(label):
            cell(x+i, y, (' ' + ''.join(font)).index(ch))

    for x in range(20):
        cell(x, 0, edge)
        cell(x, 17, edge)
    for y in range(18):
        cell(0, y, edge)
        cell(19, y, edge)
    text(5, 2, 'ORBIT DOCK')
    text(8, 4, 'GBC' if color else 'GB')
    text(5, 12, 'SAVE')
    text(6, 15, 'ABSTRLUD')
    code = bytearray()
    labels, fixups = {}, []

    def asm(*values):
        code.extend(values)

    def label(name):
        labels[name] = len(code)

    def jr(op, name):
        fixups.append((len(code)+1, name))
        asm(op, 0)

    def load(addr):
        asm(0xfa, addr & 255, addr >> 8)

    def store(addr):
        asm(0xea, addr & 255, addr >> 8)

    def reg(index, value):
        asm(0x3e, value, 0xe0, index)

    def wait_ly(name, opcode):
        label(name)
        asm(0xf0, 0x44, 0xfe, 144)
        jr(opcode, name)

    asm(0xf3, 0x31, 0xfe, 0xff)  # DI; SP = fffe
    reg(0x40, 0)
    asm(0x21, 0, 0x80, 0x11, 0, 0x10, 0x01, 0, 0x1c)
    label('copy')
    asm(0x1a, 0x22, 0x13, 0x0b, 0x78, 0xb1)  # *HL++ = *DE++, --BC
    jr(0x20, 'copy')
    reg(0x47, 0x1b)
    if color:
        reg(0x68, 0x80)
        for byte in bytes.fromhex('611c 1247 ff1a ffff'):
            reg(0x69, byte)
    reg(0x26, 0x80)
    reg(0x24, 0x77)
    reg(0x25, 0x11)
    reg(0x11, 0x80)
    reg(0x12, 0x93)
    asm(0x3e, 10)
    store(0)
    load(0xa000)
    asm(0xfe, 0x42)
    jr(0x28, 'saved')
    asm(0x3e, 0x42)
    store(0xa000)
    asm(0xaf)
    store(0xa001)
    label('saved')
    asm(0xaf)
    store(0xc000)  # previous buttons
    store(0xc002)  # turn
    asm(0x3e, 0x09)
    store(0xc001)  # cursor x
    asm(0x3e, 8)
    store(0xc003)  # cursor y
    reg(0x40, 0x91)
    start = 0x150 + len(code)
    wait_ly('active', 0x30)
    wait_ly('vblank', 0x38)
    reg(0, 0x20)
    asm(0xf0, 0, 0xf0, 0, 0x2f, 0xe6, 15, 0xcb, 0x37, 0x47)  # directions in high nibble
    reg(0, 0x10)
    asm(0xf0, 0, 0xf0, 0, 0x2f, 0xe6, 15, 0xb0, 0x47)  # full pad in B
    load(0xc000)
    asm(0x2f, 0xa0, 0x4f, 0x78)  # rising edges in C
    store(0xc000)
    asm(0xcb, 0x41)
    jr(0x28, 'quiet')
    load(0xa001)
    asm(0x3c)
    store(0xa001)
    reg(0x14, 0x87)
    label('quiet')
    asm(0xcb, 0x49)
    jr(0x28, 'same')
    load(0xc002)
    asm(0xee, 1)
    store(0xc002)
    label('same')

    def position():
        load(0xc003)
        asm(0x6f, 0x26, 0, *([0x29]*5))  # HL = y * 32
        load(0xc001)
        asm(0x5f, 0x16, 0x98, 0x19)

    position()
    asm(0x36, 0)
    for bit, addr, limit, step in [(4,0xc001,17,0x3c), (5,0xc001,2,0x3d), (6,0xc003,6,0x3d), (7,0xc003,10,0x3c)]:
        asm(0xcb, 0x41 + bit*8)
        jr(0x28, bit)
        load(addr)
        asm(0xfe, limit)
        jr(0x28, bit)
        asm(step)
        store(addr)
        label(bit)
    position()
    load(0xc002)
    asm(0xc6, edge+2, 0x77)
    load(0xa001)
    asm(0xcb, 0x37, 0xe6, 15, 0x3c)
    store(0x998b)
    load(0xa001)
    asm(0xe6, 15, 0x3c)
    store(0x998c)
    asm(0x21, 0xc6, 0x99, 0x0e, 8)
    label('keys')
    asm(0xcb, 0x38, 0x3e, edge+1)  # SRL B, carry = next key
    jr(0x30, 'released')
    asm(0x3d)
    label('released')
    asm(0x22, 0x0d)
    jr(0x20, 'keys')
    asm(0xc3, start & 255, start >> 8)
    for i, target in fixups:
        delta = labels[target] - i - 1
        assert -128 <= delta < 128
        code[i] = delta & 255
    rom[0x150:0x150+len(code)] = code
    rom[0x14e:0x150] = (sum(rom) & 65535).to_bytes(2, 'big')
    emit('orbit.gbc' if color else 'orbit.gb', rom)


advance()
pocket(True)
pocket(False)
