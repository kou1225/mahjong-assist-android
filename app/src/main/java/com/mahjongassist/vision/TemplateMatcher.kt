package com.mahjongassist.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mahjongassist.model.Tiles
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ③-A OpenCV不要の高速テンプレート照合（ARGBピクセル NCC＝TM_CCOEFF_NORMED 相当）。
 * - 登録画像とリサイズ結果をキャッシュ（clearTemplateCaches で初期化）
 * - 0.5x粗探索 → 元倍率精密化、0.5〜1.6倍マルチスケール、しきい値段階ゆるめ
 * - 浮き上がり牌許容（absorbLiftedTiles）と赤5／通常5の色差タイブレーク
 */
object TemplateMatcher {
    private val FALLBACK_SCALES = floatArrayOf(0.9f, 1.1f, 0.8f, 1.25f, 0.7f, 1.4f, 0.6f, 1.6f, 0.5f)
    private val LOOSE_THRESHOLDS = floatArrayOf(0.78f, 0.72f)
    val VALID_HAND_COUNTS = setOf(2, 4, 5, 7, 8, 10, 11, 13, 14)

    private data class CachedBitmap(val mtime: Long, val size: Long, val bitmap: Bitmap)
    private val bitmapCache = ConcurrentHashMap<String, CachedBitmap>()
    private val scaledTplCache = ConcurrentHashMap<String, Map<String, Bitmap>>()
    @Volatile
    private var lastGoodScale: Float = 1.0f
    private val lastHandBand = ConcurrentHashMap<String, Pair<Int, Int>>()

    fun clearTemplateCaches() {
        bitmapCache.clear()
        scaledTplCache.clear()
        lastHandBand.clear()
        lastGoodScale = 1.0f
    }

    fun loadBitmapCached(file: File): Bitmap? {
        if (!file.isFile) return null
        val key = file.absolutePath
        val mtime = file.lastModified()
        val size = file.length()
        val cached = bitmapCache[key]
        if (cached != null && cached.mtime == mtime && cached.size == size) {
            return cached.bitmap
        }
        val bmp = BitmapFactory.decodeFile(key) ?: return null
        bitmapCache[key] = CachedBitmap(mtime, size, bmp)
        return bmp
    }

    fun loadTileTemplates(templatesDir: File): Map<String, Bitmap> {
        if (!templatesDir.exists()) return emptyMap()
        val result = LinkedHashMap<String, Bitmap>()
        for (tile in Tiles.ALL_TILES) {
            val file = File(templatesDir, "${tile.code}.png")
            val bmp = loadBitmapCached(file) ?: continue
            if (bmp.width >= 8 && bmp.height >= 8 && bitmapStd(bmp) > 1.0) {
                result[tile.code] = bmp
            }
        }
        return result
    }

