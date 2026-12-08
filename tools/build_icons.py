#!/usr/bin/env python3
"""Draws the launcher icons of all the themes of the app: the vector resources, the PNGs for old phones and the pictures of the docs.

The one mark of the app (a white sheet with a folded corner and three lines of a list) stays; what changes from theme to theme is
the gradient behind it, the colours of the list and a glow in the corner. The gradients are read from
app/src/main/java/app/fileviewer/ThemeCatalog.kt, so the icon of a theme always has the colours of its theme (a unit test,
ThemeResourcesTest, checks that). Run it from the project folder after a theme was added or changed:

    python3 -I tools/build_icons.py

It needs rsvg-convert (librsvg) and Pillow. The first theme (teal) keeps the colours that the icon has had since 2.1.

What it writes (res = app/src/main/res; <s> is "" for the first theme and "_<id>" for the others):
    res/drawable/ic_launcher_background<s>.xml, ic_launcher_foreground<s>.xml, ic_logo_mark<s>.xml
    res/mipmap-anydpi-v26/ic_launcher<s>.xml, ic_launcher<s>_round.xml
    res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher<s>.png, ic_launcher<s>_round.png
    docs/assets/logo.svg, logo-512.png, icons.png
The monochrome layer (res/drawable/ic_launcher_monochrome.xml) is one for all the icons and is not touched.
"""
import io
import math
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / "app/src/main/java/app/fileviewer/ThemeCatalog.kt"
RES = ROOT / "app/src/main/res"
DOCS = ROOT / "docs/assets"

DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}

# ---------------------------------------------------------------------------------------------------------------------------
# The colour arithmetic of ThemeColors.kt (OKLab and tones), so that the colours of an icon are made the way the app makes its own.


def to_linear(channel):
    v = channel / 255.0
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def from_linear(x):
    v = min(max(x, 0.0), 1.0)
    s = 12.92 * v if v <= 0.0031308 else 1.055 * v ** (1.0 / 2.4) - 0.055
    return min(max(int(math.floor(s * 255.0 + 0.5)), 0), 255)


def luminance(rgb):
    r, g, b = rgb
    return 0.2126 * to_linear(r) + 0.7152 * to_linear(g) + 0.0722 * to_linear(b)


def tone_of(rgb):
    y = luminance(rgb)
    f = y ** (1.0 / 3.0) if y > 216.0 / 24389.0 else (24389.0 / 27.0 * y + 16.0) / 116.0
    return 116.0 * f - 16.0


def to_lch(rgb):
    r, g, b = (to_linear(c) for c in rgb)
    l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1.0 / 3.0)
    m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1.0 / 3.0)
    s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1.0 / 3.0)
    lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
    a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
    bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    return lightness, math.hypot(a, bb), math.degrees(math.atan2(bb, a)) % 360.0


def linear_of(l, c, h):
    rad = math.radians(h)
    a = c * math.cos(rad)
    b = c * math.sin(rad)
    l3 = (l + 0.3963377774 * a + 0.2158037573 * b) ** 3
    m3 = (l - 0.1055613458 * a - 0.0638541728 * b) ** 3
    s3 = (l - 0.0894841775 * a - 1.2914855480 * b) ** 3
    return (
        4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3,
        -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3,
        -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3,
    )


def in_gamut(rgb):
    return all(-1e-4 <= v <= 1.0 + 1e-4 for v in rgb)


def lch_color(l, c, h):
    if l <= 0.0:
        return (0, 0, 0)
    if l >= 1.0:
        return (255, 255, 255)
    wanted = max(c, 0.0)
    rgb = linear_of(l, wanted, h)
    if not in_gamut(rgb):
        low, high = 0.0, wanted
        for _ in range(24):
            mid = (low + high) / 2.0
            if in_gamut(linear_of(l, mid, h)):
                low = mid
            else:
                high = mid
        rgb = linear_of(l, low, h)
    return tuple(from_linear(v) for v in rgb)


def tone_color(hue, chroma, tone):
    if tone <= 0.0:
        return (0, 0, 0)
    if tone >= 100.0:
        return (255, 255, 255)
    low, high = 0.0, 1.0
    for _ in range(40):
        mid = (low + high) / 2.0
        if tone_of(lch_color(mid, chroma, hue)) < tone:
            low = mid
        else:
            high = mid
    return lch_color((low + high) / 2.0, chroma, hue)


def hex6(rgb):
    return "#%02X%02X%02X" % tuple(rgb)


# ---------------------------------------------------------------------------------------------------------------------------
# The themes and their palettes


