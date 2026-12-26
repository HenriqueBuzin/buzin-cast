"""Regression checks for transient API17 UiAutomator null-root startup."""
import unittest
from unittest.mock import patch, Mock
import xml.etree.ElementTree as ET

from legacy_ui_wait import UiHierarchyUnavailable, wait_for_labels


class WaitForLabelsTest(unittest.TestCase):
    @patch("legacy_ui_wait.time.sleep")
    def test_fresh_root_after_temporary_null_root(self, _sleep):
        tree = ET.fromstring('<hierarchy><node text="Buzin Cast"/><node text="Ready"/></hierarchy>')
        reader = Mock(side_effect=[UiHierarchyUnavailable("null root"), tree])
        self.assertIs(tree, wait_for_labels(reader, ("Ready", "Buzin Cast"), 5))
        self.assertEqual(2, reader.call_count)

    @patch("legacy_ui_wait.time.sleep")
    @patch("legacy_ui_wait.time.monotonic", side_effect=[0, 0, 2])
    def test_persistent_null_root_fails_at_deadline(self, _time, _sleep):
        with self.assertRaisesRegex(AssertionError, "UI remained unavailable"):
            wait_for_labels(Mock(side_effect=UiHierarchyUnavailable("null root")), ("Ready",), 1)

    @patch("legacy_ui_wait.time.sleep")
    @patch("legacy_ui_wait.time.monotonic", side_effect=[0, 0, 2])
    def test_wrong_screen_does_not_pass(self, _time, _sleep):
        tree = ET.fromstring('<hierarchy><node text="Launcher"/></hierarchy>')
        with self.assertRaisesRegex(AssertionError, "Missing UI"):
            wait_for_labels(Mock(return_value=tree), ("Ready",), 1)

    def test_unrelated_assertion_is_not_swallowed(self):
        with self.assertRaisesRegex(AssertionError, "invalid command"):
            wait_for_labels(Mock(side_effect=AssertionError("invalid command")), ("Ready",), 5)


if __name__ == "__main__":
    unittest.main()
