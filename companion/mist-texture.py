"""Makes the picture of fog that the TV app and the web page's preview both use. Only needed for changing it.

It needs numpy and Pillow: python3 mist-texture.py
"""

from pathlib import Path

import numpy as np
from PIL import Image

SIZE = 512
HERE = Path(__file__).resolve().parent
OUTPUTS = [HERE / "web/mist.webp", HERE.parent / "app/src/main/res/drawable-nodpi/mist.webp"]
random = np.random.default_rng(11)


def noise(x, y, cells):
    """Smooth random numbers from 0 to 1, with this many across"""
    grid = random.random((cells + 3, cells + 3))
    x, y = x * cells % cells, y * cells % cells
    column, row = x.astype(int), y.astype(int)
    fx, fy = (t * t * t * (t * (t * 6 - 15) + 10) for t in (x - column, y - row))
    top = grid[row, column] * (1 - fx) + grid[row, column + 1] * fx
    bottom = grid[row + 1, column] * (1 - fx) + grid[row + 1, column + 1] * fx
    return top * (1 - fy) + bottom * fy


def layers(x, y, cells, count):
    total = sum(noise(x, y, cells * 2**i) * 0.5**i for i in range(count))
    return total / sum(0.5**i for i in range(count))


y, x = np.mgrid[0:SIZE, 0:SIZE] / SIZE * 0.8 + 0.1
# Bending it by more of the same is what turns blobs into wisps
for amount in (0.10, 0.07):
    x, y = x + (layers(x, y, 3, 3) - 0.5) * amount * 2, y + (layers(x, y, 3, 3) - 0.5) * amount * 2
fog = layers(x, y, 7, 5)
low, high = np.percentile(fog, (4, 99.7))
fog = np.clip((fog - low) / (high - low), 0, 1)
fog = fog**1.4
# A little grain, so that such gentle changes don't show as steps on a dark screen
alpha = np.clip(fog * 255 + random.uniform(-3, 3, fog.shape), 0, 255).astype(np.uint8)
image = Image.merge("RGBA", [Image.new("L", (SIZE, SIZE), 255)] * 3 + [Image.fromarray(alpha)])
for output in OUTPUTS:
    output.parent.mkdir(exist_ok=True)
    image.save(output, lossless=True)
    print(output, output.stat().st_size)
