package com.mahjongassist

import com.mahjongassist.engine.CallAdvisor
import com.mahjongassist.engine.DiscardCalculator
import com.mahjongassist.engine.ShantenCalculator
import com.mahjongassist.engine.TargetYaku
import com.mahjongassist.model.Tiles
import com.mahjongassist.vision.AiRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM単体テスト（Kotlin版コアエンジン・v10 鳴き分離ロジック）。
 */
class MahjongEngineTest {
    @Test
    fun testShantenRegularTenpaiAndAgari() {
        val agari = Tiles.codesTo34Array("1m 2m 3m 4p 5p 6p 7s 8s 9s 2m 2m 5z 5z 5z".split(" "))
        assertEquals(-1, ShantenCalculator.calculateShanten(agari))

        val tenpai13 = Tiles.codesTo34Array("1m 2m 3m 4p 5p 6p 7s 8s 9s 2m 2m 2p 3p".split(" "))
        assertEquals(0, ShantenCalculator.calculateShanten(tenpai13))
    }

    @Test
    fun testChiitoiAndKokushi() {
        val chiitoiAgari = Tiles.codesTo34Array("1m 1m 3m 3m 2p 2p 4p 4p 5s 5s 7s 7s 1z 1z".split(" "))
        assertEquals(-1, ShantenCalculator.calculateChiitoitsuShanten(chiitoiAgari))

        val kokushiTenpai = Tiles.codesTo34Array("1m 9m 1p 9p 1s 9s 1z 2z 3z 4z 5z 6z 7z".split(" "))
        assertEquals(0, ShantenCalculator.calculateKokushiShanten(kokushiTenpai))
    }

    @Test
    fun testDiscardRedFivePreservation() {
        val hand = "0m 5m 1p 2p 3p 4p 5p 6p 7s 8s 9s 1z 1z 3m".split(" ")
        val res = DiscardCalculator.calculateBestDiscard(hand)
        assertNotNull(res.bestCandidate)
        assertEquals("5m", res.bestCandidate!!.tileCode)
    }

    @Test
    fun testDiscardTargetYaku() {
        val tanyaoHand = "2m 3m 4m 3p 4p 5p 6s 7s 8s 5m 5m 2s 3s 9p".split(" ")
        val tanyaoRes = DiscardCalculator.calculateBestDiscard(tanyaoHand, TargetYaku.TANYAO)
        assertEquals("9p", tanyaoRes.bestCandidate?.tileCode)

        val kokushiHand = "1m 9m 1p 9p 1s 9s 1z 2z 3z 4z 5z 6z 2m 5p".split(" ")
        val kokushiRes = DiscardCalculator.calculateBestDiscard(kokushiHand, TargetYaku.KOKUSHI)
        assertTrue(kokushiRes.bestCandidate?.tileCode in setOf("2m", "5p"))

        // 鳴き手（11枚）で門前限定役を選ぶとおまかせへフォールバック
        val open11 = "2m 3m 4m 5p 6p 7p 3s 4s 5s 1z 8m".split(" ")
        val fb = DiscardCalculator.calculateBestDiscard(open11, TargetYaku.RIICHI)
        assertTrue(fb.strategyNote.contains("おまかせで計算中"))
    }

    @Test
    fun testRiichiBlocksCalls() {
        val hand = "1m 2m 3m 4p 5p 6p 7s 8s 2m 2m 5z 5z 9m".split(" ")
        val autoCalls = CallAdvisor.analyzeCalls(hand, TargetYaku.AUTO)
        val riichiCalls = CallAdvisor.analyzeCalls(hand, TargetYaku.RIICHI)
        assertTrue(autoCalls.ponOptions.any { it.targetIndex34 == 31 })
        assertTrue(riichiCalls.ponOptions.isEmpty())
        assertTrue(riichiCalls.chiOptions.isEmpty())
    }

    @Test
    fun testAnkanRecommendation() {
        val kanTenpai = "5z 5z 5z 5z 1m 2m 3m 4p 5p 6p 7s 8s 9s 9s".split(" ")
        val opts = CallAdvisor.analyzeAnkan(kanTenpai)
        assertEquals(1, opts.size)
        assertTrue(opts.first().isRecommended)
    }

