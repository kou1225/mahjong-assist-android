package com.mahjongassist.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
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

    /** 今の画面の実際の大きさ（回転も反映）。 */
    private fun currentScreenSize(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    @Synchronized
    fun start(projection: MediaProjection, onStop: () -> Unit) {
        stop()
        val (sw, sh) = currentScreenSize()
        width = sw.coerceAtLeast(1)
        height = sh.coerceAtLeast(1)
        densityDpi = context.resources.displayMetrics.densityDpi

        mediaProjection = projection
        // Android 14 以降は createVirtualDisplay の前に登録が必要
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // 前回の取り込みの停止通知が、新しい取り込みを止めてしまわないようにする
                if (mediaProjection !== projection) return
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

    /**
     * 画面が回転して縦横が変わったら、取り込みの大きさを合わせ直す。
     * Android 14 以降は createVirtualDisplay を1回しか呼べないので、resize と setSurface で直す。
     * 大きさを変えたときは true（この回の画像は使わない）。
     */
    @Synchronized
    private fun followRotation(): Boolean {
        val vd = virtualDisplay ?: return false
        val (sw, sh) = currentScreenSize()
        if (sw <= 0 || sh <= 0 || (sw == width && sh == height)) return false
        width = sw
        height = sh
        val newReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        vd.resize(width, height, densityDpi)
        vd.surface = newReader.surface
        imageReader?.close()
        imageReader = newReader
        lastCapturedBitmap = null
        return true
    }

    @Synchronized
    fun captureScreen(): Bitmap? {
        if (followRotation()) return null
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null
        } ?: return lastCapturedBitmap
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
                // v19：切り出したら元の大きい画像はすぐ捨てる（約0.5秒ごとに画面1枚分のメモリがむだに残っていた）
                Bitmap.createBitmap(tmp, 0, 0, image.width, image.height).also { tmp.recycle() }
            } else {
                tmp
            }
            lastCapturedBitmap = cropped
            cropped
        } finally {
            image.close()
        }
    }

    @Synchronized
    fun stop() {
        // v19：止めたら前回の画像も忘れる（取り込みをやり直した直前に、前の回の古い画面を読んでしまうことがあった）
        lastCapturedBitmap = null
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
