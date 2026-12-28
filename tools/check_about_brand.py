"""Check the accessible company lockup, official logo and visible registration mark.

Usage: python3 tools/check_about_brand.py about.png about.xml
Only the Python standard library is required, including on the modern runner.
"""
import argparse
from dataclasses import dataclass
from functools import lru_cache
import heapq
import math
from pathlib import Path
import re
from statistics import median
import struct
import xml.etree.ElementTree as ET
import zlib


SIGNATURE = Path(__file__).resolve().parents[1] / "app/src/main/res/drawable-nodpi/buzin_solutions_logo_registered.png"
LIGHT_SIGNATURE = SIGNATURE.with_name("buzin_solutions_logo_light_registered.png")
# The approved composite extends the original 640 × 238 artwork to the
# right, with the professionally positioned registration glyph in that strip.
BASE_WIDTH = 640
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"


@dataclass(frozen=True)
class Raster:
    width: int
    height: int
    channels: int
    pixels: bytes

    def pixel(self, x, y):
        offset = (y * self.width + x) * self.channels
        return self.pixels[offset:offset + self.channels]


def _paeth(a, b, c):
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    return a if pa <= pb and pa <= pc else b if pb <= pc else c


def read_png(path):
    """Decode truecolor/RGBA 8-bit, noninterlaced PNGs from Android captures.

    Reject malformed/unsupported images instead of silently accepting a partial
    screenshot; implement all five PNG row filters, including Paeth.
    """
    data = Path(path).read_bytes()
    assert data.startswith(PNG_MAGIC), f"Not a PNG: {path}"
    position, header, ended = 8, None, False
    compressed = []
    while position + 12 <= len(data):
        length, kind = struct.unpack_from(">I4s", data, position)
        end = position + 8 + length
        assert end + 4 <= len(data), f"Truncated PNG chunk: {path}"
        payload = data[position + 8:end]
        assert zlib.crc32(kind + payload) == struct.unpack_from(">I", data, end)[0], f"Invalid PNG CRC: {path}"
        position = end + 4
        if kind == b"IHDR":
            assert header is None and length == 13 and not compressed, f"Invalid PNG header: {path}"
            header = struct.unpack(">IIBBBBB", payload)
        elif kind == b"IDAT":
            assert header is not None, f"Missing PNG header: {path}"
            compressed.append(payload)
        elif kind == b"IEND":
            assert length == 0, f"Invalid PNG end: {path}"
            ended = True
            break
    assert header and compressed and ended and position == len(data), f"Incomplete PNG: {path}"
    width, height, depth, color, compression, filtering, interlace = header
    assert 0 < width * height <= 35_000_000 and depth == 8 and color in (2, 6) and not (compression or filtering or interlace), f"Unsupported PNG format: {path}"
    channels = 3 if color == 2 else 4
    stride = width * channels
    expected = height * (stride + 1)
    decoder = zlib.decompressobj()
    raw = decoder.decompress(b"".join(compressed), expected + 1)
    assert len(raw) == expected and decoder.eof and not decoder.unused_data, f"Invalid PNG pixel data: {path}"
    previous = bytearray(stride)
    pixels = bytearray()
    for position in range(0, len(raw), stride + 1):
        mode = raw[position]
        row = bytearray(raw[position + 1:position + stride + 1])
        if mode == 1:
            for i in range(channels, stride):
                row[i] = (row[i] + row[i - channels]) & 255
        elif mode == 2:
            row = bytearray((a + b) & 255 for a, b in zip(row, previous))
        elif mode == 3:
            for i in range(stride):
                left = row[i - channels] if i >= channels else 0
                row[i] = (row[i] + ((left + previous[i]) >> 1)) & 255
        elif mode == 4:
            for i in range(stride):
                left = row[i - channels] if i >= channels else 0
                upper_left = previous[i - channels] if i >= channels else 0
                row[i] = (row[i] + _paeth(left, previous[i], upper_left)) & 255
        else:
            assert mode == 0, f"Unsupported PNG row filter: {path}"
        pixels.extend(row)
        previous = row
    return Raster(width, height, channels, bytes(pixels))


