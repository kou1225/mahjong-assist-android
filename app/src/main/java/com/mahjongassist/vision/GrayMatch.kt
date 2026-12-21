package com.mahjongassist.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 白黒（輝度）画像。テンプレート照合の計算をスマホで間に合う速さにするための土台。
 * Android の Bitmap に依存しないので、JVM の単体テストでも動かせる。
 *
 * - 合計・2乗合計の積分画像を持ち、各位置の平均・ばらつきを一定時間で求める
 * - 1/2・1/4・1/8 に縮めた版（ピラミッド）をあとから作って使い回す
 */
class GrayImage(val width: Int, val height: Int, val data: FloatArray) {
    init {
        require(width > 0 && height > 0 && data.size == width * height)
    }

    /** 積分画像（(width+1)×(height+1)）。sum と 2乗 sum。 */
    private val integrals: Pair<DoubleArray, DoubleArray> by lazy {
        val w1 = width + 1
        val s = DoubleArray(w1 * (height + 1))
        val q = DoubleArray(w1 * (height + 1))
        for (y in 0 until height) {
            var rowS = 0.0
            var rowQ = 0.0
            val base = y * width
            for (x in 0 until width) {
                val v = data[base + x].toDouble()
                rowS += v
                rowQ += v * v
                val i = (y + 1) * w1 + (x + 1)
                s[i] = s[i - w1] + rowS
                q[i] = q[i - w1] + rowQ
            }
        }
        s to q
    }

    private val downCache = HashMap<Int, GrayImage>()

    /** 縦横を factor 分の1に縮めた画像（平均で縮める）。factor=1 なら自分自身。 */
    fun downscaled(factor: Int): GrayImage {
        if (factor <= 1) return this
        synchronized(downCache) {
            downCache[factor]?.let { return it }
        }
        val nw = max(1, width / factor)
        val nh = max(1, height / factor)
        val out = FloatArray(nw * nh)
        for (y in 0 until nh) {
            for (x in 0 until nw) {
                var sum = 0f
                var n = 0
                val sy = y * factor
                val sx = x * factor
                for (dy in 0 until factor) {
                    val yy = sy + dy
                    if (yy >= height) break
                    val row = yy * width
                    for (dx in 0 until factor) {
                        val xx = sx + dx
                        if (xx >= width) break
                        sum += data[row + xx]
                        n++
                    }
                }
                out[y * nw + x] = if (n > 0) sum / n else 0f
            }
        }
        val img = GrayImage(nw, nh, out)
        synchronized(downCache) { downCache[factor] = img }
        return img
    }

    /** (x, y) から w×h の範囲の 合計 と 2乗合計。 */
    fun boxStats(x: Int, y: Int, w: Int, h: Int): Pair<Double, Double> {
        val (s, q) = integrals
        val w1 = width + 1
        val a = y * w1 + x
        val b = y * w1 + x + w
        val c = (y + h) * w1 + x
        val d = (y + h) * w1 + x + w
        return (s[d] - s[b] - s[c] + s[a]) to (q[d] - q[b] - q[c] + q[a])
    }

    /** テンプレート側の平均を引いた値と、そのノルム（照合のたびに計算しないよう覚えておく）。 */
    val centered: Pair<FloatArray, Double> by lazy {
        var sum = 0.0
        for (v in data) sum += v
        val mean = (sum / data.size).toFloat()
        val c = FloatArray(data.size)
        var norm = 0.0
        for (i in data.indices) {
            val d = data[i] - mean
            c[i] = d
            norm += d.toDouble() * d
        }
        c to sqrt(norm)
    }

    /** 見た目のばらつき（標準偏差）。真っ平らな画像を登録画像として使わないための確認用。 */
    fun std(): Double {
        val (s, q) = boxStats(0, 0, width, height)
        val n = (width * height).toDouble()
        val mean = s / n
        return sqrt((q / n - mean * mean).coerceAtLeast(0.0))
    }
}

/**
 * テンプレート照合（TM_CCOEFF_NORMED 相当の正規化相互相関）。
 * 粗い（縮小した）画像で候補を探し、元の大きさで細かく詰める。
 */
object GrayMatch {
    data class Result(val score: Float, val x: Int, val y: Int)

