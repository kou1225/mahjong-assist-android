package com.mahjongassist.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.mahjongassist.model.Tiles
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ③-B AI（YOLOv11n ONNX Runtime Android・CPU専用）＋ハイブリッド読み取り（v10 完全準拠）。
 * - 鳴いた牌の誤分離防止（isPlausibleMeldSplit：v10 の divmod(full - leftLen, 3) 判定）
 * - 4〜8枚の部分読みを lastHandBand に固定しない
 * - 赤5／通常5の色差タイブレーク・低確信度AI救済・すき間／両端補完・横帯テンプレートフォールバック
 */
object AiRecognizer {
    const val DEFAULT_MODEL_ASSET = "models/mahjong-yolon-best.onnx"
    const val REGION_FALLBACK_CONF = 0.14f
    const val HYBRID_TEMPLATE_THRESHOLD = 0.85f
    const val HYBRID_FAST_ACCEPT = 0.96f
    const val HYBRID_LOW_AI_CONF = 0.60f
    const val HYBRID_LOW_AI_TEMPLATE_THRESHOLD = 0.78f
    const val HYBRID_GAP_MIN_THRESHOLD = 0.80f
    private const val INPUT_SIZE = 640

    private val CLASS_NAMES = arrayOf(
        "1m", "1p", "1s", "1z", "2m", "2p", "2s", "2z",
        "3m", "3p", "3s", "3z", "4m", "4p", "4s", "4z",
        "5m", "5p", "5s", "5z", "6m", "6p", "6s", "6z",
        "7m", "7p", "7s", "7z", "8m", "8p", "8s",
        "9m", "9p", "9s", "0m", "0p", "0s",
    )

    private val lock = Any()
    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var inputName: String = "images"
    private var lastHandBand: Triple<Int, Int, ScanRegion>? = null

    fun clearAiBandHint() {
        synchronized(lock) {
            lastHandBand = null
        }
    }

    fun clearAiCaches() {
        clearAiBandHint()
        TemplateMatcher.clearTemplateCaches()
    }

    fun isModelAvailable(context: Context): Boolean = try {
        context.assets.open(DEFAULT_MODEL_ASSET).use { true }
    } catch (_: Exception) {
        false
    }

