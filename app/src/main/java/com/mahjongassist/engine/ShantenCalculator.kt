package com.mahjongassist.engine

import com.mahjongassist.model.Tiles
import kotlin.math.min

/**
 * 向聴数計算（MahjongRepository/mahjong の Shanten アルゴリズムを Kotlin へ移植・MIT License）。
 */
object ShantenCalculator {
    const val AGARI_STATE = -1
    const val TENPAI_STATE = 0

    fun calculateShanten(
        tiles34: IntArray,
        useChiitoitsu: Boolean = true,
        useKokushi: Boolean = true,
    ): Int {
        val countOfTiles = tiles34.sum()
        var best = calculateRegularShanten(tiles34)
        if (countOfTiles >= 13) {
            if (useChiitoitsu) {
                best = min(best, calculateChiitoitsuShanten(tiles34))
            }
            if (useKokushi) {
                best = min(best, calculateKokushiShanten(tiles34))
            }
        }
        return best
    }

    fun calculateChiitoitsuShanten(tiles34: IntArray): Int {
        var pairs = 0
        var kinds = 0
        for (qty in tiles34) {
            if (qty >= 2) pairs++
            if (qty >= 1) kinds++
        }
        if (pairs == 7) return AGARI_STATE
        val shortage = if (kinds < 7) 7 - kinds else 0
        return 6 - pairs + shortage
    }

    fun calculateKokushiShanten(tiles34: IntArray): Int {
        var completed = 0
        var terminals = 0
        for (idx in Tiles.YAOCHUU_INDICES) {
            if (tiles34[idx] >= 2) completed++
            if (tiles34[idx] != 0) terminals++
        }
        return 13 - terminals - (if (completed > 0) 1 else 0)
    }

    fun calculateToitoiShanten(tiles34: IntArray, totalHandTiles: Int): Int {
        val completedMelds = ((14 - totalHandTiles) / 3).coerceAtLeast(0)
        var triplets = 0
        var pairs = 0
        for (qty in tiles34) {
            if (qty >= 3) triplets++
            else if (qty == 2) pairs++
        }
        val totalTriplets = min(4, triplets + completedMelds)
        val neededForPair = (5 - totalTriplets).coerceAtLeast(0)
        return 8 - 2 * totalTriplets - min(pairs, neededForPair)
    }

    fun calculateRegularShanten(tiles34: IntArray): Int {
        val total = tiles34.sum()
        require(total <= 14) { "手牌が多すぎます: $total" }
        require(total % 3 != 0) { "不正な枚数です: $total" }
        return RegularShantenSolver(tiles34).calculate(total)
    }

    private class RegularShantenSolver(src: IntArray) {
        private val tiles = src.copyOf()
        private var numberMelds = 0
        private var numberTatsu = 0
        private var numberPairs = 0
        private var numberJidahai = 0
        private var flagFourCopies = 0
        private var flagIsolatedTiles = 0
        private var minShanten = 8

        fun calculate(countOfTiles: Int): Int {
            removeHonorTiles(countOfTiles)
            val initMentsu = (14 - countOfTiles) / 3
            for (i in 0 until 27) {
                if (tiles[i] == 4) {
                    flagFourCopies = flagFourCopies or (1 shl i)
                }
            }
            numberMelds += initMentsu
            run(0)
            return minShanten
        }

        private fun removeHonorTiles(nc: Int) {
            var fourCopies = 0
            var isolated = 0
            for (pos in 0 until 7) {
                val i = 27 + pos
                when (tiles[i]) {
                    4 -> {
                        numberMelds++
                        numberJidahai++
                        fourCopies = fourCopies or (1 shl pos)
                        isolated = isolated or (1 shl pos)
                    }
                    3 -> numberMelds++
                    2 -> numberPairs++
                    1 -> isolated = isolated or (1 shl pos)
                }
            }
            if (numberJidahai > 0 && nc % 3 == 2) {
                numberJidahai--
            }
            if (isolated != 0) {
                flagIsolatedTiles = flagIsolatedTiles or (1 shl 27)
                if ((fourCopies or isolated) == fourCopies) {
                    flagFourCopies = flagFourCopies or (1 shl 27)
                }
            }
        }

