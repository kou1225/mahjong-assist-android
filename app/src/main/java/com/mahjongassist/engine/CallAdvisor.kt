package com.mahjongassist.engine

import android.graphics.Bitmap
import com.mahjongassist.model.Tiles
import com.mahjongassist.vision.TemplateMatcher
import java.io.File

data class CallButtonsDetected(
    val hasPon: Boolean = false,
    val hasChi: Boolean = false,
    val hasKan: Boolean = false,
    val hasRiichi: Boolean = false,
    val hasRon: Boolean = false,
) {
    val anyDetected: Boolean
        get() = hasPon || hasChi || hasKan || hasRiichi || hasRon
}

data class AnkanOption(
    val tileIndex34: Int,
    val isRecommended: Boolean,
    val reason: String,
)

data class CallOption(
    val callType: String, // "pon" or "chi"
    val targetIndex34: Int,
    val useIndices34: Pair<Int, Int>,
    val discardIndex34: Int,
    val shantenAfter: Int,
    val ukeireCount: Int,
    val reason: String,
    val isConditional: Boolean,
)

data class CallAnalysis(
    val currentShanten: Int,
    val isClosed: Boolean,
    val ponOptions: List<CallOption>,
    val chiOptions: List<CallOption>,
    val errorMessage: String? = null,
    val winningTiles: List<Int> = emptyList(),
)

/**
 * ④-B 鳴き（ポン・チー・カン）の目安計算と5種ボタン検知（v10 同等）。
 */
object CallAdvisor {
    val CALL_HAND_COUNTS = setOf(4, 7, 10, 13)
    const val BUTTON_PON_CODE = "btn_pon"
    const val BUTTON_CHI_CODE = "btn_chi"
    const val BUTTON_KAN_CODE = "btn_kan"
    const val BUTTON_RIICHI_CODE = "btn_riichi"
    const val BUTTON_RON_CODE = "btn_ron"

    val CALL_BUTTON_ITEMS: List<Pair<String, String>> = listOf(
        BUTTON_PON_CODE to "【鳴きボタン】ポン",
        BUTTON_CHI_CODE to "【鳴きボタン】チー",
        BUTTON_KAN_CODE to "【鳴きボタン】カン",
        BUTTON_RIICHI_CODE to "【ボタン】リーチ",
        BUTTON_RON_CODE to "【ボタン】ロン",
    )

    private fun isFlush(counts34: IntArray): Boolean =
        (0 until 27).filter { counts34[it] > 0 }.map { it / 9 }.toSet().size == 1

    private fun findDragonTriplet(after34: IntArray): Int? =
        Tiles.DRAGON_INDICES.firstOrNull { after34[it] >= 3 }

    private fun classifyYakuReason(
        callType: String,
        targetIdx: Int,
        meldIndices: Triple<Int, Int, Int>,
        after34: IntArray,
        isClosed: Boolean,
        shantenAfter: Int,
    ): Pair<String, Boolean>? {
        val combined = after34.copyOf()
        combined[meldIndices.first]++
        combined[meldIndices.second]++
        combined[meldIndices.third]++

        if (callType == "pon" && targetIdx in Tiles.DRAGON_INDICES) {
            return if (shantenAfter <= 2) "役牌（${Tiles.shortLabel(targetIdx)}）で役確定" to false else null
        }
        if (shantenAfter > 1) return null
        val dragon = findDragonTriplet(after34)
        if (dragon != null) return "役牌（${Tiles.shortLabel(dragon)}）あり" to false
        if (isFlush(combined)) return "染め手（ホンイツ／チンイツ）" to false
        if (DiscardCalculator.isAllTanyao(combined)) return "タンヤオ（喰いタンありなら役あり）" to true
        if (callType == "pon" && targetIdx in Tiles.WIND_INDICES) return "場風・自風のときだけ役あり" to true
        if (!isClosed) return "すでに役があるなら" to true
        return null
    }

