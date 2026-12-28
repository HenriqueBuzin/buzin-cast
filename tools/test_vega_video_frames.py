"""Exercise the Vega frame matcher with synthetic 10 x 6 RGB grids."""
import unittest
from random import Random

if __package__:
    from .vega_video_frames import match_frames
    from .vega_video_scale import expected_sizes, marker_levels, measure_marker
else:
    from vega_video_frames import match_frames
    from vega_video_scale import expected_sizes, marker_levels, measure_marker


class MeasureVideoTest(unittest.TestCase):
    bounds = dict(x=32, y=18, width=576, height=324)

    @staticmethod
    def frame(width, height, shift=0):
        # The composited frame may extend vertically beyond the display.
        left = (640 - width) // 2 + shift
        red, green = bytes((255, 0, 0)), bytes((0, 255, 0))
        margin = bytes(left * 3)
        tail = bytes((640 - left - width) * 3)
        marked = red * (width // 4) + green * (width // 2) + red * (width // 4)
        return b''.join(margin + (marked if abs(y - 180) <= height // 4 else red * width) + tail
                        for y in range(360))

    def test_measures_all_four_framings_behind_controls(self):
        expected = {'fit': (432, 324), 'stretch': (576, 324), 'crop': (576, 432), 'original': (480, 360)}
        self.assertEqual(expected_sizes(self.bounds), expected)
        for mode, size in expected.items():
            with self.subTest(mode=mode):
                rgb = self.frame(*size)
                self.assertEqual(measure_marker(rgb, 640, 360, self.bounds), size)

    def test_rejects_shifted_and_missing_frames(self):
        for rgb in (self.frame(432, 324, shift=30), bytes(640 * 360 * 3), b''):
            with self.assertRaises(ValueError):
                measure_marker(rgb, 640, 360, self.bounds)

    def test_samples_brightness_of_both_colours_without_the_controls(self):
        original = self.frame(432, 324)
        dimmed = original.replace(b'\xff', b'\xe6')
        panel = bytes([255]) * (640 * 90 * 3)
        self.assertEqual(marker_levels(original, 640, 360), [255, 255])
        self.assertEqual(marker_levels(dimmed[:-len(panel)] + panel, 640, 360), [230, 230])
        for invalid in (b'', bytes(len(original)), bytes([255]) * len(original), self.frame(320, 240, shift=96)):
            with self.assertRaises(ValueError):
                marker_levels(invalid, 640, 360)


class MatchFramesTest(unittest.TestCase):
    def setUp(self):
        rng = Random(42)
        self.reference = [bytes(rng.randrange(16, 240) for _ in range(10 * 6 * 3))
                          for _ in range(36)]

    def test_matches_first_and_last_frames(self):
        observed = [self.reference[0], self.reference[-1]]
        self.assertEqual(match_frames(self.reference, observed), [0, 35])

    def test_matches_with_small_rgb_errors(self):
        observed = [bytes(value + i % 5 - 2 for i, value in enumerate(self.reference[index]))
                    for index in (5, 27)]
        self.assertEqual(match_frames(self.reference, observed), [5, 27])

    def test_rejects_frozen_or_reversed_video(self):
        for first, last in ((5, 5), (27, 5)):
            with self.subTest(first=first, last=last), self.assertRaises(ValueError):
                match_frames(self.reference, [self.reference[first], self.reference[last]])

    def test_rejects_imperceptible_change_between_distant_frames(self):
        self.reference[27] = bytes(value + 1 for value in self.reference[5])
        with self.assertRaises(ValueError):
            match_frames(self.reference, [self.reference[5], self.reference[27]])

    def test_rejects_black_or_unrelated_images(self):
        black = bytes(10 * 6 * 3)
        for name, observed in (
            ('black', [black, black]),
            ('black start', [black, self.reference[27]]),
            ('black end', [self.reference[5], black]),
            ('unrelated colours', [bytes((255, 0, 255)) * 60, bytes((0, 255, 0)) * 60]),
        ):
            with self.subTest(name=name), self.assertRaises(ValueError):
                match_frames(self.reference, observed)

    def test_requires_reference_and_two_observations(self):
        observed = self.reference[::12]
        with self.assertRaises(ValueError):
            match_frames([], observed[:2])
        for count in (0, 1, 3):
            with self.subTest(count=count), self.assertRaises(ValueError):
                match_frames(self.reference, observed[:count])

    def test_rejects_inconsistent_or_incomplete_rgb_grids(self):
        first, last = self.reference[5], self.reference[27]
        partial = [grid[:-1] for grid in self.reference]
        for name, reference, observed in (
            ('empty', [b''] * 36, [b'', b'']),
            ('observation', self.reference, [first, last[:-3]]),
            ('reference', self.reference + [last[:-3]], [first, last]),
            ('partial pixel', partial, [partial[5], partial[27]]),
        ):
            with self.subTest(name=name), self.assertRaises(ValueError):
                match_frames(reference, observed)


if __name__ == '__main__':
    unittest.main()
