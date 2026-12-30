// Orbit Dock • original GBA cartridge. Two players can tap L and R together
// to light both docking gates; take turns moving the orb and saving a pulse.
// The Power-on count is battery backed. The ship's position is not.
typedef unsigned short u16;
typedef unsigned char u8;
#define REG(i) (*(volatile u16 *)(0x04000000 + (i)))
#define SKY 0x1c61
#define MINT 0x47b2
#define GOLD 0x1aff
#define ICE 0x7fc4
#define GREY 0x38e6
#define WHITE 0x7fff
#define RAM ((volatile u8 *)0x0e000000)

__asm__(".section .boot,\"ax\"\n.arm\nb start\n.space 156\n.ascii \"ORBIT DOCK  ORBT00\"\n.byte 0x96\n.space 13\n.text");

static void rect(int x, int y, int w, int h, u16 color) {
    volatile u16 *base = (volatile u16 *)0x06000000 + y * 240 + x;
    for (int i = 0; i < h; ++i, base += 240)
        for (int j = 0; j < w; ++j) base[j] = color;
}

static const u16 font[] = {
    075557, 026227, 071747, 071717, 055711, 074717, 074757, 071111, 075757, 075717,
    025552, 065654, 065656, 072227, 072222, 065556, 034443, 055655, 044447,
};

static void glyph(int x, int y, int n, int size, u16 color) {
    unsigned bits = font[n];
    for (int row = 4; row >= 0; --row)
        for (int col = 2; col >= 0; --col, bits >>= 1)
            rect(x + col * size, y + row * size, size, size, bits & 1 ? color : SKY);
}

// No division helper in the cartridge; keep these two short subtraction loops.
static void meter(volatile int n) {
    int hundreds = 0, tens = 0;
    while (n >= 100) { n -= 100; ++hundreds; }
    while (n >= 10) { n -= 10; ++tens; }
    glyph(100, 115, hundreds, 3, GOLD);
    glyph(116, 115, tens, 3, GOLD);
    glyph(132, 115, n, 3, GOLD);
}

void start(void) {
    REG(0) = 0x403;  // Mode 3, BG2
    REG(0x84) = 0x80;
    REG(0x80) = 0x1177;
    REG(0x82) = 2;
    REG(0x60) = 0;
    REG(0x62) = 0x9380;
    rect(0, 0, 240, 160, SKY);
    rect(0, 0, 240, 1, ICE);
    rect(0, 159, 240, 1, ICE);
    rect(0, 0, 1, 160, ICE);
    rect(239, 0, 1, 160, ICE);
    const int title[] = {10, 11, 12, 13, 14, 15, 10, 16, 17};
    for (int i = 0; i < 9; ++i) glyph(43 + i * 16 + (i >= 5 ? 8 : 0), 16, title[i], 4, WHITE);
    glyph(17, 77, 18, 2, MINT);
    glyph(217, 77, 11, 2, MINT);
    if (RAM[0] != 0x42) { RAM[1] = 0; RAM[0] = 0x42; }
    meter(RAM[1]);
    int x = 116, y = 76, prev = 0, frame = 0, turn = 0;
    for (;;) {
        while (REG(6) >= 160) {}
        while (REG(6) < 160) {}
        int keys = ~REG(0x130) & 1023;
        int pressed = keys & ~prev;
        prev = keys;
        rect(x, y, 9, 9, SKY);
        if ((keys & 16) && x < 191) ++x;
        if ((keys & 32) && x > 40) --x;
        if ((keys & 64) && y > 49) --y;
        if ((keys & 128) && y < 96) ++y;
        if (pressed & 2) turn ^= 1;
        if (pressed & 8) { x = 116; y = 76; }
        if (pressed & 1) {
            ++RAM[1];
            meter(RAM[1]);
            REG(0x64) = 0x8700;
        }
        u16 color = turn ? ICE : MINT;
        rect(10, 49, 20, 19, keys & 512 ? GOLD : GREY);
        rect(210, 49, 20, 19, keys & 256 ? GOLD : GREY);
        rect(x + 2, y, 5, 9, color);
        rect(x, y + 2, 9, 5, color);
        rect(x + 2, y + 2, 2, 2, WHITE);
        for (int i = 0; i < 10; ++i)
            rect(22 + i * 20, 139, 15, 6, keys & (1 << i) ? GOLD : GREY);
        rect(frame + 10, 151, 3, 2, SKY);
        if (++frame == 218) frame = 0;
        rect(frame + 10, 151, 3, 2, ICE);
    }
}