    private fun chiPatterns(targetIdx: Int): List<Pair<Pair<Int, Int>, Set<Int>>> {
        if (targetIdx >= 27) return emptyList()
        val suit = targetIdx / 9
        val rank = targetIdx % 9
        val patterns = mutableListOf<Pair<Pair<Int, Int>, Set<Int>>>()
        if (rank >= 2) {
            val forbid = mutableSetOf(targetIdx)
            if (rank >= 3) forbid.add(suit * 9 + rank - 3)
            patterns.add((suit * 9 + rank - 2 to suit * 9 + rank - 1) to forbid)
        }
        if (rank in 1..7) {
            patterns.add((suit * 9 + rank - 1 to suit * 9 + rank + 1) to setOf(targetIdx))
        }
        if (rank <= 6) {
            val forbid = mutableSetOf(targetIdx)
            if (rank <= 5) forbid.add(suit * 9 + rank + 3)
            patterns.add((suit * 9 + rank + 1 to suit * 9 + rank + 2) to forbid)
        }
        return patterns
    }

    private fun bestDiscardAfterCall(
        afterCall34: IntArray,
        used34: IntArray,
        forbidden: Set<Int>,
        currentShanten: Int,
        countBeforeCall: Int,
        effectiveTarget: TargetYaku,
        honitsuSuit: Int?,
    ): Triple<Int, Int, Int>? {
        val afterCount = countBeforeCall - 3
        var bestKey: List<Int>? = null
        var bestResult: Triple<Int, Int, Int>? = null

        for (dIdx in 0 until 34) {
            if (afterCall34[dIdx] <= 0 || dIdx in forbidden) continue
            val rem34 = afterCall34.copyOf()
            rem34[dIdx]--

            val shantenAfter: Int
            val ukeire: Int
            val key: List<Int>
            when (effectiveTarget) {
                TargetYaku.TOITOI -> {
                    shantenAfter = ShantenCalculator.calculateToitoiShanten(rem34, afterCount)
                    if (shantenAfter >= currentShanten || shantenAfter > 2) continue
                    var u = 0
                    for (draw in 0 until 34) {
                        val left = 4 - used34[draw]
                        if (left <= 0) continue
                        rem34[draw]++
                        if (ShantenCalculator.calculateToitoiShanten(rem34, afterCount + 1) < shantenAfter) u += left
                        rem34[draw]--
                    }
                    ukeire = u
                    key = listOf(shantenAfter, -ukeire, DiscardCalculator.tieBreakPriority34(dIdx), dIdx)
                }
                TargetYaku.TANYAO -> {
                    val nonTanyao = DiscardCalculator.terminalOrHonorCount(rem34)
                    if (nonTanyao > 1) continue
                    shantenAfter = ShantenCalculator.calculateShanten(rem34, false, false)
                    if (shantenAfter >= currentShanten || shantenAfter > 2) continue
                    var u = 0
                    for (draw in 0 until 34) {
                        if (Tiles.isYaochuu34(draw)) continue
                        val left = 4 - used34[draw]
                        if (left <= 0) continue
                        rem34[draw]++
                        if (ShantenCalculator.calculateShanten(rem34, false, false) < shantenAfter) u += left
                        rem34[draw]--
                    }
                    ukeire = u
                    key = listOf(shantenAfter, nonTanyao, -ukeire, DiscardCalculator.tieBreakPriority34(dIdx), dIdx)
                }
                TargetYaku.HONITSU -> {
                    val offSuit = DiscardCalculator.offSuitCount(rem34, honitsuSuit)
                    if (offSuit > 1) continue
                    shantenAfter = ShantenCalculator.calculateShanten(rem34, false, false)
                    if (shantenAfter >= currentShanten || shantenAfter > 2) continue
                    var u = 0
                    for (draw in 0 until 34) {
                        if (draw < 27 && honitsuSuit != null && draw / 9 != honitsuSuit) continue
                        val left = 4 - used34[draw]
                        if (left <= 0) continue
                        rem34[draw]++
                        if (ShantenCalculator.calculateShanten(rem34, false, false) < shantenAfter) u += left
                        rem34[draw]--
                    }
                    ukeire = u
                    key = listOf(offSuit, shantenAfter, -ukeire, DiscardCalculator.tieBreakPriority34(dIdx), dIdx)
                }
                else -> {
                    shantenAfter = ShantenCalculator.calculateShanten(rem34, false, false)
                    if (shantenAfter >= currentShanten) continue
                    var u = 0
                    for (draw in 0 until 34) {
                        val left = 4 - used34[draw]
                        if (left <= 0) continue
                        rem34[draw]++
                        if (ShantenCalculator.calculateShanten(rem34, false, false) < shantenAfter) u += left
                        rem34[draw]--
                    }
                    ukeire = u
                    key = listOf(shantenAfter, -ukeire, DiscardCalculator.tieBreakPriority34(dIdx), dIdx)
                }
            }

            if (bestKey == null || compareIntLists(key, bestKey) < 0) {
                bestKey = key
                bestResult = Triple(dIdx, shantenAfter, ukeire)
            }
        }
        return bestResult
    }

