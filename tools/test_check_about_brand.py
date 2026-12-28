"""Exercise the About pixel contract with disposable RGB/RGBA screenshots."""
import math
from pathlib import Path
import struct
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zlib

from check_about_brand import BASE_WIDTH, LIGHT_SIGNATURE, PNG_MAGIC, SIGNATURE, read_png, verify_about_logo


def png(path, width, height, channels, pixels, all_filters=False):
    """Small independent PNG encoder for synthetic screenshot/decoder tests."""
    stride = width * channels
    raw = bytearray()
    previous = bytes(stride)
    for y in range(height):
        row = pixels[y * stride:(y + 1) * stride]
        mode = y % 5 if all_filters else 0
        raw.append(mode)
        for i, value in enumerate(row):
            a = row[i - channels] if i >= channels else 0
            b = previous[i]
            c = previous[i - channels] if i >= channels else 0
            if mode == 4:
                predictor = min((a, b, c), key=lambda item: abs(a + b - c - item))
            else:
                predictor = (0, a, b, (a + b) // 2)[mode]
            raw.append((value - predictor) & 255)
        previous = row

    def chunk(kind, payload):
        return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))

    path.write_bytes(PNG_MAGIC + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2 if channels == 3 else 6, 0, 0, 0)) +
                     chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


class AboutBrandTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.logo = read_png(SIGNATURE)
        cls.light_logo = read_png(LIGHT_SIGNATURE)

    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.screenshot = Path(directory.name) / "about.png"

    def render(self, *, rtl=False, width=156, height=None, offset=(0, 0), channels=3,
               name="Buzin Solutions®", variant="official", nearest=False, glyph="registered",
               logo_offset=(0, 0), bounds=None, duplicate=False, visible_name=None, symbol_node=False,
               light_surface=False, art_for_light=None, dark_glyph=None, background=None):
        frame_width, frame_height = 480, 260
        background = background or ((245, 244, 241) if light_surface else (24, 37, 54))
        art = self.light_logo if (light_surface if art_for_light is None else art_for_light) else self.logo
        color = bytes((*background, 255) if channels == 4 else background)
        frame = bytearray(color * (frame_width * frame_height))
        group_x = (35 if rtl else 270) + offset[0]
        group_y = 88 + offset[1]
        group_height = width / (3 if width <= 120 else 156/54)
        image_width = min(width, group_height * art.width / art.height)
        image_height = image_width * art.height / art.width
        x = group_x + (width - image_width) / 2 + logo_offset[0]
        y = group_y + (group_height - image_height) / 2 + logo_offset[1]
        height = height if height is not None else image_height
        bounds = bounds if bounds is not None else f"[{round(group_x)},{round(group_y)}][{round(group_x + width)},{round(group_y + group_height)}]"
        tree = ET.Element("hierarchy")
        ET.SubElement(tree, "node", {"content-desc": name, "bounds": bounds})
        if duplicate:
            ET.SubElement(tree, "node", {"content-desc": "Buzin Solutions®", "bounds": bounds})
        if visible_name:
            ET.SubElement(tree, "node", text=visible_name, bounds="[10,100][220,120]")
        if symbol_node:
            ET.SubElement(tree, "node", text="®", bounds="[420,88][430,100]")
        ET.SubElement(tree, "node", text="© 2026 Buzin Solutions LTDA", bounds="[100,230][380,249]")

        def pixel(sx, sy):
            ix = max(0, min(art.width - 1, sx))
            iy = max(0, min(art.height - 1, sy))
            r, g, b, a = art.pixel(ix, iy)
            # Alter only the professionally drawn glyph in the source strip,
            # leaving the official base and compositing path identical.
            if ix >= BASE_WIDTH:
                if glyph == "missing":
                    a = 0
                elif glyph in ("above", "below", "right"):
                    ax = ix - (14 if glyph == "right" else 0)
                    ay = iy + (42 if glyph == "above" else -85 if glyph == "below" else 0)
                    if BASE_WIDTH <= ax < art.width and 0 <= ay < art.height:
                        r, g, b, a = art.pixel(ax, ay)
                    else:
                        a = 0
                elif glyph == "clipped" and ix >= 659:
                    a = 0
                elif glyph == "bottom-clipped" and iy >= 80:
                    a = 0
                elif glyph == "damaged" and iy >= 69:
                    a = 0
                elif glyph == "block":
                    r = g = b = 26 if light_surface else 242
                    a = 255 if BASE_WIDTH <= ix < 678 and 49 <= iy < 90 else 0
                elif glyph == "wrong-color" and a:
                    r, g, b = (230, 45, 22)
                if dark_glyph is not None and a:
                    r = g = b = 26 if dark_glyph else 242
            if variant == "missing" or (variant == "dot-only" and not r - g > 50):
                a = 0
            if variant == "wrong-color" and r - g > 50:
                r, g, b = 255, 34, 8
            if variant == "wrong-white" and a and r - g <= 50:
                r, g, b = 114, 200, 250
            if variant == "clipped" and ix >= art.width * .81:
                a = 0
            if variant == "missing-caption" and iy > art.height * .72:
                a = 0
            return tuple((v * a + bg * (255 - a)) / 255 for v, bg in zip((r, g, b), background))

        for py in range(max(0, math.floor(y)), min(frame_height, math.ceil(y + height))):
            for px in range(max(0, math.floor(x)), min(frame_width, math.ceil(x + image_width))):
                # Emulate nearest on one device; bilinear (premultiplied over
                # the actual modal color) on the others, including fractional
                # image placement and scale. The verifier does not resample.
                sx = (px + .5 - x) * art.width / image_width - .5
                sy = (py + .5 - y) * art.height / height - .5
                if nearest:
                    rgb = pixel(round(sx), round(sy))
                else:
                    ix, iy = math.floor(sx), math.floor(sy)
                    dx, dy = sx - ix, sy - iy
                    values = [(pixel(ix, iy), (1 - dx) * (1 - dy)), (pixel(ix + 1, iy), dx * (1 - dy)),
                              (pixel(ix, iy + 1), (1 - dx) * dy), (pixel(ix + 1, iy + 1), dx * dy)]
                    rgb = tuple(sum(colors[i] * weight for colors, weight in values) for i in range(3))
                start = (py * frame_width + px) * channels
                frame[start:start + 3] = bytes(round(c) for c in rgb)
        png(self.screenshot, frame_width, frame_height, channels, frame)
        return tree

    def test_decodes_rgb_and_rgba_with_all_png_filters(self):
        for channels in (3, 4):
            with self.subTest(channels=channels):
                pixels = bytes((i * 71 % 251) for i in range(9 * 10 * channels))
                png(self.screenshot, 9, 10, channels, pixels, all_filters=True)
                raster = read_png(self.screenshot)
                self.assertEqual((raster.width, raster.height, raster.channels, raster.pixels), (9, 10, channels, pixels))

    def test_rejects_corrupt_png(self):
        png(self.screenshot, 2, 2, 3, bytes(12))
        self.screenshot.write_bytes(self.screenshot.read_bytes()[:-5])
        with self.assertRaises(AssertionError):
            read_png(self.screenshot)

    def test_official_signature_on_either_side_and_at_different_scales(self):
        for light_surface in (False, True):
            for options in ({}, {"rtl": True, "width": 120, "channels": 4},
                            {"width": 175.5, "offset": (-5.5, 2.5), "nearest": True},
                            {"rtl": True, "width": 88.5, "offset": (3.5, -2.2), "name": "\u202aBuzin\u00a0Solutions ®\u202c"}):
                with self.subTest(light_surface=light_surface, options=options):
                    verify_about_logo(self.screenshot, self.render(light_surface=light_surface, **options))

    def test_compact_low_density_nearest_sampling_preserves_glyph_validation(self):
        # 120dp compact group at the standard 0.75 ldpi density; independent
        # fractional placement and nearest sampling must not defeat the mask.
        for light in (False, True):
            options = dict(width=90, offset=(.99, -.1), nearest=True, light_surface=light)
            with self.subTest(light=light, glyph="registered"):
                verify_about_logo(self.screenshot, self.render(**options))
            for glyph in ("missing", "clipped", "damaged", "block"):
                with self.subTest(light=light, glyph=glyph), self.assertRaisesRegex(AssertionError, "registered mark"):
                    verify_about_logo(self.screenshot, self.render(glyph=glyph, **options))

    def test_extreme_nearest_aliasing_is_insufficient_evidence_of_complete_glyph(self):
        # Below the intended 120dp/156dp design widths even at ldpi, nearest
        # sampling at this phase loses so much detail that a bottom-clipped
        # glyph produces pixel-identical evidence. Do not accept it by tuning
        # subpixel matching for the valid source alone.
        for light in (False, True):
            options = dict(width=68, offset=(.99, -.1), nearest=True, light_surface=light)
            with self.subTest(light=light):
                tree = self.render(**options)
                registered = self.screenshot.read_bytes()
                with self.assertRaisesRegex(AssertionError, "registered mark"):
                    verify_about_logo(self.screenshot, tree)
                tree = self.render(glyph="bottom-clipped", **options)
                self.assertEqual(self.screenshot.read_bytes(), registered)
                with self.assertRaisesRegex(AssertionError, "registered mark"):
                    verify_about_logo(self.screenshot, tree)

    def test_requires_correct_variant_and_glyph_contrast_for_local_surface(self):
        for light_surface in (False, True):
            with self.subTest(light_surface=light_surface, art="wrong"), self.assertRaisesRegex(AssertionError, "official (white|dark)/orange"):
                verify_about_logo(self.screenshot, self.render(light_surface=light_surface, art_for_light=not light_surface))
            with self.subTest(light_surface=light_surface, glyph="wrong"), self.assertRaisesRegex(AssertionError, "registered mark"):
                verify_about_logo(self.screenshot, self.render(light_surface=light_surface, dark_glyph=not light_surface))
        with self.assertRaisesRegex(AssertionError, "mid-tone surface"):
            verify_about_logo(self.screenshot, self.render(background=(128, 128, 128)))

    def test_explicit_appearance_cannot_pass_with_the_other_surface(self):
        for light in (False, True):
            tree = self.render(light_surface=light)
            verify_about_logo(self.screenshot, tree, expected_light=light)
            with self.assertRaisesRegex(AssertionError, "selected light/dark appearance"):
                verify_about_logo(self.screenshot, tree, expected_light=not light)

    def test_requires_accessible_registered_name(self):
        with self.assertRaisesRegex(AssertionError, "registered"):
            verify_about_logo(self.screenshot, self.render(name="Buzin Solutions"))

    def test_disallows_duplicate_name_and_separate_symbol_accessibility_nodes(self):
        for options in ({"visible_name": "Buzin Solutions"}, {"visible_name": "Buzin Solutions ®"},
                        {"visible_name": "Desenvolvido e mantido por Buzin Solutions®"},
                        {"symbol_node": True}, {"duplicate": True}):
            with self.subTest(options=options), self.assertRaises(AssertionError):
                verify_about_logo(self.screenshot, self.render(**options))

    def test_requires_the_exact_registration_glyph_in_the_approved_position(self):
        for light_surface in (False, True):
            for glyph in ("missing", "above", "below", "right", "clipped", "bottom-clipped", "damaged", "block", "wrong-color"):
                with self.subTest(light_surface=light_surface, glyph=glyph), self.assertRaisesRegex(AssertionError, "registered mark"):
                    verify_about_logo(self.screenshot, self.render(light_surface=light_surface, glyph=glyph))

    def test_requires_a_visible_tight_logo_group(self):
        for bounds in ("[270,88][430,88]", "[270,88][560,142]", "[20,20][460,200]", "[10,10][166,64]"):
            with self.subTest(bounds=bounds), self.assertRaises(AssertionError):
                verify_about_logo(self.screenshot, self.render(bounds=bounds))

    def test_rejects_missing_partial_or_recolored_signature(self):
        for light_surface in (False, True):
            for variant in ("missing", "dot-only", "wrong-color", "wrong-white", "clipped", "missing-caption"):
                with self.subTest(light_surface=light_surface, variant=variant), self.assertRaisesRegex(AssertionError, "official (white|dark)/orange"):
                    verify_about_logo(self.screenshot, self.render(light_surface=light_surface, variant=variant))

    def test_rejects_stretched_signature_and_wrong_group_position(self):
        for options in ({"height": 34}, {"height": 78}, {"logo_offset": (0, -75)}, {"rtl": True, "logo_offset": (12, 0)}):
            with self.subTest(options=options), self.assertRaisesRegex(AssertionError, "official white/orange"):
                verify_about_logo(self.screenshot, self.render(**options))


if __name__ == "__main__":
    unittest.main()