    fun getScaledTemplates(templatesDir: File, scale: Float): Map<String, Bitmap> {
        val base = loadTileTemplates(templatesDir)
        if (base.isEmpty()) return emptyMap()
        if (abs(scale - 1.0f) < 1e-4f) return base
        val key = "${templatesDir.absolutePath}@${(scale * 100).roundToInt()}@${base.size}"
        scaledTplCache[key]?.let { return it }
        val scaled = base.mapValues { (_, bmp) ->
            val nw = (bmp.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (bmp.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bmp, nw, nh, true)
        }
        if (scaledTplCache.size > 24) scaledTplCache.clear()
        scaledTplCache[key] = scaled
        return scaled
    }

    fun bitmapStd(bmp: Bitmap): Double {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return 0.0
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        var sum = 0.0
        var sumSq = 0.0
        val step = max(1, pixels.size / 2000)
        var count = 0
        var i = 0
        while (i < pixels.size) {
            val p = pixels[i]
            val l = ((p shr 16) and 0xFF) * 0.299 + ((p shr 8) and 0xFF) * 0.587 + (p and 0xFF) * 0.114
            sum += l
            sumSq += l * l
            count++
            i += step
        }
        if (count == 0) return 0.0
        val mean = sum / count
        return sqrt((sumSq / count - mean * mean).coerceAtLeast(0.0))
    }

    private fun toGrayArray(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val gray = FloatArray(w * h)
        for (i in px.indices) {
            val p = px[i]
            gray[i] = ((p shr 16) and 0xFF) * 0.299f + ((p shr 8) and 0xFF) * 0.587f + (p and 0xFF) * 0.114f
        }
        return gray
    }

    data class MatchResult(val score: Float, val x: Int, val y: Int)

    fun matchBestInRange(
        src: Bitmap,
        tpl: Bitmap,
        minX: Int = 0,
        maxX: Int = src.width - tpl.width,
        minY: Int = 0,
        maxY: Int = src.height - tpl.height,
        step: Int = 1,
    ): MatchResult {
        val sw = src.width
        val tw = tpl.width
        val th = tpl.height
        if (tw <= 0 || th <= 0 || tw > sw || th > src.height) {
            return MatchResult(-1f, 0, 0)
        }
        val x0 = minX.coerceIn(0, sw - tw)
        val x1 = maxX.coerceIn(0, sw - tw)
        val y0 = minY.coerceIn(0, src.height - th)
        val y1 = maxY.coerceIn(0, src.height - th)
        if (x1 < x0 || y1 < y0) return MatchResult(-1f, 0, 0)

        val srcG = toGrayArray(src)
        val tplG = toGrayArray(tpl)
        var tSum = 0.0
        for (v in tplG) tSum += v
        val tMean = (tSum / tplG.size).toFloat()
        var tVar = 0.0
        val tCentered = FloatArray(tplG.size)
        for (i in tplG.indices) {
            val d = tplG[i] - tMean
            tCentered[i] = d
            tVar += d * d
        }
        if (tVar < 1e-3) return MatchResult(-1f, 0, 0)
        val tNorm = sqrt(tVar)

        var bestScore = -1f
        var bestX = x0
        var bestY = y0
        val pxStride = if (tw * th > 4000) 2 else 1

        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                var sSum = 0.0
                var sSq = 0.0
                var dot = 0.0
                var n = 0
                var ty = 0
                while (ty < th) {
                    val sRow = (y + ty) * sw + x
                    val tRow = ty * tw
                    var tx = 0
                    while (tx < tw) {
                        val sv = srcG[sRow + tx]
                        sSum += sv
                        sSq += sv * sv
                        dot += sv * tCentered[tRow + tx]
                        n++
                        tx += pxStride
                    }
                    ty += pxStride
                }
                val sVar = (sSq - (sSum * sSum) / n).coerceAtLeast(0.0)
                if (sVar > 1e-3) {
                    val tScale = if (pxStride == 1) tNorm else tNorm / pxStride
                    val score = (dot / (sqrt(sVar) * tScale)).toFloat().coerceIn(-1f, 1f)
                    if (score > bestScore) {
                        bestScore = score
                        bestX = x
                        bestY = y
                    }
                }
                x += step
            }
            y += step
        }
        return MatchResult(bestScore, bestX, bestY)
    }

    fun matchMaxScore(src: Bitmap, tpl: Bitmap): Float {
        if (tpl.width > src.width || tpl.height > src.height) return -1f
        val coarseStep = if (min(src.width, src.height) >= 160) 2 else 1
        val rough = matchBestInRange(src, tpl, step = coarseStep)
        if (coarseStep == 1 || rough.score < 0.55f) return rough.score
        val fine = matchBestInRange(
            src, tpl,
            minX = rough.x - 3, maxX = rough.x + 3,
            minY = rough.y - 3, maxY = rough.y + 3,
            step = 1,
        )
        return max(rough.score, fine.score)
    }

    fun meanBgrDistance(a: Bitmap, b: Bitmap): Double {
        if (a.width != b.width || a.height != b.height || a.width == 0 || a.height == 0) return Double.MAX_VALUE
        val n = a.width * a.height
        val pa = IntArray(n)
        val pb = IntArray(n)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var sum = 0.0
        for (i in 0 until n) {
            val c1 = pa[i]; val c2 = pb[i]
            sum += abs(((c1 shr 16) and 0xFF) - ((c2 shr 16) and 0xFF))
            sum += abs(((c1 shr 8) and 0xFF) - ((c2 shr 8) and 0xFF))
            sum += abs((c1 and 0xFF) - (c2 and 0xFF))
        }
        return sum / (n * 3.0)
    }

    fun resolveRedFiveTie(
        patch: Bitmap,
        templates: Map<String, Bitmap>,
        bestCode: String,
        bestScore: Float,
        bestX: Int,
        bestY: Int,
        tileCx: Float,
        patchX0: Int,
        maxCxDiff: Float,
    ): Triple<String, Float, Pair<Int, Int>> {
        val partner = Tiles.RED_FIVE_PAIRS[bestCode] ?: return Triple(bestCode, bestScore, bestX to bestY)
        val bestTpl = templates[bestCode] ?: return Triple(bestCode, bestScore, bestX to bestY)
        val partnerTpl = templates[partner] ?: return Triple(bestCode, bestScore, bestX to bestY)
        if (partnerTpl.width > patch.width || partnerTpl.height > patch.height) {
            return Triple(bestCode, bestScore, bestX to bestY)
        }
        val pRes = matchBestInRange(patch, partnerTpl)
        val pCx = patchX0 + pRes.x + partnerTpl.width / 2f
        if (abs(pCx - tileCx) > maxCxDiff) return Triple(bestCode, bestScore, bestX to bestY)
        if (abs(pRes.score - bestScore) > 0.04f) {
            return if (pRes.score > bestScore) Triple(partner, pRes.score, pRes.x to pRes.y)
            else Triple(bestCode, bestScore, bestX to bestY)
        }
        if (bestX + bestTpl.width > patch.width || bestY + bestTpl.height > patch.height) {
            return Triple(bestCode, bestScore, bestX to bestY)
        }
        val cropB = Bitmap.createBitmap(patch, bestX, bestY, bestTpl.width, bestTpl.height)
        val cropP = Bitmap.createBitmap(patch, pRes.x, pRes.y, partnerTpl.width, partnerTpl.height)
        val distB = meanBgrDistance(cropB, bestTpl)
        val distP = meanBgrDistance(cropP, partnerTpl)
        return if (distP < distB) Triple(partner, pRes.score, pRes.x to pRes.y)
        else Triple(bestCode, bestScore, bestX to bestY)
    }

    fun applyNms(tiles: List<DetectedTile>, overlapThreshold: Float = 0.3f): List<DetectedTile> {
        val kept = mutableListOf<DetectedTile>()
        for (cand in tiles.sortedByDescending { it.score }) {
            val overlaps = kept.any { k ->
                val ix1 = max(cand.x, k.x)
                val iy1 = max(cand.y, k.y)
                val ix2 = min(cand.x + cand.width, k.x + k.width)
                val iy2 = min(cand.y + cand.height, k.y + k.height)
                if (ix2 <= ix1 || iy2 <= iy1) false
                else {
                    val inter = (ix2 - ix1) * (iy2 - iy1)
                    val smaller = min(cand.width * cand.height, k.width * k.height).coerceAtLeast(1)
                    inter.toFloat() / smaller > overlapThreshold
                }
            }
            if (!overlaps) kept.add(cand)
        }
        return kept
    }

    fun medianFloat(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2f
    }

    /**
     * ホバー・選択中で少し上に浮き上がった牌を、鳴き牌分離の前に手牌へ取り込む。
     */
    fun absorbLiftedTiles(baseHand: List<DetectedTile>, allTiles: List<DetectedTile>): List<DetectedTile> {
        if (baseHand.size < 2) return baseHand
        val rowH = medianFloat(baseHand.map { it.height.toFloat() })
        val rowW = medianFloat(baseHand.map { it.width.toFloat() })
        val rowCenter = medianFloat(baseHand.map { it.y + it.height / 2f })
        if (rowH <= 0f || rowW <= 0f) return baseHand

        val leftBound = baseHand.minOf { it.x } - rowW * 1.15f
        val rightBound = baseHand.maxOf { it.x + it.width } + rowW * 1.15f
        val result = baseHand.toMutableList()
        for (cand in allTiles) {
            if (cand in result) continue
            val cx = cand.x + cand.width / 2f
            if (cx < leftBound || cx > rightBound) continue
            if (cand.width < rowW * 0.65f) continue
            if (cand.height / rowH !in 0.72f..1.38f) continue
            val cy = cand.y + cand.height / 2f
            val dyUp = rowCenter - cy
            if (dyUp !in (rowH * 0.12f)..(rowH * 0.62f)) continue
            val tooClose = result.any { abs(cx - (it.x + it.width / 2f)) < rowW * 0.72f }
            if (!tooClose) result.add(cand)
        }
        return result.sortedBy { it.x }
    }

    fun recognizeHandByTemplates(
        screen: Bitmap,
        templatesDir: File,
        threshold: Float = 0.85f,
        searchRegion: ScanRegion? = null,
        useBandHint: Boolean = true,
    ): HandReading {
        val base = loadTileTemplates(templatesDir)
        if (base.isEmpty()) return HandReading(emptyList())

        val crop: Bitmap
        val offsetX: Int
        val offsetY: Int
        if (searchRegion != null) {
            val rx = searchRegion.x.coerceIn(0, screen.width)
            val ry = searchRegion.y.coerceIn(0, screen.height)
            val rw = searchRegion.width.coerceIn(0, screen.width - rx)
            val rh = searchRegion.height.coerceIn(0, screen.height - ry)
            if (rw <= 0 || rh <= 0) return HandReading(emptyList())
            crop = Bitmap.createBitmap(screen, rx, ry, rw, rh)
            offsetX = rx
            offsetY = ry
        } else {
            crop = screen
            offsetX = 0
            offsetY = 0
        }

        val bandKey = "${templatesDir.absolutePath}#${crop.width}x${crop.height}"
        if (searchRegion == null && useBandHint) {
            lastHandBand[bandKey]?.let { (by0, by1) ->
                val y0 = by0.coerceIn(0, crop.height)
                val y1 = by1.coerceIn(y0, crop.height)
                if (y1 - y0 >= 32) {
                    val strip = Bitmap.createBitmap(crop, 0, y0, crop.width, y1 - y0)
                    val fast = detectTilesOnBitmap(strip, getScaledTemplates(templatesDir, lastGoodScale), threshold)
                    if (fast.size in VALID_HAND_COUNTS && fast.size >= 10) {
                        val shifted = fast.map { it.copy(x = it.x + offsetX, y = it.y + offsetY + y0) }.sortedBy { it.x }
                        return HandReading(shifted, scale = lastGoodScale, allFound = shifted)
                    }
                }
            }
        }

        val scales = mutableListOf(lastGoodScale, 1.0f).distinct() + FALLBACK_SCALES.filter { it != lastGoodScale }
        var best = HandReading(emptyList())
        for (sc in scales) {
            val tpls = getScaledTemplates(templatesDir, sc)
            var found = detectTilesOnBitmap(crop, tpls, threshold)
            var (hand, side, other) = splitHandRow(found)
            if (hand.size < 14 && hand.size !in VALID_HAND_COUNTS) {
                for (loose in LOOSE_THRESHOLDS) {
                    val lf = detectTilesOnBitmap(crop, tpls, loose)
                    val (lh, ls, lo) = splitHandRow(lf)
                    if (lh.size > hand.size && lh.size <= 14) {
                        found = lf; hand = lh; side = ls; other = lo
                        if (hand.size in VALID_HAND_COUNTS) break
                    }
                }
            }
            if (hand.size > best.tiles.size) {
                best = HandReading(
                    tiles = hand.map { it.copy(x = it.x + offsetX, y = it.y + offsetY) },
                    scale = sc,
                    sideTiles = side,
                    otherTiles = other,
                    allFound = found.map { it.copy(x = it.x + offsetX, y = it.y + offsetY) },
                )
                lastGoodScale = sc
            }
            if (best.tiles.size >= 8) break
        }

        if (searchRegion == null && best.tiles.size >= 10) {
            val mh = medianFloat(best.tiles.map { it.height.toFloat() })
            val y0 = (best.tiles.minOf { it.y } - mh * 0.8f).roundToInt()
            val y1 = (best.tiles.maxOf { it.y + it.height } + mh * 0.5f).roundToInt()
            lastHandBand[bandKey] = y0 to y1
        }
        return best
    }

    private fun detectTilesOnBitmap(
        src: Bitmap,
        templates: Map<String, Bitmap>,
        threshold: Float,
    ): List<DetectedTile> {
        val raw = mutableListOf<DetectedTile>()
        for ((code, tpl) in templates) {
            val tw = tpl.width
            val th = tpl.height
            if (tw > src.width || th > src.height) continue
            // 画面を縦ストリップ・横グリッドで粗くスキャンして複数枚の同一牌も検出
            val stepX = max(8, tw / 3)
            val stepY = max(8, th / 3)
            var y = 0
            while (y <= src.height - th) {
                var x = 0
                while (x <= src.width - tw) {
                    val res = matchBestInRange(src, tpl, x, min(src.width - tw, x + stepX), y, min(src.height - th, y + stepY), step = 2)
                    if (res.score >= threshold) {
                        val fine = matchBestInRange(
                            src, tpl,
                            res.x - 2, res.x + 2,
                            res.y - 2, res.y + 2,
                            step = 1,
                        )
                        if (fine.score >= threshold) {
                            raw.add(DetectedTile(code, fine.x, fine.y, tw, th, fine.score))
                        }
                    }
                    x += stepX
                }
                y += stepY
            }
        }
        return applyNms(raw, 0.3f)
    }

    private fun splitHandRow(tiles: List<DetectedTile>): Triple<List<DetectedTile>, Int, Int> {
        if (tiles.isEmpty()) return Triple(emptyList(), 0, 0)
        val rows = mutableListOf<MutableList<DetectedTile>>()
        for (t in tiles.sortedBy { it.y + it.height / 2f }) {
            val c = t.y + t.height / 2f
            val target = rows.firstOrNull { r ->
                val rh = medianFloat(r.map { it.height.toFloat() })
                val rc = medianFloat(r.map { it.y + it.height / 2f })
                abs(c - rc) <= max(1f, rh) * 0.45f && (t.height / max(1f, rh)) in 0.75f..1.33f
            }
            if (target != null) target.add(t) else rows.add(mutableListOf(t))
        }
        val row = rows.maxByOrNull { it.size * 1000 + (it.firstOrNull()?.y ?: 0) }?.sortedBy { it.x } ?: return Triple(emptyList(), 0, 0)
        val absorbed = absorbLiftedTiles(row, tiles)
        val mw = medianFloat(absorbed.map { it.width.toFloat() })
        val hand = mutableListOf(absorbed.first())
        var side = 0
        for (i in 1 until absorbed.size) {
            val prev = absorbed[i - 1]
            val curr = absorbed[i]
            val gap = curr.x - (prev.x + prev.width)
            if (AiRecognizer.isPlausibleMeldSplit(hand.size, absorbed.size - i, gap.toFloat(), max(prev.width.toFloat(), mw))) {
                side = absorbed.size - i
                break
            }
            hand.add(curr)
        }
        val others = (tiles.size - absorbed.size).coerceAtLeast(0)
        return Triple(hand, side, others)
    }
}