    private fun compareIntLists(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return a.size.compareTo(b.size)
    }

    private fun sortCallOptions(list: MutableList<CallOption>) {
        list.sortWith(compareBy({ if (it.isConditional) 1 else 0 }, { it.shantenAfter }, { -it.ukeireCount }, { it.targetIndex34 }))
    }

    fun analyzeCalls(
        handCodes: List<String>,
        targetYaku: TargetYaku = TargetYaku.AUTO,
    ): CallAnalysis {
        val count = handCodes.size
        if (count !in CALL_HAND_COUNTS) {
            return CallAnalysis(0, count >= 13, emptyList(), emptyList(),
                errorMessage = "鳴きの目安は手牌が13・10・7・4枚のときに計算します（今は ${count} 枚です）。")
        }
        val original34 = try {
            Tiles.codesTo34Array(handCodes)
        } catch (e: IllegalArgumentException) {
            return CallAnalysis(0, count == 13, emptyList(), emptyList(), errorMessage = "手牌の内容に問題があります：${e.message}")
        }
        if (original34.any { it > 4 }) {
            return CallAnalysis(0, count == 13, emptyList(), emptyList(), errorMessage = "同じ種類の牌が5枚以上になっています。")
        }

        val isClosed = count == 13
        val effectiveTarget = if (!isClosed && targetYaku in setOf(TargetYaku.RIICHI, TargetYaku.CHIITOI, TargetYaku.KOKUSHI)) {
            TargetYaku.AUTO
        } else {
            targetYaku
        }

        // v19：狙う役に関係なく、手牌がふつうの形でテンパイなら鳴きは案内しない（鳴きが来ても無視して上がりを待つ）。
        // 例：狙う役をトイトイ・七対子などにしていて、その形ではテンパイでなくても、ふつうの形でテンパイなら鳴かない。
        val generalShanten = ShantenCalculator.calculateShanten(original34, isClosed, isClosed)
        val generalTenpai: CallAnalysis? = if (generalShanten <= 0) {
            val waits = mutableListOf<Int>()
            for (w in 0 until 34) {
                if (original34[w] >= 4) continue
                val t = original34.copyOf(); t[w]++
                if (ShantenCalculator.calculateShanten(t, isClosed, isClosed) == -1) waits.add(w)
            }
            CallAnalysis(generalShanten, isClosed, emptyList(), emptyList(), winningTiles = waits)
        } else null

        if (effectiveTarget in setOf(TargetYaku.RIICHI, TargetYaku.CHIITOI, TargetYaku.KOKUSHI)) {
            val shFn: (IntArray) -> Int = when (effectiveTarget) {
                TargetYaku.CHIITOI -> { arr -> ShantenCalculator.calculateChiitoitsuShanten(arr) }
                TargetYaku.KOKUSHI -> { arr -> ShantenCalculator.calculateKokushiShanten(arr) }
                else -> { arr -> ShantenCalculator.calculateShanten(arr, true, true) }
            }
            val currentShanten = shFn(original34)
            if (currentShanten > 0 && generalTenpai != null) return generalTenpai
            val waits = mutableListOf<Int>()
            if (currentShanten <= 0) {
                for (w in 0 until 34) {
                    if (original34[w] >= 4) continue
                    val t = original34.copyOf(); t[w]++
                    if (shFn(t) == -1) waits.add(w)
                }
            }
            return CallAnalysis(currentShanten, isClosed, emptyList(), emptyList(), winningTiles = waits)
        }

        val currentShanten = when (effectiveTarget) {
            TargetYaku.TOITOI -> ShantenCalculator.calculateToitoiShanten(original34, count)
            TargetYaku.YAKUHAI -> ShantenCalculator.calculateShanten(original34, false, false)
            TargetYaku.TANYAO, TargetYaku.HONITSU -> ShantenCalculator.calculateShanten(original34, isClosed, false)
            else -> ShantenCalculator.calculateShanten(original34, isClosed, isClosed)
        }

        if (currentShanten > 0 && generalTenpai != null) return generalTenpai

        if (currentShanten <= 0) {
            val waits = mutableListOf<Int>()
            for (w in 0 until 34) {
                if (original34[w] >= 4) continue
                val t = original34.copyOf(); t[w]++
                val sh = if (effectiveTarget == TargetYaku.TOITOI) {
                    ShantenCalculator.calculateToitoiShanten(t, count + 1)
                } else {
                    ShantenCalculator.calculateShanten(
                        t,
                        useChiitoitsu = isClosed && effectiveTarget != TargetYaku.YAKUHAI,
                        useKokushi = isClosed && effectiveTarget == TargetYaku.AUTO,
                    )
                }
                if (sh == -1) waits.add(w)
            }
            return CallAnalysis(currentShanten, isClosed, emptyList(), emptyList(), winningTiles = waits)
        }

        val honitsuSuit = if (effectiveTarget == TargetYaku.HONITSU) DiscardCalculator.dominantSuit(original34).first else null
        val ponOptions = mutableListOf<CallOption>()
        val chiBest = HashMap<Int, CallOption>()

        for (tIdx in 0 until 34) {
            if (original34[tIdx] !in 2..3) continue
            if (effectiveTarget == TargetYaku.TANYAO && Tiles.isYaochuu34(tIdx)) continue
            if (effectiveTarget == TargetYaku.HONITSU && tIdx < 27 && (honitsuSuit == null || tIdx / 9 != honitsuSuit)) continue

            val afterCall = original34.copyOf(); afterCall[tIdx] -= 2
            val used = original34.copyOf(); used[tIdx]++
            val bestD = bestDiscardAfterCall(afterCall, used, setOf(tIdx), currentShanten, count, effectiveTarget, honitsuSuit) ?: continue
            val (dIdx, shAfter, ukeire) = bestD

            val (reason, cond) = when (effectiveTarget) {
                TargetYaku.TOITOI -> "トイトイ狙い（指定中）" to false
                TargetYaku.TANYAO -> "タンヤオ狙い（指定中・喰いタンありなら）" to true
                TargetYaku.HONITSU -> "染め手狙い（指定中）" to false
                else -> {
                    val afterDisc = afterCall.copyOf(); afterDisc[dIdx]--
                    if (effectiveTarget == TargetYaku.YAKUHAI && tIdx in Tiles.DRAGON_INDICES && shAfter <= 3) {
                        "役牌（${Tiles.shortLabel(tIdx)}）狙い（指定中）" to false
                    } else {
                        classifyYakuReason("pon", tIdx, Triple(tIdx, tIdx, tIdx), afterDisc, isClosed, shAfter) ?: continue
                    }
                }
            }
            ponOptions.add(CallOption("pon", tIdx, tIdx to tIdx, dIdx, shAfter, ukeire, reason, cond))
        }

        if (effectiveTarget != TargetYaku.TOITOI) {
            for (tIdx in 0 until 27) {
                if (original34[tIdx] >= 4) continue
                if (effectiveTarget == TargetYaku.TANYAO && Tiles.isYaochuu34(tIdx)) continue
                if (effectiveTarget == TargetYaku.HONITSU && (honitsuSuit == null || tIdx / 9 != honitsuSuit)) continue
                for ((pair, forbid) in chiPatterns(tIdx)) {
                    val (u1, u2) = pair
                    if (original34[u1] <= 0 || original34[u2] <= 0) continue
                    if (effectiveTarget == TargetYaku.TANYAO && (Tiles.isYaochuu34(u1) || Tiles.isYaochuu34(u2))) continue

                    val afterCall = original34.copyOf(); afterCall[u1]--; afterCall[u2]--
                    val used = original34.copyOf(); used[tIdx]++
                    val bestD = bestDiscardAfterCall(afterCall, used, forbid, currentShanten, count, effectiveTarget, honitsuSuit) ?: continue
                    val (dIdx, shAfter, ukeire) = bestD

                    val (reason, cond) = when (effectiveTarget) {
                        TargetYaku.TANYAO -> "タンヤオ狙い（指定中・喰いタンありなら）" to true
                        TargetYaku.HONITSU -> "染め手狙い（指定中）" to false
                        else -> {
                            val afterDisc = afterCall.copyOf(); afterDisc[dIdx]--
                            classifyYakuReason("chi", tIdx, Triple(tIdx, u1, u2), afterDisc, isClosed, shAfter) ?: continue
                        }
                    }
                    val opt = CallOption("chi", tIdx, pair, dIdx, shAfter, ukeire, reason, cond)
                    val prev = chiBest[tIdx]
                    if (prev == null || compareCallOpt(opt, prev) < 0) chiBest[tIdx] = opt
                }
            }
        }

        sortCallOptions(ponOptions)
        val chiOptions = chiBest.values.toMutableList()
        sortCallOptions(chiOptions)
        return CallAnalysis(currentShanten, isClosed, ponOptions, chiOptions)
    }

