"""Extract the lunation GIF into per-frame WebP assets for the app.

Usage: python3 tools/extract_frames.py Lunar_libration_with_phase_Oct_2007.gif
Frame i is at 2007-10-11 00:00 UT + 12h * i (see MoonFrames.kt).
"""
import sys
from pathlib import Path
from PIL import Image, ImageDraw

SIZE = 640  # native GIF width; frames are cropped square, not scaled
out = Path(__file__).resolve().parent.parent / "app/src/main/assets/phases"
out.mkdir(parents=True, exist_ok=True)

gif = Image.open(sys.argv[1])
for i in range(gif.n_frames):
    gif.seek(i)
    frame = gif.convert("RGB")
    ImageDraw.Draw(frame).rectangle((0, 0, frame.width, 24), fill=(0, 0, 0))  # timestamp text
    w, h = frame.size
    side = min(w, h)
    frame = frame.crop(((w - side) // 2, (h - side) // 2, (w + side) // 2, (h + side) // 2))
    if frame.size != (SIZE, SIZE):
        frame = frame.resize((SIZE, SIZE), Image.LANCZOS)
    frame.save(out / f"{i:02d}.webp", quality=88, method=6)
print(f"wrote {gif.n_frames} frames to {out}")
