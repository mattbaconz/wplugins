# Paints the pixel-art textures for the W Rewards crate and key models (Blockbench sources in this folder).
# Run: python paint.py   -> vote_crate.png, treasure_crate.png (64x64 atlases), vote_key.png, treasure_key.png (16x16)
# Atlas tiles are 16x16; build-models.js maps model faces onto them by tile index (see TILES there).
import random
from pathlib import Path
from PIL import Image

HERE = Path(__file__).parent


def hexes(*h):
    return [tuple(int(x[i:i + 2], 16) for i in (1, 3, 5)) + (255,) for x in h]


# Dark to light ramps.
OAK = hexes("#3a2213", "#55331c", "#6e4426", "#865530", "#9d673b", "#b47c4a")
DARK = hexes("#1c120b", "#2a1b10", "#382416", "#46301d")
SPRUCE = hexes("#24180f", "#352418", "#463021", "#583d2a", "#6a4b34")
GOLD = hexes("#5c3409", "#8a5410", "#bf7d1a", "#e2a92c", "#f6d24a", "#fff3a6")
GREEN = hexes("#0f3d26", "#175a37", "#1f7646", "#2a9157", "#3fae6c", "#68cf8c")
MINT = hexes("#8fe8b0", "#b8ffd0", "#e6fff0")
IRON = hexes("#25302b", "#3e4c45", "#5d6e65", "#83978c", "#b3c6bb", "#e2efe8")
RUBY = hexes("#4a0712", "#7d0d1d", "#b5172c", "#e33a4a", "#ff8a8a")
EMERALD = hexes("#06331b", "#0b5a2e", "#11843f", "#27b55c", "#7cf0a0")
SAPPHIRE = hexes("#0b1d4f", "#163a8a", "#2a62c9", "#6ea2ff")
PAPER = hexes("#b9b39c", "#d8d2bb", "#eeeadb", "#fffdf2")
INK = hexes("#0c0805")


