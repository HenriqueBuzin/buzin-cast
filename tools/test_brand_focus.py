"""Pure offline tests for the new focus-pixel contract."""
import unittest

from brand_focus import (ARCHIVED_FOCUS, COMPOSE_ABOUT_TRANSMISSION, DARK_FOCUS,
                         LIGHT_FOCUS, NATIVE_ABOUT_TRANSMISSION, is_focus_pixel)


class BrandFocusTest(unittest.TestCase):
    def test_matches_both_real_opaque_strokes(self):
        self.assertTrue(is_focus_pixel(DARK_FOCUS))
        self.assertTrue(is_focus_pixel(LIGHT_FOCUS))
        self.assertTrue(is_focus_pixel((250, 140, 108, 255), theme="dark"))
        self.assertFalse(is_focus_pixel(LIGHT_FOCUS, theme="dark"))
        self.assertFalse(is_focus_pixel(DARK_FOCUS, theme="light"))

    def test_scrim_modes_require_the_actual_composited_color(self):
        for mode in (COMPOSE_ABOUT_TRANSMISSION, NATIVE_ABOUT_TRANSMISSION):
            for color, theme in ((DARK_FOCUS, "dark"), (LIGHT_FOCUS, "light")):
                with self.subTest(mode=mode, theme=theme):
                    dimmed = tuple(round(c*mode) for c in color)
                    self.assertTrue(is_focus_pixel(dimmed, transmission=mode, theme=theme))
                    self.assertFalse(is_focus_pixel(color, transmission=mode, theme=theme))
                    self.assertFalse(is_focus_pixel(dimmed, theme=theme))
                    # Dark focused panel, dimmed behind About, cannot impersonate its stroke.
                    self.assertFalse(is_focus_pixel(tuple(round(c*mode) for c in (80,40,30)), transmission=mode))

    def test_rejects_decorations_and_unrelated_orange_tones(self):
        for pixel in ((252,73,20), (233,77,36), (26,26,26), (80,40,30),
                      (250,216,203), (242,242,242), (255,255,255), (179,38,30), ARCHIVED_FOCUS):
            with self.subTest(pixel=pixel):
                self.assertFalse(is_focus_pixel(pixel))
        self.assertFalse(is_focus_pixel((255,153,109))) # one channel outside tolerance

    def test_archived_release_palette_is_opt_in(self):
        self.assertTrue(is_focus_pixel(ARCHIVED_FOCUS, archived=True))
        self.assertFalse(is_focus_pixel(DARK_FOCUS, archived=True))

    def test_invalid_theme_or_scrim_is_not_silently_accepted(self):
        with self.assertRaises(ValueError):
            is_focus_pixel(DARK_FOCUS, theme="system")
        with self.assertRaises(ValueError):
            is_focus_pixel(DARK_FOCUS, transmission=0)


if __name__ == "__main__":
    unittest.main()