    private fun ensureSession(context: Context): Pair<OrtEnvironment, OrtSession> {
        synchronized(lock) {
            val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
            ortSession?.let { return env to it }
            val modelBytes = context.assets.open(DEFAULT_MODEL_ASSET).use { it.readBytes() }
            val opts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setInterOpNumThreads(1)
                setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
            }
            val session = env.createSession(modelBytes, opts)
            inputName = session.inputNames.first()
            ortSession = session
            return env to session
        }
    }

    /**
     * v10 同等：右側の塊が本物の「鳴いた牌」かどうかを枚数とすき間から判定する。
     */
    fun isPlausibleMeldSplit(
        leftLen: Int,
        rightLen: Int,
        gap: Float,
        refW: Float,
    ): Boolean {
        if (gap <= refW * 1.35f) return false
        if (leftLen >= 13) return true
        for (full in intArrayOf(13, 14)) {
            val diff = full - leftLen
            if (diff > 0 && diff % 3 == 0) {
                val melds = diff / 3
                if (rightLen in (3 * melds)..(4 * melds)) return true
            }
        }
        return false
    }

    fun hasInternalGap(tiles: List<DetectedTile>): Boolean {
        if (tiles.size < 2) return false
        val ordered = tiles.sortedBy { it.x }
        val widths = ordered.filter { it.width > 0 }.map { it.width.toFloat() }
        if (widths.isEmpty()) return false
        val mw = TemplateMatcher.medianFloat(widths)
        for (i in 1 until ordered.size) {
            val gap = ordered[i].x - (ordered[i - 1].x + ordered[i - 1].width)
            if (gap >= mw * 0.65f) return true
        }
        return false
    }

    fun pickHandRowAi(
        tiles: List<DetectedTile>,
        preferBottom: Boolean,
    ): Triple<List<DetectedTile>, Int, Int> {
        if (tiles.isEmpty()) return Triple(emptyList(), 0, 0)
        val rows = mutableListOf<MutableList<DetectedTile>>()
        for (t in tiles.sortedBy { it.y + it.height / 2f }) {
            val center = t.y + t.height / 2f
            val match = rows.firstOrNull { r ->
                val rh = TemplateMatcher.medianFloat(r.map { it.height.toFloat() })
                val rc = TemplateMatcher.medianFloat(r.map { it.y + it.height / 2f })
                abs(center - rc) <= max(1f, rh) * 0.45f && (t.height / max(1f, rh)) in 0.72f..1.38f
            }
            if (match != null) match.add(t) else rows.add(mutableListOf(t))
        }
        val rows2 = rows.filter { it.size >= 2 }.ifEmpty { rows }
        val biggest = rows2.maxOf { it.first().height }
        val bigRows = rows2.filter { it.first().height >= biggest * 0.85f }
        val bestRow = (if (preferBottom) {
            bigRows.maxWithOrNull(compareBy({ it.first().y }, { it.size }))
        } else {
            bigRows.maxWithOrNull(compareBy({ it.size }, { it.first().y }))
        })?.sortedBy { it.x } ?: return Triple(emptyList(), 0, 0)

        val mw = TemplateMatcher.medianFloat(bestRow.map { it.width.toFloat() })
        val filtered = if (mw > 0f) bestRow.filter { it.width >= mw * 0.65f }.ifEmpty { bestRow } else bestRow

        val deduped = mutableListOf(filtered.first())
        val minCenterDist = mw * 0.72f
        for (i in 1 until filtered.size) {
            val curr = filtered[i]
            val prev = deduped.last()
            if (abs((curr.x + curr.width / 2f) - (prev.x + prev.width / 2f)) < minCenterDist) {
                if (curr.score > prev.score) deduped[deduped.lastIndex] = curr
            } else {
                deduped.add(curr)
            }
        }

        val absorbed = TemplateMatcher.absorbLiftedTiles(deduped, tiles)
        val hand = mutableListOf(absorbed.first())
        var sideTiles = 0
        for (i in 1 until absorbed.size) {
            val prev = absorbed[i - 1]
            val curr = absorbed[i]
            val gap = (curr.x - (prev.x + prev.width)).toFloat()
            if (isPlausibleMeldSplit(hand.size, absorbed.size - i, gap, max(prev.width.toFloat(), mw))) {
                sideTiles = absorbed.size - i
                break
            }
            hand.add(curr)
        }
        val others = (tiles.size - absorbed.size).coerceAtLeast(0)
        return Triple(hand, sideTiles, others)
    }

    private fun detectOnCrop(
        env: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        confThreshold: Float,
        scaleOverride: Float? = null,
    ): List<DetectedTile> {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return emptyList()

        val fitScale = min(INPUT_SIZE.toFloat() / w, INPUT_SIZE.toFloat() / h)
        // scaleOverride は「縮める」方向だけ使う（640px の枠からはみ出さないように）
        val scale = if (scaleOverride != null) min(scaleOverride, fitScale) else fitScale
        val newW = (w * scale).roundToInt().coerceAtLeast(1)
        val newH = (h * scale).roundToInt().coerceAtLeast(1)
        val padLeft = ((INPUT_SIZE - newW) / 2f).roundToInt()
        val padTop = ((INPUT_SIZE - newH) / 2f).roundToInt()

        val canvasBmp = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val scaled = Bitmap.createScaledBitmap(crop, newW, newH, true)
        canvas.drawBitmap(scaled, padLeft.toFloat(), padTop.toFloat(), null)

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        canvasBmp.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        val area = INPUT_SIZE * INPUT_SIZE
        val inputData = FloatArray(3 * area)
        for (i in 0 until area) {
            val p = pixels[i]
            inputData[i] = ((p shr 16) and 0xFF) / 255f
            inputData[area + i] = ((p shr 8) and 0xFF) / 255f
            inputData[2 * area + i] = (p and 0xFF) / 255f
        }

        val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
        val rawOutput: Array<Array<FloatArray>> = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                result[0].value as Array<Array<FloatArray>>
            }
        }
        val preds = rawOutput[0] // [4 + numClasses][numBoxes]
        val numBoxes = preds[0].size
        val numClasses = min(CLASS_NAMES.size, preds.size - 4)
        val candidates = mutableListOf<DetectedTile>()

        for (b in 0 until numBoxes) {
            var bestCls = 0
            var bestConf = -1f
            for (c in 0 until numClasses) {
                val sc = preds[4 + c][b]
                if (sc > bestConf) {
                    bestConf = sc
                    bestCls = c
                }
            }
            if (bestConf < confThreshold) continue
            val cx = preds[0][b]
            val cy = preds[1][b]
            val bw = preds[2][b]
            val bh = preds[3][b]

            val x1 = ((cx - bw / 2f - padLeft) / scale).coerceIn(0f, w.toFloat())
            val y1 = ((cy - bh / 2f - padTop) / scale).coerceIn(0f, h.toFloat())
            val x2 = ((cx + bw / 2f - padLeft) / scale).coerceIn(0f, w.toFloat())
            val y2 = ((cy + bh / 2f - padTop) / scale).coerceIn(0f, h.toFloat())
            val boxW = x2 - x1
            val boxH = y2 - y1
            if (boxW < 8f || boxH < 8f) continue
            if (boxW > w * 0.6f && boxH > h * 0.9f) continue

            candidates.add(
                DetectedTile(
                    code = CLASS_NAMES[bestCls],
                    x = x1.roundToInt(),
                    y = y1.roundToInt(),
                    width = boxW.roundToInt(),
                    height = boxH.roundToInt(),
                    score = bestConf,
                )
            )
        }
        return TemplateMatcher.applyNms(candidates, 0.25f)
    }

    // 大きな画面を、AIが読みやすい大きさの窓に分けて読むときの設定（PC版 v10 と同じ）
    private const val TILE_WINDOW = 640
    private const val TILE_STRIDE = 480

    /**
     * AI（640px の入力）の中で、牌の幅がこのくらいになると一番よく読める。
     * スマホの画面で確かめた結果：約28〜40px でよく読め、100px 以上（大きすぎ）や 20px 未満（小さすぎ）は読めない。
     */
    private const val GOOD_TILE_PX_MIN = 20f
    private const val GOOD_TILE_PX_MAX = 48f
    private const val GOOD_TILE_PX = 32f

    private fun windowStarts(length: Int, window: Int, stride: Int): List<Int> {
        if (length <= window) return listOf(0)
        val points = (0 until (length - window) step stride).toMutableList()
        points.add(length - window)
        return points.distinct().sorted()
    }

    /** 画像を重なりのある窓に分けて読む（窓の切れ目にかかった牌は使わない）。 */
    private fun detectWindows(
        env: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        confThreshold: Float,
        window: Int,
    ): List<DetectedTile> {
        val w = crop.width
        val h = crop.height
        val stride = max(1, (window * 0.75f).toInt())
        val found = mutableListOf<DetectedTile>()
        val edge = 3
        for (y0 in windowStarts(h, window, stride)) {
            for (x0 in windowStarts(w, window, stride)) {
                val winW = min(window, w - x0)
                val winH = min(window, h - y0)
                val win = Bitmap.createBitmap(crop, x0, y0, winW, winH)
                for (t in detectOnCrop(env, session, win, confThreshold)) {
                    val cutLeft = x0 > 0 && t.x <= edge
                    val cutTop = y0 > 0 && t.y <= edge
                    val cutRight = x0 + winW < w && t.x + t.width >= winW - edge
                    val cutBottom = y0 + winH < h && t.y + t.height >= winH - edge
                    if (cutLeft || cutTop || cutRight || cutBottom) continue
                    found.add(t.copy(x = t.x + x0, y = t.y + y0))
                }
            }
        }
        return TemplateMatcher.applyNms(found, 0.35f)
    }

    /** 自信のある検出（0.5以上）の数。読み方を比べるときに使う。 */
    private fun confidentCount(tiles: List<DetectedTile>): Int = tiles.count { it.score >= 0.5f }

    /**
     * 牌がAIにとってちょうどよい大きさになるように縮め方を合わせて読む。
     * 1) まず全体を1回だけ読む（ふつうはこれで足りるので速い）
     * 2) 牌が大きすぎたら（範囲を狭く決めたときなど）、縮めて読み直す
     * 3) 牌が小さすぎたら、窓に分けて読み直す
     */
    private fun detectAdaptive(
        env: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        confThreshold: Float,
    ): List<DetectedTile> {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return emptyList()
        val fitScale = min(INPUT_SIZE.toFloat() / w, INPUT_SIZE.toFloat() / h)
        val first = detectOnCrop(env, session, crop, confThreshold)
        if (first.isEmpty()) {
            // 何も見つからないときだけ、PC版と同じ 640px の窓で読み直す（大きな画面で牌が小さすぎる場合）
            return if (max(w, h) > (TILE_WINDOW * 1.5f).toInt()) {
                detectWindows(env, session, crop, confThreshold, TILE_WINDOW)
            } else {
                // 小さな範囲で牌が大きすぎる場合に備えて、縮めて読み直す
                val shrink = fitScale * 0.35f
                detectOnCrop(env, session, crop, confThreshold, shrink)
            }
        }
        val tilePx = TemplateMatcher.medianFloat(first.map { it.width.toFloat() })
        if (tilePx <= 0f) return first
        val inModel = tilePx * fitScale
        return when {
            inModel > GOOD_TILE_PX_MAX -> {
                val again = detectOnCrop(env, session, crop, confThreshold, GOOD_TILE_PX / tilePx)
                if (confidentCount(again) >= confidentCount(first)) again else first
            }
            inModel < GOOD_TILE_PX_MIN -> {
                val window = (INPUT_SIZE * tilePx / GOOD_TILE_PX).roundToInt().coerceIn(160, max(w, h))
                val again = detectWindows(env, session, crop, confThreshold, window)
                if (confidentCount(again) >= confidentCount(first)) again else first
            }
            else -> first
        }
    }

    private fun recognizeOnRegion(
        env: OrtEnvironment,
        session: OrtSession,
        image: Bitmap,
        region: ScanRegion,
        confThreshold: Float,
        preferBottom: Boolean,
    ): HandReading {
        val rx = region.x.coerceIn(0, image.width)
        val ry = region.y.coerceIn(0, image.height)
        val rw = region.width.coerceIn(0, image.width - rx)
        val rh = region.height.coerceIn(0, image.height - ry)
        if (rw <= 0 || rh <= 0) return HandReading(emptyList())

        val crop = Bitmap.createBitmap(image, rx, ry, rw, rh)
        val found = detectAdaptive(env, session, crop, confThreshold)
        val (hand, side, other) = pickHandRowAi(found, preferBottom)
        var best = HandReading(
            tiles = hand.map { it.copy(x = it.x + rx, y = it.y + ry) },
            scale = 1.0f,
            sideTiles = side,
            otherTiles = other,
            allFound = found.map { it.copy(x = it.x + rx, y = it.y + ry) },
        )

        val needsRetry = (best.tiles.size !in TemplateMatcher.VALID_HAND_COUNTS) ||
            (best.tiles.size < 14 && hasInternalGap(best.tiles))
        if (needsRetry && confThreshold > REGION_FALLBACK_CONF) {
            val lf = detectAdaptive(env, session, crop, REGION_FALLBACK_CONF)
            val (lh, ls, lo) = pickHandRowAi(lf, preferBottom)
            if (lh.size in (best.tiles.size + 1)..14 &&
                (lh.size in TemplateMatcher.VALID_HAND_COUNTS || !hasInternalGap(lh))
            ) {
                best = HandReading(
                    tiles = lh.map { it.copy(x = it.x + rx, y = it.y + ry) },
                    scale = 1.0f,
                    sideTiles = ls,
                    otherTiles = lo,
                    allFound = lf.map { it.copy(x = it.x + rx, y = it.y + ry) },
                )
            }
        }
        return best
    }

    fun recognizeHandAi(
        context: Context,
        screen: Bitmap,
        confThreshold: Float = 0.22f,
        searchRegion: ScanRegion? = null,
        useBandHint: Boolean = true,
    ): HandReading {
        val (env, session) = ensureSession(context)
        val w = screen.width
        val h = screen.height
        if (w <= 0 || h <= 0) return HandReading(emptyList())

        if (searchRegion != null) {
            return recognizeOnRegion(env, session, screen, searchRegion, confThreshold, false)
        }

        if (useBandHint) {
            val cached = synchronized(lock) { lastHandBand }
            if (cached != null && cached.first == w && cached.second == h) {
                val band = cached.third
                val hint = recognizeOnRegion(env, session, screen, band, confThreshold, true)
                if (hint.tiles.size in 10..14 &&
                    hint.sideTiles == 0 &&
                    hint.tiles.size in TemplateMatcher.VALID_HAND_COUNTS &&
                    !hasInternalGap(hint.tiles)
                ) {
                    val mw = TemplateMatcher.medianFloat(hint.tiles.map { it.width.toFloat() })
                    val leftOk = band.x == 0 || (hint.tiles.minOf { it.x } - band.x) >= mw * 0.8f
                    val rightOk = (band.x + band.width) >= w || ((band.x + band.width) - hint.tiles.maxOf { it.x + it.width }) >= mw * 0.8f
                    if (leftOk && rightOk) return hint
                }
            }
        }

        val foundFull = detectAdaptive(env, session, screen, confThreshold)
        val (hf, sf, of) = pickHandRowAi(foundFull, true)
        var best = HandReading(hf, 1.0f, sf, of, foundFull)

        if (best.tiles.size < 8 && h >= 200) {
            val splitY = (h * 0.5f).toInt()
            val bot = recognizeOnRegion(env, session, screen, ScanRegion(0, splitY, w, h - splitY), confThreshold, true)
            if (bot.tiles.size > best.tiles.size) best = bot
        }

        if (best.tiles.size >= 4) {
            val mw = TemplateMatcher.medianFloat(best.tiles.map { it.width.toFloat() })
            val mh = TemplateMatcher.medianFloat(best.tiles.map { it.height.toFloat() })
            if (mw > 0f && mh > 0f) {
                val zx1 = (best.tiles.minOf { it.x } - mw * 3.0f).toInt().coerceAtLeast(0)
                val zx2 = (best.tiles.maxOf { it.x + it.width } + mw * 3.0f).toInt().coerceAtMost(w)
                val zy1 = (best.tiles.minOf { it.y } - mh * 1.5f).toInt().coerceAtLeast(0)
                val zy2 = (best.tiles.maxOf { it.y + it.height } + mh * 1.5f).toInt().coerceAtMost(h)
                if ((zx2 - zx1) < w * 0.88f || (zy2 - zy1) < h * 0.50f) {
                    val zoomed = recognizeOnRegion(env, session, screen, ScanRegion(zx1, zy1, zx2 - zx1, zy2 - zy1), confThreshold, true)
                    if (zoomed.tiles.size in best.tiles.size..14 ||
                        (zoomed.tiles.size in TemplateMatcher.VALID_HAND_COUNTS && best.tiles.size !in TemplateMatcher.VALID_HAND_COUNTS)
                    ) {
                        best = zoomed
                    }
                }
                if (best.tiles.size >= 10 && best.sideTiles == 0 && !hasInternalGap(best.tiles)) {
                    val cx = (best.tiles.minOf { it.x } + best.tiles.maxOf { it.x + it.width }) / 2f
                    val halfW = max((best.tiles.maxOf { it.x + it.width } - best.tiles.minOf { it.x }) / 2f + mw * 3.0f, mw * 8.5f)
                    val bx1 = (cx - halfW).roundToInt().coerceAtLeast(0)
                    val bx2 = (cx + halfW).roundToInt().coerceAtMost(w)
                    val by1 = (best.tiles.minOf { it.y } - mh * 1.5f).toInt().coerceAtLeast(0)
                    val by2 = (best.tiles.maxOf { it.y + it.height } + mh * 1.5f).toInt().coerceAtMost(h)
                    synchronized(lock) {
                        lastHandBand = Triple(w, h, ScanRegion(bx1, by1, bx2 - bx1, by2 - by1))
                    }
                }
            }
        }
        return best
    }

    fun recognizeHandHybrid(
        context: Context,
        screen: Bitmap,
        templatesDir: File,
        confThreshold: Float = 0.22f,
        templateThreshold: Float = HYBRID_TEMPLATE_THRESHOLD,
        searchRegion: ScanRegion? = null,
        useBandHint: Boolean = true,
    ): HandReading {
        val ai = recognizeHandAi(context, screen, confThreshold, searchRegion, useBandHint)
        if (ai.tiles.isEmpty()) return ai
        val baseTpls = TemplateMatcher.loadTileTemplates(templatesDir)
        if (baseTpls.isEmpty()) return ai

        val aiMw = TemplateMatcher.medianFloat(ai.tiles.map { it.width.toFloat() })
        val tplMw = TemplateMatcher.medianFloat(baseTpls.values.map { it.width.toFloat() })
        val ratio = if (tplMw > 0f) aiMw / tplMw else 1.0f
        val scales = if (ratio in 0.92f..1.08f) listOf(1.0f) else listOf(ratio, 1.0f)
        val scaledSets = scales.map { TemplateMatcher.getScaledTemplates(templatesDir, it) }

        val refined = ai.tiles.map { tile ->
            val px = max(6, (tile.width * 0.22f).toInt())
            val pyTop = max(12, (tile.height * 0.75f).toInt())
            val pyBot = max(8, (tile.height * 0.30f).toInt())
            val x1 = (tile.x - px).coerceAtLeast(0)
            val x2 = (tile.x + tile.width + px).coerceAtMost(screen.width)
            val y1 = (tile.y - pyTop).coerceAtLeast(0)
            val y2 = (tile.y + tile.height + pyBot).coerceAtMost(screen.height)
            if (x2 <= x1 || y2 <= y1) return@map tile

            val patch = Bitmap.createBitmap(screen, x1, y1, x2 - x1, y2 - y1)
            val tileCx = tile.x + tile.width / 2f
            val maxCxDiff = max(6f, tile.width * 0.35f)

            var bestCode: String? = null
            var bestScore = -1f
            var bestX = 0
            var bestY = 0
            var bestDict: Map<String, Bitmap>? = null

            val priority = mutableListOf(tile.code)
            Tiles.RED_FIVE_PAIRS[tile.code]?.let { priority.add(it) }
            val firstDict = scaledSets.first()
            for (code in priority) {
                val tpl = firstDict[code] ?: continue
                if (tpl.width > patch.width || tpl.height > patch.height) continue
                val r = TemplateMatcher.matchBestInRange(patch, tpl)
                if (r.score <= bestScore) continue
                if (abs(x1 + r.x + tpl.width / 2f - tileCx) > maxCxDiff) continue
                bestScore = r.score; bestCode = code; bestX = r.x; bestY = r.y; bestDict = firstDict
            }

            if (bestCode == null || bestScore < HYBRID_FAST_ACCEPT) {
                for ((sIdx, dict) in scaledSets.withIndex()) {
                    for ((code, tpl) in dict) {
                        if (sIdx == 0 && code in priority) continue
                        if (tpl.width > patch.width || tpl.height > patch.height) continue
                        val r = TemplateMatcher.matchBestInRange(patch, tpl)
                        if (r.score <= bestScore) continue
                        if (abs(x1 + r.x + tpl.width / 2f - tileCx) > maxCxDiff) continue
                        bestScore = r.score; bestCode = code; bestX = r.x; bestY = r.y; bestDict = dict
                        if (bestScore >= HYBRID_FAST_ACCEPT) break
                    }
                    if (bestScore >= HYBRID_FAST_ACCEPT) break
                }
            }

            if (bestCode != null && bestDict != null && bestCode in Tiles.RED_FIVE_PAIRS) {
                val resolved = TemplateMatcher.resolveRedFiveTie(patch, bestDict, bestCode, bestScore, bestX, bestY, tileCx, x1, maxCxDiff)
                bestCode = resolved.first; bestScore = resolved.second
            }

            val accept = bestScore >= templateThreshold ||
                (tile.score < HYBRID_LOW_AI_CONF && bestScore >= HYBRID_LOW_AI_TEMPLATE_THRESHOLD)
            if (bestCode != null && accept) {
                tile.copy(code = bestCode, score = bestScore)
            } else {
                tile
            }
        }.toMutableList()

        // 大きく欠落したときは横帯に絞ってテンプレート照合へフォールバック
        val needsStripFallback = baseTpls.size >= 10 && refined.size >= 2 && (
            refined.size !in TemplateMatcher.VALID_HAND_COUNTS ||
                hasInternalGap(refined) ||
                (refined.size <= 8 && ai.sideTiles < 4)
            )
        if (needsStripFallback) {
            val mh = TemplateMatcher.medianFloat(refined.map { it.height.toFloat() })
            if (mh > 0f) {
                val sx1 = searchRegion?.x?.coerceIn(0, screen.width) ?: 0
                val sx2 = searchRegion?.let { (it.x + it.width).coerceIn(0, screen.width) } ?: screen.width
                val sy1 = (refined.minOf { it.y } - mh * 1.1f).roundToInt().coerceAtLeast(0)
                val sy2 = (refined.maxOf { it.y + it.height } + mh * 0.6f).roundToInt().coerceAtMost(screen.height)
                if (sx2 > sx1 && sy2 > sy1) {
                    val tplReading = TemplateMatcher.recognizeHandByTemplates(
                        screen, templatesDir, threshold = 0.82f,
                        searchRegion = ScanRegion(sx1, sy1, sx2 - sx1, sy2 - sy1),
                        useBandHint = false,
                    )
                    if (tplReading.tiles.size in (refined.size + 1)..14) return tplReading
                }
            }
        }

        return ai.copy(tiles = refined)
    }
}
