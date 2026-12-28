"""Fast guard of the Fire OS theme tokens and translated appearance labels.

This checks the solid color roles and known tinted surfaces directly from the
two authored palettes. Real screenshots, video and focus remain separate UI
contracts; a passing palette test is not an accessibility certification.
"""
import re
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
MODERN = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/theme/Theme.kt"
MEDIA = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/VideoControls.kt"
ABOUT = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinAbout.kt"
WELCOME = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinWelcome.kt"
LEGACY = ROOT / "fireos-legacy/src/main/java/io/buzincast/legacy/LegacyUi.java"
LEGACY_ACTIVITY = ROOT / "fireos-legacy/src/main/java/io/buzincast/legacy/LegacyActivity.java"
LEGACY_MARK = ROOT / "fireos-legacy/src/main/java/io/buzincast/legacy/BrandMark.java"
REVEAL = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinLogoReveal.kt"
LAUNCH = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinLaunch.kt"
RESOURCES = ROOT / "app/src/main/res"
APPEARANCE_KEYS = {"setting_appearance_theme", "appearance_theme_light",
                   "appearance_theme_dark", "appearance_theme_system"}


def rgb(hex_color):
    return tuple(int(hex_color[i:i + 2], 16) / 255 for i in (0, 2, 4))


def luminance(color):
    linear = [c / 12.92 if c <= .04045 else ((c + .055) / 1.055) ** 2.4 for c in color]
    return sum(c * weight for c, weight in zip(linear, (.2126, .7152, .0722)))


def contrast(first, second):
    low, high = sorted((luminance(first), luminance(second)))
    return (high + .05) / (low + .05)


def overlay(ink, surface, alpha):
    return tuple(f * alpha + b * (1 - alpha) for f, b in zip(ink, surface))


def modern_palette(mode):
    source = MODERN.read_text(encoding="utf-8")
    match = re.search(rf"\bval Buzin{mode.title()}Scheme\s*=\s*{mode}ColorScheme\((.*?)\n\)", source, re.S)
    if not match:
        raise AssertionError(f"Cannot locate explicit {mode} Compose palette")
    return {name: rgb(value or "FFFFFF") for name, value in re.findall(
        r"\b(\w+)\s*=\s*Color(?:\(0[xX][fF]{2}([0-9a-fA-F]{6})\)|\.White\b)", match.group(1))}


def legacy_palette(mode):
    source = LEGACY.read_text(encoding="utf-8")
    # Use the declared Palette constructor names instead of an implicit order
    # duplicated in the test. Require every role to have an explicit RGB color.
    constructor = re.search(r"\bPalette\(boolean\s+light,(.*?)\)", source, re.S)
    args = re.search(rf"\b{mode.upper()}\s*=\s*new Palette\((.*?)\);", source, re.S)
    if not constructor or not args:
        raise AssertionError(f"Cannot locate explicit {mode} native palette")
    roles = re.findall(r"\bint\s+(\w+)", constructor.group(1))
    values = re.findall(r"\b0[xX][fF]{2}([0-9a-fA-F]{6})\b", args.group(1))
    if len(roles) != len(values):
        raise AssertionError(f"Native {mode}: {len(roles)} roles, {len(values)} color values")
    return dict(zip(roles, map(rgb, values)))


