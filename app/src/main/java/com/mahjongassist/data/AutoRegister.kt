package com.mahjongassist.data

import android.graphics.Bitmap
import com.mahjongassist.model.Tiles
import com.mahjongassist.vision.DetectedTile
import java.io.File
import java.io.FileOutputStream

/**
 * 牌画像の自動登録ロジック（既存画像は上書きしない安全設計）。
 */
object AutoRegister {
    const val AUTO_REGISTER_MIN_SCORE = 0.78f

    fun saveTileTemplate(templatesDir: File, code: String, bitmap: Bitmap): File {
        templatesDir.mkdirs()
        val out = File(templatesDir, "$code.png")
        FileOutputStream(out).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        return out
    }

    fun cropTile(screen: Bitmap, tile: DetectedTile): Bitmap? {
        val x = tile.x.coerceIn(0, screen.width - 1)
        val y = tile.y.coerceIn(0, screen.height - 1)
        val w = tile.width.coerceIn(0, screen.width - x)
        val h = tile.height.coerceIn(0, screen.height - y)
        if (w < 8 || h < 8) return null
        return Bitmap.createBitmap(screen, x, y, w, h)
    }

    fun autoRegisterFromTiles(
        screen: Bitmap,
        tiles: List<DetectedTile>,
        templatesDir: File,
        minScore: Float = AUTO_REGISTER_MIN_SCORE,
    ): List<String> {
        val saved = mutableListOf<String>()
        for (tile in tiles) {
            if (tile.code !in Tiles.TILE_BY_CODE) continue
            if (tile.score < minScore) continue
            val out = File(templatesDir, "${tile.code}.png")
            if (out.isFile) continue // 登録済みは絶対に上書きしない
            val crop = cropTile(screen, tile) ?: continue
            saveTileTemplate(templatesDir, tile.code, crop)
            saved.add(tile.code)
        }
        return saved
    }
}
