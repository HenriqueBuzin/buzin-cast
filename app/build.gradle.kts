plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    jacoco
}

import java.util.Properties
import java.security.MessageDigest

val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

val legacyEdition = providers.gradleProperty("buzinLegacy").orNull == "true"
val coverageEnabled = providers.gradleProperty("buzinCoverage").orNull == "true"
val regionalAppstoreAssets = providers.gradleProperty("buzinRegionalAppstoreAssets").orNull?.let { path ->
    file(path).also { directory ->
        require(directory.resolve("AppstoreAuthenticationKey.pem").isFile) {
            "Provide the regional AppstoreAuthenticationKey.pem in buzinRegionalAppstoreAssets"
        }
    }
}
val noDownloadEdition = regionalAppstoreAssets != null || providers.gradleProperty("buzinNoDownload").orNull == "true"
val fireOsRelease = Properties().apply {
    rootProject.file("gradle/fireos-release.properties").inputStream().use(::load)
}
val releaseTarget = if (legacyEdition) "compat" else "modern"
val releaseRegion = if (noDownloadEdition) "nodownload" else "general"
val editionVersionCode = fireOsRelease.getProperty("$releaseTarget.$releaseRegion.versionCode").toInt()
val editionVersionName = buildString {
    append(fireOsRelease.getProperty("versionName"))
    if (legacyEdition) append("-compat")
    if (noDownloadEdition) append("-nodownload")
}
val editionBuildDirectory = "build" + (if (legacyEdition) "-legacy" else "") + (if (noDownloadEdition) "-nodownload" else "") + (if (coverageEnabled) "-coverage" else "")
layout.buildDirectory.set(file(editionBuildDirectory))

val allAbis = providers.gradleProperty("buzinAbis").orNull?.split(",")
    ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64")

