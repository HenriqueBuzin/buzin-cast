"""Keep the approved product artwork and distinct corporate signature intact."""
import hashlib
import json
import math
import re
import struct
import tomllib
import xml.etree.ElementTree as ET
from pathlib import Path

from check_about_brand import read_png
from vega_brand_contract import VEGA_BRAND_FILES, check_manifest_icon

root = Path(__file__).resolve().parents[1]
approved = json.loads((root / "docs/approved-brand.json").read_text(encoding="utf-8"))
resources = root / "app/src/main/res"
legacy_resources = root / "fireos-legacy/src/main/res"
stems = {"buzin_launcher", "buzin_tv_banner", "buzin_banner", "buzin_icon", "buzin_fire_icon", "buzin_mark"}

# Enforce both the inventory and dimensions independently of the approved sha256.
# Screen captures and listing copy belong to their own release contracts.
product_sizes = {
    "app/src/main/res/drawable-nodpi/buzin_banner.png": (1280, 720),
    "app/src/main/res/drawable-nodpi/buzin_fire_icon.png": (512, 512),
    "app/src/main/res/drawable-nodpi/buzin_icon.png": (1024, 1024),
    "app/src/main/res/drawable-xhdpi/buzin_tv_banner.png": (320, 180),
}
for density, size in (("mdpi", 128), ("hdpi", 192), ("xhdpi", 256), ("xxhdpi", 384), ("xxxhdpi", 512)):
    for qualifier in ("mipmap", "mipmap-television"):
        product_sizes[f"app/src/main/res/{qualifier}-{density}/buzin_launcher.png"] = (size, size)

mark = "app/src/main/res/drawable/buzin_mark.xml"
distribution_sizes = {
    "store/amazon/images/icon-114.png": (114, 114),
    "store/amazon/images/icon-512.png": (512, 512),
    "store/amazon/images/fire-tv-icon-1280x720.png": (1280, 720),
    "store/amazon/images/fire-tv-background-1920x1080.png": (1920, 1080),
    "fastlane/metadata/android/en-US/images/icon.png": (512, 512),
    "fastlane/metadata/android/en-US/images/featureGraphic.png": (1024, 500),
    "vega/assets/image/buzin_launcher.png": (512, 512),
    "vega/src/assets/buzin_banner.png": (1280, 720),
}


def png_header(png, role):
    if len(png) < 26 or png[:8] != b"\x89PNG\r\n\x1a\n" or png[12:16] != b"IHDR":
        raise SystemExit(f"{role} must be a PNG resource.")
    return struct.unpack(">IIBB", png[16:26])


