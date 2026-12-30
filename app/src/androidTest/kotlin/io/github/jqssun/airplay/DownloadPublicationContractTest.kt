package io.github.jqssun.airplay

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableMap
import io.github.jqssun.airplay.download.VideoDownloader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.nio.ByteBuffer

/** Publication uses isolated cache files and a private in-process store on Q+. */
@RunWith(AndroidJUnit4::class)
class DownloadPublicationContractTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val roots = mutableListOf<File>()
    private enum class Destination {
        NORMAL, MISSING, UNWRITABLE, STREAM_UNAVAILABLE, FINALIZATION_REJECTED, CLEANUP_REJECTED
    }
    private enum class QueryResult { PATH, NULL_CURSOR, EMPTY_CURSOR, NULL_PATH, PATH_LOOKUP_FAILED }

    private class Store(
        val output: File,
        val destination: Destination,
        val queryResult: QueryResult,
        private val beforePublication: () -> Unit,
    ) : ContentProvider() {
        val inserts = mutableListOf<ContentValues>()
        val updates = mutableListOf<ContentValues>()
        val deletes = mutableListOf<Uri>()
        override fun onCreate() = true
        override fun getType(uri: Uri) = "video/mp4"
        override fun insert(uri: Uri, values: ContentValues?): Uri? {
            inserts += ContentValues(requireNotNull(values))
            return if (destination == Destination.MISSING) null else Uri.withAppendedPath(uri, "1")
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            updates += ContentValues(requireNotNull(values))
            return when (destination) {
                Destination.FINALIZATION_REJECTED, Destination.CLEANUP_REJECTED -> 0
                else -> 1
            }
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            deletes += uri
            if (destination == Destination.CLEANUP_REJECTED) throw SecurityException("Cannot remove pending copy")
            if (output.exists()) check(output.delete())
            return 1
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
            if (queryResult == QueryResult.PATH_LOOKUP_FAILED) throw UnsupportedOperationException("Path lookup unavailable")
            if (queryResult == QueryResult.NULL_CURSOR) return null
            return MatrixCursor(arrayOf(MediaStore.MediaColumns.DATA)).apply {
                if (queryResult != QueryResult.EMPTY_CURSOR)
                    addRow(arrayOf<Any?>(if (queryResult == QueryResult.NULL_PATH) null else output.absolutePath))
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            beforePublication()
            if (destination == Destination.STREAM_UNAVAILABLE) return null
            if (destination == Destination.UNWRITABLE) throw FileNotFoundException("Controlled unavailable destination")
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
        }
    }

    private data class Fixture(val downloader: VideoDownloader, val root: File, val store: Store?)
    private fun fixture(
        destination: Destination = Destination.NORMAL,
        queryResult: QueryResult = QueryResult.PATH,
        cacheAvailable: Boolean = true,
        beforePublication: () -> Unit = {},
        createDownloader: (Context) -> VideoDownloader = ::VideoDownloader,
    ): Fixture {
        val appContext = context
        val root = File(context.cacheDir, "publication-contract-${System.nanoTime()}").also { it.mkdirs(); roots += it }
        val cache = if (cacheAvailable) root else File(root, "unusable-cache").apply { writeText("Not a directory") }
        val external = File(root, "downloads")
        if (destination == Destination.UNWRITABLE) external.writeText("Not a directory") else external.mkdirs()
        val store = if (Build.VERSION.SDK_INT >= 29) Store(File(root, "published.mp4"), destination, queryResult, beforePublication).apply {
            attachInfo(appContext, ProviderInfo().apply { authority = "media"; applicationInfo = appContext.applicationInfo })
        } else null
        val wrapped = object : ContextWrapper(context) {
            override fun getCacheDir() = cache
            override fun getExternalFilesDir(type: String?): File? {
                if (Build.VERSION.SDK_INT < 29 && type == Environment.DIRECTORY_DOWNLOADS) beforePublication()
                return if (destination == Destination.MISSING) null else external
            }
            override fun getContentResolver(): ContentResolver =
                if (Build.VERSION.SDK_INT >= 29) ContentResolver.wrap(requireNotNull(store)) else super.getContentResolver()
        }
        return Fixture(createDownloader(wrapped), root, store)
    }
    private fun publish(fixture: Fixture, source: File): String? =
        VideoDownloader::class.java.getDeclaredMethod("_publish", File::class.java).apply { isAccessible = true }
            .invoke(fixture.downloader, source) as String?
    private fun temporaryExports(fixture: Fixture): List<File> =
        fixture.root.listFiles().orEmpty().filter { it.name.startsWith("video_download") }

    private fun assertNoPublication(fixture: Fixture) {
        val store = fixture.store
        if (store == null) {
            val files = requireNotNull(File(fixture.root, "downloads").listFiles())
            assertTrue("Unexpected files in Downloads: ${files.toList()}", files.isEmpty())
        } else {
            assertTrue("Unexpected MediaStore insertion", store.inserts.isEmpty())
            assertFalse("Unexpected MediaStore output", store.output.exists())
        }
    }

    @After fun cleanup() {
        roots.forEach { it.deleteRecursively() }
        if (runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }

    @Test fun publicationCopiesExactBytesAndCompletesThePendingStoreEntry() {
        val formats = if (Build.VERSION.SDK_INT >= 29) {
            listOf(QueryResult.PATH, QueryResult.NULL_CURSOR, QueryResult.EMPTY_CURSOR, QueryResult.NULL_PATH)
        } else listOf(QueryResult.PATH)
        for (format in formats) {
            val fixture = fixture(queryResult = format)
            val source = File(fixture.root, "source.bin")
            val original = ByteArray(512) { it.toByte() }
            source.writeBytes(original)
            val path = requireNotNull(publish(fixture, source))
            val output = fixture.store?.output ?: File(path)
            assertArrayEquals(original, output.readBytes())
            assertArrayEquals("Publication consumed the export before completion", original, source.readBytes())
            fixture.store?.let { store ->
                assertEquals(1, store.inserts.size)
                assertEquals("video/mp4", store.inserts.single().getAsString(MediaStore.MediaColumns.MIME_TYPE))
                assertEquals(1, store.inserts.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
                assertEquals(0, store.updates.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
                assertTrue("Successful publication deleted its destination", store.deletes.isEmpty())
                if (format == QueryResult.PATH) assertEquals(output.absolutePath, path)
                else assertEquals("${Environment.DIRECTORY_DOWNLOADS}/${store.inserts.single().getAsString(MediaStore.MediaColumns.DISPLAY_NAME)}", path)
            }
        }
    }

    @Test fun publishedDownloadUsesItsRelativePathWhenTheStoreRejectsPathLookup() {
        if (Build.VERSION.SDK_INT < 29) return
        val fixture = fixture(queryResult = QueryResult.PATH_LOOKUP_FAILED)
        val bytes = byteArrayOf(42, 23, 16, 8)
        val source = File(fixture.root, "source.bin").apply { writeBytes(bytes) }

        val path = publish(fixture, source)
        val store = requireNotNull(fixture.store)
        val name = store.inserts.single().getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        assertEquals("${Environment.DIRECTORY_DOWNLOADS}/$name", path)
        assertEquals(0, store.updates.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        assertTrue(store.deletes.isEmpty())
        assertArrayEquals(bytes, store.output.readBytes())
    }

    @Test fun aLegacyDownloadKeepsTheExistingVideoWhenItsNameIsTaken() {
        if (Build.VERSION.SDK_INT >= 29) return
        val fixture = fixture()
        val downloads = File(fixture.root, "downloads")
        val format = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val time = System.currentTimeMillis()
        val occupied = (-2..5).map { offset ->
            val stamp = format.format(Date(time + offset * 1000L))
            File(downloads, "AirPlay_$stamp.mp4").apply { writeText("Existing video") }
        }
        val source = File(fixture.root, "source.mp4").apply { writeText("New video") }
        val published = File(requireNotNull(publish(fixture, source)))
        assertTrue("The existing name was reused", published !in occupied)
        assertEquals("New video", published.readText())
        assertTrue("An existing video was overwritten", occupied.all { it.readText() == "Existing video" })
    }

    @Test fun missingOutputStreamRemovesThePendingStoreEntry() {
        if (Build.VERSION.SDK_INT < 29) return
        val fixture = fixture(Destination.STREAM_UNAVAILABLE)
        val bytes = byteArrayOf(2, 4, 6, 8)
        val source = File(fixture.root, "source.bin").apply { writeBytes(bytes) }

        assertNull(publish(fixture, source))
        val store = requireNotNull(fixture.store)
        assertEquals(1, store.inserts.size)
        assertTrue(store.updates.isEmpty())
        assertEquals(listOf(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1")), store.deletes)
        assertFalse(store.output.exists())
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun missingAndUnwritableDestinationsReportFailureAndPreserveTheExport() {
        for (destination in listOf(Destination.MISSING, Destination.UNWRITABLE)) {
            val fixture = fixture(destination)
            val source = File(fixture.root, "source.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            assertNull(publish(fixture, source))
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), source.readBytes())
            fixture.store?.let { store ->
                assertTrue("Failed publication was marked complete", store.updates.isEmpty())
                val expectedDeletes = if (destination == Destination.MISSING) emptyList()
                    else listOf(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1"))
                assertEquals("Only an inserted pending destination should be removed", expectedDeletes, store.deletes)
            }
        }
    }

    @Test fun sourceRemovedDuringPublicationLeavesNoIncompleteDownload() {
        lateinit var source: File
        val fixture = fixture(beforePublication = { check(source.delete()) })
        source = File(fixture.root, "source.mp4").apply { writeBytes(byteArrayOf(3, 1, 4)) }

        assertNull(publish(fixture, source))
        assertFalse(source.exists())
        val store = fixture.store
        if (store != null) {
            assertTrue(store.updates.isEmpty())
            assertEquals(listOf(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1")), store.deletes)
            assertFalse("Incomplete publication was left in MediaStore", store.output.exists())
        } else {
            assertTrue("Incomplete publication was left in Downloads",
                requireNotNull(File(fixture.root, "downloads").listFiles()).isEmpty())
        }
    }

    @Test fun rejectedFinalizationRemovesThePendingCopyAndPreservesTheExport() {
        if (Build.VERSION.SDK_INT < 29) return // App-specific storage has no pending MediaStore row.
        val fixture = fixture(Destination.FINALIZATION_REJECTED)
        val bytes = byteArrayOf(1, 2, 3, 4)
        val source = File(fixture.root, "source.bin").apply { writeBytes(bytes) }

        assertNull(publish(fixture, source))
        val store = requireNotNull(fixture.store)
        assertEquals(1, store.inserts.size)
        assertEquals(0, store.updates.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        assertEquals(listOf(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1")), store.deletes)
        assertFalse("Failed publication left a pending copy", store.output.exists())
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun cleanupRejectionStillReportsFailureAndPreservesTheExport() {
        if (Build.VERSION.SDK_INT < 29) return
        val fixture = fixture(Destination.CLEANUP_REJECTED)
        val bytes = byteArrayOf(5, 10, 15, 20)
        val source = File(fixture.root, "source.bin").apply { writeBytes(bytes) }

        assertNull(publish(fixture, source))
        val store = requireNotNull(fixture.store)
        assertEquals(1, store.inserts.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        assertEquals(0, store.updates.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        assertEquals(listOf(Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "1")), store.deletes)
        assertArrayEquals(bytes, source.readBytes())
    }

    @Test fun cancellingAnIdleDownloaderKeepsItsStateAndExistingTemporaryFile() {
        val fixture = fixture()
        val file = File(fixture.root, "video_download.mp4").apply { writeText("Existing export") }
        assertNull(fixture.downloader.progress.value)
        fixture.downloader.cancel()
        instrumentation.runOnMainSync { }
        assertNull(fixture.downloader.progress.value)
        assertEquals("Existing export", file.readText())
    }

    @Test fun invalidCacheDirectoryKeepsTheDownloaderIdleAndAllowsARetry() {
        val fixture = fixture(cacheAvailable = false)
        val cache = File(fixture.root, "unusable-cache")
        val input = Uri.fromFile(File(fixture.root, "missing-input.mp4")).toString()

        fixture.downloader.start(input)
        instrumentation.waitForIdleSync()
        assertNull(fixture.downloader.progress.value)
        assertEquals("Not a directory", cache.readText())
        assertNoPublication(fixture)

        assertTrue(cache.delete())
        assertTrue(cache.mkdir())
        val retryProgress = AtomicReference<Int?>()
        val inspected = CountDownLatch(1)
        instrumentation.runOnMainSync {
            fixture.downloader.start(input)
            Handler(Looper.getMainLooper()).post {
                retryProgress.set(fixture.downloader.progress.value)
                inspected.countDown()
            }
            fixture.downloader.cancel()
        }
        assertTrue(inspected.await(10, TimeUnit.SECONDS))
        assertEquals(-1, retryProgress.get())
        instrumentation.waitForIdleSync()
        assertNull(fixture.downloader.progress.value)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        assertNoPublication(fixture)
    }

    @Test fun unreadableMediaResetsProgressAndRemovesTheFailedExport() {
        val fixture = fixture()
        val started = CountDownLatch(1)
        val initial = AtomicReference<Int?>()
        instrumentation.runOnMainSync {
            fixture.downloader.start(Uri.fromFile(File(fixture.root, "missing-input.mp4")).toString())
            Handler(Looper.getMainLooper()).post {
                initial.set(fixture.downloader.progress.value)
                started.countDown()
            }
        }
        assertTrue("Export did not start", started.await(10, TimeUnit.SECONDS))
        assertEquals(-1, initial.get())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (fixture.downloader.progress.value != null && System.nanoTime() < deadline) Thread.sleep(20)
        instrumentation.waitForIdleSync()
        assertNull("Failed export remained active", fixture.downloader.progress.value)
        assertTrue("Failed export left a temporary file", temporaryExports(fixture).isEmpty())
        assertNoPublication(fixture)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun synchronousTransformerFailureCleansTheExportAndAllowsARetry() {
        val attempts = AtomicInteger()
        val fixture = fixture(createDownloader = { wrapped ->
            VideoDownloader(wrapped) {
                check(attempts.incrementAndGet() > 1) { "Transformer unavailable on first attempt" }
                Transformer.Builder(wrapped)
            }
        })
        val download = fixture.downloader
        val input = Uri.fromFile(File(fixture.root, "missing-input.mp4")).toString()

        try {
            download.start(input)
            instrumentation.waitForIdleSync()
            assertEquals(1, attempts.get())
            assertNull("Synchronous failure left the downloader active", download.progress.value)
            assertTrue("Synchronous failure left a temporary file", temporaryExports(fixture).isEmpty())

            val inspected = CountDownLatch(1)
            val retryProgress = AtomicReference<Int?>()
            instrumentation.runOnMainSync {
                download.start(input)
                Handler(Looper.getMainLooper()).post {
                    retryProgress.set(download.progress.value)
                    inspected.countDown()
                }
                download.cancel()
            }
            assertTrue("The main looper did not inspect the retry", inspected.await(10, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
            assertEquals("Retry did not start a fresh export", -1, retryProgress.get())
        } finally {
            download.cancel()
            instrumentation.waitForIdleSync()
        }
        assertNull(download.progress.value)
        assertTrue("Retry cancellation left a temporary file", temporaryExports(fixture).isEmpty())
        assertNoPublication(fixture)
    }

    @Test fun repeatedStartKeepsTheActiveTransformerAndCancellationCleansItsFile() {
        val fixture = fixture()
        val transformer = VideoDownloader::class.java.getDeclaredField("transformer").apply { isAccessible = true }
        val checked = CountDownLatch(1)
        val first = AtomicReference<Any?>()
        val second = AtomicReference<Any?>()
        instrumentation.runOnMainSync {
            fixture.downloader.start(Uri.fromFile(File(fixture.root, "missing-first.mp4")).toString())
            Handler(Looper.getMainLooper()).post { first.set(transformer.get(fixture.downloader)) }
            fixture.downloader.start(Uri.fromFile(File(fixture.root, "missing-second.mp4")).toString())
            Handler(Looper.getMainLooper()).post {
                second.set(transformer.get(fixture.downloader))
                temporaryExports(fixture).single().writeText("In-flight export")
            }
            fixture.downloader.cancel()
            Handler(Looper.getMainLooper()).post { checked.countDown() }
        }
        assertTrue("Cancellation did not finish", checked.await(10, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        assertNotNull("No active transformer was created", first.get())
        assertSame("Repeated start replaced the active export", first.get(), second.get())
        assertNull(transformer.get(fixture.downloader))
        assertNull(fixture.downloader.progress.value)
        assertTrue("Cancelled export left its temporary file", temporaryExports(fixture).isEmpty())
        assertNoPublication(fixture)
    }

    @Test fun waitingForRemoteMediaKeepsProgressIndeterminateUntilCancellation() {
        val fixture = fixture()
        val handler = Handler(Looper.getMainLooper())
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            fixture.downloader.start("http://127.0.0.1:${server.localPort}/waiting.mp4")
            try {
                server.accept().use { source ->
                    source.soTimeout = 10_000
                    val request = source.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                    assertTrue("The exporter did not request the media", request.startsWith("GET /waiting.mp4 "))

                    // Let the progress poll run while the server withholds its response.
                    val polled = CountDownLatch(1)
                    handler.postDelayed({ polled.countDown() }, 1_100)
                    assertTrue("The main looper did not process the progress interval",
                        polled.await(10, TimeUnit.SECONDS))
                    assertEquals(-1, fixture.downloader.progress.value)
                    assertEquals(1, temporaryExports(fixture).size)
                    fixture.downloader.cancel()
                    instrumentation.waitForIdleSync()
                    assertNull(fixture.downloader.progress.value)
                    assertTrue("Cancellation left a temporary file", temporaryExports(fixture).isEmpty())
                    assertNoPublication(fixture)
                }
            } finally {
                fixture.downloader.cancel()
                instrumentation.waitForIdleSync()
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun failedCancellationStillDeletesTheActualExportAndAllowsANewHttpRequest() {
        val cancelled = AtomicInteger()
        val fixture = fixture(createDownloader = { wrapped ->
            VideoDownloader(wrapped, cancelTransformer = { transformer ->
                // Retire the actual Media3 exporter before injecting an
                // exception at its cancellation boundary, so the test never
                // leaves a live media worker behind.
                transformer.cancel()
                if (cancelled.incrementAndGet() == 1) throw IllegalStateException("Cancellation boundary failed")
            }) { Transformer.Builder(wrapped) }
        })
        val download = fixture.downloader
        for (attempt in 1..2) {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 10_000
                download.start("http://127.0.0.1:${server.localPort}/cancel-$attempt.mp4")
                try {
                    server.accept().use { source ->
                        source.soTimeout = 10_000
                        val request = source.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                        assertTrue("Expected the real export request for attempt $attempt",
                            request.startsWith("GET /cancel-$attempt.mp4 "))
                        val export = temporaryExports(fixture).single()
                        assertTrue(export.isFile)
                        assertEquals(-1, download.progress.value)
                        download.cancel()
                        instrumentation.waitForIdleSync()
                        assertEquals(attempt, cancelled.get())
                        assertNull("Cancellation did not reset progress", download.progress.value)
                        assertFalse("Cancellation left the original export", export.exists())
                        assertTrue(temporaryExports(fixture).isEmpty())
                        assertNoPublication(fixture)
                    }
                } finally {
                    download.cancel()
                    instrumentation.waitForIdleSync()
                }
            }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun measurableExportProgressUpdatesTheDownloaderUntilCancellation() {
        val started = CountDownLatch(1)
        val released = CountDownLatch(1)
        val percentage = AtomicInteger(-1)
        val loaderFactory = AssetLoader.Factory { _, _, listener, _ ->
            object : AssetLoader {
                override fun start() {
                    val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setSampleRate(48_000).setChannelCount(2)
                        .setInitializationData(listOf(byteArrayOf(0x11, 0x90.toByte()))).build()
                    listener.onDurationUs(10_000_000)
                    listener.onTrackCount(1)
                    check(!listener.onTrackAdded(format, AssetLoader.SUPPORTED_OUTPUT_TYPE_ENCODED))
                    checkNotNull(listener.onOutputFormat(format))
                    started.countDown()
                }
                override fun release() { released.countDown() }
                override fun getDecoderNames(): ImmutableMap<Int, String> = ImmutableMap.of()

                override fun getProgress(holder: ProgressHolder): Int {
                    val current = percentage.get()
                    if (current < 0) return Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY
                    holder.progress = current
                    return Transformer.PROGRESS_STATE_AVAILABLE
                }
            }
        }
        val fixture = fixture(createDownloader = { wrapped ->
            VideoDownloader(wrapped) { Transformer.Builder(wrapped).setAssetLoaderFactory(loaderFactory) }
        })
        val download = fixture.downloader
        try {
            download.start(Uri.fromFile(File(fixture.root, "controlled-media.mp4")).toString())
            assertTrue("The Transformer did not start the asset loader", started.await(10, TimeUnit.SECONDS))
            assertEquals(-1, download.progress.value)
            runBlocking {
                withTimeout(10_000) {
                    percentage.set(37)
                    download.progress.first { it == 37 }
                    percentage.set(84)
                    download.progress.first { it == 84 }
                }
            }
        } finally {
            download.cancel()
            instrumentation.waitForIdleSync()
        }
        assertTrue("Cancellation did not release the asset loader", released.await(10, TimeUnit.SECONDS))
        assertNull(download.progress.value)
        assertTrue("Cancellation left a temporary file", temporaryExports(fixture).isEmpty())
        assertNoPublication(fixture)
    }

    @Test fun cancellingAnotherExportPreservesTheVideoBeingPublished() {
        val publishing = CountDownLatch(1)
        val releasePublication = CountDownLatch(1)
        val fixture = fixture(beforePublication = {
            publishing.countDown()
            check(releasePublication.await(15, TimeUnit.SECONDS))
        })
        val input = File(fixture.root, "first.mp4")
        instrumentation.context.assets.open("download/sample.mp4").use { source ->
            input.outputStream().use(source::copyTo)
        }
        val firstBytes: ByteArray
        try {
            fixture.downloader.start(Uri.fromFile(input).toString())
            assertTrue("First export did not reach publication", publishing.await(20, TimeUnit.SECONDS))
            val first = temporaryExports(fixture).single()
            firstBytes = first.readBytes()
            assertTrue(firstBytes.isNotEmpty())
            val cancelled = CountDownLatch(1)
            instrumentation.runOnMainSync {
                fixture.downloader.start(Uri.fromFile(File(fixture.root, "missing-second.mp4")).toString())
                fixture.downloader.cancel()
                Handler(Looper.getMainLooper()).post { cancelled.countDown() }
            }
            assertTrue("Second export did not reach cancellation", cancelled.await(10, TimeUnit.SECONDS))
            assertTrue("Cancellation removed the first export during publication", first.isFile)
            assertArrayEquals(firstBytes, first.readBytes())
        } finally {
            releasePublication.countDown()
        }

        fun published(): File? = fixture.store?.output?.takeIf { it.length() > 0 }
            ?: File(fixture.root, "downloads").listFiles()?.singleOrNull { it.extension == "mp4" }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while ((published() == null || temporaryExports(fixture).isNotEmpty()) &&
            System.nanoTime() < deadline) Thread.sleep(20)
        assertArrayEquals(firstBytes, requireNotNull(published()) { "The first video was not published" }.readBytes())
        assertNull(fixture.downloader.progress.value)
    }

    @Test fun localVideoExportPublishesAPlayableFileWithEveryVideoSample() {
        val fixture = fixture()
        val input = File(fixture.root, "input.mp4")
        instrumentation.context.assets.open("download/sample.mp4").use { source ->
            input.outputStream().use { source.copyTo(it) }
        }
        val started = CountDownLatch(1)
        val initial = AtomicReference<Int?>()
        instrumentation.runOnMainSync {
            fixture.downloader.start(Uri.fromFile(input).toString())
            Handler(Looper.getMainLooper()).post {
                initial.set(fixture.downloader.progress.value)
                started.countDown()
            }
        }
        assertTrue("Export did not start", started.await(10, TimeUnit.SECONDS))
        assertEquals(-1, initial.get())
        fun published(): File? = fixture.store?.output?.takeIf { it.isFile && it.length() > 0 }
            ?: File(fixture.root, "downloads").listFiles()?.singleOrNull { it.extension == "mp4" }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while ((published() == null || temporaryExports(fixture).isNotEmpty() || fixture.downloader.progress.value != null) &&
            System.nanoTime() < deadline) Thread.sleep(20)
        assertNull("Completed export remained active", fixture.downloader.progress.value)
        assertTrue("Completed export left its temporary file", temporaryExports(fixture).isEmpty())
        val output = requireNotNull(published()) { "Export produced no published video" }
        assertTrue("Export removed its input", input.isFile)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.absolutePath)
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals("video/avc", format.getString(MediaFormat.KEY_MIME))
            assertEquals(32, format.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(32, format.getInteger(MediaFormat.KEY_HEIGHT))
            extractor.selectTrack(0)
            val buffer = ByteBuffer.allocate(64 * 1024)
            var samples = 0
            while (extractor.readSampleData(buffer, 0) >= 0) {
                assertEquals("Video timestamp changed", samples * 100_000L, extractor.sampleTime)
                samples++
                extractor.advance()
            }
            assertEquals("Video samples were lost", 10, samples)
        } finally { extractor.release() }
        fixture.store?.let { store ->
            assertEquals(1, store.inserts.size)
            assertEquals(0, store.updates.single().getAsInteger(MediaStore.MediaColumns.IS_PENDING).toInt())
        }
    }

    @Test fun aCompletedExportToAnUnwritableDestinationLeavesNoPendingDownload() {
        val publishing = CountDownLatch(1)
        val fixture = fixture(destination = Destination.UNWRITABLE, beforePublication = publishing::countDown)
        val input = File(fixture.root, "input.mp4")
        instrumentation.context.assets.open("download/sample.mp4").use { source ->
            input.outputStream().use(source::copyTo)
        }

        fixture.downloader.start(Uri.fromFile(input).toString())
        assertTrue("The completed export did not attempt publication", publishing.await(25, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (temporaryExports(fixture).isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
        instrumentation.waitForIdleSync()

        assertNull("The failed publication left the export active", fixture.downloader.progress.value)
        assertTrue("The failed publication left its temporary export", temporaryExports(fixture).isEmpty())
        assertTrue("The failed publication removed its input", input.isFile)
        assertFalse("The failed publication created a legacy download directory", File(fixture.root, "downloads").isDirectory)
        fixture.store?.let { store ->
            assertEquals(1, store.inserts.size)
            assertTrue("An unwritable copy was finalized", store.updates.isEmpty())
            assertEquals(1, store.deletes.size)
            assertFalse("A partial download was left behind", store.output.exists())
        }
    }
}
