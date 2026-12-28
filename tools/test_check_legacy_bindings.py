"""Fast source preflight for the guarded shared-transport platform bindings.

The actual Gradle Sync still validates the generated Kotlin. These checks
catch drift in concurrently edited shared sources before the Android build.
"""
import hashlib
import pathlib
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
SHARED = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay"
BINDINGS = (ROOT / "fireos-legacy/build.gradle.kts").read_text()


def reviewed_hash(variable):
    match = re.search(r'check\(' + variable + r' == "([0-9a-f]{64})"\)', BINDINGS)
    if not match:
        raise AssertionError(f"Missing reviewed {variable} in Gradle binding")
    return match.group(1)


class LegacyBindingSourceTest(unittest.TestCase):
    def test_settings_receiver_matches_protected_component_and_actions(self):
        android = "{http://schemas.android.com/apk/res/android}"
        package = "io.github.jqssun.airplay."
        actions = {package + "SET_SETTING", package + "LIST_SETTINGS"}
        for module in ("app", "fireos-legacy"):
            root = ET.parse(ROOT / module / "src/main/AndroidManifest.xml")
            name = ".SettingsReceiver" if module == "app" else package + "SettingsReceiver"
            receivers = [r for r in root.findall("application/receiver")
                         if r.get(android + "name") == name or
                         any(a.get(android + "name") in actions for a in r.findall("intent-filter/action"))]
            self.assertEqual(1, len(receivers), module)
            receiver, = receivers
            self.assertEqual(name, receiver.get(android + "name"))
            self.assertEqual("true", receiver.get(android + "exported"))
            self.assertEqual("android.permission.DUMP", receiver.get(android + "permission"))
            self.assertEqual(actions, {a.get(android + "name") for a in receiver.findall("intent-filter/action")})

    def test_shared_settings_binding_keeps_the_typed_registry_and_writer(self):
        for file in ("Prefs.kt", "SettingsReceiver.kt"):
            self.assertIn(f'"io/github/jqssun/airplay/{file}"', BINDINGS)
        source = (SHARED / "Prefs.kt").read_text()
        for anchor in ("import androidx.core.content.edit", "import android.media.MediaFormat",
                       "MediaFormat.KEY_ALLOW_FRAME_DROP", "MediaFormat.KEY_PRIORITY",
                       "p.edit { store(v) }"):
            self.assertEqual(1, source.count(anchor), anchor)
            self.assertIn(anchor, BINDINGS)
        self.assertIn("LegacySettingChanges.write(p, key, v, restart) { store(v) }", BINDINGS)
        receiver = (SHARED / "SettingsReceiver.kt").read_text()
        self.assertIn("val pref = Prefs.all[key]", receiver)
        self.assertIn("Prefs.all.forEach", receiver)
        self.assertIn("pref.writeText(prefs, value)", receiver)

    def test_tv_hardware_remains_optional_in_both_frontends(self):
        android="{http://schemas.android.com/apk/res/android}"
        def declared(module):
            xml=ET.parse(ROOT/module/"src/main/AndroidManifest.xml")
            return {f.get(android+"name"):f.get(android+"required","true") for f in xml.findall("uses-feature")}
        modern=declared("app")
        legacy=declared("fireos-legacy")
        self.assertEqual("false",modern["android.hardware.wifi"])
        for name,required in modern.items():
            if required=="false":
                self.assertEqual("false",legacy.get(name),f"Legacy TV must not require {name}")

    def test_dlna_wifi_lock_binding_keeps_null_safe_release(self):
        source=(SHARED/"discovery/DlnaReceiver.kt").read_text()
        for anchor in (
            'val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager',
            'lock = wifi.createMulticastLock("buzin-dlna").apply { setReferenceCounted(false); acquire() }',
            'lock?.takeIf { it.isHeld }?.release()',
        ):
            self.assertEqual(1,source.count(anchor))
            self.assertIn(anchor,BINDINGS)
        self.assertIn('LegacyMulticast.acquire(context, "buzin-dlna")',BINDINGS)

    def test_reviewed_photo_loader_and_shared_policy_anchors(self):
        source = (SHARED / "media/PhotoActivity.kt").read_text()
        start = '        internal fun loadPhoto(location: String, availableHeap: () -> Long): Bitmap {'
        end = '\n    }\n}'
        for anchor in (
            start, "import androidx.lifecycle.lifecycleScope",
            "class PhotoActivity : ComponentActivity() {",
            "        internal fun photoByteLimit(", "        internal fun photoSampleSize(",
            "        internal suspend fun loadCancellablePhoto(", "private class PhotoLoadException",
        ):
            self.assertEqual(1, source.count(anchor), f"Review photo platform binding: {anchor}")
        loader = source[source.index(start):source.rindex(end)]
        self.assertEqual(reviewed_hash("loaderHash"), hashlib.sha256(loader.encode()).hexdigest(),
                         "Review new shared photo HTTP/decode behavior before rebinding")
        self.assertIn("val loaded = loadCancellablePhoto { loadPhoto(request.url) }", source)
        self.assertIn("pending.getAndSet(null)?.recycle()", source)
        self.assertIn("LegacyPhotoLoader.load(location, LegacyPhotoLoader.HeapBudget { availableHeap() })", BINDINGS)

    def test_photo_fixture_does_not_cast_api17_socket_to_closeable(self):
        source = (ROOT / "fireos-legacy/src/androidTest/java/io/buzincast/legacy/LegacyPhotoSafetyScenario.kt").read_text()
        self.assertIn("val peer = socket.accept()", source)
        self.assertIn("try { respond(peer) } finally { peer.close() }", source)
        self.assertNotRegex(source, r"(?:socket\.accept\(\)|peer)\s*\.use\s*[(\{]")

    def test_relay_queues_and_crypto_constructor_anchors(self):
        source = (SHARED / "media/MirrorRelay.kt").read_text()
        self.assertEqual(2, source.count("ArrayBlockingQueue<MirrorPacket>("))
        for anchor in (
            "    private var queue = ArrayBlockingQueue<MirrorPacket>(120)",
            "        val pending = ArrayBlockingQueue<MirrorPacket>(120)",
            "        queue = pending",
            "    private val alive = AtomicBoolean(false)",
        ):
            self.assertEqual(1, source.count(anchor), f"Review shared API17 relay anchor: {anchor}")
        constructors = [line for line in source.splitlines()
                        if line.strip().startswith("val channel = SecureMirrorChannel(")]
        self.assertEqual(2, len(constructors))
        self.assertTrue(all("SecureMirrorChannel.deriveKey(" in line and line.endswith("))") for line in constructors))

    def test_cast_tls_identity_policy_still_matches_reviewed_source(self):
        source = (SHARED / "discovery/CastV2Receiver.kt").read_text()
        start, end = "    internal fun tlsKeyManager(): X509KeyManager {", "    @Synchronized override fun start() {"
        for anchor in (start, end):
            self.assertEqual(1, source.count(anchor))
        prefix, suffix = source[:source.index(start)], source[source.index(end):]
        self.assertNotIn("tlsKeyManager(", prefix + suffix, "Modern key manager escaped the replaced platform section")
        self.assertIn('line == "' + start + '"', BINDINGS)
        self.assertIn("LegacyTlsIdentity.nativeContext(context)", BINDINGS)
        tls = source[source.index(start):source.index(end)]
        self.assertEqual(reviewed_hash("tlsHash"), hashlib.sha256(tls.encode()).hexdigest(),
                         "Review change to shared Cast TLS identity before rebinding")
