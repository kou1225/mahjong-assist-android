package com.mahjongassist.engine

import com.mahjongassist.model.Tiles
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

enum class TargetYaku(val code: String, val label: String) {
    AUTO("auto", "おまかせ（いちばん勝ちやすい手）"),
    RIICHI("riichi", "リーチ（鳴かずに早く上がる）"),
    TANYAO("tanyao", "タンヤオ（2〜8の数字だけ）"),
    YAKUHAI("yakuhai", "役牌（白・發・中）"),
    CHIITOI("chiitoi", "チートイツ（同じ牌2枚を7組）"),
    HONITSU("honitsu", "ホンイツ・チンイツ（1色あつめ）"),
    TOITOI("toitoi", "トイトイ（同じ牌3枚を4組）"),
    KOKUSHI("kokushi", "国士無双（1・9・漢字を全種）");

    companion object {
        fun fromCode(code: String): TargetYaku = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

data class DiscardCandidate(
    val handSlotIndex: Int,
    val tileCode: String,
    val shantenAfter: Int,
    val ukeireCount: Int,
    val usefulTileIndices: List<Int>,
)

data class DiscardAnalysis(
    val currentShanten: Int,
    val isAgari: Boolean,
    val bestCandidate: DiscardCandidate?,
    val candidates: List<DiscardCandidate>,
    val errorMessage: String? = null,
    val adviceHeadline: String = "",
    val strategyNote: String = "",
)

/**
 * ④-A 切る牌の計算（v10 同等：8種狙い役・テンパイ期待値・1向聴2手先読み・初心者案内）。
 */
object DiscardCalculator {
    val VALID_HAND_COUNTS = setOf(2, 5, 8, 11, 14)
    private val DRAGON_NAMES = mapOf(31 to "白", 32 to "發", 33 to "中")
    private val SUIT_NAMES = mapOf(0 to "萬子（マンズ）", 1 to "筒子（ピンズ）", 2 to "索子（ソウズ）")

    fun tieBreakPriority(tileCode: String): Int {
        val num = tileCode[0]
        val suit = tileCode[1]
        if (suit == 'z') return if (num in '1'..'4') 0 else 1
        if (num == '1' || num == '9') return 2
        if (num == '2' || num == '8') return 3
        return 4
    }

    fun tieBreakPriority34(idx34: Int): Int {
        if (idx34 in 27..30) return 0
        if (idx34 in 31..33) return 1
        val rank = idx34 % 9
        if (rank == 0 || rank == 8) return 2
        if (rank == 1 || rank == 7) return 3
        return 4
    }

    fun isAllTanyao(counts34: IntArray): Boolean {
        for (idx in 0 until 34) {
            if (counts34[idx] > 0 && Tiles.isYaochuu34(idx)) return false
        }
        return true
    }

    fun terminalOrHonorCount(counts34: IntArray): Int {
        var total = 0
        for (idx in 0 until 34) {
            if (counts34[idx] > 0 && Tiles.isYaochuu34(idx)) total += counts34[idx]
        }
        return total
    }

    fun dominantSuit(counts34: IntArray): Pair<Int?, Int> {
        val suits = IntArray(3)
        var honors = 0
        for (idx in 0 until 34) {
            val q = counts34[idx]
            if (q <= 0) continue
            if (idx >= 27) honors += q else suits[idx / 9] += q
        }
        var bestSuit = 0
        for (s in 1..2) {
            if (suits[s] > suits[bestSuit]) bestSuit = s
        }
        return (if (suits[bestSuit] > 0) bestSuit else null) to (suits[bestSuit] + honors)
    }

    fun offSuitCount(counts34: IntArray, targetSuit: Int?): Int {
        var total = 0
        for (idx in 0 until 27) {
            val q = counts34[idx]
            if (q <= 0) continue
            if (targetSuit == null || idx / 9 != targetSuit) total += q
        }
        return total
    }

    private fun dragonTier(counts34: IntArray): Int {
        val maxDragon = Tiles.DRAGON_INDICES.maxOf { counts34[it] }
        return when {
            maxDragon >= 3 -> 0
            maxDragon == 2 -> 1
            maxDragon == 1 -> 2
            else -> 3
        }
    }

    private fun openYakuNames(counts34: IntArray): List<String> {
        val names = mutableListOf<String>()
        for (d in Tiles.DRAGON_INDICES) {
            if (counts34[d] >= 3) names.add("${DRAGON_NAMES[d]}の3枚組")
        }
        if (isAllTanyao(counts34)) names.add("タンヤオ（2〜8だけ）")
        val suits = (0 until 27).filter { counts34[it] > 0 }.map { it / 9 }.toSet()
        if (suits.size == 1) names.add("${SUIT_NAMES[suits.first()]}あつめ（1色）")
        if (counts34.sum() >= 5 && counts34.all { it in setOf(0, 2, 3, 4) }) {
            val pairs = counts34.count { it == 2 }
            if (pairs <= 2) names.add("同じ牌を3枚ずつ（トイトイ）")
        }
        return names
    }

    private fun estimateClosedTenpaiValue(
        afterCodes13: List<String>,
        after34: IntArray,
        drawIdx: Int,
    ): Pair<Int, List<String>> {
        val test34 = after34.copyOf()
        test34[drawIdx]++
        val yaku = mutableListOf("リーチ")
        var han = 1
        val redCount = afterCodes13.count { Tiles.TILE_BY_CODE[it]?.isRed == true }
        if (redCount > 0) {
            han += redCount
            yaku.add("赤ドラ")
        }
        if (ShantenCalculator.calculateChiitoitsuShanten(test34) == ShantenCalculator.AGARI_STATE) {
            han += 2
            yaku.add("チートイツ")
        } else if (ShantenCalculator.calculateKokushiShanten(test34) == ShantenCalculator.AGARI_STATE) {
            return 32000 to listOf("国士無双")
        }
        if (isAllTanyao(test34)) {
            han += 1
            yaku.add("タンヤオ")
        }
        for (d in Tiles.DRAGON_INDICES) {
            if (test34[d] >= 3) {
                han += 1
                yaku.add(DRAGON_NAMES[d] ?: "役牌")
            }
        }
        val suits = (0 until 27).filter { test34[it] > 0 }.map { it / 9 }.toSet()
        val hasHonor = (27 until 34).any { test34[it] > 0 }
        if (suits.size == 1 && !hasHonor) {
            han += 6
            yaku.add("チンイツ")
        } else if (suits.size == 1 && hasHonor) {
            han += 3
            yaku.add("ホンイツ")
        }
        val approxPoints = when {
            han >= 8 -> 16000
            han >= 6 -> 12000
            han >= 5 -> 8000
            han == 4 -> 7700
            han == 3 -> 5200
            han == 2 -> 2600
            else -> 1300
        }
        return approxPoints to yaku
    }

    private fun candidateWaitIndices(counts34: IntArray, isClosed: Boolean): Set<Int> {
        val waits = HashSet<Int>(24)
        var yaochuuKinds = 0
        for (idx in 0 until 34) {
            if (counts34[idx] <= 0) continue
            waits.add(idx)
            if (idx < 27) {
                val rank = idx % 9
                if (rank > 0) waits.add(idx - 1)
                if (rank < 8) waits.add(idx + 1)
                if (rank == 0 || rank == 8) yaochuuKinds++
            } else {
                yaochuuKinds++
            }
        }
        if (isClosed && yaochuuKinds >= 11) {
            for (y in Tiles.YAOCHUU_INDICES) waits.add(y)
        }
        return waits
    }

    private fun calcShantenForTarget(
        counts34: IntArray,
        totalTiles: Int,
        isClosed: Boolean,
        target: TargetYaku,
    ): Int = when (target) {
        TargetYaku.CHIITOI -> ShantenCalculator.calculateChiitoitsuShanten(counts34)
        TargetYaku.KOKUSHI -> ShantenCalculator.calculateKokushiShanten(counts34)
        TargetYaku.TOITOI -> ShantenCalculator.calculateToitoiShanten(counts34, totalTiles)
        TargetYaku.YAKUHAI -> ShantenCalculator.calculateShanten(counts34, useChiitoitsu = false, useKokushi = false)
        TargetYaku.TANYAO, TargetYaku.HONITSU ->
            ShantenCalculator.calculateShanten(counts34, useChiitoitsu = isClosed, useKokushi = false)
        TargetYaku.AUTO, TargetYaku.RIICHI ->
            ShantenCalculator.calculateShanten(counts34, useChiitoitsu = isClosed, useKokushi = isClosed)
    }

    private fun twoStepTenpaiQuality(
        after34: IntArray,
        original34: IntArray,
        usefulIndices: List<Int>,
        isClosed: Boolean,
    ): Double {
        var ukeireTotal = 0
        var weightedWaits = 0.0
        for (drawIdx in usefulIndices) {
            val rem = 4 - original34[drawIdx]
            if (rem <= 0) continue
            ukeireTotal += rem
            val temp34 = after34.copyOf()
            temp34[drawIdx]++
            var bestWaits = 0
            for (dIdx in 0 until 34) {
                if (temp34[dIdx] <= 0) continue
                temp34[dIdx]--
                if (ShantenCalculator.calculateShanten(temp34, isClosed, isClosed) == 0) {
                    var waits = 0
                    for (wIdx in candidateWaitIndices(temp34, isClosed)) {
                        val wRem = 4 - temp34[wIdx]
                        if (wRem <= 0) continue
                        temp34[wIdx]++
                        if (ShantenCalculator.calculateShanten(temp34, isClosed, isClosed) == -1) {
                            waits += wRem
                        }
                        temp34[wIdx]--
                    }
                    if (waits > bestWaits) bestWaits = waits
                }
                temp34[dIdx]++
            }
            weightedWaits += rem * bestWaits
        }
        return weightedWaits / ukeireTotal.coerceAtLeast(1)
    }

    private fun handValueBonus(afterCodes13: List<String>, after34: IntArray, isClosed: Boolean): Double {
        var bonus = 0.8 * afterCodes13.count { Tiles.TILE_BY_CODE[it]?.isRed == true }
        for (d in Tiles.DRAGON_INDICES) {
            if (after34[d] >= 3) bonus += 0.7
            else if (after34[d] == 2) bonus += 0.25
        }
        if (!isClosed) {
            if (openYakuNames(after34).isNotEmpty()) bonus += 2.5
            else if (terminalOrHonorCount(after34) == 1) bonus += 0.4
        } else {
            if (isAllTanyao(after34)) bonus += 0.6
            if (dominantSuit(after34).second >= 10) bonus += 0.5
        }
        return bonus
    }

    private fun buildBeginnerGuidance(
        best: DiscardCandidate,
        after34: IntArray,
        isClosed: Boolean,
        bestYakuJa: List<String>,
    ): Pair<String, String> {
        if (best.shantenAfter == 0) {
            return if (isClosed) {
                val note = if (bestYakuJa.isNotEmpty()) {
                    "狙い：リーチ（予想の役：${bestYakuJa.take(4).joinToString("・")}）"
                } else {
                    "狙い：リーチ（あと1枚で上がり！）"
                }
                "切ったらリーチ！" to note
            } else {
                val note = if (bestYakuJa.isNotEmpty()) {
                    "狙い：${bestYakuJa.take(2).joinToString("／")}"
                } else {
                    "狙い：鳴いた役で上がり待ち（※役がないと上がれないので注意）"
                }
                "あと1枚で上がり！" to note
            }
        }
        if (!isClosed) {
            val openNames = openYakuNames(after34)
            return if (openNames.isNotEmpty()) {
                "" to "狙い：${openNames.take(2).joinToString("／")}"
            } else {
                "" to "狙い：鳴いた役をいかして早く上がる"
            }
        }
        val (bestSuit, suitPlusHonor) = dominantSuit(after34)
        if (bestSuit != null && suitPlusHonor >= 10) {
            return "" to "狙い：${SUIT_NAMES[bestSuit]}あつめ（1色）＋リーチ"
        }
        if (isAllTanyao(after34)) return "" to "狙い：2〜8の数字だけ（タンヤオ）＋リーチ"
        for (d in Tiles.DRAGON_INDICES) {
            if (after34[d] >= 2) return "" to "狙い：${DRAGON_NAMES[d]}を3枚そろえる＋リーチ"
        }
        if (after34.count { it >= 2 } >= 4) {
            if (ShantenCalculator.calculateChiitoitsuShanten(after34) <= ShantenCalculator.calculateRegularShanten(after34)) {
                return "" to "狙い：同じ牌2枚を7組（チートイツ）"
            }
        }
        return "" to "狙い：いちばん早くリーチ（ふつうの上がり）"
    }

    fun calculateBestDiscard(
        handCodes: List<String>,
        targetYaku: TargetYaku = TargetYaku.AUTO,
    ): DiscardAnalysis {
        val count = handCodes.size
        if (count !in VALID_HAND_COUNTS) {
            val msg = if ((count + 1) in VALID_HAND_COUNTS) {
                "今の手牌は ${count} 枚です。牌を1枚引いて ${count + 1} 枚になったら計算します。（読み取りもれは「牌を1枚追加」で足せます）"
            } else {
                "今の手牌は ${count} 枚です。手牌が14枚（鳴いている場合は11・8・5・2枚）になるように手で直してください。"
            }
            return DiscardAnalysis(0, false, null, emptyList(), errorMessage = msg)
        }

        val original34 = try {
            Tiles.codesTo34Array(handCodes)
        } catch (e: IllegalArgumentException) {
            return DiscardAnalysis(0, false, null, emptyList(), errorMessage = "手牌の内容に問題があります：${e.message}")
        }
        if (original34.any { it > 4 }) {
            return DiscardAnalysis(0, false, null, emptyList(), errorMessage = "同じ種類の牌が5枚以上になっています。")
        }

        val isClosed = count == 14
        var effectiveTarget = targetYaku
        var fallbackNote = ""
        if (!isClosed && targetYaku in setOf(TargetYaku.RIICHI, TargetYaku.CHIITOI, TargetYaku.KOKUSHI)) {
            effectiveTarget = TargetYaku.AUTO
            fallbackNote = "※鳴いているためこの役は作れません（おまかせで計算中）"
        }

        val currentShanten = calcShantenForTarget(original34, count, isClosed, effectiveTarget)
        if (currentShanten == ShantenCalculator.AGARI_STATE) {
            return DiscardAnalysis(ShantenCalculator.AGARI_STATE, true, null, emptyList())
        }

        val chosenSlotByIdx = LinkedHashMap<Int, Triple<Int, String, Boolean>>()
        handCodes.forEachIndexed { slotIdx, code ->
            val tile = Tiles.TILE_BY_CODE[code] ?: return@forEachIndexed
            val prev = chosenSlotByIdx[tile.index34]
            if (prev == null || (prev.third && !tile.isRed)) {
                chosenSlotByIdx[tile.index34] = Triple(slotIdx, code, tile.isRed)
            }
        }

        val honitsuSuit = if (effectiveTarget == TargetYaku.HONITSU) dominantSuit(original34).first else null
        val candidates = mutableListOf<DiscardCandidate>()
        val after34BySlot = HashMap<Int, IntArray>()

        for ((idx34, slotTriple) in chosenSlotByIdx) {
            val (slotIdx, code, _) = slotTriple
            val after34 = original34.copyOf()
            after34[idx34]--
            after34BySlot[slotIdx] = after34
            val shantenAfter = calcShantenForTarget(after34, count - 1, isClosed, effectiveTarget)

            var ukeire = 0
            val useful = mutableListOf<Int>()
            for (drawIdx in 0 until 34) {
                val rem = 4 - original34[drawIdx]
                if (rem <= 0) continue
                if (effectiveTarget == TargetYaku.TANYAO && Tiles.isYaochuu34(drawIdx)) continue
                if (effectiveTarget == TargetYaku.HONITSU && drawIdx < 27 && honitsuSuit != null && drawIdx / 9 != honitsuSuit) continue
                after34[drawIdx]++
                val shantenDraw = calcShantenForTarget(after34, count, isClosed, effectiveTarget)
                after34[drawIdx]--
                if (shantenDraw < shantenAfter) {
                    ukeire += rem
                    useful.add(drawIdx)
                }
            }
            candidates.add(DiscardCandidate(slotIdx, code, shantenAfter, ukeire, useful))
        }

        if (candidates.isEmpty()) return DiscardAnalysis(currentShanten, false, null, emptyList())
        val minShanten = candidates.minOf { it.shantenAfter }

        if (effectiveTarget == TargetYaku.AUTO || effectiveTarget == TargetYaku.RIICHI) {
            val evalScores = HashMap<Int, Double>()
            val tenpaiYaku = HashMap<Int, List<String>>()
            for (c in candidates) {
                val after34 = after34BySlot[c.handSlotIndex]!!
                val afterCodes = handCodes.filterIndexed { i, _ -> i != c.handSlotIndex }
                if (c.shantenAfter == minShanten) {
                    when (minShanten) {
                        0 -> {
                            var ev = 0.0
                            var bestPts = 0
                            var bestY = emptyList<String>()
                            if (!isClosed) {
                                for (drawIdx in c.usefulTileIndices) {
                                    val rem = 4 - original34[drawIdx]
                                    if (rem <= 0) continue
                                    val t34 = after34.copyOf(); t34[drawIdx]++
                                    val names = openYakuNames(t34)
                                    ev += rem * (if (names.isNotEmpty()) 1.6 else 0.6)
                                    if (names.size > bestY.size) bestY = names
                                }
                            } else {
                                for (drawIdx in c.usefulTileIndices) {
                                    val rem = 4 - original34[drawIdx]
                                    if (rem <= 0) continue
                                    val (pts, yJa) = estimateClosedTenpaiValue(afterCodes, after34, drawIdx)
                                    ev += rem * pts.toDouble().pow(0.60)
                                    if (pts > bestPts || (pts == bestPts && yJa.size > bestY.size)) {
                                        bestPts = pts
                                        bestY = yJa
                                    }
                                }
                            }
                            evalScores[c.handSlotIndex] = ev
                            tenpaiYaku[c.handSlotIndex] = bestY
                        }
                        1 -> {
                            val avgWaits = twoStepTenpaiQuality(after34, original34, c.usefulTileIndices, isClosed)
                            val yBonus = handValueBonus(afterCodes, after34, isClosed)
                            evalScores[c.handSlotIndex] =
                                c.ukeireCount * (1.0 + 0.12 * min(avgWaits, 12.0)) * (1.0 + 0.10 * yBonus)
                        }
                        else -> {
                            val yBonus = handValueBonus(afterCodes, after34, isClosed)
                            evalScores[c.handSlotIndex] = c.ukeireCount * (1.0 + 0.08 * yBonus)
                        }
                    }
                } else {
                    evalScores[c.handSlotIndex] = c.ukeireCount.toDouble()
                }
            }

            candidates.sortWith(
                compareBy<DiscardCandidate>(
                    { it.shantenAfter },
                    { -(((evalScores[it.handSlotIndex] ?: 0.0) * 10000.0).roundToLong()) },
                    { -it.ukeireCount },
                    { if (Tiles.TILE_BY_CODE[it.tileCode]?.isRed == true) 1 else 0 },
                    { tieBreakPriority(it.tileCode) },
                    { it.handSlotIndex },
                )
            )
            val best = candidates.first()
            val yakuJa = tenpaiYaku[best.handSlotIndex].orEmpty()
            var (headline, note) = buildBeginnerGuidance(best, after34BySlot[best.handSlotIndex]!!, isClosed, yakuJa)
            if (effectiveTarget == TargetYaku.RIICHI) {
                note = if (best.shantenAfter == 0 && yakuJa.isNotEmpty()) {
                    "狙い（指定中）：リーチ（予想の役：${yakuJa.take(4).joinToString("・")}）"
                } else {
                    "狙い（指定中）：リーチ（鳴かずに早く上がる）"
                }
            }
            if (fallbackNote.isNotEmpty()) note = "$note　$fallbackNote"
            return DiscardAnalysis(currentShanten, false, best, candidates, adviceHeadline = headline, strategyNote = note)
        }

        val hasAnyDragon = Tiles.DRAGON_INDICES.any { original34[it] > 0 }
        candidates.sortWith(
            compareBy<DiscardCandidate>(
                { c ->
                    val after34 = after34BySlot[c.handSlotIndex]!!
                    when (effectiveTarget) {
                        TargetYaku.TANYAO -> terminalOrHonorCount(after34)
                        TargetYaku.HONITSU -> offSuitCount(after34, honitsuSuit)
                        TargetYaku.YAKUHAI -> if (hasAnyDragon && c.shantenAfter > minShanten + 1) 1 else 0
                        else -> c.shantenAfter
                    }
                },
                { c ->
                    val after34 = after34BySlot[c.handSlotIndex]!!
                    if (effectiveTarget == TargetYaku.YAKUHAI && hasAnyDragon) dragonTier(after34) else c.shantenAfter
                },
                { it.shantenAfter },
                { -it.ukeireCount },
                { c ->
                    val idx34 = Tiles.TILE_BY_CODE[c.tileCode]?.index34 ?: 0
                    if (effectiveTarget == TargetYaku.KOKUSHI && Tiles.isYaochuu34(idx34)) 1 else 0
                },
                { if (Tiles.TILE_BY_CODE[it.tileCode]?.isRed == true) 1 else 0 },
                { tieBreakPriority(it.tileCode) },
                { it.handSlotIndex },
            )
        )
        val best = candidates.first()
        val headline = if (best.shantenAfter == 0) (if (isClosed) "切ったらリーチ！" else "あと1枚で上がり！") else ""
        val note = when {
            effectiveTarget == TargetYaku.HONITSU && honitsuSuit != null ->
                "狙い（指定中）：${SUIT_NAMES[honitsuSuit]}あつめ（ホンイツ・チンイツ）"
            effectiveTarget == TargetYaku.YAKUHAI && !hasAnyDragon ->
                "狙い（指定中）：役牌（白・發・中） ※手牌にまだないため通常効率で計算中"
            else -> "狙い（指定中）：${effectiveTarget.label}"
        }
        return DiscardAnalysis(currentShanten, false, best, candidates, adviceHeadline = headline, strategyNote = note)
    }
}
