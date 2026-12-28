import unittest

from check_legacy_parity import LEGACY, MODERN, audit


class LegacyParityAuditTest(unittest.TestCase):
    def test_all_modern_settings_labels_referenced_in_legacy_activity(self):
        result = audit(MODERN.read_text(encoding="utf-8"), LEGACY.read_text(encoding="utf-8"))
        self.assertTrue(result["modern_labels"])
        self.assertEqual([], result["unmatched_labels"])
        self.assertFalse(result["parity_verified"])

    def test_labels_not_descriptions(self):
        result = audit(
            "R.string.setting_port R.string.setting_port R.string.setting_port_desc "
            "R.string.setting_discovery R.string.setting_discovery_usb_desc "
            "R.string.setting_profile_unavailable",
            "R.string.setting_port R.string.setting_discovery_desc",
        )
        self.assertEqual(["setting_discovery", "setting_port"], result["modern_labels"])
        self.assertEqual(["setting_port"], result["shared_labels"])
        self.assertEqual(["setting_discovery"], result["unmatched_labels"])
        self.assertFalse(result["parity_verified"])

    def test_all_labels_still_not_behavioral_parity(self):
        result = audit("R.string.setting_port", "R.string.setting_port")
        self.assertEqual([], result["unmatched_labels"])
        self.assertFalse(result["parity_verified"])
