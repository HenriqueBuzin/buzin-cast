plugins {
    alias(libs.plugins.android.application)
}

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.security.MessageDigest
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Properties

// JmDNS 3.6.5 uses StandardCharsets (Android API 19). Keep the maintained
// library and substitute its constant lookups with the equivalent API 1 call.
// No protocol, certificate or cryptography behavior is changed.
abstract class LegacyApi17Charsets : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className.startsWith("javax.jmdns.")
    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
                val delegate = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, delegate) {
                    override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                        if (opcode == Opcodes.GETSTATIC && owner == "java/nio/charset/StandardCharsets" && name == "UTF_8") {
                            super.visitLdcInsn("UTF-8")
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/charset/Charset", "forName", "(Ljava/lang/String;)Ljava/nio/charset/Charset;", false)
                        } else super.visitFieldInsn(opcode, owner, name, descriptor)
                    }
                }
            }
        }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(LegacyApi17Charsets::class.java, InstrumentationScope.ALL) {}
}

val storeEdition = providers.gradleProperty("buzinLegacyStore").orNull == "true"
val regionalAssets = providers.gradleProperty("buzinRegionalAppstoreAssets").orNull?.let(::file)
val noDownload = regionalAssets != null || providers.gradleProperty("buzinNoDownload").orNull == "true"
val fireOsRelease = Properties().apply {
    rootProject.file("gradle/fireos-release.properties").inputStream().use(::load)
}
val plannedVersionCode = fireOsRelease.getProperty("legacy.${if (noDownload) "nodownload" else "general"}.versionCode").toInt()
val plannedVersionName = fireOsRelease.getProperty("versionName") + "-legacy" + if (noDownload) "-nodownload" else ""
val storeVersionCode = providers.gradleProperty("buzinLegacyVersionCode").orNull?.toIntOrNull()
val storeVersionName = providers.gradleProperty("buzinLegacyVersionName").orNull
val signingProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
}
val storeKey = if (noDownload) regionalAssets?.resolve("AppstoreAuthenticationKey.pem")
    else rootProject.file("app/src/main/assets/AppstoreAuthenticationKey.pem")