    /** 縮めたテンプレートの短い辺がこの大きさ（px）を下回らない範囲で、なるべく縮めて粗探しする。 */
    private const val COARSE_MIN_SIDE = 10

    /** 粗探しで残す候補の数。 */
    private const val COARSE_CANDIDATES = 8

    /**
     * 1つの位置での正規化相互相関（-1〜1）。
     * x, y はテンプレート左上の位置。範囲外なら -1。
     */
    fun nccAt(src: GrayImage, tpl: GrayImage, x: Int, y: Int): Float {
        val tw = tpl.width
        val th = tpl.height
        if (x < 0 || y < 0 || x + tw > src.width || y + th > src.height) return -1f
        val (tc, tNorm) = tpl.centered
        if (tNorm < 1e-3) return -1f
        val (sSum, sSq) = src.boxStats(x, y, tw, th)
        val n = (tw * th).toDouble()
        val sVar = (sSq - sSum * sSum / n).coerceAtLeast(0.0)
        if (sVar < 1e-3) return -1f
        var dot = 0.0
        val sd = src.data
        val sw = src.width
        for (ty in 0 until th) {
            val sRow = (y + ty) * sw + x
            val tRow = ty * tw
            var acc = 0f
            for (tx in 0 until tw) {
                acc += sd[sRow + tx] * tc[tRow + tx]
            }
            dot += acc
        }
        // テンプレート側は平均0なので、src 側の平均を引かなくても同じ値になる
        return (dot / (sqrt(sVar) * tNorm)).toFloat().coerceIn(-1f, 1f)
    }

    /** 指定範囲（テンプレート左上の位置）を全部調べて、上位 k 個の位置を返す（近すぎる位置はまとめる）。 */
    private fun exhaustiveTopK(
        src: GrayImage,
        tpl: GrayImage,
        x0: Int,
        x1: Int,
        y0: Int,
        y1: Int,
        k: Int,
    ): List<Result> {
        val top = ArrayList<Result>(k + 1)
        val minSep = max(1, min(tpl.width, tpl.height) / 2)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val s = nccAt(src, tpl, x, y)
                if (s <= -1f) continue
                if (top.size == k && s <= top.last().score) continue
                val near = top.indexOfFirst { kotlin.math.abs(it.x - x) < minSep && kotlin.math.abs(it.y - y) < minSep }
                if (near >= 0) {
                    if (s > top[near].score) {
                        top.removeAt(near)
                    } else {
                        continue
                    }
                }
                val pos = top.indexOfFirst { it.score < s }.let { if (it < 0) top.size else it }
                top.add(pos, Result(s, x, y))
                if (top.size > k) top.removeAt(top.size - 1)
            }
        }
        return top
    }

    /** 粗探しに使う縮小倍率（1, 2, 4, 8 のどれか）。 */
    fun coarseFactor(tplW: Int, tplH: Int): Int {
        var f = 1
        while (f < 8 && min(tplW, tplH) / (f * 2) >= COARSE_MIN_SIDE) f *= 2
        return f
    }

    /**
     * src の中で tpl がいちばん合う位置を探す。
     * minX..maxX / minY..maxY はテンプレート左上が動ける範囲（src の座標）。
     */
    fun bestMatch(
        src: GrayImage,
        tpl: GrayImage,
        minX: Int = 0,
        maxX: Int = src.width - tpl.width,
        minY: Int = 0,
        maxY: Int = src.height - tpl.height,
    ): Result {
        val tw = tpl.width
        val th = tpl.height
        if (tw > src.width || th > src.height) return Result(-1f, 0, 0)
        val x0 = minX.coerceIn(0, src.width - tw)
        val x1 = maxX.coerceIn(0, src.width - tw)
        val y0 = minY.coerceIn(0, src.height - th)
        val y1 = maxY.coerceIn(0, src.height - th)
        if (x1 < x0 || y1 < y0) return Result(-1f, 0, 0)

        var f = coarseFactor(tw, th)
        // 調べる位置がもともと少ないときは縮めずにそのまま全部調べる
        while (f > 1 && (x1 - x0 + 1).toLong() * (y1 - y0 + 1) <= 64L * f) f /= 2
        if (f == 1) {
            return exhaustiveTopK(src, tpl, x0, x1, y0, y1, 1).firstOrNull() ?: Result(-1f, x0, y0)
        }

        // 1) 縮めた画像で全体を粗く探す
        val sSmall = src.downscaled(f)
        val tSmall = tpl.downscaled(f)
        val cx0 = (x0 / f).coerceIn(0, max(0, sSmall.width - tSmall.width))
        val cx1 = (x1 / f).coerceIn(cx0, max(cx0, sSmall.width - tSmall.width))
        val cy0 = (y0 / f).coerceIn(0, max(0, sSmall.height - tSmall.height))
        val cy1 = (y1 / f).coerceIn(cy0, max(cy0, sSmall.height - tSmall.height))
        var cands = exhaustiveTopK(sSmall, tSmall, cx0, cx1, cy0, cy1, COARSE_CANDIDATES)
            .map { Result(it.score, it.x * f, it.y * f) }
        if (cands.isEmpty()) {
            return exhaustiveTopK(src, tpl, x0, x1, y0, y1, 1).firstOrNull() ?: Result(-1f, x0, y0)
        }

        // 2) 半分ずつ細かくしながら、候補のまわりを詰める
        var level = f / 2
        while (level >= 1) {
            val s = src.downscaled(level)
            val t = tpl.downscaled(level)
            val r = 2
            cands = cands.map { c ->
                val lx = c.x / level
                val ly = c.y / level
                val lx0 = max(x0 / level, lx - r)
                val lx1 = min(min(x1 / level, s.width - t.width), lx + r)
                val ly0 = max(y0 / level, ly - r)
                val ly1 = min(min(y1 / level, s.height - t.height), ly + r)
                if (lx1 < lx0 || ly1 < ly0) {
                    c
                } else {
                    val best = exhaustiveTopK(s, t, lx0, lx1, ly0, ly1, 1).firstOrNull()
                    if (best == null) c else Result(best.score, best.x * level, best.y * level)
                }
            }
            level /= 2
        }
        // 最後に元の大きさでの値で比べる（範囲内に収める）
        return cands.map { c ->
            val x = c.x.coerceIn(x0, x1)
            val y = c.y.coerceIn(y0, y1)
            Result(nccAt(src, tpl, x, y), x, y)
        }.maxByOrNull { it.score } ?: Result(-1f, x0, y0)
    }
}

