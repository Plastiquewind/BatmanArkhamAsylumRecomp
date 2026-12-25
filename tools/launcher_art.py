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


def splash(target, width=2880, height=1080):
    """The loading screen on Android, from Play until the game's first frame. GameActivity scales it to fill the
    screen and crops the rest, so it is wider (24:9) than any phone: only the wall at the sides is cut, never the
    title or Batman's head."""
    picture = widened(source(), width, height)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=90, optimize=True)


def backdrop(target, width=1920, height=1080):
    """The launcher's background: the splash darkened, since the launcher's cards and texts lie over it."""
    from PIL import ImageEnhance
    picture = ImageEnhance.Brightness(widened(source(), width, height)).enhance(0.7)
    target.parent.mkdir(parents=True, exist_ok=True)
    picture.save(target, quality=88, optimize=True)


def extract_icon_from_exe():
    """The game's own Windows icon (RT_ICON, largest entry) extracted from ShippingPC-BmGame.exe."""
    import struct, io
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ext/x86-recomp-lifter/tools"))
    import pefile
    from PIL import Image

    exe_path = Path(local_paths.game_dir()) / "Binaries/ShippingPC-BmGame.exe"
    pe = pefile.PE(str(exe_path))
    pe.parse_data_directories([7])

    best = None
    for rsrc_type in pe.DIRECTORY_ENTRY_RESOURCE.entries:
        if rsrc_type.id != 3:
            continue
        for rsrc_id in rsrc_type.directory.entries:
            for lang in rsrc_id.directory.entries:
                data_rva = lang.data.struct.OffsetToData
                data_size = lang.data.struct.Size
                raw = pe.get_memory_mapped_image()[data_rva:data_rva + data_size]
                if data_size < 16:
                    continue
                w = struct.unpack_from('<I', raw, 4)[0]
                h = struct.unpack_from('<I', raw, 8)[0] // 2
                if w > 512 or w < 8 or h != w:
                    continue
                # XOR pixel data starts after BITMAPINFOHEADER (40 bytes)
                xor_size = w * h * 4
                if data_size < 40 + xor_size:
                    continue
                xor_data = raw[40:40 + xor_size]
                # Build a proper top-down 32-bit BMP
                bmp = bytearray(b'BM')
                bmp.extend(struct.pack('<I', 14 + 40 + xor_size))
                bmp.extend(struct.pack('<HH', 0, 0))
                bmp.extend(struct.pack('<I', 14 + 40))
                bmp.extend(struct.pack('<I', 40))
                bmp.extend(struct.pack('<ii', w, h))
                bmp.extend(struct.pack('<HHI', 1, 32, 0))
                bmp.extend(struct.pack('<IIIIII', xor_size, 0, 0, 0, 0, 0))
                bmp.extend(xor_data)
                img = Image.open(io.BytesIO(bytes(bmp))).convert('RGB')
                if best is None or img.size[0] * img.size[1] > best.size[0] * best.size[1]:
                    best = img
    return best


def icon(target, size=432):
    """The app icon's picture over the whole 108 dp adaptive canvas (432 px, xxxhdpi): the game's own Windows
    icon (Batman's head from ShippingPC-BmGame.exe) centred inside the 72 dp every mask shows, with the splash's
    sky colour filling the rest. The repository holds none of the game's art."""
    from PIL import Image, ImageFilter, ImageEnhance
    from pathlib import Path
    target = Path(target)
    image = extract_icon_from_exe()
    if image is None:
        raise SystemExit("Could not extract an icon from the game's executable")

    # Sky colour from the splash's top edge
    splash = source()
    sky = splash.getpixel((splash.width - 1, 0))

    canvas = Image.new("RGB", (size, size), sky)
    # Fit the icon inside the 72 dp safe circle (302 px at 432), centred
    fit = int(size * 0.7)
    icon_img = image.resize((fit, fit), Image.LANCZOS)
    canvas.paste(icon_img, ((size - fit) // 2, (size - fit) // 2))
    target.parent.mkdir(parents=True, exist_ok=True)
    target = Path(target)
    canvas.save(target, optimize=True)


if __name__ == "__main__":
    {"backdrop": backdrop, "splash": splash, "icon": icon}[sys.argv[1]](Path(sys.argv[2]))
