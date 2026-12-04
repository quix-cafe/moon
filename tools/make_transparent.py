#!/usr/bin/env python3
"""Remove the black background from moon phase images, leaving a smooth transparent edge.

Usage:
    python3 tools/make_transparent.py [path ...]

Defaults to all .webp and .png images in app/src/main/assets/phases/.
"""

import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image

DEFAULT_DIR = Path(__file__).resolve().parent.parent / "app/src/main/assets/phases"
SUPPORTED_EXTS = {".png", ".webp"}

# Brightness threshold separating the moon disc (including earthshine) from black space.
DISC_THRESHOLD = 10
# Slight inset (px) trims the dark anti-aliased halo baked against the original black background.
EDGE_INSET_PX = 0.75
# Width (px) of the smooth anti-aliased alpha transition at the limb.
FEATHER_PX = 1.5


def make_transparent(path: Path) -> tuple[float, float, float]:
    """Convert an image's black space background to transparent RGBA in place."""
    img = Image.open(path).convert("RGBA")
    arr = np.array(img, dtype=np.uint8)
    h, w = arr.shape[:2]

    # Identify moon disc pixels (earthshine limb is >= ~14; space is 0-2).
    # Use the bounding box so dark craters/shadows inside the disc don't shrink the radius.
    max_rgb = arr[:, :, :3].max(axis=2)
    mask = max_rgb >= DISC_THRESHOLD
    ys, xs = np.nonzero(mask)
    if xs.size == 0:
        raise ValueError(f"No moon disc found in {path}")

    x0, x1 = int(xs.min()), int(xs.max())
    y0, y1 = int(ys.min()), int(ys.max())
    cx = (x0 + x1) / 2.0
    cy = (y0 + y1) / 2.0
    radius = ((x1 - x0) + (y1 - y0)) / 4.0

    # Smooth circular alpha mask with a slight inset to eliminate black fringing.
    yy, xx = np.ogrid[:h, :w]
    dist = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
    outer = radius - EDGE_INSET_PX
    inner = outer - FEATHER_PX
    alpha = np.clip((outer - dist) / FEATHER_PX, 0.0, 1.0)
    alpha_u8 = np.rint(alpha * 255.0).astype(np.uint8)

    # Zero RGB on fully transparent pixels for clean filtering and smaller files.
    out = arr.copy()
    out[alpha_u8 == 0, :3] = 0
    out[:, :, 3] = alpha_u8

    result = Image.fromarray(out, mode="RGBA")
    if path.suffix.lower() == ".webp":
        result.save(path, format="WEBP", quality=88, method=6)
    else:
        result.save(path, format="PNG", optimize=True)

    return cx, cy, radius


def collect_targets(args: list[str]) -> list[Path]:
    paths = [Path(a) for a in args] if args else [DEFAULT_DIR]
    targets: list[Path] = []
    for p in paths:
        if p.is_dir():
            targets.extend(
                sorted(f for f in p.iterdir() if f.is_file() and f.suffix.lower() in SUPPORTED_EXTS)
            )
        elif p.is_file() and p.suffix.lower() in SUPPORTED_EXTS:
            targets.append(p)
    return targets


def main() -> None:
    targets = collect_targets(sys.argv[1:])
    if not targets:
        sys.exit("No .png or .webp images found.")

    radii = []
    for path in targets:
        _, _, r = make_transparent(path)
        radii.append(r)

    print(
        f"Processed {len(targets)} images with transparent backgrounds "
        f"(moon radius {min(radii):.1f}..{max(radii):.1f} px)."
    )


if __name__ == "__main__":
    main()