class BrandPaletteTest(unittest.TestCase):
    def assertContrast(self, a, b, minimum=4.5):
        value = contrast(a, b)
        self.assertGreaterEqual(value, minimum, f"contrast {value:.2f}:1 below {minimum}:1")

    def test_contrast_math_reference_values(self):
        self.assertAlmostEqual(contrast(rgb("000000"), rgb("FFFFFF")), 21.0)
        self.assertAlmostEqual(contrast(rgb("FFFFFF"), rgb("FFFFFF")), 1.0)
        self.assertEqual(overlay(rgb("FF0000"), rgb("000000"), .5), (.5, 0, 0))

    def test_product_mark_matches_official_orange_and_graphite_in_every_renderer(self):
        android = "{http://schemas.android.com/apk/res/android}"
        mark = ET.parse(RESOURCES / "drawable/buzin_mark.xml").getroot()
        self.assertEqual([path.get(android + "fillColor", "").upper() for path in mark.findall("path")],
                         ["#FC4914", "#1A1A1A"])
        self.assertContrast(rgb("FC4914"), rgb("1A1A1A"))
        theme = MODERN.read_text(encoding="utf-8")
        self.assertRegex(theme, r"\bBuzinOrange\s*=\s*Color\(0xFFFC4914\)")
        self.assertRegex(theme, r"\bBuzinGraphite\s*=\s*Color\(0xFF1A1A1A\)")
        reveal = REVEAL.read_text(encoding="utf-8")
        self.assertRegex(reveal, r"\bdrawPath\(tile,\s*BuzinOrange\b")
        self.assertRegex(reveal, r"\bdrawPath\(glyph,\s*BuzinGraphite\b")
        launch = LAUNCH.read_text(encoding="utf-8")
        self.assertRegex(launch, r"\bbackground\(BuzinGraphite\)")
        legacy = LEGACY_MARK.read_text(encoding="utf-8").lower()
        self.assertRegex(legacy, r"paint\.setcolor\(0xfffc4914\);\s*canvas\.drawpath\(tile,paint\)")
        self.assertRegex(legacy, r"paint\.setcolor\(0xff1a1a1a\);\s*canvas\.drawpath\(letter,paint\)")

    def test_compose_text_and_semantic_roles(self):
        for mode in ("light", "dark"):
            palette = modern_palette(mode)
            for role in ("primary", "primaryContainer", "secondary", "secondaryContainer",
                         "tertiary", "tertiaryContainer", "background", "surface", "surfaceVariant",
                         "error", "errorContainer"):
                with self.subTest(mode=mode, surface=role):
                    self.assertContrast(palette[role], palette["on" + role[0].upper() + role[1:]])
            self.assertContrast(palette["inverseSurface"], palette["inverseOnSurface"])
            self.assertContrast(palette["inverseSurface"], palette["inversePrimary"])
            # Text and active orange links/focus can appear on any regular panel.
            for surface in ("background", "surface", "surfaceVariant", "surfaceContainerLowest",
                            "surfaceContainerLow", "surfaceContainer", "surfaceContainerHigh",
                            "surfaceContainerHighest", "surfaceDim", "surfaceBright"):
                for foreground in ("onSurface", "onSurfaceVariant", "primary"):
                    with self.subTest(mode=mode, surface=surface, foreground=foreground):
                        self.assertContrast(palette[foreground], palette[surface])
            # Welcome uses lightly tinted status and step chips, plus a
            # tinted decorative cast icon. Evaluate the composited colors.
            for ink, surface, alpha, minimum in (
                ("primary", "surface", .12, 4.5),
                ("primary", "background", .08, 4.5),
                ("onSurfaceVariant", "background", .08, 4.5),
                ("primary", "primaryContainer", .13, 3.0),
            ):
                with self.subTest(mode=mode, tinted=surface, foreground=ink):
                    self.assertContrast(palette[ink], overlay(palette[ink], palette[surface], alpha), minimum)

    def test_native_text_actions_and_dpad_focus(self):
        for mode in ("light", "dark"):
            palette = legacy_palette(mode)
            for surface in ("background", "sidebar", "surface", "card", "accentPanel", "focusedPanel", "gradient"):
                for foreground in ("text", "muted", "accent"):
                    with self.subTest(mode=mode, surface=surface, foreground=foreground):
                        self.assertContrast(palette[foreground], palette[surface])
            self.assertContrast(palette["onAccent"], palette["accent"])
            self.assertContrast(palette["error"], palette["errorPanel"])

    def test_video_overlay_and_seekbar_contrast_on_any_frame(self):
        source = MEDIA.read_text(encoding="utf-8")
        alpha = re.search(r"\bMediaOverlayScrim\s*=\s*Color.Black.copy\(alpha\s*=\s*([\d.]+)f\)", source)
        track = re.search(r"\.height\(4.dp\)\s*\.clip\(MaterialTheme.shapes.extraSmall\)\s*\.background\(Color\(0xFF([0-9A-Fa-f]{6})\)\)", source)
        self.assertIsNotNone(alpha, "The video scrim must explicitly control contrast")
        self.assertIsNotNone(track, "The seekbar track must use an opaque neutral color")
        self.assertRegex(source, r"\bMediaOverlayAccent\s*=\s*BuzinDarkScheme.primary\b")
        self.assertRegex(source, r"\bMediaOverlayError\s*=\s*BuzinDarkScheme.error\b")
        palette = modern_palette("dark")
        # Any video RGB composited onto black is at most as bright as a
        # white frame through the same scrim, our worst-case background.
        brightest_frame = overlay(rgb("000000"), rgb("FFFFFF"), float(alpha.group(1)))
        self.assertContrast(rgb("FFFFFF"), brightest_frame)
        self.assertContrast(palette["error"], brightest_frame)
        self.assertContrast(palette["primary"], brightest_frame, 3.0)
        self.assertContrast(palette["primary"], rgb(track.group(1)), 3.0)

    def test_about_version_badge_uses_readable_container_ink(self):
        source = ABOUT.read_text(encoding="utf-8")
        badge = re.search(r"Text\(stringResource\(R.string.buzin_version, BuildConfig.VERSION_NAME\),\s*(.*?)\n\s*\}", source, re.S)
        self.assertIsNotNone(badge)
        self.assertRegex(badge.group(1), r"color\s*=\s*colors.onPrimaryContainer\b")
        alpha = re.search(r"accent.copy\(alpha\s*=\s*([\d.]+)f\)", badge.group(1))
        self.assertIsNotNone(alpha)
        for mode in ("light", "dark"):
            palette = modern_palette(mode)
            for surface in ("primaryContainer", "surfaceVariant"):
                with self.subTest(mode=mode, surface=surface):
                    background = overlay(palette["primary"], palette[surface], float(alpha.group(1)))
                    self.assertContrast(palette["onPrimaryContainer"], background)

    def test_receiver_status_chip_has_room_and_centered_text(self):
        # A source-level guard for the requested spacing. Actual localization
        # wrapping, font metrics and rendered alignment still need UI captures.
        modern = WELCOME.read_text(encoding="utf-8").split("private fun WelcomeHeader", 1)[1]
        legacy = LEGACY_ACTIVITY.read_text(encoding="utf-8").split("private void overview()", 1)[1].split("LinearLayout columns=", 1)[0]
        modern_padding = re.search(r"\.padding\(horizontal\s*=\s*(\d+)\.dp,\s*vertical\s*=\s*(\d+)\.dp\)", modern)
        legacy_padding = re.search(r"status\.setPadding\(dp\(this,(\d+)\),dp\(this,(\d+)\),dp\(this,(\d+)\),dp\(this,(\d+)\)\)", legacy)
        self.assertIsNotNone(modern_padding)
        self.assertIsNotNone(legacy_padding)
        horizontal, vertical = map(int, modern_padding.groups())
        self.assertGreaterEqual(horizontal, 16)
        self.assertGreaterEqual(vertical, 8)
        left, top, right, bottom = map(int, legacy_padding.groups())
        self.assertEqual((left, top), (right, bottom))
        self.assertGreaterEqual(left, 16)
        self.assertGreaterEqual(top, 8)
        self.assertRegex(modern, r"heightIn\(min\s*=\s*36\.dp\)")
        self.assertRegex(modern, r"verticalAlignment\s*=\s*Alignment.CenterVertically")
        self.assertRegex(modern, r"textAlign\s*=\s*TextAlign.Center")
        self.assertRegex(modern, r"if\s*\(maxWidth\s*<\s*400\.dp\)")
        self.assertIn("status.setGravity(Gravity.CENTER)", legacy)
        self.assertIn("status.setMinHeight(dp(this,36))", legacy)
        self.assertNotIn("maxLines = 1", modern, "Leave room for wrapping localized status labels")

    def test_two_frontends_share_corporate_color_roles(self):
        for mode in ("light", "dark"):
            modern = modern_palette(mode)
            legacy = legacy_palette(mode)
            for native, compose in (("background", "background"), ("surface", "surface"),
                                    ("card", "surfaceVariant"), ("text", "onSurface"),
                                    ("muted", "onSurfaceVariant"), ("accent", "primary"),
                                    ("onAccent", "onPrimary"), ("accentPanel", "primaryContainer"),
                                    ("focusedPanel", "secondaryContainer")):
                with self.subTest(mode=mode, role=native):
                    self.assertEqual(legacy[native], modern[compose])
            self.assertGreater(luminance(modern["background"]) if mode == "light" else luminance(modern["onBackground"]), .7)

    def test_every_existing_locale_has_all_three_appearance_options(self):
        locales = {path.parent for path in RESOURCES.glob("values*/strings.xml")}
        localized = {path.parent for path in RESOURCES.glob("values*/appearance_strings.xml")}
        self.assertIn(RESOURCES / "values-pt-rBR", locales)
        self.assertEqual(locales, localized, "Missing or orphaned appearance strings")
        for locale in sorted(locales):
            with self.subTest(locale=locale.name):
                strings = list(ET.parse(locale / "appearance_strings.xml").getroot())
                self.assertEqual({node.get("name") for node in strings}, APPEARANCE_KEYS)
                self.assertEqual(len(strings), len(APPEARANCE_KEYS), "Duplicate appearance string")
                self.assertTrue(all(node.tag == "string" and (node.text or "").strip() for node in strings))
                options = {(node.text or "").strip().casefold() for node in strings if node.get("name") != "setting_appearance_theme"}
                self.assertEqual(len(options), 3, "Theme options must be distinguishable")


if __name__ == "__main__":
    unittest.main()