def tile(img, i):
    """The pixel offset of tile i in a 64x64 atlas (4 tiles a row)."""
    return (i % 4) * 16, (i // 4) * 16


def put(img, x, y, c):
    if 0 <= x < img.width and 0 <= y < img.height:
        img.putpixel((x, y), c)


def planks(img, i, ramp, seed, rows=4):
    """Horizontal planks, rows tall each, with grain, staggered seams and dark gaps."""
    ox, oy = tile(img, i)
    r = random.Random(seed)
    h = 16 // rows
    for p in range(rows):
        base = r.choice([2, 3, 3, 4]) if len(ramp) > 4 else 2
        seam = r.randrange(3, 13)
        grain = [r.random() for _ in range(16)]
        for y in range(h):
            for x in range(16):
                if y == h - 1:
                    c = ramp[0]  # gap under each plank
                elif x == seam:
                    c = ramp[max(0, base - 2)]
                else:
                    v = base + (1 if y == 0 else 0) - (1 if grain[(x + y * 5) % 16] < 0.18 else 0)
                    v += -1 if r.random() < 0.08 else 0
                    c = ramp[max(1, min(len(ramp) - 1, v))]
                put(img, ox + x, oy + p * h + y, c)


def metal(img, i, ramp, seed, rivets=()):
    """Bevelled metal: light top and left edge, dark bottom and right, faint scratches, optional rivets."""
    ox, oy = tile(img, i)
    r = random.Random(seed)
    top = len(ramp) - 1
    for y in range(16):
        for x in range(16):
            v = top - 2 - (1 if r.random() < 0.05 else 0) + (1 if y % 5 == 2 and r.random() < 0.5 else 0)
            if x == 0 or y == 0:
                v = top
            elif x == 15 or y == 15:
                v = 1
            elif x == 1 or y == 1:
                v = top - 1
            put(img, ox + x, oy + y, ramp[max(0, v)])
    for x, y in rivets:
        put(img, ox + x, oy + y, ramp[top])
        put(img, ox + x + 1, oy + y + 1, ramp[1])
        put(img, ox + x + 1, oy + y, ramp[top - 1])
        put(img, ox + x, oy + y + 1, ramp[top - 2])


def gem(img, x0, y0, ramp, size=4):
    """A cut gem: light facet top-left, dark bottom-right, one white glint."""
    n = len(ramp)
    for y in range(size):
        for x in range(size):
            d = x + y
            v = n - 2 if d < size - 1 else (n - 3 if d < size + 1 else 1)
            put(img, x0 + x, y0 + y, ramp[v])
    put(img, x0, y0, ramp[n - 1])
    put(img, x0 + 1, y0, ramp[n - 1])
    put(img, x0 + size - 1, y0 + size - 1, ramp[0])


def fill(img, i, c):
    ox, oy = tile(img, i)
    for y in range(16):
        for x in range(16):
            put(img, ox + x, oy + y, c)


def treasure():
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    planks(img, 0, OAK, 7)                         # 0 body sides
    planks(img, 1, OAK, 11)                        # 1 lid
    metal(img, 2, GOLD, 3, rivets=[(7, 2), (7, 12)])  # 2 gold bands
    # 3 treasure: a heap of coins with gems
    ox, oy = tile(img, 3)
    r = random.Random(5)
    for y in range(16):
        for x in range(16):
            put(img, ox + x, oy + y, GOLD[2 if (x + y) % 3 else 1])
    for _ in range(40):
        x, y = r.randrange(0, 15), r.randrange(0, 16)
        put(img, ox + x, oy + y, GOLD[4]); put(img, ox + x + 1, oy + y, GOLD[3])
        put(img, ox + x, oy + y - 1, GOLD[5])
    for g, (x, y) in zip([RUBY, SAPPHIRE, EMERALD, RUBY], [(2, 3), (10, 2), (5, 10), (12, 11)]):
        gem(img, ox + x, oy + y, g, 3)
    planks(img, 4, DARK, 13)                       # 4 dark wood, inside of the lid
    # 5 lock plate: gold plate, dark keyhole, ruby on top
    metal(img, 5, GOLD, 9)
    ox, oy = tile(img, 5)
    for x, y in [(7, 8), (8, 8), (6, 9), (7, 9), (8, 9), (9, 9), (6, 10), (7, 10), (8, 10), (9, 10), (7, 11), (8, 11), (7, 12), (8, 12), (7, 13), (8, 13)]:
        put(img, ox + x, oy + y, INK[0])
    gem(img, ox + 6, oy + 4, RUBY, 4)
    gem(img, *tile(img, 6), RUBY, 16)              # 6 ruby (gem elements sample a corner of it)
    planks(img, 7, OAK, 17)                        # 7 lid sides
    img.save(HERE / "treasure_crate.png")


def vote():
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    # 0 sides: green painted panel in a dark spruce frame
    ox, oy = tile(img, 0)
    r = random.Random(21)
    for y in range(16):
        for x in range(16):
            if x < 2 or x > 13 or y < 2 or y > 13:
                v = SPRUCE[3 if (x in (0, 15) or y in (0, 15)) else 2]
            else:
                v = GREEN[3 + (1 if y == 2 or x == 2 else 0) - (1 if y == 13 or x == 13 else 0) - (1 if r.random() < 0.1 else 0)]
            put(img, ox + x, oy + y, v)
    planks(img, 1, SPRUCE, 23)                     # 1 lid
    metal(img, 2, IRON, 25, rivets=[(7, 2), (7, 12)])  # 2 iron trim
    # 3 inside: ballots with green ticks over a green glow
    ox, oy = tile(img, 3)
    for y in range(16):
        for x in range(16):
            put(img, ox + x, oy + y, GREEN[4 if (x + y) % 4 else 5])
    for px, py in [(1, 1), (8, 3), (3, 8), (10, 10)]:
        for y in range(5):
            for x in range(6):
                put(img, ox + px + x, oy + py + y, PAPER[3 if y == 0 else (1 if x == 5 or y == 4 else 2)])
        for x, y in [(1, 2), (2, 3), (3, 2), (4, 1)]:
            put(img, ox + px + x, oy + py + y, GREEN[2])
    # 4 front: the same panel with a big mint tick on a dark plaque
    ox, oy = tile(img, 4)
    for y in range(16):
        for x in range(16):
            put(img, ox + x, oy + y, img.getpixel((x, y)))
    for y in range(3, 13):
        for x in range(3, 13):
            put(img, ox + x, oy + y, GREEN[0] if 3 < x < 12 and 3 < y < 12 else GOLD[3 if x == 3 or y == 3 else 1])
    tick = [(4, 8), (5, 9), (6, 10), (7, 9), (8, 8), (9, 7), (10, 6), (11, 5)]
    for x, y in tick:
        put(img, ox + x, oy + y, MINT[1])
        put(img, ox + x, oy + y - 1, MINT[2])
    # 5 lid top: planks with a gold-rimmed ballot slot
    planks(img, 5, SPRUCE, 27)
    ox, oy = tile(img, 5)
    for x in range(3, 13):
        for y in range(6, 10):
            put(img, ox + x, oy + y, GOLD[4 if y == 6 else 2] if y in (6, 9) or x in (3, 12) else INK[0])
    gem(img, *tile(img, 6), EMERALD, 16)           # 6 emerald
    metal(img, 7, GOLD, 29)                        # 7 gold
    img.save(HERE / "vote_crate.png")


def key(name, metal_ramp, gem_ramp):
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    top = len(metal_ramp) - 1
    for y in range(16):          # left half: metal, lit from the top left
        for x in range(8):
            v = top - 1 if (x + y) % 5 else top - 2
            v = top if x == 0 or y == 0 else (1 if x == 7 or y == 15 else v)
            put(img, x, y, metal_ramp[v])
    gem(img, 8, 0, gem_ramp, 8)  # top right: gem
    img.save(HERE / f"{name}.png")


if __name__ == "__main__":
    treasure()
    vote()
    key("treasure_key", GOLD, RUBY)
    key("vote_key", IRON, EMERALD)
    print("painted", sorted(p.name for p in HERE.glob("*.png")))
