# /// script
# requires-python = ">=3.10"
# dependencies = ["resvg-py==0.5.0", "pillow==13.0.0"]
# ///
"""Render a Google Play feature graphic (1024 x 500, opaque 24-bit PNG) with the app fonts.

uv run --script tools/design/render_feature_graphic.py \
  tools/design/feature-graphic-fr.svg ui/src/commonMain/composeResources/font \
  docs/store/aqualog-play-feature-graphic-fr.png
"""

import sys
from io import BytesIO
from pathlib import Path

import resvg_py
from PIL import Image, PngImagePlugin

svg, fonts, out = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
png = resvg_py.svg_to_bytes(
    svg_string=svg.read_text(), width=1024, height=500, skip_system_fonts=True, font_dirs=[fonts],
)
meta = PngImagePlugin.PngInfo()
meta.add(b"sRGB", b"\x00")
with Image.open(BytesIO(bytes(png))) as image:
    assert image.convert("RGBA").getchannel("A").getextrema() == (255, 255), "not opaque"
    image.convert("RGB").save(out, optimize=True, pnginfo=meta)
with Image.open(out) as image:
    print(out, image.size, image.mode, out.stat().st_size, "bytes")