/** 画面の中から、同じテンプレートに合う場所をすべて探す（同じ牌が何枚あっても拾う）。 */
fun GrayMatch.findAll(
    src: GrayImage,
    tpl: GrayImage,
    threshold: Float,
    coarseMargin: Float = 0.15f,
): List<GrayMatch.Result> {
    val tw = tpl.width
    val th = tpl.height
    if (tw > src.width || th > src.height) return emptyList()
    val f = coarseFactor(tw, th)
    val s = src.downscaled(f)
    val t = tpl.downscaled(f)
    if (t.width > s.width || t.height > s.height) return emptyList()
    val mw = s.width - t.width + 1
    val mh = s.height - t.height + 1
    val map = FloatArray(mw * mh)
    for (y in 0 until mh) for (x in 0 until mw) map[y * mw + x] = nccAt(s, t, x, y)

    val coarseTh = if (f == 1) threshold else threshold - coarseMargin
    val out = ArrayList<GrayMatch.Result>()
    for (y in 0 until mh) {
        for (x in 0 until mw) {
            val v = map[y * mw + x]
            if (v < coarseTh) continue
            // まわり（3×3）でいちばん高い所だけを候補にする
            var isPeak = true
            loop@ for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val xx = x + dx
                val yy = y + dy
                if (xx < 0 || yy < 0 || xx >= mw || yy >= mh) continue
                val n = map[yy * mw + xx]
                if (n > v || (n == v && (dy < 0 || (dy == 0 && dx < 0)))) { isPeak = false; break@loop }
            }
            if (!isPeak) continue
            if (f == 1) {
                out.add(GrayMatch.Result(v, x, y))
            } else {
                val r = bestMatch(
                    src, tpl,
                    minX = x * f - f, maxX = x * f + f,
                    minY = y * f - f, maxY = y * f + f,
                )
                if (r.score >= threshold) out.add(r)
            }
        }
    }
    return out
}
