package io.github.jqssun.airplay

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.media.ConnectionApproval
import io.github.jqssun.airplay.media.ExternalSubtitles
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class FeatureIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @After fun checkpoint() {
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    private fun awaitRequest(approval: ConnectionApproval): ConnectionApproval.Request {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (approval.request.value == null) { assertTrue(System.nanoTime() < deadline); Thread.sleep(10) }
        return requireNotNull(approval.request.value)
    }
    @Test fun approvalAcceptDenialAndForeignPeerIsolation() {
        val executor = Executors.newSingleThreadExecutor()
        val approval = ConnectionApproval {}
        try {
            val accepted = executor.submit<Boolean> { approval.ask("FCast", "192.0.2.1") }
            val request = awaitRequest(approval)
            assertFalse(approval.ask("DLNA", "192.0.2.2"))
            approval.answer(request.id + 1, true); assertNotNull(approval.request.value)
            approval.answer(request.id, true); assertTrue(accepted.get(5, TimeUnit.SECONDS))
            assertTrue(approval.ask("FCast", "192.0.2.1"))
            val denied = executor.submit<Boolean> { approval.ask("DLNA", "192.0.2.1") }
            approval.answer(awaitRequest(approval).id, false)
            assertFalse(denied.get(5, TimeUnit.SECONDS)); assertFalse(approval.ask("DLNA", "192.0.2.1"))
        } finally { approval.close(); executor.shutdownNow() }
    }
    @Test fun approvalShutdownUnblocksPendingAndCanReopen() {
        val executor = Executors.newSingleThreadExecutor()
        val approval = ConnectionApproval {}
        try {
            val pending = executor.submit<Boolean> { approval.ask("AirPlay", "192.0.2.3") }
            awaitRequest(approval); approval.close()
            assertFalse(pending.get(5, TimeUnit.SECONDS)); assertNull(approval.request.value)
            assertFalse(approval.ask("AirPlay", "192.0.2.3"))
            approval.open()
            val fresh = executor.submit<Boolean> { approval.ask("AirPlay", "192.0.2.3") }
            approval.answer(awaitRequest(approval).id, true)
            assertTrue(fresh.get(5, TimeUnit.SECONDS))
        } finally { approval.close(); executor.shutdownNow() }
    }
    private fun subtitle(bytes: ByteArray): Pair<Uri, String> {
        val file = File(context.cacheDir, "integration-subtitle.txt")
        try {
            file.writeBytes(bytes)
            return ExternalSubtitles.import(context, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
        } finally { file.delete() }
    }
    @Test fun subtitlesImportSrtAndBomVttThroughContentResolver() {
        val srt = subtitle("1\n00:00:00,000 --> 00:00:05,000\nBuzin\n".toByteArray())
        assertEquals("application/x-subrip", srt.second); assertTrue(File(srt.first.path!!).readText().contains("Buzin"))
        val vtt = subtitle("\uFEFFWEBVTT\n\n00:00.000 --> 00:05.000\nCast\n".toByteArray())
        assertEquals("text/vtt", vtt.second); assertTrue(File(vtt.first.path!!).readText().startsWith("WEBVTT"))
    }
    @Test fun subtitlesRejectRemoteInvalidUtf8MalformedAndOversizedFiles() {
        assertThrows(IllegalArgumentException::class.java) { ExternalSubtitles.import(context, Uri.parse("https://example.test/sub.srt")) }
        assertThrows(IllegalArgumentException::class.java) { subtitle("not subtitles".toByteArray()) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { subtitle(byteArrayOf(-61,40)) }
        assertThrows(IllegalArgumentException::class.java) { subtitle(ByteArray(2*1024*1024+1)) }
    }

    @Test fun unavailableSubtitleStreamPreservesThePreviouslyImportedCaptions() {
        val app = context
        val cache = File(app.cacheDir, "unavailable-subtitle-${System.nanoTime()}").apply { check(mkdir()) }
        val oldCaptions = "WEBVTT\n\n00:00.000 --> 00:05.000\nPreviously imported\n"
        val imported = File(cache, "external-subtitle.vtt")
        try {
            imported.writeText(oldCaptions)
            var opened: Uri? = null
            val providerAuthority = "${app.packageName}.subtitle-contract"
            val provider = if (Build.VERSION.SDK_INT >= 29) object : ContentProvider() {
                override fun onCreate() = true
                override fun getType(uri: Uri) = "text/vtt"
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                                   selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
                override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
                    assertEquals("r", mode)
                    opened = uri
                    return null
                }
            }.apply {
                attachInfo(app, ProviderInfo().apply { authority = providerAuthority; applicationInfo = app.applicationInfo })
            } else null
            val isolated = object : ContextWrapper(app) {
                override fun getCacheDir() = cache
                override fun getContentResolver(): ContentResolver =
                    if (Build.VERSION.SDK_INT >= 29) ContentResolver.wrap(requireNotNull(provider)) else super.getContentResolver()
            }

            if (Build.VERSION.SDK_INT >= 29) {
                val input = Uri.parse("content://$providerAuthority/captions.vtt")
                val error = assertThrows(IllegalStateException::class.java) { ExternalSubtitles.import(isolated, input) }
                assertEquals(input, opened)
                assertEquals("Não foi possível ler a legenda", error.message)
            } else {
                val input = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", File(cache, "missing.vtt"))
                assertThrows(FileNotFoundException::class.java) { ExternalSubtitles.import(isolated, input) }
            }
            assertEquals(oldCaptions, imported.readText())
            assertEquals(listOf(imported.name), cache.list().orEmpty().toList())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun securityAndReceiverNameDefaultsAreStable() {
        val name = "integration-defaults"
        val prefs = context.getSharedPreferences(name,0)
        prefs.edit().clear().commit()
        try {
            assertFalse(Prefs.REQUIRE_PIN.read(prefs)); assertFalse(Prefs.APPROVE_CONNECTIONS.read(prefs))
            assertEquals("Buzin Cast", Prefs.SERVER_NAME.read(prefs))
            Prefs.REQUIRE_PIN.write(prefs,true); assertTrue(Prefs.REQUIRE_PIN.read(prefs))
            Prefs.SERVER_NAME.write(prefs,"Sala"); assertEquals("Sala",Prefs.SERVER_NAME.read(prefs))
        } finally { prefs.edit().clear().commit() }
    }
    @Test fun defaultProfileRestoresOnlyPresetSettingsAndKeepsExistingProfileNames() {
        val prefs = context.getSharedPreferences("integration-profiles", 0)
        prefs.edit().clear().commit()
        try {
            assertEquals(Prefs.DEFAULT_PROFILE, Prefs.EXPERIENCE_PROFILE.read(prefs))
            Prefs.SERVER_NAME.write(prefs, "Sala")
            Prefs.TV_MARGIN.write(prefs, 6)
            Prefs.REQUIRE_PIN.write(prefs, true)
            val device = io.buzincast.core.DeviceCapabilities(setOf(io.buzincast.core.VideoMode(1280, 720, 60)), true)
            io.github.jqssun.airplay.media.ExperienceProfiles.apply(prefs, "Jogos", device)
            assertEquals("Jogos", Prefs.EXPERIENCE_PROFILE.read(prefs))
            assertEquals("1280x720", Prefs.RESOLUTION.read(prefs))
            assertFalse(Prefs.AUDIO_AUTO_BUFFER.read(prefs))
            io.github.jqssun.airplay.media.ExperienceProfiles.apply(prefs, Prefs.DEFAULT_PROFILE,
                io.buzincast.core.DeviceCapabilities(emptySet(), false))
            val defaults = listOf(Prefs.RESOLUTION, Prefs.MAX_FPS, Prefs.H265, Prefs.LOW_LATENCY,
                Prefs.AUDIO_AUTO_BUFFER, Prefs.AUDIO_CUSHION_MS, Prefs.AUDIO_ADAPTIVE_STEP, Prefs.SYNC_CLIENT_VOLUME)
            defaults.forEach { assertEquals(it.key, it.def, it.read(prefs)) }
            assertEquals(Prefs.DEFAULT_PROFILE, Prefs.EXPERIENCE_PROFILE.read(prefs))
            assertEquals("Sala", Prefs.SERVER_NAME.read(prefs))
            assertEquals(6, Prefs.TV_MARGIN.read(prefs))
            assertTrue(Prefs.REQUIRE_PIN.read(prefs))
        } finally { prefs.edit().clear().commit() }
    }
    @Test fun diagnosticsAndPhysicalDisplayWorkOnLegacyAndModernAndroid() {
        val report = io.github.jqssun.airplay.media.NetworkDiagnostics.report(context, true)
        assertTrue(report.contains(context.getString(R.string.diag_receiver_running)))
        val prefs = context.getSharedPreferences(Prefs.NAME, android.content.Context.MODE_PRIVATE)
        assertTrue(report.contains(context.getString(R.string.diag_airplay, Prefs.SERVER_NAME.read(prefs), Prefs.SERVER_PORT.read(prefs))))
        val size = context.realDisplaySize()
        assertTrue(size.first > 0 && size.second > 0)
    }
    @Test fun networkWatcherRegistersAndClosesWithoutRestartingAnUnchangedNetwork() {
        val notifications = java.util.concurrent.atomic.AtomicInteger()
        val watcher = io.github.jqssun.airplay.media.NetworkRecovery(context) { notifications.incrementAndGet() }
        try { watcher.start(); Thread.sleep(1800); assertEquals(0, notifications.get()) }
        finally { watcher.close(); watcher.close() }
    }
    @Test fun volumeAdapterUsesAvailablePlatformApiAndClampsItsRange() {
        val manager = context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val original = manager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        try {
            val state = io.github.jqssun.airplay.ui.gestures.ServerVolumeState(context)
            state.update(-20); assertEquals(0, state.percentage)
            state.update(150); assertEquals(100, state.percentage)
            state.adjust(false); state.sync(); assertTrue(state.percentage in 0..100)
        } finally { manager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC,original,0) }
    }
}
