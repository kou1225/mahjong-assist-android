package com.mahjongassist.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import com.mahjongassist.vision.ScanRegion
import kotlin.math.abs

/**
 * ① 画面取り込み（MediaProjection + VirtualDisplay + ImageReader）。
 * Android 14/15 の MediaProjection.Callback 必須要件にも対応。
 */
class ScreenCaptureManager(private val context: Context) {
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var width: Int = 0
    private var height: Int = 0
    private var densityDpi: Int = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastCapturedBitmap: Bitmap? = null

    fun isRunning(): Boolean = mediaProjection != null && virtualDisplay != null

    fun getLastBitmap(): Bitmap? = lastCapturedBitmap

    fun start(projection: MediaProjection, onStop: () -> Unit) {
        stop()
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        width = dm.widthPixels.coerceAtLeast(1)
        height = dm.heightPixels.coerceAtLeast(1)
        densityDpi = dm.densityDpi

        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
                onStop()
            }
        }, mainHandler)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "MahjongAssistCapture",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )
    }

    fun captureScreen(): Bitmap? {
        val reader = imageReader ?: return null
        val image = reader.acquireLatestImage() ?: return lastCapturedBitmap
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + rowPadding / pixelStride
            val tmp = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            tmp.copyPixelsFromBuffer(buffer)
            val cropped = if (paddedWidth != image.width) {
                Bitmap.createBitmap(tmp, 0, 0, image.width, image.height)
            } else {
                tmp
            }
            lastCapturedBitmap = cropped
            cropped
        } finally {
            image.close()
        }
    }

    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
    }

    companion object {
        private const val PIXEL_DIFF_THRESHOLD = 15

        /**
         * 前回と今回で大きく変化したピクセル割合（0.0〜1.0）を計算する。
         * 赤枠・鳴き枠の線まわりはマスクして除外し、牌の内側の変化は検知する。
         */
        fun computeRegionDiff(
            prev: Bitmap,
            curr: Bitmap,
            region: ScanRegion?,
            discardRect: Rect?,
            extraRects: List<Rect>,
        ): Float {
            if (prev.width != curr.width || prev.height != curr.height) return 1.0f
            val x0 = region?.x?.coerceIn(0, curr.width) ?: 0
            val y0 = region?.y?.coerceIn(0, curr.height) ?: 0
            val x1 = region?.let { (it.x + it.width).coerceIn(x0, curr.width) } ?: curr.width
            val y1 = region?.let { (it.y + it.height).coerceIn(y0, curr.height) } ?: curr.height
            if (x1 <= x0 || y1 <= y0) return 1.0f

            val area = (x1 - x0) * (y1 - y0)
            val step = if (area > 200_000) 4 else 2
            val w = curr.width
            val pRow = IntArray(w)
            val cRow = IntArray(w)
            var changed = 0
            var total = 0
            val pad = 12
            val innerShrink = 10

            var y = y0
            while (y < y1) {
                prev.getPixels(pRow, 0, w, 0, y, w, 1)
                curr.getPixels(cRow, 0, w, 0, y, w, 1)
                var x = x0
                while (x < x1) {
                    var masked = false
                    if (discardRect != null &&
                        x in (discardRect.left - pad)..(discardRect.right + pad) &&
                        y in (discardRect.top - pad)..(discardRect.bottom + pad)
                    ) {
                        masked = true
                    }
                    if (!masked) {
                        for (er in extraRects) {
                            val inOuter = x in (er.left - pad)..(er.right + pad) && y in (er.top - pad)..(er.bottom + pad)
                            val inInner = x in (er.left + innerShrink)..(er.right - innerShrink) && y in (er.top + innerShrink)..(er.bottom - innerShrink)
                            if (inOuter && !inInner) {
                                masked = true
                                break
                            }
                        }
                    }
                    if (!masked) {
                        val p1 = pRow[x]; val p2 = cRow[x]
                        val diff = (abs(((p1 shr 16) and 0xFF) - ((p2 shr 16) and 0xFF)) +
                            abs(((p1 shr 8) and 0xFF) - ((p2 shr 8) and 0xFF)) +
                            abs((p1 and 0xFF) - (p2 and 0xFF))) / 3
                        if (diff >= PIXEL_DIFF_THRESHOLD) changed++
                        total++
                    }
                    x += step
                }
                y += step
            }
            return if (total == 0) 0f else changed.toFloat() / total
        }
    }
}
