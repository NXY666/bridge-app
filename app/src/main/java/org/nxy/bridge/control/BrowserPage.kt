package org.nxy.bridge.control

import android.graphics.Bitmap
import android.os.Build
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

internal class BrowserPage : GeckoSession.ProgressDelegate, GeckoSession.ContentDelegate {
    var url: String? = null
    var title: String? = null
    var loading = false
    var progress: Int? = null
    var canGoBack = false
    var canGoForward = false

    override fun onPageStart(session: GeckoSession, url: String) {
        this.url = url
        title = null
        loading = true
        progress = 0
    }

    override fun onProgressChange(session: GeckoSession, progress: Int) {
        this.progress = progress
    }

    override fun onPageStop(session: GeckoSession, success: Boolean) {
        loading = false
        if (success) progress = 100
    }

    override fun onTitleChange(session: GeckoSession, title: String?) {
        this.title = title
    }
}

internal fun BrowserPage?.info(visible: Boolean): Info = mapOf(
    "opened" to (this != null),
    "visible" to visible,
    "url" to this?.url,
    "title" to this?.title,
    "loading" to (this?.loading ?: false),
    "progress" to this?.progress,
    "canGoBack" to (this?.canGoBack ?: false),
    "canGoForward" to (this?.canGoForward ?: false)
)

internal fun capturePage(options: ScreenshotOptions, currentView: () -> GeckoView?): ByteArray? {
    val bitmap = runBlocking {
        withTimeoutOrNull(5000.milliseconds) {
            withContext(Dispatchers.Main) {
                val view = currentView() ?: return@withContext null
                suspendCancellableCoroutine<Bitmap?> { result ->
                    view.capturePixels().accept(
                        { image -> result.resume(image?.takeIf { currentView() === view }) },
                        { result.resume(null) }
                    )
                }
            }
        }
    } ?: return null

    val width = options.width
    val image = if (width != null && width < bitmap.width) {
        val height = (bitmap.height.toDouble() * width / bitmap.width).roundToInt().coerceAtLeast(1)
        bitmap.scale(width, height)
    } else {
        bitmap
    }

    @Suppress("DEPRECATION")
    val format = when (options.format) {
        "png" -> Bitmap.CompressFormat.PNG
        "webp" -> if (Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }

        else -> Bitmap.CompressFormat.JPEG
    }
    return try {
        val output = ByteArrayOutputStream()
        if (image.compress(format, options.quality, output)) output.toByteArray() else null
    } finally {
        if (image !== bitmap) image.recycle()
        bitmap.recycle()
    }
}