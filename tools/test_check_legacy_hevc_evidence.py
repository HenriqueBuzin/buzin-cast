import unittest

from test_legacy_gestures import hevc_preview_evidence


class HevcEvidenceTest(unittest.TestCase):
    def test_accept_adb_crlf_and_lf(self):
        for newline in ("\r\n", "\n"):
            for sdk, value in ((17, "unsupported_api"), (22, "decoded_cropped_main"), (22, "no_decoder")):
                result = newline.join(("INSTRUMENTATION_RESULT: status=pass",
                                       "INSTRUMENTATION_RESULT: hevc_preview=" + value,
                                       "INSTRUMENTATION_CODE: -1", ""))
                self.assertEqual(value, hevc_preview_evidence(result, sdk))

    def test_reject_missing_duplicate_and_malformed_evidence(self):
        prefix = "INSTRUMENTATION_RESULT: hevc_preview="
        line = prefix + "decoded_cropped_main"
        for result in ("", line + "\r\n" + line, prefix + "unknown", line + " ", "prefix " + line,
                       prefix + "\r\n", line + "\r\n" + prefix + "no_decoder"):
            with self.subTest(result=result), self.assertRaises(AssertionError):
                hevc_preview_evidence(result, 22)

    def test_reject_wrong_sdk_capability(self):
        for sdk, value in ((17, "decoded_cropped_main"), (17, "no_decoder"), (22, "unsupported_api")):
            with self.assertRaises(AssertionError):
                hevc_preview_evidence("INSTRUMENTATION_RESULT: hevc_preview=" + value, sdk)
