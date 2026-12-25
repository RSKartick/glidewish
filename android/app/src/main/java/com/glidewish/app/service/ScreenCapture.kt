package com.glidewish.app.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

class ScreenCapture(
    private val context: Context,
    private val onFrame: (ByteArray, Int, Int) -> Unit,
) {
    private val thread = HandlerThread("GlidewishScreen").apply { start() }
    private val handler = Handler(thread.looper)

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile
    private var running = false
    @Volatile
    private var forceNext = false
    @Volatile
    private var lastSentAt = 0L
    @Volatile
    private var lastFrameAt = 0L

    @Volatile
    var latestFrame: ByteArray? = null
        private set

    /** Increments whenever a new screen image has been decoded. */
    @Volatile
    var frameSeq: Long = 0L
        private set

    /** Tiny 16x16 luma fingerprint of the latest frame, used to detect purely visual changes. */
    @Volatile
    var latestVisualSignature: IntArray? = null
        private set

    private data class EncodedFrame(val jpeg: ByteArray, val visual: IntArray)

    var onStopped: (() -> Unit)? = null

    fun start(resultCode: Int, data: Intent): Boolean {
        val projectionManager =
            context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                ?: return false
        val newProjection = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (_: Exception) {
            return false
        } ?: return false

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val size = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Pair(metrics.widthPixels, metrics.heightPixels)
        }
        val longest = max(size.first, size.second).coerceAtLeast(1)
        val scale = min(1f, MAX_LONG_SIDE.toFloat() / longest.toFloat())
        val width = ((size.first * scale).toInt()).coerceAtLeast(2).let { it - (it % 2) }
        val height = ((size.second * scale).toInt()).coerceAtLeast(2).let { it - (it % 2) }

        val imageReader = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        } catch (_: Exception) {
            newProjection.stop()
            return false
        }

        newProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                running = false
                onStopped?.invoke()
            }
        }, handler)

        val density = max(1, (context.resources.displayMetrics.densityDpi * scale).toInt())
        val display = try {
            newProjection.createVirtualDisplay(
                "GlidewishScreen",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler
            )
        } catch (_: Exception) {
            imageReader.close()
            newProjection.stop()
            return false
        }

        projection = newProjection
        reader = imageReader
        virtualDisplay = display
        running = true
        lastSentAt = 0L
        lastFrameAt = 0L
        latestFrame = null
        frameSeq = 0L
        latestVisualSignature = null

        imageReader.setOnImageAvailableListener({ ir ->
            if (!running) return@setOnImageAvailableListener
            val image = try {
                ir.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                val frame = encode(image) ?: return@setOnImageAvailableListener
                latestFrame = frame.jpeg
                latestVisualSignature = frame.visual
                frameSeq = frameSeq + 1
                val now = SystemClock.elapsedRealtime()
                val dueToTime = lastSentAt == 0L || now - lastSentAt >= MIN_INTERVAL_MS
                if (dueToTime || forceNext) {
                    forceNext = false
                    lastSentAt = now
                    onFrame(frame.jpeg, width, height)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    image.close()
                } catch (_: Exception) {
                }
            }
        }, handler)

        return true
    }

    fun requestFrame() {
        forceNext = true
    }

    private fun encode(image: Image): EncodedFrame? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride
        val bitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)
        val cropped = if (paddedWidth == width) bitmap else Bitmap.createBitmap(bitmap, 0, 0, width, height)
        if (cropped !== bitmap) bitmap.recycle()
        val visual = visualSignature(cropped)
        val output = ByteArrayOutputStream()
        cropped.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        cropped.recycle()
        return EncodedFrame(output.toByteArray(), visual)
    }

    private fun visualSignature(bitmap: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bitmap, VISUAL_GRID, VISUAL_GRID, true)
        val pixels = IntArray(VISUAL_GRID * VISUAL_GRID)
        small.getPixels(pixels, 0, VISUAL_GRID, 0, 0, VISUAL_GRID, VISUAL_GRID)
        if (small !== bitmap) small.recycle()
        return IntArray(pixels.size) { i ->
            val c = pixels[i]
            (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
    }

    fun stop() {
        running = false
        reader?.let {
            try {
                it.setOnImageAvailableListener(null, null)
            } catch (_: Exception) {
            }
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        reader = null
        virtualDisplay?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        virtualDisplay = null
        projection?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
        }
        projection = null
        onStopped = null
        latestFrame = null
        frameSeq = 0L
        latestVisualSignature = null
        try {
            thread.quitSafely()
        } catch (_: Exception) {
        }
    }

    companion object {
        // Higher resolution so small toolbar icons, labels above the keyboard and
        // status/navigation details stay readable to the model.
        private const val MAX_LONG_SIDE = 1440
        private const val JPEG_QUALITY = 66
        private const val MIN_INTERVAL_MS = 650L
        private const val VISUAL_GRID = 16
    }
}
