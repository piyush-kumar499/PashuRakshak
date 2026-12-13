#!/usr/bin/env python
"""Render the PashuRakshak launcher icons from the SVG sources in design/icons.

Each source SVG contains the complete 1024x1024 artwork:
  * everything between "<!-- background -->" and the emblem group is the
    adaptive-icon background layer,
  * the emblem group is the foreground layer.

The script splits the two layers, renders them through headless Chrome (so all
SVG gradients and filters survive), then writes:

  mipmap-<density>/ic_launcher.png          legacy square icon
  mipmap-<density>/ic_launcher_round.png    legacy circular icon
  mipmap-<density>/ic_launcher_background.png   adaptive background layer
  mipmap-<density>/ic_launcher_foreground.png   adaptive foreground layer

Usage:  python scripts/generate-app-icons.py
Requires: Chrome or Edge, Pillow.
"""

from __future__ import annotations

import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
DESIGN = ROOT / "design" / "icons"

# density bucket -> (legacy icon px for 48dp, adaptive layer px for 108dp)
DENSITIES = {
    "mdpi": (48, 108),
    "hdpi": (72, 162),
    "xhdpi": (96, 216),
    "xxhdpi": (144, 324),
    "xxxhdpi": (192, 432),
}

APPS = {
    "farmer": {
        "module": "app-farmer",
        "svg": DESIGN / "farmer.svg",
        "background": "#0E3A22",
    },
    "vet": {
        "module": "app-vet",
        "svg": DESIGN / "vet.svg",
        "background": "#00333C",
    },
}

BACKGROUND_MARKER = "<!-- background -->"
FOREGROUND_MARKER = '<g transform="translate(512 505)'

CANVAS = 1024

BROWSERS = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
]


def find_browser() -> str:
    for candidate in BROWSERS:
        if Path(candidate).is_file():
            return candidate
    raise SystemExit("No Chrome or Edge found; install one or set the path in BROWSERS.")


def split_source(svg: str) -> tuple[str, str, str]:
    """Return (head, background_layer, foreground_layer) for one SVG source."""
    if BACKGROUND_MARKER not in svg:
        raise SystemExit(f"missing {BACKGROUND_MARKER!r} marker")
    head, rest = svg.split(BACKGROUND_MARKER, 1)
    head = head.rstrip() + "\n"
    if FOREGROUND_MARKER not in rest:
        raise SystemExit(f"missing foreground marker {FOREGROUND_MARKER!r}")
    background, foreground = rest.split(FOREGROUND_MARKER, 1)
    foreground = FOREGROUND_MARKER + foreground.rsplit("</svg>", 1)[0]
    return head, background, foreground


def render_html(browser: str, html: str, out: Path) -> Image.Image:
    with tempfile.TemporaryDirectory() as tmp:
        tmpdir = Path(tmp)
        page = tmpdir / "icon.html"
        page.write_text(html, encoding="utf-8")
        png = tmpdir / "icon.png"
        subprocess.run(
            [
                browser,
                "--headless=new",
                "--disable-gpu",
                "--hide-scrollbars",
                "--force-device-scale-factor=1",
                "--default-background-color=00000000",
                f"--window-size={CANVAS},{CANVAS}",
                f"--screenshot={png}",
                page.as_uri(),
            ],
            check=False,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        if not png.is_file():
            raise SystemExit(f"render failed for {out.name}")
        image = Image.open(png).convert("RGBA")
        if image.size != (CANVAS, CANVAS):
            raise SystemExit(f"unexpected render size {image.size} for {out.name}")
        return image


def page_for(image_svg: str) -> str:
    return (
        "<!doctype html><html><head><meta charset='utf-8'>"
        "<style>html,body{margin:0;padding:0;background:transparent;"
        f"overflow:hidden}}img{{display:block;width:{CANVAS}px;height:{CANVAS}px}}"
        "</style></head><body>"
        f"{image_svg}"
        "</body></html>"
    )


def square_mask(size: int, radius_ratio: float) -> Image.Image:
    """Antialiased rounded-square alpha mask at 4x supersampling."""
    scale = 4
    big = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(big)
    radius = int(size * scale * radius_ratio)
    draw.rounded_rectangle((0, 0, size * scale - 1, size * scale - 1), radius=radius, fill=255)
    return big.resize((size, size), Image.LANCZOS)


def circle_mask(size: int) -> Image.Image:
    scale = 4
    big = Image.new("L", (size * scale, size * scale), 0)
    draw = ImageDraw.Draw(big)
    draw.ellipse((0, 0, size * scale - 1, size * scale - 1), fill=255)
    return big.resize((size, size), Image.LANCZOS)


def write_layer(module: Path, density: str, name: str, image: Image.Image, size: int) -> None:
    target = module / "src" / "main" / "res" / f"mipmap-{density}" / name
    target.parent.mkdir(parents=True, exist_ok=True)
    image.resize((size, size), Image.LANCZOS).save(target, "PNG", optimize=True)


def main() -> int:
    browser = find_browser()
    for app, spec in APPS.items():
        module = ROOT / spec["module"]
        svg = spec["svg"].read_text(encoding="utf-8")
        head, background_layer, foreground_layer = split_source(svg)

        background = render_html(browser, page_for(head + background_layer + "</svg>"), Path("background"))
        foreground = render_html(browser, page_for(head + foreground_layer + "</svg>"), Path("foreground"))

        composite = Image.alpha_composite(background, foreground)

        round_mask = circle_mask(CANVAS)
        rounded = composite.copy()
        rounded.putalpha(round_mask)

        for density, (legacy_px, adaptive_px) in DENSITIES.items():
            write_layer(module, density, "ic_launcher.png", composite, legacy_px)
            write_layer(module, density, "ic_launcher_round.png", rounded, legacy_px)
            write_layer(module, density, "ic_launcher_background.png", background, adaptive_px)
            write_layer(module, density, "ic_launcher_foreground.png", foreground, adaptive_px)

        preview = module / "src" / "main" / "res" / "mipmap-xxxhdpi"
        print(f"{app}: wrote 20 bitmaps under {preview.parent.relative_to(ROOT)}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