    private fun compareCallOpt(a: CallOption, b: CallOption): Int {
        val c1 = (if (a.isConditional) 1 else 0).compareTo(if (b.isConditional) 1 else 0)
        if (c1 != 0) return c1
        val c2 = a.shantenAfter.compareTo(b.shantenAfter)
        if (c2 != 0) return c2
        val c3 = (-a.ukeireCount).compareTo(-b.ukeireCount)
        if (c3 != 0) return c3
        return a.targetIndex34.compareTo(b.targetIndex34)
    }

    fun analyzeAnkan(handCodes: List<String>): List<AnkanOption> {
        val count = handCodes.size
        if (count !in setOf(5, 8, 11, 14)) return emptyList()
        val counts34 = try {
            Tiles.codesTo34Array(handCodes)
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        if (counts34.any { it > 4 }) return emptyList()
        val quads = (0 until 34).filter { counts34[it] == 4 }
        if (quads.isEmpty()) return emptyList()

        val isClosed = count == 14
        var bestNoKan = 99
        for (dIdx in 0 until 34) {
            if (counts34[dIdx] <= 0) continue
            val after = counts34.copyOf(); after[dIdx]--
            val sh = ShantenCalculator.calculateShanten(after, isClosed, isClosed)
            if (sh < bestNoKan) bestNoKan = sh
        }

        return quads.map { idx ->
            val rem = counts34.copyOf(); rem[idx] = 0
            val shKan = ShantenCalculator.calculateShanten(rem, false, false)
            when {
                shKan > bestNoKan -> AnkanOption(idx, false, "カンすると形が崩れるため、そのまま切るのがおすすめ")
                shKan <= 1 -> AnkanOption(
                    idx,
                    true,
                    if (shKan == 0) "テンパイ維持でカンOK（もう1枚引ける）" else "形を崩さずカンOK（もう1枚引ける）",
                )
                else -> AnkanOption(idx, false, "まだ上がりが遠いため、カンしないのが安全（相手のドラが増える）")
            }
        }.sortedWith(compareBy({ if (it.isRecommended) 0 else 1 }, { it.tileIndex34 }))
    }

    fun hasRegisteredCallButtons(templatesDir: File): Boolean =
        CALL_BUTTON_ITEMS.any { (code, _) -> File(templatesDir, "$code.png").isFile }

    fun detectCallButtons(
        screen: Bitmap,
        templatesDir: File,
        threshold: Float = 0.80f,
    ): CallButtonsDetected {
        if (!templatesDir.exists()) return CallButtonsDetected()
        val halfScreen = if (screen.width >= 64 && screen.height >= 64) {
            Bitmap.createScaledBitmap(screen, (screen.width / 2).coerceAtLeast(1), (screen.height / 2).coerceAtLeast(1), true)
        } else {
            null
        }
        val flags = HashMap<String, Boolean>()
        for ((code, _) in CALL_BUTTON_ITEMS) {
            val file = File(templatesDir, "$code.png")
            if (!file.isFile) continue
            val tpl = TemplateMatcher.loadBitmapCached(file) ?: continue
            val hit = if (halfScreen != null && minOf(tpl.width, tpl.height) >= 32) {
                val halfTpl = Bitmap.createScaledBitmap(tpl, (tpl.width / 2).coerceAtLeast(1), (tpl.height / 2).coerceAtLeast(1), true)
                val rough = TemplateMatcher.matchMaxScore(halfScreen, halfTpl)
                when {
                    rough >= threshold -> true
                    rough < threshold - 0.12f -> false
                    else -> TemplateMatcher.matchMaxScore(screen, tpl) >= threshold
                }
            } else {
                TemplateMatcher.matchMaxScore(screen, tpl) >= threshold
            }
            flags[code] = hit
        }
        return CallButtonsDetected(
            hasPon = flags[BUTTON_PON_CODE] == true,
            hasChi = flags[BUTTON_CHI_CODE] == true,
            hasKan = flags[BUTTON_KAN_CODE] == true,
            hasRiichi = flags[BUTTON_RIICHI_CODE] == true,
            hasRon = flags[BUTTON_RON_CODE] == true,
        )
    }
}