def tile_bounds(image):
    """Find the orange tile from its full-width middle row, above CAST."""
    def orange(pixel):
        r, g, b = pixel
        return r >= 200 and g <= 120 and b <= 75

    xs = [x for x in range(image.width) if orange(image.pixel(x, image.height // 2))]
    if not xs:
        raise SystemExit("Approved external product artwork is missing its orange tile.")
    left, right = min(xs), max(xs) + 1
    top = next((y for y in range(image.height) if orange(image.pixel((left + right) // 2, y))), None)
    if top is None:
        raise SystemExit("Approved external product artwork is missing its orange tile.")
    return left, top, right - left


def check_signal(image, filename):
    """Keep both graphite quarter-circle waves, separate from each other and the B."""
    left, top, tile = tile_bounds(image)

    def sample(cx, cy, radius, theta):
        # Match the geometry, not single exact pixels: tolerate raster rounding
        # and antialiasing, while requiring dark stroke centers along each arc.
        x = left + (6 + .85 * (cx + radius * math.sin(theta))) * tile / 100
        y = top + (4 + .85 * (cy - radius * math.cos(theta))) * tile / 100
        return image.pixel(round(x), round(y))

    for theta in map(math.radians, (15, 45, 75)):
        inner = sample(83, 25, 7, theta)
        outer = sample(91, 25, 15, theta)
        gap = sample(87, 25, 11, theta)
        if max(inner) > 85 or max(outer) > 85 or gap[0] < 185 or gap[0] - gap[1] < 75:
            raise SystemExit("Approved external product artwork must retain the two separate graphite signal waves: " + filename)


def orbit_fractions(image):
    # The compact square identity uses two rings; the wider compositions
    # retain the third, smaller ring approved for TV and store backgrounds.
    return (.38, .50) if image.width == image.height else (.27, .38, .50)


def check_graphite(image, filename, background_only):
    """Require exact solid graphite outside the foreground and centered rings."""
    graphite = bytes((26, 26, 26))
    width, height = image.width, image.height
    rectangles = []
    if not background_only:
        left, top, size = tile_bounds(image)
        # Sample interior points of the B, not its antialiased edges.
        if any(image.pixel(round(left + size * u / 100), round(top + size * v / 100)) != graphite
               for u, v in ((35, 43), (35, 60), (35, 75), (52, 23))):
            raise SystemExit("Approved external product artwork must use the exact #1A1A1A graphite B: " + filename)
        if width == height:
            # Omit the tile rectangle and the separate wordmark's text band.
            scale = width / 512
            rectangles = [(left - 2, top - 2, left + size + 2, top + size + 2),
                          (0, top + size + 28 * scale - 2, width, top + size + 82 * scale + 2)]
        else:
            # Horizontal logo and text fit inside the centered signature band.
            rectangles = [(left - 2, top - 2, width - left + 2, top + size + 2)]

    # All non-graphite pixels outside the foreground must lie on one of the
    # two or three expected strokes. Account for stroke width and raster
    # antialiasing. This independently prevents a gradient, displaced layer
    # or extra inner ring from passing merely because the intended rings exist.
    radii = tuple(fraction * width for fraction in orbit_fractions(image))
    tolerance = width / 1024 + 1.5
    for offset in range(0, len(image.pixels), 3):
        if image.pixels[offset:offset + 3] == graphite:
            continue
        y, x = divmod(offset // 3, width)
        if any(x1 <= x <= x2 and y1 <= y <= y2 for x1, y1, x2, y2 in rectangles):
            continue
        distance = math.hypot(x + .5 - width / 2, y + .5 - height / 2)
        if not any(abs(distance - radius) <= tolerance for radius in radii):
            raise SystemExit("Approved external product artwork must have a solid #1A1A1A background and exactly centered orbits: " + filename)


def check_orbits(image, filename):
    """Find every approved warm concentric ring in visible segments."""
    def warm_orbit(pixel):
        r, g, b = pixel
        # Dim warm orange, distinct from both the neutral graphite background
        # and saturated orange used for the tile and CAST wordmark.
        return 43 <= r <= 115 and r - g >= 10 and g - b >= 3

    cx, cy = .5 * image.width, .5 * image.height
    tolerance = max(1, round(image.width / 512))
    fractions = orbit_fractions(image)
    for fraction in fractions:
        radius = fraction * image.width
        hits = 0
        for degrees in range(0, 360, 5):
            radians = math.radians(degrees)
            x, y = round(cx + radius * math.cos(radians)), round(cy + radius * math.sin(radians))
            if any(warm_orbit(image.pixel(px, py))
                   for py in range(max(0, y - tolerance), min(image.height, y + tolerance + 1))
                   for px in range(max(0, x - tolerance), min(image.width, x + tolerance + 1))):
                hits += 1
        # The tile and wordmark can cover parts of the rings, and some arc
        # sections are cropped at the edge of a wide canvas. Many distinct
        # angular samples must nevertheless show the same concentric ring.
        if hits < 8:
            count = "two" if len(fractions) == 2 else "three"
            raise SystemExit(f"Approved external product artwork must retain the {count} background orbits centered on the canvas: " + filename)


def protected_android_overlays():
    """Do not allow individual release/debug/compat/DEAT source sets to replace the art."""
    corporate = {Path(approved[key]["path"]).stem for key in
                 ("corporateSignature", "corporateSignatureLight", "corporateRegistered", "corporateRegisteredLight")}
    protected = stems | corporate | {"buzin_solutions_pattern"}
    tools_ns = "{http://schemas.android.com/tools}"
    launcher_categories = {"android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER"}

    def is_launcher(component):
        return any(category.get(android + "name") in launcher_categories
                   for category in component.findall("intent-filter/category"))

    def name(component):
        return component.get(android + "name", "").rsplit(".", 1)[-1]

    def check_overlay_node(node, path):
        for key, value in approved["application"].items():
            if node.get(android + key, value) != value:
                raise SystemExit("Android source-set manifest overrides approved launcher artwork: " + str(path.relative_to(root)))
        removed = {part.strip().split(":")[-1] for part in node.get(tools_ns + "remove", "").split(",")}
        if (removed & set(approved["application"]) or
                node.get(tools_ns + "node") in {"remove", "removeAll", "replace", "strict"}):
            raise SystemExit("Android source-set manifest overrides approved launcher artwork: " + str(path.relative_to(root)))

    for module in ("app", "fireos-legacy"):
        source = root / module / "src"
        main_manifest = ET.parse(source / "main/AndroidManifest.xml").getroot().find("application")
        launchers = [component for component in main_manifest if is_launcher(component)]
        if not launchers:
            raise SystemExit("No approved launcher component in " + module)
        launcher_names = {name(component) for component in launchers}
        launcher_names |= {component.get(android + "targetActivity", "").rsplit(".", 1)[-1] for component in launchers if component.get(android + "targetActivity")}
        for component in main_manifest:
            if name(component) in launcher_names:
                check_overlay_node(component, source / "main/AndroidManifest.xml")
        for resource_root in source.glob("*/res"):
            if resource_root.parent.name in ("androidTest", "test", "testFixtures"):
                continue
            if resource_root != resources and resource_root != legacy_resources:
                for candidate in resource_root.rglob("*"):
                    if candidate.is_file() and candidate.name.split(".", 1)[0] in protected:
                        raise SystemExit("Android source-set has an unapproved resource override: " + str(candidate.relative_to(root)))
            # A values XML alias can override a raster/vector without sharing
            # its filename. Guard all qualifiers and source sets.
            for filename in resource_root.glob("values*/*.xml"):
                for node in ET.parse(filename).getroot():
                    if node.get("name") in protected and node.get("type", node.tag) in {"drawable", "mipmap"}:
                        raise SystemExit("Android source-set has an unapproved drawable alias: " + str(filename.relative_to(root)))
        for filename in source.glob("*/AndroidManifest.xml"):
            if filename.parent.name in ("main", "androidTest"):
                continue
            application = ET.parse(filename).getroot().find("application")
            if application is None:
                continue
            check_overlay_node(application, filename)
            for component in application:
                if name(component) in launcher_names or is_launcher(component):
                    check_overlay_node(component, filename)


def check_android_build_sharing():
    # These editions currently differ by capabilities, SDK floor and signing,
    # not by resource or Java/Kotlin source sets containing alternate artwork.
    app_build = (root / "app/build.gradle.kts").read_text(encoding="utf-8")
    for filename, content in (("app/build.gradle.kts", app_build), ("fireos-legacy/build.gradle.kts", legacy_build)):
        if re.search(r"\bres\s*(?:\.\s*(?:srcDir|srcDirs|setSrcDirs|directories)\b|\{)", content):
            raise SystemExit("Android edition adds a separate resource source directory: " + filename)
    if (not re.search(r'val\s+releaseTarget\s*=\s*if\s*\(legacyEdition\)\s*"compat"\s*else\s*"modern"', app_build)
            or 'providers.gradleProperty("buzinLegacy")' not in app_build
            or 'providers.gradleProperty("buzinNoDownload")' not in app_build
            or 'providers.gradleProperty("buzinNoDownload")' not in legacy_build):
        raise SystemExit("Fire OS edition wiring changed; verify shared brand sources for every release.")
    if (not re.search(r'val\s+sharedResources\s*=\s*tasks.register<SharedResourcesCopy>\("syncSharedResources"\)\s*\{\s*from\(rootProject.file\("app/src/main/res"\)\)', legacy_build)
            or not re.search(r'androidComponents.onVariants\s*\{\s*variant\s*->\s*variant.sources.res\?\.addGeneratedSourceDirectory\(sharedResources,\s*SharedResourcesCopy::outputDir\)', legacy_build)
            or len(re.findall(r'\bvariant.sources.res\b', legacy_build)) != 1):
        raise SystemExit("API17 branded resources must be generated from main resources for every build variant.")


def check_vega_brand():
    vega = root / "vega"
    for relative in VEGA_BRAND_FILES:
        if not (vega / relative).is_file():
            raise SystemExit("Vega edition is missing shared brand source: " + relative)
    try:
        check_manifest_icon(tomllib.loads((vega / "manifest.toml").read_text(encoding="utf-8")))
    except RuntimeError as error:
        raise SystemExit(str(error)) from None
    profile = root / "vega-rn072"
    if not (profile / "package.json").is_file() or any((profile / directory).exists() for directory in ("src", "assets")):
        raise SystemExit("The RN 0.72 Vega profile must share the main Vega brand sources, not override assets or UI.")

    for key, source in (("corporateVegaRegistered", "corporateRegistered"),
                        ("corporateVegaRegisteredLight", "corporateRegisteredLight")):
        canonical = approved[source]
        asset = approved[key]
        expected = "vega/src/assets/" + Path(canonical["path"]).name
        if (asset["path"] != expected or asset["sha256"] != canonical["sha256"]
                or (root / expected).read_bytes() != (root / canonical["path"]).read_bytes()):
            raise SystemExit("Vega registered corporate signature must match the approved Fire OS signature: " + expected)
    mark = approved["vegaInternalMark"]
    filename = "vega/src/assets/buzin_mark.png"
    path = root / filename
    if (mark["path"] != filename or hashlib.sha256(path.read_bytes()).hexdigest() != mark["sha256"]
            or png_header(path.read_bytes(), "Vega internal product mark") != (256, 256, 8, 6)):
        raise SystemExit("Vega simple in-app mark must retain the approved transparent 256px artwork.")
    raster = read_png(path)
    orange, graphite = bytes((252, 73, 20, 255)), bytes((26, 26, 26, 255))
    if (any(raster.pixel(x, y)[3] for x, y in ((0, 0), (255, 0), (0, 255), (255, 255)))
            or raster.pixel(90, 110) != graphite
            or any(raster.pixel(x, y) != orange for x, y in ((210, 50), (225, 50), (230, 50), (220, 40), (128, 1)))):
        raise SystemExit("Vega internal mark must retain the simple orange tile and graphite B without external signal waves.")
    app = (vega / "src/App.tsx").read_text(encoding="utf-8")
    for filename in ("buzin_mark.png", "buzin_solutions_logo_registered.png", "buzin_solutions_logo_light_registered.png"):
        if not re.search(r"\brequire\(['\"]\./assets/" + re.escape(filename) + r"['\"]\)", app):
            raise SystemExit("Vega UI is missing approved in-app brand artwork: " + filename)
    if "./assets/buzin_banner.png" in app:
        raise SystemExit("Vega UI must not use the detailed external banner in place of the simple in-app product mark.")
    builder = (root / "tools/build_vega_deat.py").read_text(encoding="utf-8")
    for call in ("stage_brand_files(ROOT / 'vega', project)", "verify_staged_brand(ROOT / 'vega', project)",
                 "verify_packaged_brand(project, extract)"):
        if call not in builder:
            raise SystemExit("Vega edition build is missing canonical brand validation: " + call)



actual = {
    path.relative_to(root).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
    for path in resources.rglob("*") if path.is_file() and path.stem in stems
}
if set(actual) != set(product_sizes) | {mark} or actual != approved["resources"]:
    raise SystemExit("Approved launcher artwork changed. Preserve the logo; a redesign requires Henrique's explicit request.")
if any(candidate.is_file() and candidate.stem in stems for candidate in legacy_resources.rglob("*")):
    raise SystemExit("Approved launcher artwork has an unapproved API17 resource override.")
distribution = approved["distributionResources"]
if set(distribution) != set(distribution_sizes):
    raise SystemExit("Approved distribution artwork inventory changed.")
for filename, digest in distribution.items():
    source = root / filename
    if not source.is_file() or hashlib.sha256(source.read_bytes()).hexdigest() != digest:
        raise SystemExit("Approved distribution artwork changed: " + filename)
for filename, dimensions in (product_sizes | distribution_sizes).items():
    width, height, bit_depth, color_type = png_header((root / filename).read_bytes(), filename)
    # Canonical assets are all opaque RGB (no transparent launcher corners).
    if (width, height) != dimensions or bit_depth != 8 or color_type != 2:
        raise SystemExit("Approved product artwork must retain its dimensions and opaque RGB encoding: " + filename)
all_hashes = actual | distribution
alias_groups = [
    ("app/src/main/res/drawable-nodpi/buzin_fire_icon.png", "app/src/main/res/mipmap-xxxhdpi/buzin_launcher.png",
     "store/amazon/images/icon-512.png", "fastlane/metadata/android/en-US/images/icon.png", "vega/assets/image/buzin_launcher.png"),
    ("app/src/main/res/drawable-nodpi/buzin_banner.png", "store/amazon/images/fire-tv-icon-1280x720.png", "vega/src/assets/buzin_banner.png"),
]
for density in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
    alias_groups.append(tuple(f"app/src/main/res/{folder}-{density}/buzin_launcher.png" for folder in ("mipmap", "mipmap-television")))
for group in alias_groups:
    if len({all_hashes[path] for path in group}) != 1:
        raise SystemExit("Approved product artwork aliases must be byte-identical: " + ", ".join(group))
android = "{http://schemas.android.com/apk/res/android}"
mark_tree = ET.parse(root / mark).getroot()
if (mark_tree.tag != "vector" or [path.tag for path in mark_tree] != ["path", "path"]
        or [path.get(android + "fillColor", "").upper() for path in mark_tree] != ["#FC4914", "#1A1A1A"]
        or any(path.get(android + "strokeColor") is not None or len(path) for path in mark_tree)):
    raise SystemExit("Approved product mark must retain its orange tile and graphite letter.")
print(f"Approved distribution artwork preserved: {len(distribution)} Amazon, Fastlane and Vega assets.")

for module in ("app", "fireos-legacy"):
    application = ET.parse(root / module / "src/main/AndroidManifest.xml").getroot().find("application")
    for name, value in approved["application"].items():
        if module == "fireos-legacy" and name == "roundIcon":
            continue  # Native API17 frontend only declares the TV icon/banner.
        if application.get(android + name) != value:
            raise SystemExit("Launcher artwork reference changed: " + module + ":" + name)
    for component in application:
        launcher = any(
            category.get(android + "name") in ("android.intent.category.LAUNCHER", "android.intent.category.LEANBACK_LAUNCHER")
            for category in component.findall("intent-filter/category")
        )
        if launcher:
            for name in ("icon", "banner"):
                if component.get(android + name, application.get(android + name)) != approved["application"][name]:
                    raise SystemExit("Launcher component uses different artwork: " + module + ":" + component.get(android + "name", ""))
print("Approved launcher artwork preserved: %d resources, modern and API17 launcher entries." % len(actual))

# The corporate marks remain separate from the frozen product artwork. The
# repeating corporate monogram was intentionally removed at Henrique's request.
legacy_frontend = "fireos-legacy/src/main/java/io/buzincast/legacy/LegacyActivity.java"
legacy_build = (root / "fireos-legacy/build.gradle.kts").read_text(encoding="utf-8")
for path in ("mipmap*/buzin_launcher.png", "drawable-xhdpi/buzin_tv_banner.png"):
    if '"' + path + '"' not in legacy_build:
        raise SystemExit("Approved launcher artwork is not shared with the API17 frontend: " + path)

retired_pattern = "buzin_solutions_pattern"
for resource_root in (resources, legacy_resources):
    if any(candidate.is_file() for candidate in resource_root.rglob(retired_pattern + ".*")):
        raise SystemExit("Retired corporate pattern must not be bundled with the app.")
for filename in ("app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinWelcome.kt", legacy_frontend, "fireos-legacy/build.gradle.kts"):
    if retired_pattern in (root / filename).read_text(encoding="utf-8"):
        raise SystemExit("Retired corporate pattern must not return to Home: " + filename)

for key, role, modern_frontend in (
    ("corporateSignature", "corporate signature", None),
    ("corporateSignatureLight", "corporate signature for light backgrounds", None),
    ("corporateRegistered", "registered corporate signature", "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinAbout.kt"),
    ("corporateRegisteredLight", "registered corporate signature for light backgrounds", "app/src/main/kotlin/io/github/jqssun/airplay/ui/BuzinAbout.kt"),
):
    asset = approved[key]
    path = root / asset["path"]
    if not path.is_file():
        raise SystemExit(f"Official Buzin Solutions {role} is missing.")
    png = path.read_bytes()
    if hashlib.sha256(png).hexdigest() != asset["sha256"]:
        raise SystemExit(f"Official Buzin Solutions {role} changed.")
    width, height, bit_depth, color_type = png_header(png, role.capitalize())
    if (width, height, bit_depth, color_type) != (asset["width"], asset["height"], 8, 6):
        raise SystemExit(f"{role.capitalize()} must retain its approved dimensions and RGBA transparency.")
    for resource_root in (resources, legacy_resources):
        for candidate in resource_root.rglob(path.stem + ".*"):
            if candidate.is_file() and candidate != path:
                raise SystemExit(f"{role.capitalize()} has an unapproved resource override: {candidate}")
    reference = r"\b" + re.escape("R.drawable." + path.stem) + r"\b"
    if modern_frontend:
        for frontend in (modern_frontend, legacy_frontend):
            if not re.search(reference, (root / frontend).read_text(encoding="utf-8")):
                raise SystemExit(f"About is missing the {role}: {frontend}")
    if '"' + path.relative_to(resources).as_posix() + '"' not in legacy_build:
        raise SystemExit(f"{role.capitalize()} is not shared with the API17 frontend.")
    print(f"{role.capitalize()} preserved: {width} x {height} RGBA, shared by both Fire OS frontends.")

protected_android_overlays()
check_android_build_sharing()
check_vega_brand()
print("Shared brand sources and launcher references preserved across modern/compat/API17 Fire OS and Vega profiles, general and no-download editions.")

# The external identity has more detail than the intentionally simple in-app
# mark. Check representative square/wide art and the standalone TV background
# independently of their digests; all other renderings remain frozen above.
for filename in ("app/src/main/res/drawable-nodpi/buzin_fire_icon.png",
                 "app/src/main/res/drawable-nodpi/buzin_banner.png",
                 "store/amazon/images/fire-tv-background-1920x1080.png"):
    image = read_png(root / filename)
    background_only = "background" in filename
    if not background_only:
        check_signal(image, filename)
    check_graphite(image, filename, background_only)
    check_orbits(image, filename)
print("Detailed external artwork retains two signal waves, two square and three wide background orbits, exact centered geometry and solid #1A1A1A; the in-app mark remains simple.")
