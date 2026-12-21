package com.mahjongassist.model

/**
 * 麻雀牌（34種＋赤ドラ3種＝計37種）の定義と変換ヘルパー。
 */
data class TileInfo(
    val code: String,
    val label: String,
    val index34: Int,
    val isRed: Boolean,
)

object Tiles {
    const val EXCLUDE_LABEL = "（除外する）"

    val ALL_TILES: List<TileInfo> = listOf(
        // 萬子（マンズ）
        TileInfo("1m", "一萬（1マン）", 0, false),
        TileInfo("2m", "二萬（2マン）", 1, false),
        TileInfo("3m", "三萬（3マン）", 2, false),
        TileInfo("4m", "四萬（4マン）", 3, false),
        TileInfo("5m", "五萬（5マン）", 4, false),
        TileInfo("0m", "赤五萬（赤5マン）", 4, true),
        TileInfo("6m", "六萬（6マン）", 5, false),
        TileInfo("7m", "七萬（7マン）", 6, false),
        TileInfo("8m", "八萬（8マン）", 7, false),
        TileInfo("9m", "九萬（9マン）", 8, false),
        // 筒子（ピンズ）
        TileInfo("1p", "一筒（1ピン）", 9, false),
        TileInfo("2p", "二筒（2ピン）", 10, false),
        TileInfo("3p", "三筒（3ピン）", 11, false),
        TileInfo("4p", "四筒（4ピン）", 12, false),
        TileInfo("5p", "五筒（5ピン）", 13, false),
        TileInfo("0p", "赤五筒（赤5ピン）", 13, true),
        TileInfo("6p", "六筒（6ピン）", 14, false),
        TileInfo("7p", "七筒（7ピン）", 15, false),
        TileInfo("8p", "八筒（8ピン）", 16, false),
        TileInfo("9p", "九筒（9ピン）", 17, false),
        // 索子（ソウズ）
        TileInfo("1s", "一索（1ソウ）", 18, false),
        TileInfo("2s", "二索（2ソウ）", 19, false),
        TileInfo("3s", "三索（3ソウ）", 20, false),
        TileInfo("4s", "四索（4ソウ）", 21, false),
        TileInfo("5s", "五索（5ソウ）", 22, false),
        TileInfo("0s", "赤五索（赤5ソウ）", 22, true),
        TileInfo("6s", "六索（6ソウ）", 23, false),
        TileInfo("7s", "七索（7ソウ）", 24, false),
        TileInfo("8s", "八索（8ソウ）", 25, false),
        TileInfo("9s", "九索（9ソウ）", 26, false),
        // 字牌（風牌・三元牌）
        TileInfo("1z", "東（トン）", 27, false),
        TileInfo("2z", "南（ナン）", 28, false),
        TileInfo("3z", "西（シャー）", 29, false),
        TileInfo("4z", "北（ペー）", 30, false),
        TileInfo("5z", "白", 31, false),
        TileInfo("6z", "發（ハツ）", 32, false),
        TileInfo("7z", "中（チュン）", 33, false),
    )

    val TILE_BY_CODE: Map<String, TileInfo> = ALL_TILES.associateBy { it.code }
    val TILE_BY_LABEL: Map<String, TileInfo> = ALL_TILES.associateBy { it.label }
    val LABEL_BY_INDEX34: Map<Int, String> = ALL_TILES.filter { !it.isRed }.associate { it.index34 to it.label }

    val RED_FIVE_PAIRS: Map<String, String> = mapOf(
        "0m" to "5m", "5m" to "0m",
        "0p" to "5p", "5p" to "0p",
        "0s" to "5s", "5s" to "0s",
    )

    val DRAGON_INDICES: IntArray = intArrayOf(31, 32, 33)
    val WIND_INDICES: IntArray = intArrayOf(27, 28, 29, 30)
    val YAOCHUU_INDICES: IntArray = intArrayOf(0, 8, 9, 17, 18, 26, 27, 28, 29, 30, 31, 32, 33)

    fun isYaochuu34(idx34: Int): Boolean = idx34 >= 27 || (idx34 % 9) == 0 || (idx34 % 9) == 8

    fun codeToLabel(code: String): String = TILE_BY_CODE[code]?.label ?: code

    fun index34ToLabel(idx34: Int): String = LABEL_BY_INDEX34[idx34] ?: "?"

    fun shortLabel(idx34: Int): String = index34ToLabel(idx34).substringBefore("（")

    fun shortCodeLabel(code: String): String = codeToLabel(code).substringBefore("（")

    fun codesTo34Array(codes: List<String>): IntArray {
        val counts = IntArray(34)
        for (code in codes) {
            val tile = TILE_BY_CODE[code]
                ?: throw IllegalArgumentException("知らない牌コードです: $code")
            counts[tile.index34]++
        }
        return counts
    }
}