if (storeEdition) {
    require(storeVersionCode != null && storeVersionCode > 0 && !storeVersionName.isNullOrBlank()) {
        "A store candidate requires explicit buzinLegacyVersionCode and buzinLegacyVersionName"
    }
    require(storeVersionCode == plannedVersionCode && storeVersionName == plannedVersionName) {
        "Legacy store version must match gradle/fireos-release.properties; update the coordinated plan first"
    }
    require(storeKey?.isFile == true) { "Provide the matching app public key; DE/AT requires buzinRegionalAppstoreAssets" }
    val publicKeyText = storeKey!!.readText(Charsets.US_ASCII).trim()
    require(publicKeyText.matches(Regex("-----BEGIN PUBLIC KEY-----\\s+[A-Za-z0-9+/=\\s]+\\s+-----END PUBLIC KEY-----"))) {
        "The Appstore asset must contain only a public key"
    }
    val encodedKey = Base64.getMimeDecoder().decode(publicKeyText.removePrefix("-----BEGIN PUBLIC KEY-----").removeSuffix("-----END PUBLIC KEY-----"))
    KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encodedKey))
    if (noDownload) {
        val generalKeyText = rootProject.file("app/src/main/assets/AppstoreAuthenticationKey.pem").readText(Charsets.US_ASCII).trim()
        val generalEncodedKey = Base64.getMimeDecoder().decode(generalKeyText.removePrefix("-----BEGIN PUBLIC KEY-----").removeSuffix("-----END PUBLIC KEY-----"))
        require(!encodedKey.contentEquals(generalEncodedKey)) {
            "The separate DE/AT app must not reuse the general app public key"
        }
    }
    require(listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { !signingProperties.getProperty(it).isNullOrBlank() }) {
        "A store candidate requires the release signing configuration in local.properties"
    }
}
if (storeEdition || noDownload) layout.buildDirectory.set(file("build" + (if (storeEdition) "-store" else "") + (if (noDownload) "-nodownload" else "")))
abstract class SharedResourcesCopy : Sync() {
    @get:org.gradle.api.tasks.OutputDirectory
    abstract val outputDir: org.gradle.api.file.DirectoryProperty
}
val sharedResources = tasks.register<SharedResourcesCopy>("syncSharedResources") {
    from(rootProject.file("app/src/main/res")) {
        include("values*/strings.xml", "values*/*_strings.xml", "mipmap*/buzin_launcher.png",
            "drawable-xhdpi/buzin_tv_banner.png", "drawable-nodpi/buzin_solutions_logo.png",
            "drawable-nodpi/buzin_solutions_logo_light.png", "drawable-nodpi/buzin_solutions_logo_registered.png",
            "drawable-nodpi/buzin_solutions_logo_light_registered.png")
        // Android 4.2 resolves Hebrew resources under the historical Java code
        // "iw". Keep translations sourced from the modern app, changing only
        // their generated qualifier so the actual device locale can find them.
        eachFile { if (path.startsWith("values-he/")) path = "values-iw/" + path.removePrefix("values-he/") }
    }
    outputDir.set(layout.buildDirectory.dir("generated/shared-res"))
    into(outputDir)
}
// Share transports, photo controls and the protected settings contract.
val sharedTransport = tasks.register<SharedResourcesCopy>("syncSharedTransport") {
    from(rootProject.file("app/src/main/kotlin")) {
        include("io/github/jqssun/airplay/discovery/FCastReceiver.kt", "io/github/jqssun/airplay/discovery/DlnaReceiver.kt",
            "io/leancast/app/ControlServer.kt", "io/leancast/app/SubscriptionRegistry.kt", "io/leancast/app/SsdpAgent.kt",
            "io/github/jqssun/airplay/media/PhotoActivity.kt")
        include("io/github/jqssun/airplay/media/ExternalSubtitles.kt")
        include("io/github/jqssun/airplay/media/ConnectionApproval.kt")
        include("io/github/jqssun/airplay/discovery/CastV2Receiver.kt")
        include("io/github/jqssun/airplay/media/MirrorRelay.kt")
        include("io/github/jqssun/airplay/Prefs.kt", "io/github/jqssun/airplay/SettingsReceiver.kt")
        // Keep the modern parser, defaults and restart flags. API17 has no
        // modern core-ktx or MediaFormat constants. Only receiver writes use
        // this binding, so the legacy UI keeps its own command lifecycle.
        filesMatching("**/Prefs.kt") {
            filter { line: String -> when (line) {
                "import android.media.MediaFormat", "import androidx.core.content.edit" -> ""
                else -> line.replace("MediaFormat.KEY_ALLOW_FRAME_DROP", "\"allow-frame-drop\"")
                    .replace("MediaFormat.KEY_PRIORITY", "\"priority\"")
                    .replace("p.edit { store(v) }", "io.buzincast.legacy.LegacySettingChanges.write(p, key, v, restart) { store(v) }")
            } }
        }
        filesMatching("**/MirrorRelay.kt") {
            filter { line: String -> when {
                line == "import io.github.jqssun.airplay.R" -> "import io.buzincast.legacy.R"
                line == "import java.util.concurrent.ArrayBlockingQueue" -> ""
                line == "    private var queue = ArrayBlockingQueue<MirrorPacket>(120)" ->
                    "    private var queue = io.buzincast.legacy.LegacyRelayQueue(120)"
                line == "        val pending = ArrayBlockingQueue<MirrorPacket>(120)" ->
                    "        val pending = io.buzincast.legacy.LegacyRelayQueue(120)"
                line == "    private val alive = AtomicBoolean(false)" ->
                    line + "\n    fun sessionActive(): Boolean = alive.get()"
                line.trimStart().startsWith("val channel = SecureMirrorChannel(") ->
                    line.dropLast(1).replace("SecureMirrorChannel.deriveKey(", "io.buzincast.legacy.LegacyMirrorCipher.deriveKey(") +
                        ", io.buzincast.legacy.LegacyMirrorCipher.INSTANCE)"
                else -> line
            } }
        }
        // Preserve the shared DLNA transport on Ethernet-only legacy TVs.
        filesMatching("**/DlnaReceiver.kt") {
            filter { line: String -> when (line.trim()) {
                "val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager" -> ""
                """lock = wifi.createMulticastLock("buzin-dlna").apply { setReferenceCounted(false); acquire() }""" ->
                    """            lock = io.buzincast.fireos3probe.LegacyMulticast.acquire(context, "buzin-dlna")"""
                else -> line
            } }
        }
        filesMatching("**/CastV2Receiver.kt") {
            // Strip both reviewed modern TLS methods: API17 uses its own
            // persisted identity and native TLS context, not AndroidKeyStore.
            var replacingTls = false
            filter { line: String -> when {
                line == "    internal fun tlsKeyManager(): X509KeyManager {" -> {
                    replacingTls = true
                    "    private fun tls(): io.buzincast.fireos3probe.LegacyNativeTls = io.buzincast.fireos3probe.LegacyTlsIdentity.nativeContext(context)"
                }
                replacingTls && line == "    @Synchronized override fun start() {" -> { replacingTls = false; line }
                replacingTls -> ""
                else -> line
            } }
        }
        filesMatching("**/PhotoActivity.kt") {
            // Bind the platform-specific HTTP loader, not its call site in
            // the shared coroutine/UI. Preserve request and bitmap ownership.
            var replacingPhotoLoader = false
            filter { line: String -> when {
                replacingPhotoLoader && line == "        }" -> { replacingPhotoLoader = false; "" }
                replacingPhotoLoader -> ""
                line == "        internal fun loadPhoto(location: String, availableHeap: () -> Long): Bitmap {" -> {
                    replacingPhotoLoader = true
                    "        fun loadPhoto(location: String, availableHeap: () -> Long): Bitmap = LegacyPhotoLoader.load(location, LegacyPhotoLoader.HeapBudget { availableHeap() })"
                }
                line == "import androidx.lifecycle.lifecycleScope" || line == "import androidx.activity.ComponentActivity" ||
                    line == "import java.io.ByteArrayOutputStream" || line == "import java.net.HttpURLConnection" ||
                    line == "import java.net.URL" -> ""
                line == "import io.github.jqssun.airplay.R" -> "import io.buzincast.legacy.R\nimport io.buzincast.legacy.LegacyPhotoActivityBase\nimport io.buzincast.legacy.LegacyPhotoLoader"
                line == "class PhotoActivity : ComponentActivity() {" -> "class PhotoActivity : LegacyPhotoActivityBase() {"
                line.startsWith("        internal fun photoByteLimit(") ||
                    line.startsWith("        internal fun photoSampleSize(") ->
                    line.replace("internal fun", "fun")
                line.startsWith("        internal suspend fun loadCancellablePhoto(") ->
                    line.replace("internal suspend fun", "suspend fun")
                line.contains("private class PhotoLoadException") -> line.replace("private class PhotoLoadException", "class PhotoLoadException")
                else -> line
            } }
        }
    }
    doFirst {
        val relay = rootProject.file("app/src/main/kotlin/io/github/jqssun/airplay/media/MirrorRelay.kt").readText()
        check(relay.lineSequence().count { it.trimStart().startsWith("val channel = SecureMirrorChannel(") &&
            it.contains("SecureMirrorChannel.deriveKey(") && it.endsWith("))") } == 2 &&
            relay.lineSequence().count { it.contains("ArrayBlockingQueue<MirrorPacket>(") } == 2 &&
            relay.lineSequence().count { it == "    private var queue = ArrayBlockingQueue<MirrorPacket>(120)" } == 1 &&
            relay.lineSequence().count { it == "        val pending = ArrayBlockingQueue<MirrorPacket>(120)" } == 1 &&
            relay.contains("        queue = pending") &&
            relay.split("    private val alive = AtomicBoolean(false)").size == 2 &&
            relay.contains("import io.github.jqssun.airplay.R")) { "Review API17 relay crypto/resource/queue bindings: shared source changed" }
        val cast = rootProject.file("app/src/main/kotlin/io/github/jqssun/airplay/discovery/CastV2Receiver.kt").readText().replace("\r\n", "\n")
        listOf("    internal fun tlsKeyManager(): X509KeyManager {", "    @Synchronized override fun start() {").forEach {
            check(cast.split(it).size == 2) { "Review the API17 Cast TLS binding: upstream source changed" }
        }
        val tlsSection = cast.substring(cast.indexOf("    internal fun tlsKeyManager(): X509KeyManager {"), cast.indexOf("    @Synchronized override fun start() {"))
        val tlsHash = MessageDigest.getInstance("SHA-256").digest(tlsSection.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        check(tlsHash == "d7fc9bcf9d700534828cc7f3229c8aa49982fde361a4dcc4c593342f36fd6def") {
            "Review the API17 Cast TLS binding: upstream identity policy changed"
        }
        val source = rootProject.file("app/src/main/kotlin/io/github/jqssun/airplay/media/PhotoActivity.kt").readText().replace("\r\n", "\n")
        val photoLoaderStart = "        internal fun loadPhoto(location: String, availableHeap: () -> Long): Bitmap {"
        listOf("import androidx.lifecycle.lifecycleScope", "class PhotoActivity : ComponentActivity() {",
            "        internal fun photoByteLimit(", "        internal fun photoSampleSize(",
            "        internal suspend fun loadCancellablePhoto(", "private class PhotoLoadException", photoLoaderStart).forEach {
            check(source.split(it).size == 2) { "Review the API17 photo platform binding: upstream source changed" }
        }
        // The loader is replaced as a complete platform binding. A source
        // change inside it requires explicit review, not silently dropping a feature.
        val loader = source.substring(source.indexOf(photoLoaderStart), source.lastIndexOf("\n    }\n}"))
        val loaderHash = MessageDigest.getInstance("SHA-256").digest(loader.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        check(loaderHash == "944674811eb7b19eb6699105ffd1078a164dd9e8c3d23136e9df3263ca88a583") {
            "Review the API17 photo platform binding: upstream HTTP/decode policy changed"
        }
    }
    doLast {
        val prefs = outputDir.get().asFile.resolve("io/github/jqssun/airplay/Prefs.kt").readText()
        check(!prefs.contains("androidx.core.content.edit") && !prefs.contains("MediaFormat.") &&
            prefs.contains("bool(\"allow-frame-drop\", true, restart = true)") &&
            prefs.contains("bool(\"priority\", true, restart = true)") &&
            prefs.lineSequence().count { it.contains("LegacySettingChanges.write(p, key, v, restart) { store(v) }") } == 1) {
            "Review the API17 settings persistence and decoder bindings"
        }
        val dlna = outputDir.get().asFile.resolve("io/github/jqssun/airplay/discovery/DlnaReceiver.kt").readText()
        check(!dlna.contains("Context.WIFI_SERVICE") && !dlna.contains("wifi.createMulticastLock") &&
            dlna.lineSequence().count { it.trim() == """lock = io.buzincast.fireos3probe.LegacyMulticast.acquire(context, "buzin-dlna")""" } == 1 &&
            dlna.contains("lock?.takeIf { it.isHeld }?.release()")) {
            "Review the legacy DLNA optional Wi-Fi binding and lock ownership"
        }
        val generated = outputDir.get().asFile.resolve("io/github/jqssun/airplay/media/MirrorRelay.kt").readText()
        check(generated.lineSequence().count { it.contains("io.buzincast.legacy.LegacyRelayQueue(120)") } == 2 &&
            !generated.contains("ArrayBlockingQueue") &&
            generated.contains("        queue = pending") &&
            generated.lineSequence().count { it.contains("io.buzincast.legacy.LegacyMirrorCipher.deriveKey(") &&
                it.contains("io.buzincast.legacy.LegacyMirrorCipher.INSTANCE") } == 2 &&
            generated.contains("import io.buzincast.legacy.R") &&
            generated.contains("fun sessionActive(): Boolean = alive.get()")) {
            "Generated API17 relay must retain both per-session bounded queues and native crypto"
        }
        val photo = outputDir.get().asFile.resolve("io/github/jqssun/airplay/media/PhotoActivity.kt").readText()
        check(photo.contains("class PhotoActivity : LegacyPhotoActivityBase() {") &&
            photo.contains("fun loadPhoto(location: String): Bitmap = loadPhoto(location, ::availablePhotoHeap)") &&
            photo.contains("LegacyPhotoLoader.load(location, LegacyPhotoLoader.HeapBudget { availableHeap() })") &&
            photo.contains("val loaded = loadCancellablePhoto { loadPhoto(request.url) }") &&
            photo.contains("pending.getAndSet(null)?.recycle()") &&
            photo.contains("        fun photoByteLimit(") && photo.contains("        fun photoSampleSize(") &&
            !photo.contains("url.openConnection()") && !photo.contains("BitmapFactory.decodeByteArray(")) {
            "Generated API17 photo viewer must use shared cancellation/heap policy and the legacy HTTP binding"
        }
    }
    outputDir.set(layout.buildDirectory.dir("generated/shared-transport"))
    into(outputDir)
}
androidComponents.onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(sharedResources, SharedResourcesCopy::outputDir)
    variant.sources.java?.addGeneratedSourceDirectory(sharedTransport, SharedResourcesCopy::outputDir)
}
if (storeEdition) {
    val storeSources = tasks.register<SharedResourcesCopy>("syncAppstoreSource") {
        from(rootProject.file("app/src/main/kotlin")) { include("io/github/jqssun/airplay/billing/AppstoreBilling.kt") }
        outputDir.set(layout.buildDirectory.dir("generated/appstore-source")); into(outputDir)
    }
    val storeAssets = tasks.register<SharedResourcesCopy>("syncAppstoreKey") {
        from(storeKey); outputDir.set(layout.buildDirectory.dir("generated/appstore-assets")); into(outputDir)
    }
    androidComponents.onVariants { variant ->
        if (variant.buildType == "release") {
            variant.sources.java?.addGeneratedSourceDirectory(storeSources, SharedResourcesCopy::outputDir)
            variant.sources.assets?.addGeneratedSourceDirectory(storeAssets, SharedResourcesCopy::outputDir)
        }
    }
}
android {
    namespace = "io.buzincast.legacy"
    compileSdk = 37
    defaultConfig {
        applicationId = (if (noDownload) "com.buzincast.tv.deat" else "com.buzincast.tv") + if (storeEdition) "" else ".legacy.preview"
        minSdk = fireOsRelease.getProperty("legacy.minSdk").toInt()
        targetSdk = 37
        testInstrumentationRunner = "io.buzincast.legacy.LegacyGestureChecks"
        versionCode = if (storeEdition) storeVersionCode!! else 1
        versionName = if (storeEdition) storeVersionName!! else fireOsRelease.getProperty("versionName") + "-legacy-preview" + if (noDownload) "-nodownload" else ""
        multiDexEnabled = true
        // The synthetic provider can start in the test APK's own process,
        // before the instrumentation runner installs secondary dex files.
        multiDexKeepProguard = file("main-dex-rules.pro")
        ndk { abiFilters += setOf("armeabi-v7a", "x86") }
        buildConfigField("boolean", "VIDEO_DOWNLOAD_ENABLED", (!noDownload).toString())
        buildConfigField("boolean", "RECORDING_ENABLED", (!noDownload).toString())
        buildConfigField("boolean", "HEVC_PREVIEW", (!storeEdition).toString())
    }
    buildFeatures { buildConfig = true }
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("fireos3-probe/src/main/assets"))
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("app/src/androidTest/assets/playback"))
    if (storeEdition) {
        sourceSets.getByName("release").apply {
            manifest.srcFile("src/store/AndroidManifest.xml")
            java.srcDir("src/store/java")
        }
        signingConfigs.create("storeRelease") {
            storeFile = rootProject.file("app").resolve(signingProperties.getProperty("storeFile"))
            storePassword = signingProperties.getProperty("storePassword")
            keyAlias = signingProperties.getProperty("keyAlias")
            keyPassword = signingProperties.getProperty("keyPassword")
            enableV1Signing = true // Android 4.2 cannot verify APK Signature Scheme v2.
            enableV2Signing = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildTypes {
        debug {
            if (storeEdition) {
                applicationIdSuffix = ".legacy.preview"
                versionNameSuffix = "-preview"
            }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (storeEdition) signingConfig = signingConfigs.getByName("storeRelease")
        }
    }
}
tasks.named("preBuild") { dependsOn(sharedResources, sharedTransport) }
dependencies {
    if (storeEdition) add("releaseImplementation", "com.amazon.device:amazon-appstore-sdk:3.0.9")
    implementation(project(":fireos3-runtime"))
    implementation(project(":dlna-domain"))
    implementation(project(":receiver-core"))
    implementation(libs.kotlinx.coroutines)
    implementation("androidx.core:core:1.8.0")
    implementation("org.jmdns:jmdns:3.6.5")
    implementation("androidx.multidex:multidex:2.0.1")
    coreLibraryDesugaring(libs.desugar)
    testImplementation(libs.junit4)
    androidTestImplementation("org.jmdns:jmdns:3.6.5")
}
