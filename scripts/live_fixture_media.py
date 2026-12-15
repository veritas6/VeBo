"""Synthetic Live fixture patterns; regenerate with python scripts/live_fixture_media.py.

Each 480x270 AVC clip has four five-second stages. The stationary background
identifies the paired media; a bright square moves across four disjoint cells.
The still covers have different backgrounds and no square.
"""
from pathlib import Path
import subprocess

from PIL import Image, ImageDraw

GRID = (16, 9)
SIZE = (480, 270)
STAGE_SECONDS = 5
STAGES = (1, 2, 3, 4)
BACKGROUNDS = {
    "first": ((40, 95, 155), (70, 135, 195)),
    "second": ((145, 65, 40), (195, 110, 65)),
    "first-cover": ((65, 125, 65), (100, 170, 100)),
    "second-cover": ((125, 65, 135), (170, 100, 180)),
    "static": ((128, 128, 128), (128, 128, 128)),
}


def pattern(asset, stage=None):
    """Return a tiny RGB reference raster in media-relative grid coordinates."""
    background, accent = BACKGROUNDS[asset]
    image = Image.new("RGB", GRID, background)
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 0, 15, 1), fill=accent)
    draw.rectangle((0, 7, 15, 8), fill=accent)
    if stage is not None:
        x = (1, 5, 9, 13)[stage - 1] if asset == "first" else (13, 9, 5, 1)[stage - 1]
        draw.rectangle((x, 3, x + 1, 5), fill=(245, 245, 245))
    return image


def generate(directory):
    for asset, filename in (("first", "live-motion.mp4"), ("second", "live-motion-2.mp4")):
        raw = b"".join(pattern(asset, stage).resize(SIZE, Image.Resampling.NEAREST).tobytes()
                       for stage in STAGES)
        # Input is one image per stage; the fps filter repeats it at 24 fps.
        subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
                        "-f", "rawvideo", "-pixel_format", "rgb24", "-video_size", "480x270",
                        "-framerate", f"1/{STAGE_SECONDS}", "-i", "pipe:0", "-vf", "fps=24",
                        "-c:v", "libx264", "-pix_fmt", "yuv420p", "-movflags", "+faststart",
                        str(directory / filename)], input=raw, check=True)
    for asset, filename in (("first-cover", "live-cover-1.jpg"), ("second-cover", "live-cover-2.jpg")):
        pattern(asset).resize(SIZE, Image.Resampling.NEAREST).save(directory / filename, quality=95)


if __name__ == "__main__":
    generate(Path(__file__).resolve().parents[1] / "fixtures" / "sanitized" / "media")