class Theme:
    def __init__(self, ident, hue, chroma, stops):
        self.id = ident
        self.hue = hue
        self.chroma = chroma
        self.stops = stops  # three colours as (r, g, b)
        self.suffix = "" if ident == "teal" else "_" + ident
        if ident == "teal":
            # The icon of the first version, to the digit.
            self.strong, self.soft, self.fold, self.glow = "#0E8F86", "#7FD1C8", "#C6F3EC", "#3EE0C2"
        else:
            self.strong = hex6(tone_color(hue, min(chroma * 1.1, 0.13), 53.0))
            self.soft = hex6(tone_color(hue, min(chroma * 0.9, 0.11), 79.0))
            self.fold = hex6(tone_color(hue, min(chroma * 0.5, 0.05), 93.0))
            end_hue = to_lch(stops[2])[2]
            self.glow = hex6(tone_color(end_hue - 17.0, 0.14, 81.0))


def read_themes():
    text = CATALOG.read_text(encoding="utf-8")
    pattern = re.compile(
        r'ThemeDef\("(\w+)",\s*([\d.]+),\s*([\d.]+),\s*stops\((0x[0-9A-Fa-f]+),\s*(0x[0-9A-Fa-f]+),\s*(0x[0-9A-Fa-f]+)\)'
    )
    themes = []
    for m in pattern.finditer(text):
        stops = []
        for value in m.groups()[3:]:
            v = int(value, 16)
            stops.append(((v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF))
        themes.append(Theme(m.group(1), float(m.group(2)), float(m.group(3)), stops))
    if not themes or themes[0].id != "teal":
        sys.exit("ThemeCatalog.kt: the themes were not found (the first one must be teal)")
    return themes


# ---------------------------------------------------------------------------------------------------------------------------
# The files

XML_HEAD = '<?xml version="1.0" encoding="utf-8"?>\n'

# The sheet, its fold and the three lines of the list, on the 108 x 108 grid of an adaptive icon.
SHEET = "M40,28H61L74,41V74a6,6 0 0 1 -6,6H40a6,6 0 0 1 -6,-6V34a6,6 0 0 1 6,-6Z"
FOLD = "M61,28L74,41H67a6,6 0 0 1 -6,-6Z"
BULLETS = ["M39.4,52a3,3 0 1,0 6,0a3,3 0 1,0 -6,0z", "M39.4,62a3,3 0 1,0 6,0a3,3 0 1,0 -6,0z", "M39.4,72a3,3 0 1,0 6,0a3,3 0 1,0 -6,0z"]
LINES = ["M49.5,52H66.5", "M49.5,62H63", "M49.5,72H58"]


def mark_paths(t, indent):
    """The paths of the mark with the colours of theme [t] (the first line and its bullet are the strong colour)."""
    colours = [t.strong, t.soft, t.soft]
    out = [f'{indent}<path android:fillColor="#FFFFFF" android:pathData="{SHEET}"/>',
           f'{indent}<path android:fillColor="{t.fold}" android:pathData="{FOLD}"/>']
    for bullet, line, colour in zip(BULLETS, LINES, colours):
        out.append(f'{indent}<path android:fillColor="{colour}" android:pathData="{bullet}"/>')
        out.append(f'{indent}<path android:pathData="{line}" android:strokeColor="{colour}" android:strokeWidth="4.2" android:strokeLineCap="round"/>')
    return "\n".join(out)


def background_xml(t):
    a, b, c = (hex6(s) for s in t.stops)
    glow = t.glow
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="20" android:startY="0"
                android:endX="88" android:endY="108">
                <item android:offset="0" android:color="{a}"/>
                <item android:offset="0.5" android:color="{b}"/>
                <item android:offset="1" android:color="{c}"/>
            </gradient>
        </aapt:attr>
    </path>
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="radial"
                android:centerX="80" android:centerY="84"
                android:gradientRadius="60">
                <item android:offset="0" android:color="#73{glow[1:]}"/>
                <item android:offset="1" android:color="#00{glow[1:]}"/>
            </gradient>
        </aapt:attr>
    </path>
</vector>
"""


def foreground_xml(t):
    return f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
{mark_paths(t, "    ")}
</vector>
"""


def mark_xml(t):
    return f"""{XML_HEAD}<!-- The sheet-and-list mark of the launcher icon, without its background tile (72 x 72 grid). -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="72dp"
    android:height="72dp"
    android:viewportWidth="72"
    android:viewportHeight="72">
    <group android:translateX="-18" android:translateY="-18">
{mark_paths(t, "        ")}
    </group>
</vector>
"""


def adaptive_xml(t):
    return f"""{XML_HEAD}<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background{t.suffix}"/>
    <foreground android:drawable="@drawable/ic_launcher_foreground{t.suffix}"/>
    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>
</adaptive-icon>
"""


def svg(t, shape):
    """The icon as a picture of the central 72 x 72 of the grid: a rounded tile ("tile"), or a circle ("round")."""
    a, b, c = (hex6(s) for s in t.stops)
    clip = '<circle cx="54" cy="54" r="36"/>' if shape == "round" else '<rect x="18" y="18" width="72" height="72" rx="15.84"/>'
    glow = t.glow
    colours = [t.strong, t.soft, t.soft]
    shapes = [f'<path d="{SHEET}" fill="#FFFFFF"/>', f'<path d="{FOLD}" fill="{t.fold}"/>']
    for i, colour in enumerate(colours):
        y = 52 + 10 * i
        end = [66.5, 63, 58][i]
        shapes.append(f'<circle cx="42.4" cy="{y}" r="3" fill="{colour}"/>')
        shapes.append(f'<path d="M49.5 {y}H{end:g}" stroke="{colour}" stroke-width="4.2" stroke-linecap="round" fill="none"/>')
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="512" height="512">\n'
        f'<clipPath id="m">{clip}</clipPath>\n'
        '<g clip-path="url(#m)"><defs>\n'
        '<linearGradient id="bg" x1="20" y1="0" x2="88" y2="108" gradientUnits="userSpaceOnUse">'
        f'<stop offset="0" stop-color="{a}"/><stop offset="0.5" stop-color="{b}"/><stop offset="1" stop-color="{c}"/></linearGradient>\n'
        '<radialGradient id="glow" cx="80" cy="84" r="60" gradientUnits="userSpaceOnUse">'
        f'<stop offset="0" stop-color="{glow}" stop-opacity="0.451"/><stop offset="1" stop-color="{glow}" stop-opacity="0"/></radialGradient>\n'
        '</defs>\n'
        '<rect width="108" height="108" fill="url(#bg)"/><rect width="108" height="108" fill="url(#glow)"/>\n'
        + "".join(shapes) +
        '</g></svg>\n'
    )


