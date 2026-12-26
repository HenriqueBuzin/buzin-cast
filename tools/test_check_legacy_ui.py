"""Regression checks for transient API17 UiAutomator null-root startup."""
import unittest
from unittest.mock import patch, Mock
import xml.etree.ElementTree as ET

from legacy_ui_wait import UiHierarchyUnavailable, wait_for_labels, scroll_down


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

    @patch("legacy_ui_wait.time.sleep")
    def test_reveals_recording_status_below_fold(self, _sleep):
        partial = ET.fromstring('<hierarchy><node class="android.widget.ScrollView" scrollable="true" bounds="[0,100][1280,720]"><node text="Stop recording"/></node></hierarchy>')
        complete = ET.fromstring('<hierarchy><node text="Stop recording"/><node text="Waiting for a keyframe"/></hierarchy>')
        swipe = Mock()
        reader = Mock(side_effect=[partial, complete])
        self.assertIs(complete, wait_for_labels(reader, ("Stop recording", "Waiting for a keyframe"), 5, reveal=lambda tree:scroll_down(tree, swipe)))
        swipe.assert_called_once_with(640,690,640,484)

    @patch("legacy_ui_wait.time.sleep")
    @patch("legacy_ui_wait.time.monotonic", side_effect=[0, 0, 2])
    def test_scroll_does_not_excuse_missing_status(self, _time, _sleep):
        partial = ET.fromstring('<hierarchy><node text="Stop recording"/></hierarchy>')
        swipe = Mock()
        with self.assertRaisesRegex(AssertionError, "Missing UI"):
            wait_for_labels(Mock(return_value=partial), ("Stop recording", "Waiting for a keyframe"), 1, reveal=lambda tree:scroll_down(tree, swipe))
        swipe.assert_not_called()

    def test_unrelated_assertion_is_not_swallowed(self):
        with self.assertRaisesRegex(AssertionError, "invalid command"):
            wait_for_labels(Mock(side_effect=AssertionError("invalid command")), ("Ready",), 5)


if __name__ == "__main__":
    unittest.main()
