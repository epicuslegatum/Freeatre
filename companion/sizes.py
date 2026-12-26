"""Copies of images in exactly the size that the TV shows them, which looks sharper and loads faster.

Needs Pillow, which install.sh gets from Debian. Without it the originals are used as they are.
"""

import os
import re
import tempfile
import threading
import time

try:
    from PIL import Image
except ImportError:
    Image = None

STEP = 16
WIDTHS = range(STEP, 2560 + 1, STEP)
NAME = re.compile(r"([0-9a-f]{32}\.(?:jpg|png))-\d+\.webp")
KEEP_UNUSED = 60 * 24 * 3600
AVAILABLE = Image is not None

# Each can briefly need a lot of memory
slots = threading.Semaphore(2)


def make(source, width):
    with slots, Image.open(source) as image:
        if image.width <= width:
            size = image.size
        else:
            size = (width, max(1, round(image.height * width / image.width)))
            # JPEGs can be opened at a fraction of their size, which is much quicker. Leaves enough for a good result
            image.draft("RGB", (size[0] * 2, size[1] * 2))
        see_through = image.mode in ("RGBA", "LA", "PA") or "transparency" in image.info
        image = image.convert("RGBA" if see_through else "RGB")
        if image.size != size:
            image = image.resize(size, Image.Resampling.LANCZOS)
        with tempfile.SpooledTemporaryFile() as file:
            if see_through:
                image.save(file, "WEBP", lossless=True, quality=60, method=4)
            else:
                image.save(file, "WEBP", quality=92, method=4)
            file.seek(0)
            return file.read()


def get(folder, source, width):
    """An image's copy, which is kept in folder for next time"""
    path = folder / f"{source.name}-{width}.webp"
    try:
        data = path.read_bytes()
        if time.time() - path.stat().st_mtime > 24 * 3600:
            # So that tidy_up() knows it's still used
            os.utime(path)
        return data
    except FileNotFoundError:
        pass
    data = make(source, width)
    folder.mkdir(exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as temporary:
        temporary.write(data)
    os.replace(temporary.name, path)
    return data


def tidy_up(folder, originals):
    """Delete copies of images that have gone, and in sizes that aren't used any more"""
    if not folder.exists():
        return
    for path in folder.iterdir():
        found = NAME.fullmatch(path.name)
        try:
            old = time.time() - path.stat().st_mtime
            if old > KEEP_UNUSED or (old > 3600 and not (found and (originals / found[1]).exists())):
                path.unlink()
        except OSError as ex:
            print(f"Can't delete {path}: {ex!r}", flush=True)
