package io.github.jqssun.airplay.media

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import io.github.jqssun.airplay.R
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/** Bounded local-network photo viewer. Downloads only the URL supplied by DLNA. */
class PhotoActivity : ComponentActivity() {
    private var bitmap: Bitmap? = null
    private lateinit var image: ImageView
    private var rotation = 0f
    private lateinit var status: TextView
    private val history = mutableListOf<String>()
    private var index = -1
    private var slideShow: Job? = null
    private class PhotoRequest(val url: String)
    private var currentRequest: PhotoRequest? = null
    private val requests = kotlinx.coroutines.channels.Channel<PhotoRequest>(kotlinx.coroutines.channels.Channel.CONFLATED)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = java.lang.ref.WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        status = TextView(this).apply { setText(R.string.photo_loading); setTextColor(Color.WHITE); setPadding(24, 12, 24, 12) }
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = getString(R.string.photo_received) }
        root.addView(status); root.addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
        val controls = LinearLayout(this)
        controls.addView(Button(this).apply { setText(R.string.media_previous); setOnClickListener { navigate(-1) } })
        controls.addView(Button(this).apply { setText(R.string.media_next); setOnClickListener { navigate(1) } })
        controls.addView(Button(this).apply { setText(R.string.photo_slideshow); setOnClickListener {
            if (slideShow?.isActive == true) { slideShow?.cancel(); setText(R.string.photo_slideshow) }
            else { setText(R.string.btn_stop); slideShow = lifecycleScope.launch { while (isActive) { delay(5000); navigate(1) } } }
        } })
        controls.addView(Button(this).apply { setText(R.string.photo_rotate); setOnClickListener { rotation = (rotation + 90) % 360; image.rotation = rotation } })
        controls.addView(Button(this).apply { setText(R.string.photo_scale); setOnClickListener { image.scaleType = if (image.scaleType == ImageView.ScaleType.FIT_CENTER) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER } })
        controls.addView(Button(this).apply { setText(R.string.buzin_close); setOnClickListener { finish() } })
        root.addView(controls); setContentView(root)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        lifecycleScope.launch {
          for (request in requests) {
            try {
                status.setText(R.string.photo_loading)
                val loaded = loadCancellablePhoto { loadPhoto(request.url) }
                if (isFinishing || isDestroyed) { loaded.recycle(); return@launch }
                if (currentRequest !== request) {
                    loaded.recycle()
                    continue
                }
                image.setImageDrawable(null); bitmap?.recycle(); rotation = 0f; image.rotation = 0f
                bitmap = loaded; image.setImageBitmap(loaded)
                status.text = getString(R.string.photo_position, index + 1, history.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhotoLoadException) {
                if (currentRequest === request) status.setText(e.messageRes)
            } catch (e: Exception) {
                if (currentRequest === request) status.setText(R.string.photo_error)
            }
          }
        }
        enqueue(intent.getStringExtra("url"))
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); enqueue(intent.getStringExtra("url")) }
    private fun enqueue(url: String?) {
        if (url == null) return
        if (history.lastOrNull() != url) { history.add(url); if (history.size > 20) history.removeAt(0) }
        index = history.lastIndex
        requestSelectedPhoto()
    }
    private fun navigate(delta: Int) {
        if (history.isEmpty()) return
        index = (index + delta + history.size) % history.size
        requestSelectedPhoto()
    }
    private fun requestSelectedPhoto() {
        val request = PhotoRequest(history[index])
        currentRequest = request
        requests.trySend(request)
    }
    override fun onDestroy() { if (current.get() === this) current.clear(); image.setImageDrawable(null); bitmap?.recycle(); bitmap = null; super.onDestroy() }
    private class PhotoLoadException(@StringRes val messageRes: Int) : IllegalArgumentException()

    companion object {
        private const val MAX_PHOTO_BYTES = 16 * 1024 * 1024

        // ByteArrayOutputStream can temporarily retain its old buffer, a grown
        // buffer and the final copy. Leave additional heap for the decoder and
        // other receiver work. In particular, old TV images may have a 16 MiB
        // process heap, not 16 MiB of free space. Keep the photo in memory only
        // (including in the restricted editions).
        internal fun photoByteLimit(availableHeap: Long): Int =
            (availableHeap.coerceAtLeast(0L) / 4).coerceAtMost(MAX_PHOTO_BYTES.toLong()).toInt()

        private fun availablePhotoHeap(): Long {
            val runtime = Runtime.getRuntime()
            return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        }

        // Encoded data can be tiny even when its decoded bitmap is huge.
        // Reserve half of the remaining heap for the receiver, decoder
        // workspace and the currently displayed photo. ARGB_8888 uses four
        // bytes per pixel. Round up sampled dimensions to be conservative.
        internal fun photoSampleSize(width: Int, height: Int, availableHeap: Long): Int? {
            val maxPixels = availableHeap.coerceAtLeast(0L) / 8
            if (maxPixels == 0L) return null
            var sample = 1
            while (true) {
                val sampledWidth = (width.toLong() + sample - 1) / sample
                val sampledHeight = (height.toLong() + sample - 1) / sample
                if (sampledWidth <= 3840 && sampledHeight <= 2160 &&
                    sampledWidth * sampledHeight <= maxPixels) return sample
                if (sample > Int.MAX_VALUE / 2) return null
                sample *= 2
            }
        }
        private var current = java.lang.ref.WeakReference<PhotoActivity>(null)
        fun closePhoto() { current.get()?.let { activity -> activity.runOnUiThread { activity.finish() } } }
        fun isVisible() = current.get() != null

        // withContext can cancel on the return dispatch after Android has
        // finished creating a bitmap. Until that dispatch succeeds, retain
        // ownership here so a cancelled load never abandons native memory.
        internal suspend fun loadCancellablePhoto(load: () -> Bitmap): Bitmap {
            val pending = AtomicReference<Bitmap?>()
            try {
                val loaded = withContext(Dispatchers.IO) { load().also(pending::set) }
                pending.set(null)
                return loaded
            } finally {
                pending.getAndSet(null)?.recycle()
            }
        }

        fun loadPhoto(location: String): Bitmap = loadPhoto(location, ::availablePhotoHeap)

        internal fun loadPhoto(location: String, availableHeap: () -> Long): Bitmap {
            var url = URL(location)
            repeat(5) {
                require(url.protocol in listOf("http", "https") && url.userInfo == null)
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000; readTimeout = 8000; instanceFollowRedirects = false
                }
                try {
                    if (connection.responseCode in 300..399) {
                        val location = connection.getHeaderField("Location")
                            ?: throw PhotoLoadException(R.string.photo_error_redirect)
                        url = URL(url, location)
                        return@repeat
                    }
                    require(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
                    val maxBytes = photoByteLimit(availableHeap())
                    if (maxBytes == 0 || connection.contentLength > maxBytes) {
                        throw PhotoLoadException(R.string.photo_error_size)
                    }
                    val data = connection.inputStream.use { input ->
                        val buffer = ByteArray(16384); val out = ByteArrayOutputStream()
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > maxBytes - out.size()) {
                                throw PhotoLoadException(R.string.photo_error_size)
                            }
                            out.write(buffer, 0, count)
                        }
                        out.toByteArray()
                    }
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) {
                        throw PhotoLoadException(R.string.photo_error_format)
                    }
                    // Re-read the available heap now that the encoded bytes
                    // have been downloaded and the bounds have been decoded.
                    val sample = photoSampleSize(options.outWidth, options.outHeight, availableHeap())
                        ?: throw PhotoLoadException(R.string.photo_error_size)
                    return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    })
                        ?: throw PhotoLoadException(R.string.photo_error_format)
                } finally { connection.disconnect() }
            }
            throw PhotoLoadException(R.string.photo_error_redirect)
        }
    }
}
