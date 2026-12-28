"""Exercise the Vega frame matcher with synthetic 10 x 6 RGB grids."""
import unittest
from random import Random

if __package__:
    from .vega_video_frames import match_frames
else:
    from vega_video_frames import match_frames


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
