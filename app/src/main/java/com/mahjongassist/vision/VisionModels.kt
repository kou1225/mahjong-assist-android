package com.mahjongassist.vision

data class DetectedTile(
    val code: String,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val score: Float,
)

data class ScanRegion(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

data class HandReading(
    val tiles: List<DetectedTile>,
    val scale: Float = 1.0f,
    val sideTiles: Int = 0,
    val otherTiles: Int = 0,
    val allFound: List<DetectedTile> = emptyList(),
)

enum class ReadingMode(val code: String, val label: String) {
    HYBRID("hybrid", "ハイブリッド（AI＋登録画像）"),
    AI("ai", "AIで読む（登録なし）"),
    TEMPLATE("template", "登録した画像で読む");
}
