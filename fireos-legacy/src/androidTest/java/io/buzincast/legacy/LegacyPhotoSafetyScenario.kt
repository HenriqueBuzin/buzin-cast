package io.buzincast.legacy

import android.content.Context
import android.graphics.Bitmap
import io.github.jqssun.airplay.media.PhotoActivity
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real HTTP/BitmapFactory on both legacy APIs, with deterministic budgets and cancellation. */
object LegacyPhotoSafetyScenario {
    private const val MIB = 1024L * 1024

    private class Server(private val image: ByteArray) : Closeable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val loops = AtomicInteger()
        fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"
        private val worker = Thread({
            while (running.get()) try {
                // Android 4.2 Socket has close(), but does not implement Closeable.
                // Kotlin use() emits that interface cast even on an accepted socket.
                val peer = socket.accept()
                try { respond(peer) } finally { peer.close() }
            } catch (error: IOException) { if (!running.get()) break }
        }, "legacy-photo-budget-http").apply { isDaemon = true; start() }

        private fun respond(peer: Socket) {
            peer.soTimeout = 5000
            val input = peer.getInputStream().bufferedReader(Charsets.US_ASCII)
            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
            while (input.readLine()?.isNotEmpty() == true) {}
            val output = peer.getOutputStream()
            fun header(status: Int, extra: String = "") {
                output.write("HTTP/1.0 $status Test\r\nConnection: close\r\n$extra\r\n".toByteArray(Charsets.US_ASCII))
            }
            when (path) {
                "/ok" -> {
                    header(200, "Content-Length: ${image.size}\r\nContent-Type: image/png\r\n")
                    output.write(image)
                }
                "/redirect" -> header(302, "Location: /ok\r\n")
                "/loop" -> { loops.incrementAndGet(); header(302, "Location: /loop\r\n") }
                "/no-location" -> header(302)
                "/file" -> header(302, "Location: file:///nonexistent-photo\r\n")
                "/credentials" -> header(302, "Location: http://user:fixture@127.0.0.1:${socket.localPort}/ok\r\n")
                "/declared" -> header(200, "Content-Length: ${16*MIB+1}\r\n")
                "/stream" -> { header(200); output.write(ByteArray(4097)) }
                "/invalid" -> { header(200, "Content-Length: 3\r\n"); output.write(byteArrayOf(1,2,3)) }
                else -> header(404)
            }
            output.flush()
        }
        override fun close() {
            running.set(false); socket.close(); worker.join(6000)
            kotlin.check(!worker.isAlive) { "Photo fixture retained HTTP worker" }
        }
    }
    private fun rejected(message: Int? = null, body: () -> Bitmap) {
        try {
            body().recycle()
            throw AssertionError("Invalid or over-budget photo was decoded")
        } catch (error: IllegalArgumentException) {
            if (message != null) kotlin.check(error is PhotoActivity.PhotoLoadException && error.messageRes == message) {
                "Wrong photo failure: ${error.javaClass.simpleName}"
            }
        }
    }

    @JvmStatic fun check(context: Context) {
        val original = Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888)
        val encoded = try {
            original.eraseColor(0xff31bf76.toInt())
            ByteArrayOutputStream().apply {
                kotlin.check(original.compress(Bitmap.CompressFormat.PNG,100,this))
            }.toByteArray()
        } finally { original.recycle() }
        val cache = { context.cacheDir.list()?.filter { it.startsWith("dlna-photo-") }?.sorted() ?: emptyList() }
        val before = cache()
        Server(encoded).use { server ->
            kotlin.check(PhotoActivity.photoByteLimit(16*MIB) == 4*MIB.toInt())
            kotlin.check(PhotoActivity.photoByteLimit(Long.MAX_VALUE) == 16*MIB.toInt())
            kotlin.check(PhotoActivity.photoSampleSize(3841,2160,Long.MAX_VALUE) == 2)
            kotlin.check(PhotoActivity.photoSampleSize(64,48,64L*48*8-1) == 2)
            kotlin.check(PhotoActivity.photoSampleSize(1,1,7) == null)
            val remaining = 128L*128*8
            var measurements = 0
            val sampled = PhotoActivity.loadPhoto(server.url("/redirect")) {
                kotlin.check(cache() == before) { "Viewing a photo created a disk cache" }
                if (++measurements == 1) 16*MIB else remaining
            }
            try {
                kotlin.check(measurements == 2 && sampled.width == 128 && sampled.height == 128)
                kotlin.check(sampled.byteCount.toLong() <= remaining/2 && sampled.getPixel(0,0) == 0xff31bf76.toInt())
            } finally { sampled.recycle() }
            rejected(R.string.photo_error_size) { PhotoActivity.loadPhoto(server.url("/ok")) { 0L } }
            measurements = 0
            rejected(R.string.photo_error_size) {
                PhotoActivity.loadPhoto(server.url("/ok")) { if (++measurements == 1) 16*MIB else 0L }
            }
            kotlin.check(measurements == 2)
            rejected(R.string.photo_error_size) { PhotoActivity.loadPhoto(server.url("/declared")) { 64*MIB } }
            rejected(R.string.photo_error_size) { PhotoActivity.loadPhoto(server.url("/stream")) { 16384L } }
            rejected(R.string.photo_error_format) { PhotoActivity.loadPhoto(server.url("/invalid")) { 16*MIB } }
            rejected(R.string.photo_error) { PhotoActivity.loadPhoto(server.url("/missing")) { 16*MIB } }
            rejected(R.string.photo_error_redirect) { PhotoActivity.loadPhoto(server.url("/loop")) { 16*MIB } }
            kotlin.check(server.loops.get() == 5)
            rejected(R.string.photo_error_redirect) { PhotoActivity.loadPhoto(server.url("/no-location")) { 16*MIB } }
            for(path in listOf("/file","/credentials")) rejected {
                PhotoActivity.loadPhoto(server.url(path)) { 16*MIB }
            }
            // Cancel after a genuine decode but before delivery to the caller.
            runBlocking {
                val pending = AtomicReference<Bitmap?>()
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val delivered = AtomicBoolean(false)
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    PhotoActivity.loadCancellablePhoto {
                        val bitmap = PhotoActivity.loadPhoto(server.url("/ok")) { 16*MIB }
                        pending.set(bitmap); entered.countDown()
                        kotlin.check(release.await(10,TimeUnit.SECONDS))
                        bitmap
                    }
                    delivered.set(true)
                }
                try {
                    kotlin.check(entered.await(5,TimeUnit.SECONDS)) { "Photo decoder did not return" }
                    job.cancel()
                    release.countDown()
                    job.join()
                    kotlin.check(!delivered.get() && pending.get()?.isRecycled == true) {
                        "Cancelled photo retained its decoded bitmap"
                    }
                } finally {
                    job.cancel(); release.countDown(); job.join()
                    pending.get()?.let { if(!it.isRecycled) it.recycle() }
                }
                val successful = PhotoActivity.loadCancellablePhoto {
                    PhotoActivity.loadPhoto(server.url("/ok")) { 16*MIB }
                }
                try { kotlin.check(!successful.isRecycled && successful.width == 256) }
                finally { successful.recycle() }
            }
        }
        kotlin.check(cache() == before) { "Photo view created a persistent cache file" }
    }
}
