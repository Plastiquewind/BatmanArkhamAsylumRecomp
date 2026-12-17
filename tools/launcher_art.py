"""The launcher's backdrop, the loading splash and the app icon, composed at build time from the installed game.

    python tools/launcher_art.py backdrop|splash|icon OUT     (build_apk.py calls them through tools/game_build.py)

All three come from the PC game's splash, BmGame/Splash/PC/Splash.bmp (541x480: the title at the top left,
Batman standing on the right, a dark textured wall behind). The repository holds none of the game's art.
Requires Pillow.
"""
from pathlib import Path
import sys

import local_paths


def source():
    from PIL import Image
    path = Path(local_paths.game_dir()) / "BmGame/Splash/PC/Splash.bmp"
    if not path.is_file():
        raise SystemExit(f"The game's splash is missing: {path}")
    return Image.open(path).convert("RGB")


def widened(image, width, height, feather=0.08):
    """The picture scaled to the full height, each side filled with the wall at that edge (its outer columns
    stretched and blurred, so the title's colours do not bleed into it) and blended in."""
    from PIL import Image, ImageFilter
    w = round(image.width * height / image.height)
    side = (width - w) // 2 + round(w * feather)
    picture = Image.new("RGB", (width, height))
    for x0, at in ((0, 0), (image.width - 4, width - side)):
        strip = image.crop((x0, 0, x0 + 4, image.height)).resize((side, height), Image.BILINEAR)
        picture.paste(strip.filter(ImageFilter.GaussianBlur(height * 0.03)), (at, 0))
    sharp = image.resize((w, height), Image.LANCZOS)
    mask = Image.new("L", (w, height), 255)
    edge = round(w * feather)
    for x in range(edge):
        level = round(255 * x / edge)
        mask.paste(level, (x, 0, x + 1, height))
        mask.paste(level, (w - 1 - x, 0, w - x, height))
    picture.paste(sharp, ((width - w) // 2, 0), mask)
    return picture


def splash(target, width=1920, height=1080):
    """The loading screen on Android, from Play until the game's first frame."""
    picture = widened(source(), width, height)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=90, optimize=True)


def backdrop(target, width=1920, height=1080):
    """The launcher's background: the splash darkened, since the launcher's cards and texts lie over it."""
    from PIL import ImageEnhance
    picture = ImageEnhance.Brightness(widened(source(), width, height)).enhance(0.7)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=88, optimize=True)


def icon(target, size=432):
    """The app icon's picture over the whole 108 dp adaptive canvas (432 px, xxxhdpi): Batman's head and
    shoulders from the splash, with the head inside the 72 dp every mask shows. His ears reach the splash's top
    edge, so rows of the wall above them are added (the top row stretched and blurred)."""
    from PIL import Image, ImageFilter
    image = source()
    # The square x 224-404, y -45..135: his head (ear tips at the top edge, chin near y 120, centre x 305) inside
    # the middle two thirds, right of the title (which ends near x 220).
    left, top, right, bottom = 224, -45, 404, 135
    canvas = Image.new("RGB", (image.width, image.height - top))
    canvas.paste(image, (0, -top))
    canvas.paste(image.crop((0, 0, image.width, 1)).resize((image.width, -top)).filter(ImageFilter.GaussianBlur(4)), (0, 0))
    picture = canvas.crop((left, 0, right, bottom - top)).resize((size, size), Image.LANCZOS)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, optimize=True)


if __name__ == "__main__":
    {"backdrop": backdrop, "splash": splash, "icon": icon}[sys.argv[1]](Path(sys.argv[2]))
