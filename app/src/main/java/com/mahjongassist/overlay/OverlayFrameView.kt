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

    private val loc = IntArray(2)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 枠の座標は「画面全体」の座標。重ね表示の窓が画面の左上からずれていても（切り欠き・ステータスバーなど）
        // 同じ場所に描けるよう、窓の位置の分だけずらす。
        getLocationOnScreen(loc)
        val offX = loc[0].toFloat()
        val offY = loc[1].toFloat()
        val pad = 4
        for (item in items) {
            paint.color = item.color
            canvas.drawRect(
                item.rect.left - pad - offX,
                item.rect.top - pad - offY,
                item.rect.right + pad - offX,
                item.rect.bottom + pad - offY,
                paint,
            )
        }
    }
}