def render(svg_text, size):
    """The PNG (bytes) of an svg at size x size pixels."""
    result = subprocess.run(
        ["rsvg-convert", "-w", str(size), "-h", str(size), "-f", "png"],
        input=svg_text.encode("utf-8"), stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True,
    )
    return result.stdout


def write_text(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def write_bytes(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def icons_strip(themes):
    """One picture with the icons of all the themes in a row, for the README (transparent background)."""
    from PIL import Image

    size, gap = 112, 20
    width = len(themes) * size + (len(themes) - 1) * gap
    strip = Image.new("RGBA", (width, size), (0, 0, 0, 0))
    for i, t in enumerate(themes):
        tile = Image.open(io.BytesIO(render(svg(t, "tile"), size))).convert("RGBA")
        strip.alpha_composite(tile, (i * (size + gap), 0))
    out = io.BytesIO()
    strip.save(out, format="PNG", optimize=True)
    return out.getvalue()


def main():
    themes = read_themes()
    for t in themes:
        s = t.suffix
        write_text(RES / f"drawable/ic_launcher_background{s}.xml", background_xml(t))
        write_text(RES / f"drawable/ic_launcher_foreground{s}.xml", foreground_xml(t))
        write_text(RES / f"drawable/ic_logo_mark{s}.xml", mark_xml(t))
        write_text(RES / f"mipmap-anydpi-v26/ic_launcher{s}.xml", adaptive_xml(t))
        write_text(RES / f"mipmap-anydpi-v26/ic_launcher{s}_round.xml", adaptive_xml(t))
        tile, round_ = svg(t, "tile"), svg(t, "round")
        for density, px in DENSITIES.items():
            write_bytes(RES / f"mipmap-{density}/ic_launcher{s}.png", render(tile, px))
            write_bytes(RES / f"mipmap-{density}/ic_launcher{s}_round.png", render(round_, px))
        print(f"{t.id:9s} {hex6(t.stops[0])} {hex6(t.stops[1])} {hex6(t.stops[2])}  strong {t.strong} soft {t.soft} fold {t.fold} glow {t.glow}")
    first = themes[0]
    write_text(DOCS / "logo.svg", svg(first, "tile"))
    write_bytes(DOCS / "logo-512.png", render(svg(first, "tile"), 512))
    write_bytes(DOCS / "icons.png", icons_strip(themes))


if __name__ == "__main__":
    main()