def _white(pixel):
    rgb = pixel[:3]
    return min(rgb) >= 170 and max(rgb) - min(rgb) <= 32


def _dark(pixel):
    return max(pixel[:3]) <= 120


def _dark_ink(pixel):
    rgb = pixel[:3]
    return max(rgb) <= 105 and max(rgb) - min(rgb) <= 32


def _luma(pixel):
    r, g, b = pixel[:3]
    return (54 * r + 183 * g + 19 * b) // 256


def _bright_gap(pixel):
    return _luma(pixel) >= 148


def _orange(pixel):
    r, g, b = pixel[:3]
    return r >= 150 and r - g >= 60 and g - b >= 15 and g <= 145


def _official_orange(pixel):
    r, g, b = pixel[:3]
    return _orange(pixel) and abs(r - 233) <= 42 and abs(g - 77) <= 28 and abs(b - 36) <= 28


def _kind(pixel, ink_color):
    if pixel[3] <= 5:
        return "gap"
    if pixel[3] >= 230:
        if ink_color(pixel):
            return "ink"
        if _orange(pixel):
            return "orange"
    return None


def _samples(template, ink_color, step, radius):
    """Sample interior ink/gaps only, omitting antialiased boundaries."""
    samples = {"ink": [], "gap": [], "orange": []}
    for y in range(step // 2, template.height - radius, step):
        for x in range(step // 2, BASE_WIDTH - radius, step):
            kind = _kind(template.pixel(x, y), ink_color)
            if kind and all(_kind(template.pixel(x + dx, y + dy), ink_color) == kind
                            for dx, dy in ((-radius, -radius), (radius, -radius),
                                           (-radius, radius), (radius, radius))):
                samples[kind].append((x + .5, y + .5))
    return samples


@lru_cache(maxsize=2)
def _reference(light_surface):
    template = read_png(LIGHT_SIGNATURE if light_surface else SIGNATURE)
    ink_color = _dark_ink if light_surface else _white
    assert (template.width, template.height, template.channels) == (693, 238, 4), "Official registered About signature must retain its approved size and transparency"
    ink = []
    dot = []
    glyph = []
    for y in range(template.height):
        for x in range(template.width):
            kind = _kind(template.pixel(x, y), ink_color)
            if x >= BASE_WIDTH:
                if kind == "ink":
                    glyph.append((x, y))
            elif kind in ("ink", "orange"):
                ink.append((x, y))
            if kind == "orange":
                dot.append((x, y))
    assert dot and ink and glyph, "Official About signature is missing its colors or registration mark"
    return template, _bounds(dot), _bounds(ink), _bounds(glyph), _samples(template, ink_color, 19, 3), _samples(template, ink_color, 7, 2)


def _bounds(points):
    return min(x for x, _ in points), min(y for _, y in points), max(x for x, _ in points) + 1, max(y for _, y in points) + 1


def _company_group(tree, frame):
    # API17 and AndroidX may include directional marks around RTL text, but
    # neither frontend translates the registered company name.
    bidi = dict.fromkeys(map(ord, "\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"))
    name = re.compile(r"\s*Buzin\s+Solutions\s*®?\s*")
    registered = re.compile(r"\s*Buzin\s+Solutions\s*®\s*")
    groups = []
    for node in tree.iter():
        text = node.get("text", "").translate(bidi)
        desc = node.get("content-desc", "").translate(bidi)
        repeated = re.search(r"\bBuzin\s+Solutions\b", text) and not re.fullmatch(r"\s*©\s+\d{4}\s+Buzin\s+Solutions\s+LTDA\s*", text)
        assert not repeated, "About repeats the company name as visible text beside the logo"
        assert text.strip() != "®" and desc.strip() != "®", "About exposes the registration mark separately from the logo"
        if name.fullmatch(desc):
            groups.append(node)
    assert len(groups) == 1 and registered.fullmatch(groups[0].get("content-desc", "").translate(bidi)), "About must expose exactly one accessible registered Buzin Solutions® logo group"
    bounds = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", groups[0].get("bounds", ""))
    assert bounds, "About logo group has no accessibility bounds"
    x1, y1, x2, y2 = map(int, bounds.groups())
    assert 0 <= x1 < x2 <= frame.width and 0 <= y1 < y2 <= frame.height, "About logo group is not fully visible"
    # The group (156:54 TV, 120:40 compact) contains the original proportional
    # artwork and a small right-side glyph, not the entire company row.
    # Integer accessibility bounds can round the two edges independently.
    assert 2.78 * (y2 - y1) - 2 <= x2 - x1 <= 3.15 * (y2 - y1) + 2, "About logo group has incorrect bounds"
    return x1, y1, x2, y2


def _dots(frame, group):
    # The group can be anywhere on the screen (including an RTL-layout row).
    # Only look inside its actual accessibility bounds.
    x1, y1, x2, y2 = group
    orange = {(x, y) for y in range(y1, y2) for x in range(x1, x2) if _orange(frame.pixel(x, y))}
    while orange:
        stack = [orange.pop()]
        component = []
        while stack:
            point = stack.pop()
            component.append(point)
            x, y = point
            for dx, dy in ((-1, 0), (1, 0), (0, -1), (0, 1)):
                neighbor = (x + dx, y + dy)
                if neighbor in orange:
                    orange.remove(neighbor)
                    stack.append(neighbor)
        if len(component) < 3:
            continue
        bx1, by1, bx2, by2 = _bounds(component)
        width, height = bx2 - bx1, by2 - by1
        if .5 <= width / height <= 2 and len(component) >= .43 * width * height:
            yield bx1, by1, bx2, by2


def _surface_luma(frame, group):
    # The official artwork is mostly transparent, and the tiny symbol adds
    # very little ink. The median of this tight group therefore measures the
    # actual local panel rather than the app's presumed/system theme.
    x1, y1, x2, y2 = group
    luma = median(_luma(frame.pixel(x, y)) for y in range(y1, y2, 2) for x in range(x1, x2, 2))
    assert luma <= 110 or luma >= 155, "About logo has an ambiguous mid-tone surface; a contrasting official variant is required"
    return luma


def _fraction(frame, points, x, y, scale, predicate):
    assert points, "No template samples available"
    return sum(predicate(frame.pixel(int(x + sx * scale), int(y + sy * scale)))
               for sx, sy in points) / len(points)


def _matches(frame, template, ink, fine, x, y, scale, ink_color, gap_color):
    foreground = fine["ink"]
    if _fraction(frame, foreground, x, y, scale, ink_color) < .81 or _fraction(frame, fine["gap"], x, y, scale, gap_color) < .94:
        return False
    if _fraction(frame, fine["orange"], x, y, scale, _official_orange) < .70:
        return False
    # Require contrasting ink across the lockup, including the smaller line of text.
    # A global score alone could let a missing word/edge through.
    for gy in range(3):
        for gx in range(4):
            region = [(sx, sy) for sx, sy in foreground if int(sx * 4 / BASE_WIDTH) == gx and int(sy * 3 / template.height) == gy]
            if len(region) >= 5 and _fraction(frame, region, x, y, scale, ink_color) < .64:
                return False
    # The whole proportional logo must fit and its ink must reach all four
    # expected extremes. Tolerate a pixel or two of resampling/AA at edges.
    visible = [(px, py) for py in range(int(y), math.ceil(y + template.height * scale))
               for px in range(int(x), math.ceil(x + BASE_WIDTH * scale))
               if ink_color(frame.pixel(px, py)) or _orange(frame.pixel(px, py))]
    if not visible:
        return False
    actual = _bounds(visible)
    target = x + ink[0] * scale, y + ink[1] * scale, x + ink[2] * scale, y + ink[3] * scale
    return all(abs(a - b) <= max(2.5, template.width * scale * .012) for a, b in zip(actual, target))


def _registered_mark(frame, group, template, glyph, x, y, scale, surface_luma):
    """Match the exact approved glyph mask in the composite's extension.

    Compare contrast-derived alpha with the reference projected through the
    same full-logo transform. Android renderers can use point, bilinear or
    filtered downsampling, so allow those kernels and small AA differences,
    not arbitrary fonts, circles, or a mark in the former top-right slot.
    """
    x1, y1, x2, y2 = group
    left = max(x1, math.floor(x + (BASE_WIDTH - 3) * scale))
    ink_luma = 27 if surface_luma >= 155 else 242
    actual = []
    visible = []
    for py in range(y1, y2):
        for px in range(left, x2):
            pixel = frame.pixel(px, py)
            strength = max(0., min(1., (_luma(pixel) - surface_luma) / (ink_luma - surface_luma)))
            if strength > .35 and max(pixel[:3]) - min(pixel[:3]) > 42:
                return False
            actual.append((px, py, strength))
            if strength >= .42:
                visible.append((px, py))
    if not visible:
        return False
    target = x + glyph[0] * scale, y + glyph[1] * scale, x + glyph[2] * scale, y + glyph[3] * scale
    if any(abs(value - wanted) > max(1.8, scale * 4) for value, wanted in zip(_bounds(visible), target)):
        return False

    def alpha_at(sx, sy):
        if 0 <= sx < template.width and 0 <= sy < template.height:
            return template.pixel(sx, sy)[3] / 255
        return 0.

    def bilinear(sx, sy):
        ix, iy = math.floor(sx), math.floor(sy)
        dx, dy = sx - ix, sy - iy
        return (alpha_at(ix, iy) * (1 - dx) * (1 - dy) + alpha_at(ix + 1, iy) * dx * (1 - dy)
                + alpha_at(ix, iy + 1) * (1 - dx) * dy + alpha_at(ix + 1, iy + 1) * dx * dy)

    def predict(px, py, mode):
        sx, sy = (px + .5 - x) / scale - .5, (py + .5 - y) / scale - .5
        if mode == "nearest":
            return alpha_at(round(sx), round(sy))
        if mode == "bilinear":
            return bilinear(sx, sy)
        return sum(bilinear(sx + dx / scale, sy + dy / scale)
                   for dx in (-1/3, 0, 1/3) for dy in (-1/3, 0, 1/3)) / 9

    mass = sum(strength for _, _, strength in actual)
    for mode in ("nearest", "bilinear", "area"):
        expected = [predict(px, py, mode) for px, py, _ in actual]
        expected_mass = sum(expected)
        if expected_mass == 0 or not .72 <= mass / expected_mass <= 1.40:
            continue
        overlap = sum(min(wanted, observed[2]) for wanted, observed in zip(expected, actual))
        union = sum(max(wanted, observed[2]) for wanted, observed in zip(expected, actual))
        if union and overlap / union >= .67:
            return True
    return False


def verify_about_logo(screenshot: Path, tree: ET.Element, *, expected_light=None) -> None:
    """Assert that the real About pixels show the official corporate lockup."""
    frame = read_png(screenshot)
    group = _company_group(tree, frame)
    surface_luma = _surface_luma(frame, group)
    light_surface = surface_luma >= 155
    if expected_light is not None:
        assert light_surface == expected_light, "About did not display the selected light/dark appearance"
    template, dot, ink, glyph, coarse, fine = _reference(light_surface)
    ink_color = _dark_ink if light_surface else _white
    gap_color = _bright_gap if light_surface else _dark
    x1, y1, x2, y2 = group
    group_width, group_height = x2 - x1, y2 - y1
    expected_width = min(group_width, group_height * template.width / template.height)
    expected_height = expected_width * template.height / template.width
    expected_x, expected_y = x1 + (group_width - expected_width) / 2, y1 + (group_height - expected_height) / 2
    tolerance = max(2.5, group_height * .04)
    logo_found = False

    def check(x, y, scale):
        nonlocal logo_found
        if x < 0 or y < 0 or x + template.width * scale > frame.width or y + template.height * scale > frame.height:
            return False
        if _matches(frame, template, ink, fine, x, y, scale, ink_color, gap_color):
            logo_found = True
            return _registered_mark(frame, group, template, glyph, x, y, scale, surface_luma)
        return False

    # ContentScale.Fit / FIT_CENTER supplies a nearly exact transform from
    # the accessible Image's bounds. Try it first, with small fractional
    # perturbations for accessibility's integer-rounded rectangles.
    for delta in (0, -.5, .5, -1, 1):
        width = expected_width + delta
        scale = width / template.width
        height = template.height * scale
        for ox in (0, -.5, .5):
            for oy in (0, -.5, .5):
                if check(x1 + (group_width - width) / 2 + ox, y1 + (group_height - height) / 2 + oy, scale):
                    return
    dot_width = max(dot[2] - dot[0], dot[3] - dot[1])
    dot_center = (dot[0] + dot[2]) / 2, (dot[1] + dot[3]) / 2
    candidates = []
    for dx1, dy1, dx2, dy2 in _dots(frame, group):
        diameter = max(dx2 - dx1, dy2 - dy1)
        # A ~6px dot at TV scale is quantized to whole pixels. Infer an
        # interval of logo widths, then refine scale against the matching art.
        lower = max(64, math.floor(expected_width - tolerance * 2), int((diameter - 2) * template.width / dot_width))
        upper = min(group_width + 2, math.ceil(expected_width + tolerance * 2), math.ceil((diameter + 2) * template.width / dot_width))
        for width in range(lower, upper + 1):
            scale = width / template.width
            height = template.height * scale
            for ox in (-1, -.5, 0, .5, 1):
                x = (dx1 + dx2) / 2 - dot_center[0] * scale + ox
                if x < 0 or x + width > frame.width or abs(x - expected_x) > tolerance or abs(x + width - expected_x - expected_width) > tolerance:
                    continue
                for oy in (-1, -.5, 0, .5, 1):
                    y = (dy1 + dy2) / 2 - dot_center[1] * scale + oy
                    if y < 0 or y + height > frame.height or abs(y - expected_y) > tolerance or abs(y + height - expected_y - expected_height) > tolerance:
                        continue
                    foreground = _fraction(frame, coarse["ink"], x, y, scale, ink_color)
                    if foreground < .65:
                        continue
                    gap = _fraction(frame, coarse["gap"], x, y, scale, gap_color)
                    if gap >= .86:
                        candidate = (foreground + gap, x, y, scale)
                        if len(candidates) < 48:
                            heapq.heappush(candidates, candidate)
                        elif candidate > candidates[0]:
                            heapq.heapreplace(candidates, candidate)
    for _, x, y, scale in sorted(candidates, reverse=True):
        if check(x, y, scale):
            return
    # With a compact, sub-100px group the 3-5px glyph is particularly
    # sensitive to independent rounding of the accessible rectangle. Try
    # the known compact 120:40 aspect and quarter-pixel placements before
    # concluding a missing glyph. Keep the exact mask thresholds unchanged.
    # Do not chase arbitrarily fine nearest-neighbor phases at very small
    # unsupported sizes: a ~68px group can rasterize the full and a clipped
    # registration mark identically. Such evidence cannot prove the glyph.
    if logo_found and group_width <= 110:
        for virtual_width in (group_width, group_width - .5, group_width + .5, group_width - 1, group_width + 1):
            width = virtual_width / 3 * template.width / template.height
            scale = width / template.width
            for ox in (0, -.25, .25, -.5, .5, -.75, .75):
                x = x1 + (group_width - width) / 2 + ox
                for oy in (0, -.25, .25, -.5, .5, -.75, .75):
                    y = y1 + oy
                    if _registered_mark(frame, group, template, glyph, x, y, scale, surface_luma) and check(x, y, scale):
                        return
    if logo_found:
        raise AssertionError("About registered mark is missing, damaged or misplaced in the approved corporate lockup")
    best = f" (best coarse score {max(candidates)[0] / 2:.2f})" if candidates else ""
    expected = "dark/orange" if light_surface else "white/orange"
    raise AssertionError(f"About does not render the complete, proportional official {expected} Buzin Solutions signature for the surface" + best)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("screenshot", type=Path)
    parser.add_argument("hierarchy", type=Path)
    args = parser.parse_args()
    verify_about_logo(args.screenshot, ET.parse(args.hierarchy).getroot())
    print("About shows the accessible official corporate signature and a visible upper-right registered mark.")


if __name__ == "__main__":
    main()
