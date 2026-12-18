#!/usr/bin/env python3
"""Generate the golden PPLA byte fixture `ppla-row-synthetic.bin`.

Builds a font-free synthetic 688x240 1-bit image from a deterministic integer
formula and encodes it with the hardware-proven Argox OS-214NU spike script
(`gen_spike_files.py`: module A, 1-bit BMP `b`, top-down wire row order,
metric `m` placement with 12 dots = 1.5 mm -> 0015 row lift, 0 col offset).

Run with:
  /tmp/argox-spike-venv/bin/python src/test/resources/label/make_ppla_fixture.py
"""

import argparse
import hashlib
import importlib.util
from pathlib import Path

try:
    from PIL import Image
except ImportError:
    Image = None

DEFAULT_SPIKE_SCRIPT = Path(
    "/home/ubuntu/Projects/pmm/mpos/operation/tasks/"
    "argox-os214nu-hardware-spike/gen_spike_files.py"
)

WIDTH = 688
HEIGHT = 240
IMAGE_NAME = "L1"
LIFT_DOTS = 12  # 1.5 mm at 8 dots/mm -> PPLA metric 0015
COL_DOTS = 0


def is_black(x, y):
    """Deterministic synthetic 688x240 1-bit pixel formula (must match PplaEncoderTest)."""
    # 2-px black border around the entire row image
    if x < 2 or x >= WIDTH - 2 or y < 2 or y >= HEIGHT - 2:
        return True
    # Single-pixel diagonal from top-left to bottom-right (breaks vertical/horizontal symmetry)
    if x == y:
        return True
    # Asymmetric top-left marker bar (breaks top-vs-bottom symmetry)
    if 6 <= y < 14 and 10 <= x < 90:
        return True
    # Single-pixel stride pattern across all 8 bit positions and into the final byte before 4-byte padding
    if y == 4 and (x % 9 == 0):
        return True
    # 8-px checkerboard in the interior
    if 16 <= x < WIDTH - 16 and 16 <= y < HEIGHT - 16:
        return ((x // 8) + (y // 8)) % 2 == 0
    return False


class _GridBitmap:
    """Minimal PIL.Image-compatible 1-bit grid fallback when Pillow is absent."""

    def __init__(self, width, height):
        self.size = (width, height)
        self._data = [[1] * width for _ in range(height)]

    def load(self):
        return self

    def __getitem__(self, xy):
        x, y = xy
        return self._data[y][x]

    def __setitem__(self, xy, val):
        x, y = xy
        self._data[y][x] = val


def build_synthetic_image():
    if Image is not None:
        img = Image.new("1", (WIDTH, HEIGHT), 1)
    else:
        img = _GridBitmap(WIDTH, HEIGHT)
    px = img.load()
    for y in range(HEIGHT):
        for x in range(WIDTH):
            if is_black(x, y):
                px[x, y] = 0
    return img


def load_spike_module(spike_path):
    spec = importlib.util.spec_from_file_location("gen_spike_files", str(spike_path))
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Could not load spike script at {spike_path}")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--spike-script",
        type=Path,
        default=DEFAULT_SPIKE_SCRIPT,
        help=f"Path to gen_spike_files.py (default: {DEFAULT_SPIKE_SCRIPT})",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=Path(__file__).resolve().parent / "ppla-row-synthetic.bin",
        help="Output path for the golden binary fixture.",
    )
    args = parser.parse_args()

    spike = load_spike_module(args.spike_script)
    img = build_synthetic_image()
    payload = spike.build_ppla_image_label(
        img,
        IMAGE_NAME,
        "bmp-a",
        bmp_row_order="topdown",
        place_row_dots=LIFT_DOTS,
        place_col_dots=COL_DOTS,
        metric_coords=True,
    )

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(payload)

    # Self-verify with the spike's own structural parser.
    events = spike.parse_ppla_prn(args.output)
    assert len(events) == 3, f"expected 3 PPLA events, got {len(events)}"
    assert events[0] == {"type": "delete", "module": "A", "ftype": "G", "name": IMAGE_NAME}
    assert events[1]["type"] == "image" and events[1]["width"] == WIDTH and events[1]["height"] == HEIGHT
    assert events[2]["type"] == "format" and events[2]["lines"] == [
        b"m",
        b"D11",
        f"1Y11000{spike.dots_to_ppla_metric(LIFT_DOTS):04d}{spike.dots_to_ppla_metric(COL_DOTS):04d}{IMAGE_NAME}".encode("ascii"),
        b"E",
    ]

    digest = hashlib.sha256(payload).hexdigest()
    print(f"Wrote {args.output} ({len(payload)} bytes, sha256={digest})")


if __name__ == "__main__":
    main()
