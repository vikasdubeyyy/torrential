"""Draws the Torrential app icon and writes it at every size the window and installer need.

Run from torrential-gui:  python tools/make_icons.py
Needs Pillow. Output goes to src/main/resources/icons (PNG sizes and a Windows .ico).
The artwork is drawn once at 1024 px and scaled down, so small sizes stay clean.
"""
from pathlib import Path

from PIL import Image, ImageDraw

SIZES = [16, 24, 32, 48, 64, 128, 256, 512]
OUT = Path(__file__).resolve().parent.parent / "src" / "main" / "resources" / "icons"
S = 1024


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3))


def draw() -> Image.Image:
    # Background: a rounded square fading from indigo (top) to teal (bottom).
    top, bottom = (74, 58, 214), (24, 168, 160)
    gradient = Image.new("RGB", (S, S))
    px = gradient.load()
    for y in range(S):
        row = lerp(top, bottom, y / (S - 1))
        for x in range(S):
            px[x, y] = row
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=230, fill=255)
    icon = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    icon.paste(gradient, (0, 0), mask)

    d = ImageDraw.Draw(icon)
    white = (255, 255, 255, 255)
    # A downward arrow: shaft and head...
    d.rounded_rectangle([452, 190, 572, 560], radius=40, fill=white)
    d.polygon([(268, 520), (756, 520), (512, 790)], fill=white)
    # ...landing in a tray.
    d.rounded_rectangle([212, 800, 812, 870], radius=35, fill=white)
    # Three small dots in the stream above the tray, for the swarm.
    for cx, cy, r in ((300, 330, 26), (724, 330, 26), (512, 120, 26)):
        d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(255, 255, 255, 210))
    return icon


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    master = draw()
    for size in SIZES:
        master.resize((size, size), Image.LANCZOS).save(OUT / f"torrential-{size}.png")
    master.save(OUT / "torrential.ico", sizes=[(s, s) for s in (16, 24, 32, 48, 64, 128, 256)])
    print("wrote", len(SIZES), "PNG sizes and torrential.ico to", OUT)


if __name__ == "__main__":
    main()
