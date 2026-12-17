from pathlib import Path
import math
from PIL import Image, ImageDraw

OUT = Path(__file__).parent / "synthetic"
OUT.mkdir(parents=True, exist_ok=True)
W, H = 1560, 720
cases = [
    ("right", (580, 270), 0),
    ("down", (900, 300), 90),
    ("left", (1150, 450), 180),
    ("up", (600, 500), 270),
    ("diagonal", (1040, 230), 135),
]

for name, (cx, cy), direction in cases:
    image = Image.new("RGB", (W, H), (16, 20, 24))
    draw = ImageDraw.Draw(image)
    draw.rectangle((310, 145, 1430, 630), fill=(46, 170, 39))

    # The visible red cue shaft is behind the cue ball; its opposite axis is aim.
    shaft_angle = math.radians(direction + 180)
    sx = cx + math.cos(shaft_angle) * 180
    sy = cy + math.sin(shaft_angle) * 180
    draw.line((sx, sy, cx, cy), fill=(220, 15, 40), width=12)
    draw.line((sx, sy, cx, cy), fill=(255, 75, 90), width=5)
    draw.ellipse((cx - 11, cy - 11, cx + 11, cy + 11), fill=(250, 250, 245), outline=(215, 215, 207), width=2)

    target_angle = math.radians(direction)
    tx = cx + math.cos(target_angle) * 250
    ty = cy + math.sin(target_angle) * 250
    draw.ellipse((tx - 12, ty - 12, tx + 12, ty + 12), fill=(230, 30, 55), outline=(130, 5, 15), width=2)
    image.save(OUT / f"{name}.png")

print(f"Wrote {len(cases)} variable-position test frames to {OUT}")