android {
    namespace = "io.github.jqssun.airplay"
    compileSdk = 37
    ndkVersion = libs.versions.ndk.get()

    if (localProps.containsKey("storeFile")) {
        signingConfigs {
            create("release") {
                storeFile = file(localProps.getProperty("storeFile"))
                storePassword = localProps.getProperty("storePassword")
                keyAlias = localProps.getProperty("keyAlias")
                keyPassword = localProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = if (regionalAppstoreAssets == null) "com.buzincast.tv" else "com.buzincast.tv.deat"
        minSdk = fireOsRelease.getProperty("$releaseTarget.minSdk").toInt()
        targetSdk = 37
        versionCode = editionVersionCode
        versionName = editionVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "VIDEO_DOWNLOAD_ENABLED", (!noDownloadEdition).toString())
        // Germany/Austria do not allow apps that enable recording, copying,
        // downloading or storing audio/video content onto the device, an SD
        // card or external storage (Amazon Fire TV FAQ). This edition exists
        // for that restriction, so it also disables local AirPlay recording.
        buildConfigField("boolean", "RECORDING_ENABLED", (!noDownloadEdition).toString())

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                if (org.gradle.internal.os.OperatingSystem.current().isWindows) {
                    // Avoids an extra top-level build.ninja regenerate check on
                    // Windows. The actual Windows-only "ninja: error: failed
                    // recompaction: Permission denied" during OpenSSL's install
                    // step came from a separate, explicit "force CMake-reload"
                    // command in upstream openssl-cmake's BuildOpenSSL.cmake,
                    // skipped for our Android cross build by patch 0004 (see
                    // src/main/cpp/patches/openssl-cmake).
                    arguments += "-DCMAKE_SUPPRESS_REGENERATION=ON"
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }

    buildTypes {
        debug {
            enableAndroidTestCoverage = coverageEnabled
            enableUnitTestCoverage = coverageEnabled
            externalNativeBuild { cmake { arguments += "-DBUZIN_COVERAGE=${if (coverageEnabled) "ON" else "OFF"}" } }
            ndk { abiFilters += allAbis }
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            ndk { abiFilters += allAbis }
        }
        // debuggable build with HWASan (arm64) + UBSan in native code
        create("sanitize") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            ndk {
                abiFilters.clear()
                abiFilters += "arm64-v8a"
            }
            externalNativeBuild {
                cmake { arguments += "-DSANITIZE=ON" }
            }
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        prefab = true
        buildConfig = true
    }
    if (regionalAppstoreAssets != null) {
        sourceSets.getByName("main").assets.setSrcDirs(listOf(regionalAppstoreAssets))
    }
    sourceSets.getByName("debug").assets.directories.add("../dlna-domain/src/test/resources")
}

fun registerSubmodulePatchTask(taskName: String, submoduleName: String) {
    tasks.register(taskName) {
        doLast {
            val submoduleDir = "$projectDir/src/main/cpp/third_party/$submoduleName"
            fun git(vararg args: String): String {
                val proc = ProcessBuilder("git", "-C", submoduleDir, *args)
                    .redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                check(proc.waitFor() == 0) { "git ${args.joinToString(" ")} failed:\n$out" }
                return out
            }
            val patches = file("src/main/cpp/patches/$submoduleName").listFiles { f -> f.extension == "patch" }!!.sorted()
            fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
                .digest(bytes).joinToString("") { "%02x".format(it) }
            val patchHash = digest(patches.flatMap { it.readBytes().toList() }.toByteArray())
            val marker = file("$submoduleDir/.buzin-patches.properties")
            var alreadyApplied = 0
            val touched = patches.flatMap { git("apply", "--numstat", it.absolutePath).trim().lines() }
                .map { it.substringAfterLast("\t") }.distinct()
            if (marker.exists()) {
                val recorded = Properties().apply { marker.inputStream().use(::load) }
                val recordedHash = recorded.getProperty("patchSet")
                alreadyApplied = if (recordedHash == patchHash) patches.size else {
                    patches.indices.firstOrNull { last ->
                        digest(patches.take(last + 1).flatMap { it.readBytes().toList() }.toByteArray()) == recordedHash
                    }?.plus(1) ?: error("$submoduleName existing patches changed; use a fresh submodule checkout.")
                }
                val previousFiles = if (alreadyApplied == patches.size) touched else patches.take(alreadyApplied)
                    .flatMap { git("apply", "--numstat", it.absolutePath).trim().lines() }
                    .map { it.substringAfterLast("\t") }.distinct()
                check(previousFiles.all { name -> recorded.getProperty(name) == digest(file("$submoduleDir/$name").readBytes()) }) {
                    "Patched $submoduleName files were edited. Review the local changes before rebuilding."
                }
                if (alreadyApplied == patches.size) return@doLast
            }
            // Only append to a verified existing prefix; never reset user edits
            // or reapply earlier overlapping patches during an incremental update.
            patches.drop(alreadyApplied).forEach { patch ->
                // Also supports source distributions without Git metadata. Never reset local edits.
                val applied = ProcessBuilder("git", "-C", submoduleDir,
                    "apply", "--reverse", "--check", "--unidiff-zero", patch.absolutePath)
                    .redirectErrorStream(true).start().let { proc ->
                        proc.inputStream.bufferedReader().readText()
                        proc.waitFor() == 0
                    }
                if (!applied) git("apply", "--unidiff-zero", patch.absolutePath)
            }
            val recorded = Properties().apply {
                setProperty("patchSet", patchHash)
                touched.forEach { name -> setProperty(name, digest(file("$submoduleDir/$name").readBytes())) }
            }
            marker.outputStream().use { recorded.store(it, "Buzin Cast applied $submoduleName patches") }
        }
    }
}

registerSubmodulePatchTask("applyUxplayPatches", "UxPlay")
registerSubmodulePatchTask("applyOpensslCmakePatches", "openssl-cmake")

tasks.configureEach {
    if (name.startsWith("configureCMake")) dependsOn("applyUxplayPatches", "applyOpensslCmakePatches")
}

dependencies {
    coreLibraryDesugaring(libs.desugar)
    androidTestImplementation(libs.android.test.runner)
    androidTestImplementation(libs.android.test.junit)
    implementation(project(":receiver-core"))
    implementation(project(":dlna-domain"))
    implementation(if (legacyEdition) "androidx.core:core-ktx:${libs.versions.legacy.core.get()}" else libs.androidx.core.ktx.get())
    implementation(if (legacyEdition) "androidx.activity:activity-compose:${libs.versions.legacy.activity.get()}" else libs.androidx.activity.compose.get())
    implementation(if (legacyEdition) "androidx.lifecycle:lifecycle-runtime-compose:${libs.versions.legacy.lifecycle.get()}" else libs.androidx.lifecycle.runtime.get())
    implementation(if (legacyEdition) "androidx.lifecycle:lifecycle-service:${libs.versions.legacy.lifecycle.get()}" else libs.androidx.lifecycle.service.get())
    implementation(if (legacyEdition) "androidx.lifecycle:lifecycle-viewmodel-compose:${libs.versions.legacy.lifecycle.get()}" else libs.androidx.lifecycle.viewmodel.get())
    implementation(if (legacyEdition) "androidx.media:media:${libs.versions.legacy.media.get()}" else libs.androidx.media.get())
    implementation(if (legacyEdition) "androidx.media3:media3-exoplayer:${libs.versions.legacy.media3.get()}" else libs.media3.exoplayer.asProvider().get())
    implementation(if (legacyEdition) "androidx.media3:media3-exoplayer-hls:${libs.versions.legacy.media3.get()}" else libs.media3.exoplayer.hls.get())
    implementation(if (legacyEdition) "androidx.media3:media3-transformer:${libs.versions.legacy.media3.get()}" else libs.media3.transformer.get())
    implementation(libs.kotlinx.coroutines)
    implementation(libs.oboe)
    implementation("com.amazon.device:amazon-appstore-sdk:3.0.9")

    implementation(platform(if (legacyEdition) "androidx.compose:compose-bom:${libs.versions.legacy.compose.bom.get()}" else libs.compose.bom.get()))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}

// Includes every production class in the three source modules. Debug fixtures,
// generated Hilt/KSP code and external dependencies are outside this inventory.
jacoco { toolVersion = libs.versions.jacoco.get() }

if (legacyEdition) {
    // Align complete AndroidX families so a transitive dependency cannot silently
    // raise the legacy APK's minimum SDK. No overrideLibrary bypass is used.
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            when (requested.group) {
                "androidx.core" -> if (requested.name in setOf("core", "core-ktx")) useVersion(libs.versions.legacy.core.get())
                "androidx.activity" -> useVersion(libs.versions.legacy.activity.get())
                "androidx.lifecycle" -> useVersion(libs.versions.legacy.lifecycle.get())
                "androidx.media3" -> useVersion(libs.versions.legacy.media3.get())
            }
        }
    }
}

