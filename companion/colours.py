"""A colour for each picture to fade into: one that's in it, but dark enough to put text on."""

import colorsys
import re

import sizes

# How bright it can be, as light looks to the eye, and for any one of red, green and blue
BRIGHTEST = 0.035
STRONGEST = 0.13
SAMPLES = 24
HUES = 12
# Below this there isn't really a colour to find
GREY = 0.06
BLURHASH = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~"


def dark(red, green, blue):
    """The same colour with less light, from and to numbers up to 1"""
    light = [c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in (red, green, blue)]
    seen = 0.2126 * light[0] + 0.7152 * light[1] + 0.0722 * light[2]
    scale = min(1, BRIGHTEST / max(seen, 1e-6), STRONGEST / max(*light, 1e-6))
    screen = [c * 12.92 if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055 for c in (c * scale for c in light)]
    return "#" + "".join(f"{round(max(0, min(1, c)) * 255):02x}" for c in screen)


def average(pixels):
    return [sum(p[i] for p in pixels) / len(pixels) for i in range(3)]


def pick(pixels):
    """The most common hue, counting strong colours for more, or a plain average if it's nearly grey"""
    groups = [[0.0, []] for _ in range(HUES)]
    for pixel in pixels:
        strength = max(pixel) - min(pixel)
        group = groups[int(colorsys.rgb_to_hsv(*pixel)[0] * HUES) % HUES]
        group[0] += strength
        if strength > GREY:
            group[1].append(pixel)
    strength, best = max(groups, key=lambda g: g[0])
    return average(best if best and strength / len(pixels) > GREY / 2 else pixels)


def of_file(path):
    """From the part of a picture that's beside the fade, or None if that can't be worked out"""
    if not sizes.AVAILABLE:
        return None
    try:
        with sizes.slots, sizes.Image.open(path) as image:
            image.draft("RGB", (SAMPLES * 4, SAMPLES * 4))
            image = image.convert("RGB")
            small = image.resize((SAMPLES, SAMPLES), sizes.Image.Resampling.BOX, (0, image.height * 0.45, image.width, image.height))
            data = small.tobytes()
    except (OSError, ValueError, SyntaxError) as ex:
        print(f"Can't find a colour in {path}: {ex!r}", flush=True)
        return None
    return dark(*pick([[c / 255 for c in data[i : i + 3]] for i in range(0, len(data), 3)]))


def of_blurhash(text):
    """Jellyfin already has one of these for its own images, which starts with the average colour"""
    if not re.fullmatch(r"[0-9A-Za-z#$%*+,\-.:;=?@\[\]^_{|}~]{6,}", text or ""):
        return None
    value = 0
    for letter in text[2:6]:
        value = value * 83 + BLURHASH.index(letter)
    return dark(*((value >> shift & 255) / 255 for shift in (16, 8, 0)))


def of_item(item):
    """For when a card uses Jellyfin's own images"""
    hashes = item.get("ImageBlurHashes") or {}
    found = {kind: of_blurhash(next(iter((hashes.get(kind) or {}).values()), None)) for kind in ("Primary", "Backdrop")}
    return {kind: colour for kind, colour in found.items() if colour}
