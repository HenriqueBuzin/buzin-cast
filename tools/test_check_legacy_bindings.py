"""Fast source preflight for the guarded shared-transport platform bindings.

The actual Gradle Sync still validates the generated Kotlin. These checks
catch drift in concurrently edited shared sources before the Android build.
"""
import hashlib
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
SHARED = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay"
BINDINGS = (ROOT / "fireos-legacy/build.gradle.kts").read_text()


def reviewed_hash(variable):
    match = re.search(r'check\(' + variable + r' == "([0-9a-f]{64})"\)', BINDINGS)
    if not match:
        raise AssertionError(f"Missing reviewed {variable} in Gradle binding")
    return match.group(1)


class LegacyBindingSourceTest(unittest.TestCase):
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
