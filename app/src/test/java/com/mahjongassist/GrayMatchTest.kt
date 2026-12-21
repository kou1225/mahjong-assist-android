package com.mahjongassist

import com.mahjongassist.vision.GrayImage
import com.mahjongassist.vision.GrayMatch
import com.mahjongassist.vision.findAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 登録画像の照合（縮小して粗く探す→元の大きさで詰める）が、ちゃんと同じ場所を見つけるかのテスト。
 */
class GrayMatchTest {
    private fun noise(w: Int, h: Int, seed: Int): GrayImage {
        // ランダムな値をぼかした模様（実際の画面のように、なめらかだがくり返しのない絵）
        val r = Random(seed)
        var d = FloatArray(w * h) { r.nextInt(0, 256).toFloat() }
        repeat(2) {
            val o = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var s = 0f
                var n = 0
                for (dy in -2..2) for (dx in -2..2) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx in 0 until w && yy in 0 until h) { s += d[yy * w + xx]; n++ }
                }
                o[y * w + x] = s / n
            }
            d = o
        }
        return GrayImage(w, h, d)
    }

    private fun crop(src: GrayImage, x: Int, y: Int, w: Int, h: Int): GrayImage {
        val d = FloatArray(w * h) { i -> src.data[(y + i / w) * src.width + x + i % w] }
        return GrayImage(w, h, d)
    }

    private fun paste(dst: GrayImage, part: GrayImage, x: Int, y: Int): GrayImage {
        val d = dst.data.copyOf()
        for (yy in 0 until part.height) for (xx in 0 until part.width) {
            d[(y + yy) * dst.width + x + xx] = part.data[yy * part.width + xx]
        }
        return GrayImage(dst.width, dst.height, d)
    }

    @Test
    fun exactCropIsFoundAtSamePlace() {
        val src = noise(420, 260, 1)
        val tpl = crop(src, 173, 91, 60, 84)
        val r = GrayMatch.bestMatch(src, tpl)
        assertEquals(173, r.x)
        assertEquals(91, r.y)
        assertTrue(r.score > 0.99f)
    }

    @Test
    fun smallTemplateWorksWithoutPyramid() {
        val src = noise(120, 80, 2)
        val tpl = crop(src, 40, 30, 12, 15)
        val r = GrayMatch.bestMatch(src, tpl)
        assertEquals(40, r.x)
        assertEquals(30, r.y)
    }

    @Test
    fun findAllFindsEveryCopy() {
        val base = noise(600, 220, 3)
        val tile = crop(noise(200, 200, 9), 10, 10, 50, 70)
        var img = paste(base, tile, 40, 100)
        img = paste(img, tile, 300, 120)
        img = paste(img, tile, 520, 20)
        val found = GrayMatch.findAll(img, tile, 0.9f)
            .sortedBy { it.x }
        val strong = found.filter { it.score > 0.98f }
        assertEquals(3, strong.size)
        assertEquals(40, strong[0].x); assertEquals(100, strong[0].y)
        assertEquals(300, strong[1].x); assertEquals(120, strong[1].y)
        assertEquals(520, strong[2].x); assertEquals(20, strong[2].y)
    }

    @Test
    fun rangeIsRespected() {
        val src = noise(300, 200, 4)
        val tpl = crop(src, 200, 120, 40, 50)
        // 本当の場所を含まない範囲だけ探したときは、その範囲の中の位置を返す
        val r = GrayMatch.bestMatch(src, tpl, minX = 0, maxX = 100, minY = 0, maxY = 100)
        assertTrue(r.x in 0..100 && r.y in 0..100)
    }
}
