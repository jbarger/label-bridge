"""Draws docs/store/feature-graphic.png (1024x500, Play Store) from the Label Bridge logo geometry.

Run on Windows (uses Segoe UI): python docs/store/make_feature_graphic.py
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ORANGE = (255, 112, 40)
HERE = Path(__file__).resolve().parent
FONTS = Path("C:/Windows/Fonts")


def label(d, x, y, s):
    """The logo's label (512-unit artwork from icon-512.png) at (x, y), scaled by s."""
    def r(x0, y0, x1, y1, fill, rad=0):
        box = (x + x0 * s, y + y0 * s, x + (x1 + 1) * s, y + (y1 + 1) * s)
        d.rounded_rectangle(box, radius=rad * s, fill=fill) if rad else d.rectangle(box, fill=fill)
    r(124, 72, 388, 439, "white", 16)
    for x0, y0, x1, y1 in [(155, 113, 296, 128), (155, 148, 246, 164), (155, 184, 266, 200)]:
        r(x0, y0, x1, y1, (60, 60, 60))
    for x0, x1 in [(155, 170), (189, 198), (214, 218), (248, 252), (273, 282), (298, 313), (332, 336)]:
        r(x0, 256, x1, 398, (17, 17, 17))


def main():
    img = Image.new("RGB", (1024, 500), ORANGE)
    d = ImageDraw.Draw(img)
    label(d, 20, 40, 0.85)  # label spans x 125..350, y 101..414
    bold = ImageFont.truetype(str(FONTS / "segoeuib.ttf"), 84)
    body = ImageFont.truetype(str(FONTS / "segoeui.ttf"), 38)
    chip = ImageFont.truetype(str(FONTS / "segoeuib.ttf"), 26)
    x = 410
    d.text((x, 108), "Label Bridge", font=bold, fill="white")
    d.text((x, 222), "Print shipping labels straight", font=body, fill="white")
    d.text((x, 270), "from your phone. No PC needed.", font=body, fill="white")
    # A small "works with" chip.
    text = "Bluetooth  ·  D450  ·  4x6"
    w = d.textlength(text, font=chip)
    d.rounded_rectangle((x, 345, x + w + 44, 395), radius=25, fill="white")
    d.text((x + 22, 352), text, font=chip, fill=(184, 74, 20))
    img.save(HERE / "feature-graphic.png", optimize=True)


if __name__ == "__main__":
    main()
