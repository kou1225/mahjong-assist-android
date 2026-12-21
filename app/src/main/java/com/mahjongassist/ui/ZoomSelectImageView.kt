package com.mahjongassist.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.mahjongassist.vision.ScanRegion
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 取り込んだ画面を表示して、指で範囲を囲む View（牌の登録・読み取り範囲の設定で共通）。
 * - 1本指でなぞる：範囲を囲む
 * - 2本指で広げる／縮める：拡大・縮小（最大12倍）
 * - 2本指で動かす：表示する場所を動かす
 * - 2回タップ：全体表示に戻す
 * 囲んだ範囲は、元の画像の座標（px）で返す。
 */
class ZoomSelectImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** 囲んだ範囲が変わったとき（指を動かしている間も呼ばれる）。 */
    var onSelectionChanged: ((ScanRegion?) -> Unit)? = null

    var boxColor: Int = 0xFFFF2E93.toInt()
        set(value) {
            field = value
            boxPaint.color = value
            fillPaint.color = (value and 0x00FFFFFF) or 0x44000000
            invalidate()
        }

    private var bitmap: Bitmap? = null
    private val matrix = Matrix()
    private val inverse = Matrix()
    private var baseScale = 1f
    private val maxZoom = 12f

    /** 囲んだ範囲（元の画像の座標）。 */
    private var selection: RectF? = null
    private var dragStart: FloatArray? = null
    private var multiTouch = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = boxColor
    }
    private val fillPaint = Paint().apply { color = 0x44FF2E93 }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val current = currentScale()
            val target = (current * detector.scaleFactor).coerceIn(baseScale, baseScale * maxZoom)
            val factor = target / current
            matrix.postScale(factor, factor, detector.focusX, detector.focusY)
            clampMatrix()
            invalidate()
            return true
        }
    })

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            resetZoom()
            return true
        }
    })

    fun setImage(bmp: Bitmap?) {
        bitmap = bmp
        selection = null
        onSelectionChanged?.invoke(null)
        resetZoom()
    }

    fun getImage(): Bitmap? = bitmap

    fun clearSelection() {
        selection = null
        onSelectionChanged?.invoke(null)
        invalidate()
    }

    /** 囲んだ範囲（元の画像の座標）。囲んでいなければ null。 */
    fun getSelection(): ScanRegion? {
        val bmp = bitmap ?: return null
        val r = selection ?: return null
        val x1 = r.left.roundToInt().coerceIn(0, bmp.width - 1)
        val y1 = r.top.roundToInt().coerceIn(0, bmp.height - 1)
        val x2 = r.right.roundToInt().coerceIn(x1 + 1, bmp.width)
        val y2 = r.bottom.roundToInt().coerceIn(y1 + 1, bmp.height)
        return ScanRegion(x1, y1, x2 - x1, y2 - y1)
    }

    fun resetZoom() {
        val bmp = bitmap
        matrix.reset()
        if (bmp != null && width > 0 && height > 0) {
            baseScale = min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            matrix.postScale(baseScale, baseScale)
            matrix.postTranslate((width - bmp.width * baseScale) / 2f, (height - bmp.height * baseScale) / 2f)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetZoom()
    }

    private fun currentScale(): Float {
        val v = FloatArray(9)
        matrix.getValues(v)
        return v[Matrix.MSCALE_X]
    }

    /** 画像が画面の外へ行きすぎないようにする。 */
    private fun clampMatrix() {
        val bmp = bitmap ?: return
        val rect = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        matrix.mapRect(rect)
        var dx = 0f
        var dy = 0f
        if (rect.width() <= width) {
            dx = (width - rect.width()) / 2f - rect.left
        } else {
            if (rect.left > 0) dx = -rect.left
            if (rect.right < width) dx = width - rect.right
        }
        if (rect.height() <= height) {
            dy = (height - rect.height()) / 2f - rect.top
        } else {
            if (rect.top > 0) dy = -rect.top
            if (rect.bottom < height) dy = height - rect.bottom
        }
        matrix.postTranslate(dx, dy)
    }

    private fun toImage(x: Float, y: Float): FloatArray {
        matrix.invert(inverse)
        val p = floatArrayOf(x, y)
        inverse.mapPoints(p)
        val bmp = bitmap
        if (bmp != null) {
            p[0] = p[0].coerceIn(0f, bmp.width.toFloat())
            p[1] = p[1].coerceIn(0f, bmp.height.toFloat())
        }
        return p
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null) return false
        tapDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                dragStart = toImage(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // 2本指になったら囲むのをやめて、拡大・移動にする
                multiTouch = true
                dragStart = null
                lastFocusX = focusX(event)
                lastFocusY = focusY(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (multiTouch && event.pointerCount >= 2) {
                    val fx = focusX(event)
                    val fy = focusY(event)
                    matrix.postTranslate(fx - lastFocusX, fy - lastFocusY)
                    clampMatrix()
                    lastFocusX = fx
                    lastFocusY = fy
                    invalidate()
                } else if (!multiTouch) {
                    updateSelection(event)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 残った指の位置から移動を続ける
                val up = event.actionIndex
                var sx = 0f
                var sy = 0f
                var n = 0
                for (i in 0 until event.pointerCount) {
                    if (i == up) continue
                    sx += event.getX(i); sy += event.getY(i); n++
                }
                if (n > 0) {
                    lastFocusX = sx / n
                    lastFocusY = sy / n
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!multiTouch) updateSelection(event)
                dragStart = null
            }
            MotionEvent.ACTION_CANCEL -> dragStart = null
        }
        return true
    }

    private fun focusX(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getX(i)
        return s / e.pointerCount
    }

    private fun focusY(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getY(i)
        return s / e.pointerCount
    }

    private fun updateSelection(event: MotionEvent) {
        val start = dragStart ?: return
        val p = toImage(event.x, event.y)
        // ほとんど動かしていない（ただのタップ）なら範囲は変えない
        if (kotlin.math.abs(p[0] - start[0]) < 1f && kotlin.math.abs(p[1] - start[1]) < 1f) return
        selection = RectF(min(start[0], p[0]), min(start[1], p[1]), max(start[0], p[0]), max(start[1], p[1]))
        onSelectionChanged?.invoke(getSelection())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(0x22, 0x22, 0x22))
        val bmp = bitmap ?: return
        canvas.drawBitmap(bmp, matrix, bitmapPaint)
        selection?.let {
            val r = RectF(it)
            matrix.mapRect(r)
            canvas.drawRect(r, fillPaint)
            canvas.drawRect(r, boxPaint)
        }
    }
}
