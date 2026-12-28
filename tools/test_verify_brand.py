"""Exercise the brand guard using disposable fixtures, never live resource files."""
import hashlib
import json
import math
from pathlib import Path
import shutil
import subprocess
import struct
import sys
import tempfile
import unittest

from check_about_brand import read_png
from test_check_about_brand import png
from vega_brand_contract import VEGA_BRAND_FILES, PACKAGED_BRAND_FILES, stage_brand_files, verify_staged_brand, verify_packaged_brand


ROOT = Path(__file__).resolve().parents[1]
METADATA = "docs/approved-brand.json"
VERIFIER = "tools/verify_brand.py"
PNG_READER = "tools/check_about_brand.py"
SQUARE_ICON = "app/src/main/res/drawable-nodpi/buzin_fire_icon.png"
WIDE_BANNER = "app/src/main/res/drawable-nodpi/buzin_banner.png"
TV_BACKGROUND = "store/amazon/images/fire-tv-background-1920x1080.png"
MODERN = "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinAbout.kt"
WELCOME = "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinWelcome.kt"
LEGACY = "fireos-legacy/src/main/java/io/buzincast/legacy/LegacyActivity.java"
LEGACY_BUILD = "fireos-legacy/build.gradle.kts"
APP_BUILD = "app/build.gradle.kts"
VEGA_BUILD = "tools/build_vega_deat.py"
VEGA_MANIFEST = "vega/manifest.toml"


class BrandGuardTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="buzin-brand-guard-")
        self.addCleanup(directory.cleanup)
        self.fixture = Path(directory.name)
        self.approved = json.loads((ROOT / METADATA).read_text(encoding="utf-8"))
        self.signature = self.approved["corporateSignature"]["path"]
        self.light_signature = self.approved["corporateSignatureLight"]["path"]
        self.registered = self.approved["corporateRegistered"]["path"]
        self.registered_light = self.approved["corporateRegisteredLight"]["path"]
        paths = [METADATA, VERIFIER, PNG_READER, MODERN, WELCOME, LEGACY, LEGACY_BUILD, APP_BUILD, VEGA_BUILD,
                 "tools/vega_brand_contract.py", VEGA_MANIFEST, "vega-rn072/package.json",
                 "app/src/main/AndroidManifest.xml", "fireos-legacy/src/main/AndroidManifest.xml",
                 "app/src/debug/AndroidManifest.xml", "fireos-legacy/src/store/AndroidManifest.xml",
                 self.signature, self.light_signature, self.registered, self.registered_light,
                 *("vega/" + path for path in VEGA_BRAND_FILES),
                 *self.approved["resources"], *self.approved["distributionResources"]]
        for path in paths:
            destination = self.fixture / path
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / path, destination)

    def verify(self):
        return subprocess.run([sys.executable, str(self.fixture / VERIFIER)],
                              capture_output=True, text=True, check=False)

    def reject(self, message):
        result = self.verify()
        self.assertNotEqual(0, result.returncode)
        self.assertIn(message, result.stderr)

    def replace_product_aliases(self, filename, data):
        """Apply changed bytes and updated hashes to every canonical alias."""
        sections = (self.approved["resources"], self.approved["distributionResources"])
        original = next(section[filename] for section in sections if filename in section)
        updated = hashlib.sha256(data).hexdigest()
        for section in sections:
            for path, digest in section.items():
                if digest == original:
                    (self.fixture / path).write_bytes(data)
                    section[path] = updated
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")

    def change_raster(self, filename, modify):
        path = self.fixture / filename
        original = path.read_bytes()
        image = read_png(path)
        altered = bytearray(image.pixels)
        for y in range(image.height):
            for x in range(image.width):
                pixel = image.pixel(x, y)
                updated = modify(x, y, pixel)
                if pixel != updated:
                    offset = (y * image.width + x) * image.channels
                    altered[offset:offset + image.channels] = updated
        self.assertNotEqual(image.pixels, altered)
        png(path, image.width, image.height, image.channels, altered)
        self.replace_product_aliases(filename, path.read_bytes())
        return original

    def test_official_product_and_corporate_artwork_are_accepted(self):
        result = self.verify()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("15 resources", result.stdout)
        self.assertIn("8 Amazon, Fastlane and Vega assets", result.stdout)
        self.assertIn("640 x 238 RGBA", result.stdout)
        self.assertIn("693 x 238 RGBA", result.stdout)
        self.assertIn("two signal waves, two square and three wide background orbits", result.stdout)
        self.assertIn("modern/compat/API17 Fire OS and Vega profiles, general and no-download editions", result.stdout)

    def test_brand_must_not_be_overridden_by_android_source_set(self):
        for relative in ("app/src/compat/res/mipmap-mdpi/buzin_launcher.png",
                         "app/src/noDownload/res/drawable/buzin_mark.xml",
                         "fireos-legacy/src/store/res/drawable-nodpi/buzin_solutions_logo_registered.png"):
            with self.subTest(relative=relative):
                override = self.fixture / relative
                override.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(self.fixture / self.signature, override)
                self.reject("Android source-set has an unapproved resource override")
                override.unlink()

    def test_brand_must_not_be_overridden_by_android_value_alias(self):
        override = self.fixture / "app/src/debug/res/values-brand/brand.xml"
        override.parent.mkdir(parents=True)
        override.write_text('<resources><item type="mipmap" name="buzin_launcher">@mipmap/alternate</item></resources>')
        self.reject("unapproved drawable alias")

    def test_android_manifest_overlays_cannot_repoint_launcher(self):
        for relative in ("app/src/debug/AndroidManifest.xml", "fireos-legacy/src/store/AndroidManifest.xml"):
            with self.subTest(relative=relative):
                manifest = self.fixture / relative
                original = manifest.read_text(encoding="utf-8")
                manifest.write_text(original.replace('<application', '<application android:icon="@mipmap/alternate"', 1))
                self.reject("Android source-set manifest overrides approved launcher artwork")
                manifest.write_text(original, encoding="utf-8")

    def test_legacy_brand_source_must_be_registered_unconditionally(self):
        build = self.fixture / LEGACY_BUILD
        source = build.read_text(encoding="utf-8")
        build.write_text(source.replace("variant.sources.res?.addGeneratedSourceDirectory", "if (storeEdition) variant.sources.res?.addGeneratedSourceDirectory"))
        self.reject("generated from main resources for every build variant")

    def test_vega_regional_and_runtime_profiles_share_exact_brand_assets(self):
        for key in ("corporateVegaRegistered", "corporateVegaRegisteredLight", "vegaInternalMark"):
            with self.subTest(key=key):
                asset = self.approved[key]; path = self.fixture / asset["path"]
                original = path.read_bytes()
                altered = original + b"different"
                path.write_bytes(altered)
                self.reject("Vega simple in-app mark" if key == "vegaInternalMark" else "Vega registered corporate signature must match")
                path.write_bytes(original)
        (self.fixture / "vega-rn072/src").mkdir()
        self.reject("RN 0.72 Vega profile must share")

    def test_vega_manifest_and_internal_mark_reference_cannot_change(self):
        manifest = self.fixture / VEGA_MANIFEST
        original = manifest.read_text(encoding="utf-8")
        manifest.write_text(original.replace("@image/buzin_launcher.png", "@image/alternate.png"))
        self.reject("Every Vega edition must retain the approved launcher icon")
        manifest.write_text(original, encoding="utf-8")
        app = self.fixture / "vega/src/App.tsx"
        app.write_text(app.read_text(encoding="utf-8").replace("./assets/buzin_mark.png", "./assets/buzin_banner.png"))
        self.reject("Vega UI is missing approved in-app brand artwork")

    def test_vega_brand_staging_and_archive_artwork_are_verified(self):
        source = self.fixture / "vega"
        # Both Vega package IDs and all runtime profiles stage these exact
        # files; this fixture intentionally starts without any tracked sources.
        project = self.fixture / "staged-vega"
        project.mkdir()
        shutil.copyfile(source / "manifest.toml", project / "manifest.toml")
        stage_brand_files(source, project)
        verify_staged_brand(source, project)
        entries = {entry: (source / relative).read_bytes() for relative, entry in PACKAGED_BRAND_FILES.items()}
        verify_packaged_brand(project, entries.__getitem__)
        entries["assets/image/buzin_launcher.png"] = b"different"
        with self.assertRaisesRegex(RuntimeError, "package artwork differs"):
            verify_packaged_brand(project, entries.__getitem__)
        (project / "src/BrandTheme.tsx").write_text("alternate")
        with self.assertRaisesRegex(RuntimeError, "missing or changed shared brand source"):
            verify_staged_brand(source, project)

    def test_rehashed_external_artwork_cannot_lose_either_signal_wave(self):
        # At 512px, the mark is centered in a 272px square above the wordmark.
        # Erase one quarter-circle stroke at a time without changing the B.
        # Valid PNG, correct dimensions and all matching aliases/hashes are
        # insufficient to approve a simplified external mark.
        for center, radius in ((76.55, 5.95), (83.35, 12.75)):
            with self.subTest(radius=radius):
                def erase(x, y, pixel):
                    u, v = (x + .5 - 120) / 2.72, (y + .5 - 79.5) / 2.72
                    if u >= center - 2 and v <= 27.25 and abs(math.hypot(u - center, v - 25.25) - radius) <= 2:
                        return bytes((252, 73, 20))
                    return pixel

                original = self.change_raster(SQUARE_ICON, erase)
                self.reject("must retain the two separate graphite signal waves")
                self.replace_product_aliases(SQUARE_ICON, original)

    def test_rehashed_external_artwork_cannot_lose_a_background_orbit(self):
        # Remove an approved ring while retaining all remaining rings, the
        # foreground logo and solid graphite. The wide-only inner circle is
        # still mandatory on both the banner and the standalone background.
        for filename, width, height, fraction, count in (
                (SQUARE_ICON, 512, 512, .38, "two"),
                (WIDE_BANNER, 1280, 720, .27, "three"),
                (TV_BACKGROUND, 1920, 1080, .27, "three")):
            with self.subTest(filename=filename):
                def erase(x, y, pixel):
                    r, g, b = pixel
                    if (abs(math.hypot(x + .5 - .5 * width, y + .5 - .5 * height) - fraction * width) <= width / 1024 + 2
                            and 43 <= r <= 115 and r - g >= 10 and g - b >= 3):
                        return bytes((26, 26, 26))
                    return pixel

                original = self.change_raster(filename, erase)
                self.reject(f"must retain the {count} background orbits")
                self.replace_product_aliases(filename, original)

    def test_rehashed_square_artwork_cannot_restore_third_inner_orbit(self):
        # Add a visible portion of the retired .27-radius ring in the gap
        # between the tile and wordmark, keeping both approved outer rings.
        def restore_inner_ring(x, y, pixel):
            if (357 <= y <= 375 and pixel == bytes((26, 26, 26))
                    and abs(math.hypot(x + .5 - 256, y + .5 - 256) - .27 * 512) <= .7):
                return bytes((89, 39, 25))
            return pixel

        self.change_raster(SQUARE_ICON, restore_inner_ring)
        self.reject("exactly centered orbits")

    def test_rehashed_external_background_and_b_must_share_exact_graphite(self):
        for bounds, message in (((0, 0, 40, 40), "must have a solid #1A1A1A background"),
                                ((200, 180, 220, 300), "must use the exact #1A1A1A graphite B")):
            with self.subTest(bounds=bounds):
                x1, y1, x2, y2 = bounds

                def recolor(x, y, pixel):
                    if x1 <= x < x2 and y1 <= y < y2 and pixel == bytes((26, 26, 26)):
                        return bytes((37, 37, 37))
                    return pixel

                original = self.change_raster(SQUARE_ICON, recolor)
                self.reject(message)
                self.replace_product_aliases(SQUARE_ICON, original)

    def test_rehashed_orbits_must_not_move_off_canvas_center(self):
        path = self.fixture / TV_BACKGROUND
        image = read_png(path)
        shift = 12 * 3  # Move the rings twelve pixels right, keep solid graphite.
        stride = image.width * 3
        pixels = b"".join(bytes((26,)) * shift + image.pixels[i:i + stride - shift]
                          for i in range(0, len(image.pixels), stride))
        self.assertNotEqual(image.pixels, pixels)
        png(path, image.width, image.height, image.channels, pixels)
        self.replace_product_aliases(TV_BACKGROUND, path.read_bytes())
        self.reject("exactly centered orbits")

    def test_light_and_registered_signatures_are_independently_protected(self):
        for path, message in ((self.light_signature, "corporate signature for light backgrounds changed"),
                              (self.registered, "registered corporate signature changed"),
                              (self.registered_light, "registered corporate signature for light backgrounds changed")):
            with self.subTest(path=path):
                file = self.fixture / path
                original = file.read_bytes()
                file.write_bytes(original + b"changed")
                self.reject(message)
                file.write_bytes(original)

    def test_removed_pattern_cannot_return_to_home_or_shared_resources(self):
        for frontend in (WELCOME, LEGACY, LEGACY_BUILD):
            with self.subTest(frontend=frontend):
                path = self.fixture / frontend
                original = path.read_text(encoding="utf-8")
                path.write_text(original + "\nR.drawable.buzin_solutions_pattern\n", encoding="utf-8")
                self.reject("Retired corporate pattern must not return to Home:")
                path.write_text(original, encoding="utf-8")
        pattern = self.fixture / "app/src/main/res/drawable-nodpi/buzin_solutions_pattern.png"
        shutil.copyfile(self.fixture / self.signature, pattern)
        self.reject("Retired corporate pattern must not be bundled")

    def test_light_signature_cannot_replace_the_dark_resource_reference(self):
        path = self.fixture / MODERN
        original = path.read_text(encoding="utf-8")
        path.write_text(original.replace("R.drawable.buzin_solutions_logo_registered else", "R.drawable.buzin_solutions_logo_light_registered else"), encoding="utf-8")
        self.reject("About is missing the registered corporate signature:")

    def test_missing_signature_is_rejected(self):
        (self.fixture / self.signature).unlink()
        self.reject("corporate signature is missing")

    def test_different_signature_is_rejected(self):
        logo = self.fixture / self.signature
        logo.write_bytes(logo.read_bytes() + b"different")
        self.reject("corporate signature changed")

    def replace_test_signature_and_digest(self, data):
        (self.fixture / self.signature).write_bytes(data)
        self.approved["corporateSignature"]["sha256"] = hashlib.sha256(data).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")

    def test_a_matching_digest_does_not_waive_the_png_contract(self):
        self.replace_test_signature_and_digest(b"not a png")
        self.reject("must be a PNG resource")

    def test_a_matching_digest_does_not_waive_rgba_dimensions(self):
        original = (self.fixture / self.signature).read_bytes()
        altered = original[:16] + struct.pack(">IIBB", 1024, 768, 8, 2) + original[26:]
        self.replace_test_signature_and_digest(altered)
        self.reject("approved dimensions and RGBA transparency")

    def test_signature_cannot_be_overridden_in_tv_resources(self):
        override = self.fixture / "app/src/main/res/drawable-television/buzin_solutions_logo.png"
        override.parent.mkdir(parents=True)
        shutil.copyfile(self.fixture / self.signature, override)
        self.reject("unapproved resource override")

    def test_signature_must_be_referenced_by_each_about(self):
        for frontend in (MODERN, LEGACY):
            with self.subTest(frontend=frontend):
                path = self.fixture / frontend
                original = path.read_text(encoding="utf-8")
                path.write_text(original.replace("R.drawable.buzin_solutions_logo_registered", "R.drawable.buzin_launcher"), encoding="utf-8")
                self.reject("About is missing the registered corporate signature: " + frontend)
                path.write_text(original, encoding="utf-8")

    def test_legacy_build_must_share_the_signature(self):
        build = self.fixture / LEGACY_BUILD
        original = build.read_text(encoding="utf-8")
        build.write_text(original.replace('"drawable-nodpi/buzin_solutions_logo.png"', '"drawable-nodpi/missing.png"'), encoding="utf-8")
        self.reject("not shared with the API17 frontend")

    def test_product_artwork_remains_independently_protected(self):
        path = self.fixture / next(iter(self.approved["resources"]))
        shutil.copyfile(self.fixture / self.signature, path)
        self.reject("Approved launcher artwork changed")

    def test_distribution_artwork_remains_independently_protected(self):
        for filename in self.approved["distributionResources"]:
            with self.subTest(filename=filename):
                path = self.fixture / filename
                original = path.read_bytes()
                path.write_bytes(original + b"changed")
                self.reject("Approved distribution artwork changed: " + filename)
                path.write_bytes(original)

    def test_product_png_dimensions_are_independent_of_digest(self):
        filename = "app/src/main/res/drawable-nodpi/buzin_banner.png"
        path = self.fixture / filename
        original = path.read_bytes()
        altered = original[:16] + struct.pack(">IIBB", 1024, 768, 8, 2) + original[26:]
        path.write_bytes(altered)
        self.approved["resources"][filename] = hashlib.sha256(altered).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")
        self.reject("Approved product artwork must retain its dimensions")

    def test_product_png_opaque_encoding_is_independent_of_digest(self):
        filename = "app/src/main/res/mipmap-mdpi/buzin_launcher.png"
        path = self.fixture / filename
        original = path.read_bytes()
        altered = original[:25] + b"\x06" + original[26:]
        path.write_bytes(altered)
        self.approved["resources"][filename] = hashlib.sha256(altered).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")
        self.reject("Approved product artwork must retain its dimensions and opaque RGB encoding")

    def test_canonical_launcher_aliases_are_independent_of_digest(self):
        filename = "app/src/main/res/mipmap-television-mdpi/buzin_launcher.png"
        path = self.fixture / filename
        altered = path.read_bytes() + b"changed"
        path.write_bytes(altered)
        self.approved["resources"][filename] = hashlib.sha256(altered).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")
        self.reject("Approved product artwork aliases must be byte-identical")

    def test_distribution_aliases_are_independent_of_digest(self):
        filename = "vega/src/assets/buzin_banner.png"
        path = self.fixture / filename
        altered = path.read_bytes() + b"changed"
        path.write_bytes(altered)
        self.approved["distributionResources"][filename] = hashlib.sha256(altered).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")
        self.reject("Approved product artwork aliases must be byte-identical")

    def test_product_mark_colors_are_independent_of_digest(self):
        filename = "app/src/main/res/drawable/buzin_mark.xml"
        path = self.fixture / filename
        original = path.read_text(encoding="utf-8")
        altered = original.replace("#FC4914", "#7CF4CD").encode()
        self.assertNotEqual(altered, original.encode())
        path.write_bytes(altered)
        self.approved["resources"][filename] = hashlib.sha256(altered).hexdigest()
        (self.fixture / METADATA).write_text(json.dumps(self.approved), encoding="utf-8")
        self.reject("Approved product mark must retain its orange tile and graphite letter")

    def test_in_app_product_mark_must_remain_simple_even_with_new_digest(self):
        filename = "app/src/main/res/drawable/buzin_mark.xml"
        original = (self.fixture / filename).read_bytes()
        altered = original.replace(b"</vector>", b'<group><path android:strokeColor="#1A1A1A" android:strokeWidth="3" android:pathData="M83,18 Q90,18 90,25" /></group></vector>')
        self.assertNotEqual(original, altered)
        self.replace_product_aliases(filename, altered)
        self.reject("Approved product mark must retain its orange tile and graphite letter")

    def test_product_artwork_cannot_be_overridden_in_legacy_resources(self):
        override = self.fixture / "fireos-legacy/src/main/res/mipmap-mdpi/buzin_launcher.png"
        override.parent.mkdir(parents=True)
        shutil.copyfile(self.fixture / self.signature, override)
        self.reject("Approved launcher artwork has an unapproved API17 resource override")

    def test_legacy_build_must_share_launcher_and_banner(self):
        build = self.fixture / LEGACY_BUILD
        original = build.read_text(encoding="utf-8")
        for path in ("mipmap*/buzin_launcher.png", "drawable-xhdpi/buzin_tv_banner.png"):
            with self.subTest(path=path):
                build.write_text(original.replace('"' + path + '"', '"missing.png"'), encoding="utf-8")
                self.reject("Approved launcher artwork is not shared with the API17 frontend:")
        build.write_text(original, encoding="utf-8")


if __name__ == "__main__":
    unittest.main()
