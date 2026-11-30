"""Generate the WakiTaki Play Store icon (512x512 PNG, pure-python, no deps)."""
import math, struct, zlib

S = 2048          # supersample canvas
OUT = 512         # final size
cx = cy = S / 2.0

# palette
NAVY_TOP = (0x0E, 0x14, 0x20)
NAVY_BOT = (0x16, 0x22, 0x38)
EMERALD = (0x2E, 0xE6, 0xA8)
LIME = (0xC6, 0xF6, 0x55)

def smooth(t):
    t = max(0.0, min(1.0, t))
    return t * t * (3 - 2 * t)

def ring_alpha(r, radius, width):
    d = abs(r - radius)
    return smooth((width / 2 + 2) - d)  # 2px feather in canvas px

def mix(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

rows = []
R_RING = S * 0.33
W_RING = S * 0.055
R_ARC = S * 0.40
W_ARC = S * 0.026
DOT_R = S * 0.115

for y in range(S):
    row = bytearray()
    vy = y / S
    base_top = mix(NAVY_TOP, NAVY_BOT, vy)  # vertical gradient
    for x in range(S):
        dx = x - cx
        dy = y - cy
        r = math.hypot(dx, dy)
        ang = (math.degrees(math.atan2(dy, dx)) + 360) % 360

        # radial emerald glow behind center
        glow = max(0.0, 1.0 - r / (S * 0.42)) ** 2 * 0.18

        col = base_top
        col = mix(col, EMERALD, glow)

        a = ring_alpha(r, R_RING, W_RING)
        if a > 0:
            col = mix(col, EMERALD, a)

        # lime arc: sweep 205deg..285deg (measured like canvas: 0=right, CW)
        if 205 <= ang <= 285:
            a = ring_alpha(r, R_ARC, W_ARC)
            if a > 0:
                col = mix(col, LIME, a)

        # soft inner dark disc
        if r < R_RING - W_RING * 1.9:
            t = smooth((R_RING - W_RING * 1.9 - r) / (S * 0.10))
            col = mix(col, (0x0A, 0x14, 0x1E), t * 0.9)

        # center dot: emerald core with subtle ring
        if r < DOT_R:
            t = smooth((DOT_R - r) / (S * 0.012))
            # gradient inside dot: emerald -> teal-ish
            inner = mix(EMERALD, (0x26, 0xC6, 0xDA), smooth(r / DOT_R))
            col = mix(col, inner, t)
        # tiny lime highlight on dot (top-right)
        hr = math.hypot(dx + DOT_R * 0.35, dy + DOT_R * 0.35)
        if hr < DOT_R * 0.28:
            col = mix(col, LIME, smooth((DOT_R * 0.28 - hr) / (S * 0.010)) * 0.7)

        row.extend(col)
    rows.append(bytes(row))

# box downsample S->OUT
px = OUT // (S // OUT) if False else None
factor = S // OUT  # 4
def get(x, y):
    return rows[y][x * 3:x * 3 + 3]

out_rows = []
for oy in range(OUT):
    line = bytearray()
    for ox in range(OUT):
        r = g = b = 0
        for sy in range(factor):
            for sx in range(factor):
                p = get(ox * factor + sx, oy * factor + sy)
                r += p[0]; g += p[1]; b += p[2]
        n = factor * factor
        line.extend((r // n, g // n, b // n))
    out_rows.append(bytes(line))

raw = b''.join(b'\x00' + r for r in out_rows)

def chunk(tag, data):
    c = struct.pack('>I', len(data)) + tag + data
    return c + struct.pack('>I', zlib.crc32(tag + data) & 0xffffffff)

png = b'\x89PNG\r\n\x1a\n'
png += chunk(b'IHDR', struct.pack('>IIBBBBB', OUT, OUT, 8, 2, 0, 0, 0))
png += chunk(b'IDAT', zlib.compress(raw, 9))
png += chunk(b'IEND', b'')

open(r'e:/WakiTaki/design/play-icon-512.png', 'wb').write(png)
print('icon written', len(png), 'bytes')