        private fun run(startDepth: Int) {
            if (minShanten == AGARI_STATE) return
            var depth = startDepth
            while (depth < 27 && tiles[depth] == 0) {
                depth++
            }
            if (depth >= 27) {
                updateResult()
                return
            }

            val i = depth % 9
            when (tiles[depth]) {
                4 -> {
                    increaseSet(depth)
                    if (i < 7 && tiles[depth + 2] > 0) {
                        if (tiles[depth + 1] > 0) {
                            increaseSyuntsu(depth); run(depth + 1); decreaseSyuntsu(depth)
                        }
                        increaseTatsuSecond(depth); run(depth + 1); decreaseTatsuSecond(depth)
                    }
                    if (i < 8 && tiles[depth + 1] > 0) {
                        increaseTatsuFirst(depth); run(depth + 1); decreaseTatsuFirst(depth)
                    }
                    increaseIsolatedTile(depth); run(depth + 1); decreaseIsolatedTile(depth)
                    decreaseSet(depth)

                    increasePair(depth)
                    if (i < 7 && tiles[depth + 2] > 0) {
                        if (tiles[depth + 1] > 0) {
                            increaseSyuntsu(depth); run(depth); decreaseSyuntsu(depth)
                        }
                        increaseTatsuSecond(depth); run(depth + 1); decreaseTatsuSecond(depth)
                    }
                    if (i < 8 && tiles[depth + 1] > 0) {
                        increaseTatsuFirst(depth); run(depth + 1); decreaseTatsuFirst(depth)
                    }
                    decreasePair(depth)
                }

                3 -> {
                    increaseSet(depth); run(depth + 1); decreaseSet(depth)
                    increasePair(depth)
                    if (i < 7 && tiles[depth + 1] > 0 && tiles[depth + 2] > 0) {
                        increaseSyuntsu(depth); run(depth + 1); decreaseSyuntsu(depth)
                    } else {
                        if (i < 7 && tiles[depth + 2] > 0) {
                            increaseTatsuSecond(depth); run(depth + 1); decreaseTatsuSecond(depth)
                        }
                        if (i < 8 && tiles[depth + 1] > 0) {
                            increaseTatsuFirst(depth); run(depth + 1); decreaseTatsuFirst(depth)
                        }
                    }
                    decreasePair(depth)
                    if (i < 7 && tiles[depth + 2] >= 2 && tiles[depth + 1] >= 2) {
                        increaseSyuntsu(depth); increaseSyuntsu(depth)
                        run(depth)
                        decreaseSyuntsu(depth); decreaseSyuntsu(depth)
                    }
                }

                2 -> {
                    increasePair(depth); run(depth + 1); decreasePair(depth)
                    if (i < 7 && tiles[depth + 2] > 0 && tiles[depth + 1] > 0) {
                        increaseSyuntsu(depth); run(depth); decreaseSyuntsu(depth)
                    }
                }

                1 -> {
                    if (i < 6 && tiles[depth + 1] == 1 && tiles[depth + 2] > 0 && (i == 5 || tiles[depth + 3] != 4)) {
                        increaseSyuntsu(depth); run(depth + 2); decreaseSyuntsu(depth)
                    } else {
                        increaseIsolatedTile(depth); run(depth + 1); decreaseIsolatedTile(depth)
                        if (i < 7 && tiles[depth + 2] > 0) {
                            if (tiles[depth + 1] > 0) {
                                increaseSyuntsu(depth); run(depth + 1); decreaseSyuntsu(depth)
                            }
                            increaseTatsuSecond(depth); run(depth + 1); decreaseTatsuSecond(depth)
                        }
                        if (i < 8 && tiles[depth + 1] > 0) {
                            increaseTatsuFirst(depth); run(depth + 1); decreaseTatsuFirst(depth)
                        }
                    }
                }
            }
        }

        private fun updateResult() {
            var retShanten = 8 - numberMelds * 2 - numberTatsu - numberPairs
            var mentsuKouho = numberMelds + numberTatsu
            if (numberPairs > 0) {
                mentsuKouho += numberPairs - 1
            } else if (
                flagFourCopies != 0 &&
                flagIsolatedTiles != 0 &&
                (flagFourCopies or flagIsolatedTiles) == flagFourCopies
            ) {
                retShanten += 1
            }
            if (mentsuKouho > 4) {
                retShanten += mentsuKouho - 4
            }
            if (retShanten != AGARI_STATE && retShanten < numberJidahai) {
                retShanten = numberJidahai
            }
            if (retShanten < minShanten) {
                minShanten = retShanten
            }
        }

        private fun increaseSet(k: Int) { tiles[k] -= 3; numberMelds++ }
        private fun decreaseSet(k: Int) { tiles[k] += 3; numberMelds-- }
        private fun increasePair(k: Int) { tiles[k] -= 2; numberPairs++ }
        private fun decreasePair(k: Int) { tiles[k] += 2; numberPairs-- }
        private fun increaseSyuntsu(k: Int) { tiles[k]--; tiles[k + 1]--; tiles[k + 2]--; numberMelds++ }
        private fun decreaseSyuntsu(k: Int) { tiles[k]++; tiles[k + 1]++; tiles[k + 2]++; numberMelds-- }
        private fun increaseTatsuFirst(k: Int) { tiles[k]--; tiles[k + 1]--; numberTatsu++ }
        private fun decreaseTatsuFirst(k: Int) { tiles[k]++; tiles[k + 1]++; numberTatsu-- }
        private fun increaseTatsuSecond(k: Int) { tiles[k]--; tiles[k + 2]--; numberTatsu++ }
        private fun decreaseTatsuSecond(k: Int) { tiles[k]++; tiles[k + 2]++; numberTatsu-- }
        private fun increaseIsolatedTile(k: Int) { tiles[k]--; flagIsolatedTiles = flagIsolatedTiles or (1 shl k) }
        private fun decreaseIsolatedTile(k: Int) { tiles[k]++; flagIsolatedTiles = flagIsolatedTiles and (1 shl k).inv() }
    }
}