val coverageFolder = "emulator-checks" + (if (legacyEdition) "-legacy" else "") + (if (noDownloadEdition) "-nodownload" else "")
val coverageInputDirectory = providers.gradleProperty("buzinCoverageData").orNull?.let { file(it) }
    ?: rootProject.layout.buildDirectory.dir(coverageFolder).get().asFile
val coverageMappingsDirectory = providers.gradleProperty("buzinCoverageMappings").orNull?.let { file(it) }
fun coverageClassDirectory(name: String, live: File): File =
    coverageMappingsDirectory?.resolve("classes/$name") ?: live
val productionClasses = files(
    fileTree(coverageClassDirectory("app", layout.buildDirectory.dir("intermediates/classes/debug/transformDebugClassesWithAsm/dirs").get().asFile)) {
        exclude("**/DebugMediaReceiver*", "**/DebugNativeBridge*", "**/DebugCoverage*", "**/DebugTvPreviewActivity*", "**/DebugTvPlaybackActivity*", "**/DebugNativeFixture*", "**/DebugDiagnosticVpnService*")
        exclude("**/Hilt_*", "**/*_Hilt*", "**/*_Factory*", "**/*_MembersInjector*", "**/hilt_aggregated_deps/**", "dagger/**")
        exclude("io/github/jqssun/airplay/BuildConfig.class", "io/github/jqssun/airplay/AirPlayApp_ComponentTreeDeps.class")
    },
    fileTree(coverageClassDirectory("app-kotlin", layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile)),
    coverageClassDirectory("core", project(":receiver-core").layout.buildDirectory.dir("classes/kotlin/main").get().asFile),
    coverageClassDirectory("domain", project(":dlna-domain").layout.buildDirectory.dir("classes/kotlin/main").get().asFile)
)
tasks.register<JacocoReport>("fullCoverageReport") {
    if (coverageMappingsDirectory == null) dependsOn(":receiver-core:test", ":dlna-domain:test")
    doFirst {
        check(coverageClassDirectory("app", layout.buildDirectory.dir("intermediates/classes/debug/transformDebugClassesWithAsm/dirs").get().asFile)
            .resolve("io/github/jqssun/airplay/ui/MainScreenKt.class").isFile) { "Build or restore the matching coverage mappings before reporting" }
        check(fileTree(coverageInputDirectory) { include("**/*.ec") }.files.isNotEmpty()) { "Android execution coverage is missing" }
    }
    executionData(fileTree(coverageInputDirectory) { include("**/*.ec", "**/*.exec") })
    if (coverageMappingsDirectory == null) executionData(
        project(":receiver-core").layout.buildDirectory.file("jacoco/test.exec"),
        project(":dlna-domain").layout.buildDirectory.file("jacoco/test.exec"))
    classDirectories.setFrom(productionClasses)
    sourceDirectories.setFrom(if (coverageMappingsDirectory == null)
        files("src/main/kotlin", "../receiver-core/src/main/kotlin", "../dlna-domain/src/main/kotlin")
        else files(coverageMappingsDirectory!!.resolve("sources/app"), coverageMappingsDirectory!!.resolve("sources/core"), coverageMappingsDirectory!!.resolve("sources/domain")))
    reports { xml.required.set(true); html.required.set(true) }
}
