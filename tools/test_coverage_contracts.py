import unittest

from ci_android_contracts import BASE, CONTRACTS, PROFILES, SOURCES, contract_selection, verify_contracts


def transcript(*cases):
    lines = []
    for class_name, method in cases:
        for code in (1, 0):
            lines.extend([f"INSTRUMENTATION_STATUS: class={class_name}",
                          f"INSTRUMENTATION_STATUS: test={method}",
                          f"INSTRUMENTATION_STATUS_CODE: {code}"])
    lines.append(f"OK ({len(cases)} tests)")
    return "\n".join(lines)


class FocusedContractTests(unittest.TestCase):
    def test_selection_tracks_every_source_method_and_limits_large_receiver_class(self):
        for class_name, prefix in CONTRACTS:
            selector, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
            self.assertTrue(expected)
            if prefix is None:
                self.assertEqual(selector, BASE + class_name)
            else:
                self.assertTrue(all(test.startswith(prefix) for _, test in expected))
                self.assertEqual(set(selector.split(",")), {f"{cls}#{test}" for cls, test in expected})

    def test_platform_profiles_run_real_source_methods_without_duplicate_suites(self):
        for profile, suites in PROFILES.items():
            with self.subTest(profile=profile):
                self.assertTrue(suites)
                all_methods = set()
                for class_name, prefix in suites:
                    _, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
                    self.assertFalse(all_methods & expected)
                    all_methods.update(expected)
                self.assertTrue(all_methods)
        self.assertEqual(CONTRACTS, PROFILES["standard"])
        self.assertIn(("VideoPipelineContractTest", None), PROFILES["graphics"])
        self.assertIn(("NativeAlacContractTest", None), PROFILES["compat"])
        self.assertIn(("ReceiverIntegrationTest", "castV2"), PROFILES["latest"])

    def test_selection_rejects_empty_or_duplicate_source(self):
        for source, prefix in [("", None), ("@Test fun other() {}", "dlnaSsdp"),
                               ("@Test fun same() {}\n@Test fun same() {}", None)]:
            with self.subTest(source=source), self.assertRaises(AssertionError):
                contract_selection("Fixture", source, prefix)

    def test_multiple_prefixes_are_independently_required_without_duplicates(self):
        source = "@Test fun relayStart() {}\n@Test fun relayStop() {}\n@Test fun other() {}"
        selector, expected = contract_selection("Fixture", source, ("relay", "relayStart"))
        self.assertEqual({(BASE + "Fixture", "relayStart"), (BASE + "Fixture", "relayStop")}, expected)
        self.assertEqual(2, len(selector.split(",")))
        with self.assertRaises(AssertionError):
            contract_selection("Fixture", source, ("relay", "missing"))

    def test_transcript_requires_exact_identities_and_no_skips(self):
        cases = {(BASE + "Fixture", "alpha"), (BASE + "Fixture", "beta")}
        self.assertEqual(2, verify_contracts(cases, transcript(*sorted(cases))))
        for bad in [transcript(*sorted(cases)[:1]),
                    transcript((BASE + "Fixture", "alpha"), (BASE + "Fixture", "unexpected")),
                    transcript(*sorted(cases)).replace("STATUS_CODE: 0", "STATUS_CODE: -3", 1)]:
            with self.assertRaises(AssertionError):
                verify_contracts(cases, bad)
