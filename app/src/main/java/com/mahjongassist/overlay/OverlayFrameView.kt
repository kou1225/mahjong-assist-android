package com.mahjongassist.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/**
 * ⑤ ゲーム画面上に色分け枠（赤＝切る牌／青＝ポン／緑＝チー／ピンク＝カン）を描く透明View。
 */
class OverlayFrameView(context: Context) : android.view.View(context) {
    data class ColoredRect(val rect: Rect, val color: Int)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 9f
    }

    @Volatile
    private var items: List<ColoredRect> = emptyList()

    fun setRects(newItems: List<ColoredRect>) {
        items = newItems
        postInvalidate()
    }

    fun clear() {
        items = emptyList()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = 4
        for (item in items) {
            paint.color = item.color
            canvas.drawRect(
                (item.rect.left - pad).toFloat(),
                (item.rect.top - pad).toFloat(),
                (item.rect.right + pad).toFloat(),
                (item.rect.bottom + pad).toFloat(),
                paint,
            )
        }
    }
}
