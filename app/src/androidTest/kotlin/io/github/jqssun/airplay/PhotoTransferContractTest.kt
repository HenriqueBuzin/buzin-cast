package io.github.jqssun.airplay

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jqssun.airplay.media.PhotoActivity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Real HTTP framing and Android image decoding; no external hosts or disk downloads. */
@RunWith(AndroidJUnit4::class)
class PhotoTransferContractTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @After fun checkpoint() {
        if(runCatching { Class.forName("org.jacoco.agent.rt.RT") }.isSuccess) DebugCoverage.dump(context)
    }
    private fun png(width:Int,height:Int):ByteArray {
        val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().apply { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,this)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private class Server(private val pictures:Map<String,ByteArray>):Closeable {
        private val server=ServerSocket(0,16,InetAddress.getByName("127.0.0.1"))
        private val running=AtomicBoolean(true)
        val requests=ConcurrentHashMap<String,AtomicInteger>()
        val port get()=server.localPort
        fun url(path:String)="http://127.0.0.1:$port$path"
        private val thread=Thread({
            while(running.get()) {
                try { server.accept().use(::respond) }
                catch(error:IOException) { if(!running.get()) break }
            }
        },"photo-contract-http").apply { isDaemon=true;start() }

        private fun respond(socket:Socket) {
            socket.soTimeout=5000
            val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request=input.readLine()?:return
            val path=request.split(' ')[1]
            while(input.readLine()?.isNotEmpty()==true) { }
            requests.getOrPut(path){AtomicInteger()}.incrementAndGet()
            val output=socket.getOutputStream()
            fun headers(status:Int,extra:String="") {
                output.write("HTTP/1.0 $status Test\r\nConnection: close\r\n$extra\r\n".toByteArray(Charsets.US_ASCII))
            }
            when(path) {
                "/redirect" -> headers(302,"Location: /ok\r\n")
                "/loop" -> headers(302,"Location: /loop\r\n")
                "/no-location" -> headers(302)
                "/redirect-file" -> headers(302,"Location: file:///nonexistent-photo\r\n")
                "/redirect-credentials" -> headers(302,"Location: http://sender:example@127.0.0.1:$port/ok\r\n")
                "/declared-oversize" -> headers(200,"Content-Length: ${16*1024*1024+1}\r\n")
                "/stream-oversize" -> {
                    headers(200)
                    val block=ByteArray(16384)
                    repeat(1025) { output.write(block) }
                }
                "/invalid" -> { headers(200,"Content-Length: 3\r\n");output.write(byteArrayOf(1,2,3)) }
                else -> {
                    val bytes=pictures[path]
                    if(bytes==null) headers(404)
                    else { headers(200,"Content-Length: ${bytes.size}\r\nContent-Type: image/png\r\n");output.write(bytes) }
                }
            }
            output.flush()
        }

        override fun close() { running.set(false);server.close();thread.join(6000);assertFalse("Photo fixture did not stop",thread.isAlive) }
    }

    @Test fun validPhotoAndRelativeRedirectDecodeWithTheirOriginalSize() {
        Server(mapOf("/ok" to png(64,48))).use { server ->
            for(path in listOf("/ok","/redirect")) {
                val bitmap=PhotoActivity.loadPhoto(server.url(path))
                try { assertEquals(64,bitmap.width);assertEquals(48,bitmap.height) }
                finally { bitmap.recycle() }
            }
            assertEquals(2,server.requests["/ok"]?.get())
        }
    }

    @Test fun oversizedDimensionsAreSampledToTheTvViewport() {
        Server(mapOf("/wide" to png(4000,8),"/tall" to png(8,2200))).use { server ->
            for(path in listOf("/wide","/tall")) {
                val bitmap=PhotoActivity.loadPhoto(server.url(path))
                try { assertTrue(bitmap.width in 1..3840);assertTrue(bitmap.height in 1..2160) }
                finally { bitmap.recycle() }
            }
        }
    }

    @Test fun rejectsRedirectLoopsMissingLocationsAndUnsupportedOrAuthenticatedTargets() {
        Server(emptyMap()).use { server ->
            for(path in listOf("/loop","/no-location","/redirect-file","/redirect-credentials"))
                assertThrows(IllegalArgumentException::class.java) { PhotoActivity.loadPhoto(server.url(path)) }
            assertEquals(5,server.requests["/loop"]?.get())
            assertNull(server.requests["/ok"])
        }
        assertThrows(IllegalArgumentException::class.java) { PhotoActivity.loadPhoto("file:///nonexistent-photo") }
        assertThrows(IllegalArgumentException::class.java) { PhotoActivity.loadPhoto("http://sender:example@127.0.0.1/photo") }
        assertThrows(java.net.MalformedURLException::class.java) { PhotoActivity.loadPhoto("not a URL") }
    }

    @Test fun encodedPhotoLimitReservesHeapForBufferGrowthAndNeverExceedsPolicy() {
        val mib = 1024L * 1024
        assertEquals(0, PhotoActivity.photoByteLimit(-1))
        assertEquals(0, PhotoActivity.photoByteLimit(3))
        assertEquals(1, PhotoActivity.photoByteLimit(4))
        assertEquals(4 * 1024 * 1024, PhotoActivity.photoByteLimit(16 * mib))
        assertEquals(16 * 1024 * 1024, PhotoActivity.photoByteLimit(64 * mib))
        assertEquals(16 * 1024 * 1024, PhotoActivity.photoByteLimit(Long.MAX_VALUE))
    }

    @Test fun decodedPhotoBudgetAccountsForPixelsRoundingAndViewportLimits() {
        assertEquals(1, PhotoActivity.photoSampleSize(3840, 2160, Long.MAX_VALUE))
        assertEquals(2, PhotoActivity.photoSampleSize(3841, 2160, Long.MAX_VALUE))
        assertEquals(2, PhotoActivity.photoSampleSize(3840, 2161, Long.MAX_VALUE))
        assertEquals(4, PhotoActivity.photoSampleSize(7681, 2160, Long.MAX_VALUE))
        val exactBudget = 64L * 48 * 8
        assertEquals(1, PhotoActivity.photoSampleSize(64, 48, exactBudget))
        assertEquals(2, PhotoActivity.photoSampleSize(64, 48, exactBudget - 1))
        assertEquals(1, PhotoActivity.photoSampleSize(1, 1, 8))
        assertNull(PhotoActivity.photoSampleSize(1, 1, 7))
        assertNull(PhotoActivity.photoSampleSize(64, 48, -1))
        assertNull(PhotoActivity.photoSampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 8))
    }

    @Test fun aSmallCompressedPhotoIsSampledToTheHeapAvailableAfterDownload() {
        val encoded = png(256, 256)
        val remainingHeap = 128L * 128 * 8
        assertTrue("The compressed fixture must be smaller than its decoded bitmap", encoded.size < remainingHeap / 4)
        Server(mapOf("/ok" to encoded)).use { server ->
            var measurements = 0
            val bitmap = PhotoActivity.loadPhoto(server.url("/ok")) {
                if (++measurements == 1) 16L * 1024 * 1024 else remainingHeap
            }
            try {
                assertEquals(2, measurements)
                assertEquals(128, bitmap.width)
                assertEquals(128, bitmap.height)
                assertTrue(bitmap.allocationByteCount.toLong() <= remainingHeap / 2)
            } finally { bitmap.recycle() }

            // No heap before reading the encoded response, or after reading
            // it, must fail gracefully instead of attempting a bitmap decode.
            assertThrows(IllegalArgumentException::class.java) {
                PhotoActivity.loadPhoto(server.url("/ok")) { 0L }
            }
            measurements = 0
            assertThrows(IllegalArgumentException::class.java) {
                PhotoActivity.loadPhoto(server.url("/ok")) {
                    if (++measurements == 1) 16L * 1024 * 1024 else 0L
                }
            }
            assertEquals(2, measurements)
            assertEquals(3, server.requests["/ok"]?.get())
        }
    }

    @Test fun cancellingACompletedBackgroundDecodeRecyclesTheUndeliveredBitmap() = runBlocking {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delivered = AtomicBoolean(false)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            PhotoActivity.loadCancellablePhoto {
                // Model a synchronous Android decoder that has allocated its
                // bitmap but has not returned to the calling dispatcher yet.
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                bitmap
            }
            delivered.set(true)
        }
        try {
            assertTrue("The background decode did not start", entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            assertFalse("The cancelled load delivered its result", delivered.get())
            assertTrue("The decoded bitmap was abandoned instead of recycled", bitmap.isRecycled)
        } finally {
            job.cancel()
            release.countDown()
            job.join()
            if (!bitmap.isRecycled) bitmap.recycle()
        }

        val successful = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try {
            assertSame(successful, PhotoActivity.loadCancellablePhoto { successful })
            assertFalse("A successful load recycled its caller's bitmap", successful.isRecycled)
        } finally { successful.recycle() }
    }

    @Test fun rejectsHttpErrorsInvalidImagesAndBothAdvertisedAndStreamedSizeOverflow() {
        Server(emptyMap()).use { server ->
            for(path in listOf("/missing","/invalid","/declared-oversize","/stream-oversize"))
                assertThrows(IllegalArgumentException::class.java) { PhotoActivity.loadPhoto(server.url(path)) }
        }
    }
}