    @Test
    fun testV10MeldSplitRules() {
        // v10: 10+3 と 11+3 は鳴いた牌として分離する
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 10, rightLen = 3, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 11, rightLen = 3, gap = 75f, refW = 48f))
        // v10: 4+5 のありえない組み合わせは切り落とさない
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 4, rightLen = 5, gap = 75f, refW = 48f))
    }

    @Test
    fun testV16MeldSplitWithMissedSidewaysTile() {
        // 鳴いたあと自分の番：手牌11枚＋（横向きの1枚を読み落として）鳴いた牌が2枚だけ見える → 外す
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 11, rightLen = 2, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 11, rightLen = 1, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 8, rightLen = 2, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 5, rightLen = 2, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 2, rightLen = 1, gap = 75f, refW = 48f))
        // 左が13枚で右に1枚：ツモった牌なので手牌に残す（14枚）
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 13, rightLen = 1, gap = 75f, refW = 48f))
        // すき間が小さいときは、今までどおり分けない
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 11, rightLen = 2, gap = 40f, refW = 48f))
        // 今までどおりの判定は変わらない
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 13, rightLen = 3, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 11, rightLen = 3, gap = 75f, refW = 48f))
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 4, rightLen = 2, gap = 75f, refW = 48f))
    }

    @Test
    fun testV17MeldSplitOnOpponentTurn() {
        // 鳴いたあと相手の番：手牌10枚＋鳴いた牌が（横向きの1枚を読み落として）2枚・1枚しか見えない → 外す
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 10, rightLen = 2, gap = 75f, refW = 48f))
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 10, rightLen = 1, gap = 75f, refW = 48f))
        // 2組鳴いたあと相手の番：手牌7枚＋鳴いた牌が4枚（2組とも横向きを読み落とし）→ 外す
        assertTrue(AiRecognizer.isPlausibleMeldSplit(leftLen = 7, rightLen = 4, gap = 75f, refW = 48f))
        // ありえない組み合わせは今までどおり外さない
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 4, rightLen = 5, gap = 75f, refW = 48f))
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 7, rightLen = 2, gap = 75f, refW = 48f))
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 13, rightLen = 1, gap = 75f, refW = 48f))
        // すき間が小さいときは分けない
        assertFalse(AiRecognizer.isPlausibleMeldSplit(leftLen = 10, rightLen = 2, gap = 40f, refW = 48f))
    }

    @Test
    fun testV19TenpaiIgnoresCalls() {
        // テンパイ（2m・白のシャンポン待ち）。どの狙う役でも鳴きの案内は出さず、待ちは出す
        val tenpai = "1m 2m 3m 4p 5p 6p 7s 8s 9s 2m 2m 5z 5z".split(" ")
        for (t in TargetYaku.values()) {
            val r = CallAdvisor.analyzeCalls(tenpai, t)
            assertTrue("$t でポン候補が出た", r.ponOptions.isEmpty())
            assertTrue("$t でチー候補が出た", r.chiOptions.isEmpty())
            assertTrue("$t で待ちが出ない", r.currentShanten <= 0)
            assertTrue(r.winningTiles.contains(1) && r.winningTiles.contains(31))
        }
        // 鳴いたあと（10枚）でもテンパイなら鳴かない
        val open10 = "2m 3m 4m 5p 6p 7p 3s 3s 7z 7z".split(" ")
        val r10 = CallAdvisor.analyzeCalls(open10, TargetYaku.TOITOI)
        assertTrue(r10.ponOptions.isEmpty() && r10.chiOptions.isEmpty())
        // テンパイでないときは今までどおり候補が出る
        val notTenpai = "1m 2m 3m 4p 5p 6p 7s 8s 2m 2m 5z 5z 9m".split(" ")
        assertTrue(CallAdvisor.analyzeCalls(notTenpai, TargetYaku.AUTO).ponOptions.isNotEmpty())
    }
}
