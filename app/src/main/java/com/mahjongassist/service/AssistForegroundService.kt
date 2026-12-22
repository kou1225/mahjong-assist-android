package com.mahjongassist.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.app.NotificationCompat
import com.mahjongassist.R
import com.mahjongassist.capture.ScreenCaptureManager
import com.mahjongassist.data.AutoRegister
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.engine.CallAdvisor
import com.mahjongassist.engine.CallAnalysis
import com.mahjongassist.engine.CallButtonsDetected
import com.mahjongassist.engine.DiscardAnalysis
import com.mahjongassist.engine.DiscardCalculator
import com.mahjongassist.engine.TargetYaku
import com.mahjongassist.model.Tiles
import com.mahjongassist.overlay.OverlayFrameView
import com.mahjongassist.overlay.OverlayManager
import com.mahjongassist.ui.AppVisibility
import com.mahjongassist.ui.MainActivity
import com.mahjongassist.vision.AiRecognizer
import com.mahjongassist.vision.DetectedTile
import com.mahjongassist.vision.HandReading
import com.mahjongassist.vision.ReadingMode
import com.mahjongassist.vision.ScanRegion
import com.mahjongassist.vision.TemplateMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

data class HandSlotState(
    val code: String,
    val rect: Rect?,
    val edited: Boolean = false,
)

data class AssistUiState(
    val isCapturing: Boolean = false,
    val headline: CharSequence = "まだ読み取っていません",
    val headlineColor: Int = 0xFF1F2328.toInt(),
    val summary: String = "まず「重ね表示を許可」と「画面取り込みを開始」を押してください。",
    val detail: String = "",
    val slots: List<HandSlotState> = emptyList(),
    val readingMode: ReadingMode = ReadingMode.HYBRID,
    val targetYaku: TargetYaku = TargetYaku.AUTO,
    val callAssistEnabled: Boolean = true,
    val autoScanEnabled: Boolean = false,
    val autoRegisterEnabled: Boolean = false,
    val statusInfo: String = "",
)

/**
 * 画面取り込み・自動読み取り（約0.5秒ごと）・オーバーレイ更新を担う Foreground Service。
 * v10 準拠：読み取り中にリセットが押された場合は世代番号で古い結果を破棄し、すぐ読み直す。
 */
class AssistForegroundService : Service() {
    companion object {
        const val ACTION_START = "com.mahjongassist.ACTION_START"
        const val ACTION_STOP = "com.mahjongassist.ACTION_STOP"
        const val ACTION_SCAN_FROM_NOTIFICATION = "com.mahjongassist.ACTION_SCAN_FROM_NOTIFICATION"
        const val ACTION_TOGGLE_AUTO_SCAN = "com.mahjongassist.ACTION_TOGGLE_AUTO_SCAN"

        /** 通知の「読み取る」を押してから、通知を閉じるのを待つ長さ。 */
        private const val NOTIFICATION_SCAN_TIMEOUT_MS = 10_000L
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val NOTIF_CHANNEL_ID = "mahjong_assist_capture"
        private const val NOTIF_ID = 1001
        private const val AUTO_SCAN_INTERVAL_MS = 450L
        private const val FRAME_CHANGE_RATIO_THRESHOLD = 0.002f

        private val _uiState = MutableStateFlow(AssistUiState())
        val uiState: StateFlow<AssistUiState> = _uiState.asStateFlow()

        @Volatile
        var instance: AssistForegroundService? = null
            private set

        /**
         * 取り込みを始める前（サービスがまだ動いていない時）に変えた設定も覚えておく。
         * これがないと、開始前に選んだ「読み取り方」や「狙う役」が開始時に初期値へ戻ってしまう。
         */
        fun updateSettings(transform: (AssistUiState) -> AssistUiState) {
            _uiState.value = transform(_uiState.value)
        }

        /** ゲーム画面の履歴として残す枚数（メモリを使いすぎない数）。 */
        private const val GAME_FRAME_HISTORY = 3

        /** アプリの画面を開く直前、この時間より前に取った画像を「ゲーム画面」として使う。 */
        private const val GAME_FRAME_MARGIN_MS = 500L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var overlayManager: OverlayManager
    private lateinit var profileStore: GameProfileStore

    private var autoScanJob: Job? = null
    private var scanJob: Job? = null
    private val scanGeneration = AtomicInteger(0)

    private var lastFrameBitmap: Bitmap? = null

    /** アプリの画面が出ていない時に取り込んだ画像（＝ゲーム画面）の履歴。新しい順。 */
    private val gameFrames = ArrayDeque<Pair<Long, Bitmap>>()
    private var lastDiscardRect: Rect? = null
    private var lastCallRects: List<Rect> = emptyList()
    private var lastButtons: CallButtonsDetected = CallButtonsDetected()
    private var lastReadingNotes: List<String> = emptyList()

    override fun onCreate() {
        super.onCreate()
        instance = this
        captureManager = ScreenCaptureManager(this)
        overlayManager = OverlayManager(this)
        profileStore = GameProfileStore(this)
        createNotificationChannel()
        updateStatusInfo()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundCompat()
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (data != null && resultCode != 0) {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val projection = mpm.getMediaProjection(resultCode, data)
                    overlayManager.enabled = true
                    captureManager.start(projection) {
                        // 画面の共有が止められた（ステータスバーの「共有を停止」など）
                        stopEverything()
                    }
                    synchronized(gameFrames) { gameFrames.clear() }
                    _uiState.value = _uiState.value.copy(isCapturing = true)
                    startAutoScan()
                }
            }
            ACTION_SCAN_FROM_NOTIFICATION -> scanFromNotification()
            ACTION_TOGGLE_AUTO_SCAN -> setAutoScanEnabled(!_uiState.value.autoScanEnabled)
            ACTION_STOP -> stopEverything()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            NOTIF_CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(ch)
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, AssistForegroundService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * 通知から操作できるようにする（ゲームの画面のまま使える）。
     * ・読み取る：通知を閉じたあとのゲーム画面を読む
     * ・自動読み込み ON/OFF
     * ・停止：画面取り込みを止める
     * 通知そのものを押すとメイン画面が開く。
     */
    private fun buildNotification(): Notification {
        val auto = _uiState.value.autoScanEnabled
        val openMain = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_mahjong)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(
                if (auto) getString(R.string.notif_text_auto_on) else getString(R.string.notif_text_auto_off)
            )
            .setContentIntent(openMain)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.notif_action_scan), servicePendingIntent(ACTION_SCAN_FROM_NOTIFICATION, 11))
            .addAction(
                0,
                getString(if (auto) R.string.notif_action_auto_off else R.string.notif_action_auto_on),
                servicePendingIntent(ACTION_TOGGLE_AUTO_SCAN, 12),
            )
            .addAction(0, getString(R.string.notif_action_stop), servicePendingIntent(ACTION_STOP, 13))
            .build()
    }

    /** 自動読み込みの ON/OFF が変わったら、通知のボタンの文字も変える。 */
    private fun refreshNotification() {
        if (!captureManager.isRunning()) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
    }

    private var notificationScanJob: Job? = null

    /**
     * 通知の「読み取る」：通知を開いている間の画面には通知が写っているので、
     * 通知が閉じて画面がゲームに戻り、落ち着いてから読む。
     */
    private fun scanFromNotification() {
        if (!captureManager.isRunning()) return
        notificationScanJob?.cancel()
        _uiState.value = _uiState.value.copy(
            headline = "通知を閉じると読み取ります",
            headlineColor = 0xFF1A5FB4.toInt(),
            summary = "通知を上にはらって閉じてください。",
        )
        notificationScanJob = scope.launch {
            val start = SystemClock.elapsedRealtime()
            val first = captureManager.captureScreen()
            var prev: Bitmap? = null
            var changedAt = 0L
            while (isActive && SystemClock.elapsedRealtime() - start < NOTIFICATION_SCAN_TIMEOUT_MS) {
                delay(250)
                if (AppVisibility.isAppUiOnScreen()) continue
                val cur = captureManager.captureScreen() ?: continue
                if (changedAt == 0L) {
                    // 通知が閉じて画面が変わるのを待つ
                    val moved = first == null ||
                        ScreenCaptureManager.computeRegionDiff(first, cur, null, null, emptyList()) > 0.02f
                    if (moved) changedAt = SystemClock.elapsedRealtime()
                    prev = cur
                    continue
                }
                val settled = prev != null &&
                    ScreenCaptureManager.computeRegionDiff(prev, cur, null, null, emptyList()) < FRAME_CHANGE_RATIO_THRESHOLD
                // ゲームの画面が動き続けていても、閉じてから1.5秒たったら読む
                if (settled || SystemClock.elapsedRealtime() - changedAt > 1_500L) {
                    rememberGameFrame(cur)
                    runScanOnBitmap(cur)
                    return@launch
                }
                prev = cur
            }
            if (isActive) {
                _uiState.value = _uiState.value.copy(
                    headline = "通知が閉じられなかったので読み取りませんでした",
                    headlineColor = 0xFFC01C28.toInt(),
                    summary = "通知の「読み取る」を押したら、通知を閉じてください。",
                )
            }
        }
    }

    /**
     * 最後に見えていたゲーム画面。
     * このアプリの画面（メイン・範囲設定・牌登録）が出ている間の画像は使わない。
     */
    fun getLastGameFrame(): Bitmap? {
        if (!AppVisibility.isAppUiOnScreen()) {
            // ゲームが前に出ている：今の画面をそのまま使う
            captureManager.captureScreen()?.let { rememberGameFrame(it); return it }
        }
        val limit = AppVisibility.lastShownAtMs - GAME_FRAME_MARGIN_MS
        synchronized(gameFrames) {
            return (gameFrames.firstOrNull { it.first <= limit } ?: gameFrames.lastOrNull())?.second
        }
    }

    private fun rememberGameFrame(bmp: Bitmap) {
        synchronized(gameFrames) {
            if (gameFrames.firstOrNull()?.second === bmp) return
            gameFrames.addFirst(SystemClock.elapsedRealtime() to bmp)
            while (gameFrames.size > GAME_FRAME_HISTORY) gameFrames.removeLast()
        }
    }

    fun setReadingMode(mode: ReadingMode) {
        _uiState.value = _uiState.value.copy(readingMode = mode)
        updateStatusInfo()
    }

    fun setTargetYaku(yaku: TargetYaku) {
        _uiState.value = _uiState.value.copy(targetYaku = yaku)
        if (_uiState.value.slots.isNotEmpty()) recalculateFromSlots(keepNotes = true)
    }

    fun setCallAssistEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(callAssistEnabled = enabled)
        if (_uiState.value.slots.isNotEmpty()) recalculateFromSlots(keepNotes = true)
        else if (!enabled) overlayManager.hideAll()
    }

    fun setAutoRegisterEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(autoRegisterEnabled = enabled)
    }

    fun setAutoScanEnabled(enabled: Boolean) {
        _uiState.value = _uiState.value.copy(autoScanEnabled = enabled)
        // 見張りのループは取り込み中ずっと動いていて、ON/OFF はループの中で見る
        if (enabled) lastFrameBitmap = null
        if (captureManager.isRunning() && autoScanJob?.isActive != true) startAutoScan()
        refreshNotification()
    }

    fun hideOverlay() {
        lastDiscardRect = null
        lastCallRects = emptyList()
        overlayManager.hideAll()
    }

    /**
     * v10 同等：読み取り中に押された場合でも世代番号を進めて古い結果を確実に捨て、すぐ読み直す。
     */
    fun resetAndRescan(rescan: Boolean = true) {
        scanGeneration.incrementAndGet()
        scanJob?.cancel()
        scanJob = null
        stopAutoScan()
        hideOverlay()
        AiRecognizer.clearAiCaches()
        lastFrameBitmap = null
        lastButtons = CallButtonsDetected()
        lastReadingNotes = emptyList()
        _uiState.value = _uiState.value.copy(
            headline = if (rescan) "リセットして読み直しています…" else "リセットしました",
            headlineColor = 0xFF1A5FB4.toInt(),
            summary = if (rescan) "位置やキャッシュを初期化して画面全体から読み直します。" else "",
            detail = "",
            slots = emptyList(),
        )
        updateStatusInfo()
        if (rescan && captureManager.isRunning()) {
            triggerScanNow()
        }
        if (captureManager.isRunning()) {
            startAutoScan()
        }
    }

    fun onProfileOrRegionChanged() {
        AiRecognizer.clearAiBandHint()
        lastFrameBitmap = null
        hideOverlay()
        updateStatusInfo()
    }

    fun updateStatusInfo() {
        val profile = profileStore.getCurrent()
        val tplCount = Tiles.ALL_TILES.count { java.io.File(profile.templatesDir, "${it.code}.png").isFile }
        val btnCount = CallAdvisor.CALL_BUTTON_ITEMS.count { (code, _) ->
            java.io.File(profile.templatesDir, "$code.png").isFile
        }
        val region = profileStore.loadScanRegion(profile.scanRegionFile)
        val regionTxt = if (region == null) "画面全体" else "指定範囲（${region.width}×${region.height}px）"
        val modelTxt = if (AiRecognizer.isModelAvailable(this)) "あり" else "なし"
        _uiState.value = _uiState.value.copy(
            statusInfo = "AIモデル：$modelTxt ／ 登録牌：$tplCount/37 ／ 鳴きボタン：$btnCount/5 ／ 範囲：$regionTxt"
        )
    }

    private fun startAutoScan() {
        stopAutoScan()
        autoScanJob = scope.launch {
            while (isActive && captureManager.isRunning()) {
                delay(AUTO_SCAN_INTERVAL_MS)
                // このアプリの画面が出ている間は、ゲーム画面ではないので読まない（結果を上書きしない）
                if (AppVisibility.isAppUiOnScreen()) continue
                if (scanJob?.isActive == true) continue
                val bmp = captureManager.captureScreen() ?: continue
                rememberGameFrame(bmp)
                if (!_uiState.value.autoScanEnabled) continue
                val prev = lastFrameBitmap
                val profile = profileStore.getCurrent()
                val region = profileStore.loadScanRegion(profile.scanRegionFile)
                if (prev != null) {
                    val diff = ScreenCaptureManager.computeRegionDiff(prev, bmp, region, lastDiscardRect, lastCallRects)
                    if (diff < FRAME_CHANGE_RATIO_THRESHOLD) {
                        if (CallAdvisor.hasRegisteredCallButtons(profile.templatesDir)) {
                            val btns = CallAdvisor.detectCallButtons(bmp, profile.templatesDir)
                            if (btns != lastButtons) {
                                lastButtons = btns
                                recalculateFromSlots(keepNotes = true)
                            }
                        }
                        continue
                    }
                }
                runScanOnBitmap(bmp)
            }
        }
    }

    private fun stopAutoScan() {
        autoScanJob?.cancel()
        autoScanJob = null
    }

    fun triggerScanNow() {
        if (!captureManager.isRunning()) {
            _uiState.value = _uiState.value.copy(
                headline = "画面取り込みが停止中です",
                headlineColor = 0xFFC01C28.toInt(),
                summary = "先に「画面取り込みを開始」を押してください。",
            )
            return
        }
        val bmp = getLastGameFrame()
        if (bmp == null) {
            _uiState.value = _uiState.value.copy(
                headline = "ゲーム画面がまだ取り込めていません",
                headlineColor = 0xFFC01C28.toInt(),
                summary = "麻雀ゲームの画面を一度表示してから、もう一度押してください。",
            )
            return
        }
        runScanOnBitmap(bmp)
    }

    private fun runScanOnBitmap(bmp: Bitmap) {
        val gen = scanGeneration.incrementAndGet()
        scanJob?.cancel()
        val mode = _uiState.value.readingMode
        val profile = profileStore.getCurrent()
        val region: ScanRegion? = profileStore.loadScanRegion(profile.scanRegionFile)
        val autoReg = _uiState.value.autoRegisterEnabled

        scanJob = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            val reading: HandReading = when (mode) {
                ReadingMode.HYBRID -> AiRecognizer.recognizeHandHybrid(
                    this@AssistForegroundService, bmp, profile.templatesDir, searchRegion = region, useBandHint = true,
                )
                ReadingMode.AI -> AiRecognizer.recognizeHandAi(
                    this@AssistForegroundService, bmp, searchRegion = region, useBandHint = true,
                )
                ReadingMode.TEMPLATE -> TemplateMatcher.recognizeHandByTemplates(
                    bmp, profile.templatesDir, searchRegion = region, useBandHint = true,
                )
            }
            val buttons = if (CallAdvisor.hasRegisteredCallButtons(profile.templatesDir)) {
                CallAdvisor.detectCallButtons(bmp, profile.templatesDir)
            } else {
                CallButtonsDetected()
            }

            // リセット後に終わった古い読み取り結果は破棄する（v10 修正）
            if (gen != scanGeneration.get()) return@launch

            lastFrameBitmap = bmp
            lastButtons = buttons
            val notes = mutableListOf<String>()
            if (reading.sideTiles > 0) {
                notes.add("※手牌の右に離れて並んだ牌が ${reading.sideTiles} 枚あったので、鳴いた牌とみなして外しました。")
            }
            if (reading.otherTiles > 0) {
                notes.add("※手牌の列のほかに ${reading.otherTiles} 枚（捨て牌など）が見つかりましたが、計算には入れていません。")
            }
            if (autoReg && mode != ReadingMode.TEMPLATE && reading.tiles.isNotEmpty()) {
                val saved = AutoRegister.autoRegisterFromTiles(bmp, reading.tiles, profile.templatesDir)
                if (saved.isNotEmpty()) {
                    notes.add("※未登録の牌を自動登録しました（${saved.size}種）")
                    updateStatusInfo()
                }
            }
            val sec = (SystemClock.elapsedRealtime() - startedAt) / 1000f
            notes.add("※読み取りにかかった時間：${"%.1f".format(sec)}秒（読めた牌：${reading.tiles.size}枚、AIの計算：${AiRecognizer.engineLabel}）")
            lastReadingNotes = notes

            val slots = reading.tiles.map { t ->
                HandSlotState(t.code, Rect(t.x, t.y, t.x + t.width, t.y + t.height))
            }
            _uiState.value = _uiState.value.copy(slots = slots)
            recalculateFromSlots(keepNotes = true)
        }
    }

    fun updateSlotsAndRecalculate(newSlots: List<HandSlotState>) {
        // 手動修正時は自動読み込みをOFFにして上書きを防ぐ
        if (_uiState.value.autoScanEnabled) {
            _uiState.value = _uiState.value.copy(autoScanEnabled = false)
            refreshNotification()
        }
        _uiState.value = _uiState.value.copy(slots = newSlots)
        recalculateFromSlots(keepNotes = false)
    }

    fun recalculateFromSlots(keepNotes: Boolean = false) {
        if (!keepNotes) lastReadingNotes = emptyList()
        val active = _uiState.value.slots.filter { it.code in Tiles.TILE_BY_CODE }
        if (active.isEmpty()) {
            hideOverlay()
            _uiState.value = _uiState.value.copy(
                headline = "牌が見つかりませんでした",
                headlineColor = 0xFFC01C28.toInt(),
                summary = "「読み取り範囲を設定」で手牌だけ囲むとうまく読めることがあります。",
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }

        val codes = active.map { it.code }
        val rects = active.map { it.rect }
        val yaku = _uiState.value.targetYaku

        if (codes.size in CallAdvisor.CALL_HAND_COUNTS) {
            if (!_uiState.value.callAssistEnabled) {
                hideOverlay()
                _uiState.value = _uiState.value.copy(
                    headline = "鳴きの補助はOFFです（ツモ待ち）",
                    headlineColor = 0xFF1F2328.toInt(),
                    summary = "今の手牌は ${codes.size} 枚です。牌を1枚引いて ${codes.size + 1} 枚になると切る牌を計算します。",
                    detail = lastReadingNotes.joinToString("\n"),
                )
                return
            }
            val callRes = CallAdvisor.analyzeCalls(codes, yaku)
            applyCallAnalysis(callRes, codes, rects, lastButtons)
            return
        }

        val discRes = DiscardCalculator.calculateBestDiscard(codes, yaku)
        applyDiscardAnalysis(discRes, codes, rects, lastButtons)
    }

    private fun applyCallAnalysis(
        res: CallAnalysis,
        codes: List<String>,
        rects: List<Rect?>,
        buttons: CallButtonsDetected,
    ) {
        if (res.errorMessage != null) {
            hideOverlay()
            _uiState.value = _uiState.value.copy(
                headline = "枚数が合いません",
                headlineColor = 0xFFC01C28.toInt(),
                summary = res.errorMessage,
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }

        if (buttons.hasRon) {
            overlayManager.showFrames(null, emptyList())
            overlayManager.showBanner("ロンしよう！（上がり！）", "ロンボタンを押して上がりましょう！", OverlayManager.COLOR_RIICHI, true)
        }

        if (res.currentShanten <= 0) {
            val waits = res.winningTiles.take(6).joinToString("・") { Tiles.shortLabel(it) }
            val waitText = if (waits.isNotEmpty()) "待ち：$waits → 相手から出たらロン！" else "鳴かず待ちがおすすめ"
            lastDiscardRect = null; lastCallRects = emptyList()
            overlayManager.showFrames(null, emptyList())
            if (buttons.anyDetected && !buttons.hasRon) {
                // v19：テンパイ中にポン・チー・カンのボタンが出ても鳴かない（無視してスキップ）
                overlayManager.showBanner(
                    "今はスルー（テンパイ中なので鳴かない）",
                    if (waits.isNotEmpty()) "待ち：$waits（出たらロン）" else "鳴かずに上がりを待つ",
                    OverlayManager.COLOR_SKIP,
                    true,
                )
            } else if (!buttons.hasRon) {
                overlayManager.showBanner("テンパイ中（${if (waits.isNotEmpty()) "${waits}が出たらロン！" else "鳴かず待ち"}）", "", OverlayManager.COLOR_CHI, false)
            }
            _uiState.value = _uiState.value.copy(
                headline = "テンパイ中（鳴かずに上がり待ち）",
                headlineColor = OverlayManager.COLOR_CHI,
                summary = waitText,
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }

        val pon = res.ponOptions
        val chi = res.chiOptions
        if (pon.isEmpty() && chi.isEmpty()) {
            val target = _uiState.value.targetYaku
            val hl = when {
                res.isClosed && target == TargetYaku.RIICHI -> "リーチ狙い中（鳴かずにツモ待ち）"
                res.isClosed && target in setOf(TargetYaku.CHIITOI, TargetYaku.KOKUSHI) -> "鳴かずにツモ待ち（指定役狙い中）"
                else -> "今は鳴かないのがおすすめ"
            }
            lastDiscardRect = null; lastCallRects = emptyList()
            overlayManager.showFrames(null, emptyList())
            if (buttons.anyDetected && !buttons.hasRon) {
                val msg = if (res.isClosed && target == TargetYaku.RIICHI) "今はスルー（リーチ狙い中）" else "今はスルー（鳴かない）"
                overlayManager.showBanner(msg, "今は鳴かずに進めるのがおすすめ", OverlayManager.COLOR_SKIP, true)
            } else if (!buttons.hasRon) {
                overlayManager.hideBanner()
            }
            _uiState.value = _uiState.value.copy(
                headline = hl,
                headlineColor = 0xFF1F2328.toInt(),
                summary = "今の状態：${res.currentShanten}向聴（テンパイまであと${res.currentShanten}枚）",
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }

        val ponNames = pon.take(3).joinToString("・") { Tiles.shortLabel(it.targetIndex34) }
        val chiNames = chi.take(3).joinToString("・") { Tiles.shortLabel(it.targetIndex34) }
        val ssb = SpannableStringBuilder()
        if (pon.isNotEmpty() && chi.isNotEmpty()) {
            val pTxt = "ポン：$ponNames"
            val cTxt = "チー：$chiNames"
            ssb.append(pTxt); ssb.setSpan(ForegroundColorSpan(OverlayManager.COLOR_PON), 0, pTxt.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.append(" ／ ")
            val start = ssb.length
            ssb.append(cTxt); ssb.setSpan(ForegroundColorSpan(OverlayManager.COLOR_CHI), start, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else if (pon.isNotEmpty()) {
            val pTxt = "ポンしてよい牌：$ponNames"
            ssb.append(pTxt); ssb.setSpan(ForegroundColorSpan(OverlayManager.COLOR_PON), 0, pTxt.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val cTxt = "チーしてよい牌（左から）：$chiNames"
            ssb.append(cTxt); ssb.setSpan(ForegroundColorSpan(OverlayManager.COLOR_CHI), 0, cTxt.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // 枠の色分け（ポン＝青、チー＝緑）
        val slotsByIdx = HashMap<Int, MutableList<Int>>()
        codes.forEachIndexed { idx, code ->
            if (rects[idx] == null) return@forEachIndexed
            val i34 = Tiles.TILE_BY_CODE[code]?.index34 ?: return@forEachIndexed
            slotsByIdx.getOrPut(i34) { mutableListOf() }.add(idx)
        }
        val colorBySlot = HashMap<Int, Int>()
        for (opt in chi.take(3)) {
            slotsByIdx[opt.useIndices34.first]?.firstOrNull()?.let { colorBySlot[it] = OverlayManager.COLOR_CHI }
            slotsByIdx[opt.useIndices34.second]?.firstOrNull()?.let { colorBySlot[it] = OverlayManager.COLOR_CHI }
        }
        for (opt in pon.take(3)) {
            slotsByIdx[opt.useIndices34.first]?.take(2)?.forEach { colorBySlot[it] = OverlayManager.COLOR_PON }
        }
        val frameItems = colorBySlot.entries.mapNotNull { (slot, col) -> rects[slot]?.let { OverlayFrameView.ColoredRect(it, col) } }
        lastDiscardRect = null
        lastCallRects = frameItems.map { it.rect }
        overlayManager.showFrames(null, frameItems)

        val first = pon.firstOrNull() ?: chi.first()
        val firstAfter = if (first.shantenAfter == 0) "テンパイ！" else "あと${first.shantenAfter}枚でテンパイ"
        val firstSub = if (first.callType == "pon") {
            "相手が【${Tiles.shortLabel(first.targetIndex34)}】を出したらポン → ${Tiles.shortLabel(first.discardIndex34)}を切る（$firstAfter）"
        } else {
            "左の人が【${Tiles.shortLabel(first.targetIndex34)}】を出したらチー → ${Tiles.shortLabel(first.discardIndex34)}を切る（$firstAfter）"
        }
        if (!buttons.hasRon) {
            overlayManager.showBanner(
                ssb,
                firstSub,
                if (pon.isNotEmpty()) OverlayManager.COLOR_PON else OverlayManager.COLOR_CHI,
                buttons.anyDetected,
            )
        }

        val lines = mutableListOf(
            "今の状態：${res.currentShanten}向聴（テンパイまであと${res.currentShanten}枚）",
            when {
                pon.isNotEmpty() && chi.isNotEmpty() -> "枠の見かた：青枠＝ポンに使う自分の牌 ／ 緑枠＝チーに使う自分の牌"
                pon.isNotEmpty() -> "枠の見かた：青枠＝ポンに使う自分の牌"
                else -> "枠の見かた：緑枠＝チーに使う自分の牌"
            },
        )
        for (opt in pon.take(2)) {
            val a = if (opt.shantenAfter == 0) "テンパイ！" else "あと${opt.shantenAfter}枚でテンパイ"
            lines.add("・相手が【${Tiles.index34ToLabel(opt.targetIndex34)}】を出したらポン → ${Tiles.index34ToLabel(opt.discardIndex34)} を切る（$a）")
        }
        for (opt in chi.take(2)) {
            val a = if (opt.shantenAfter == 0) "テンパイ！" else "あと${opt.shantenAfter}枚でテンパイ"
            lines.add("・左の人が【${Tiles.index34ToLabel(opt.targetIndex34)}】を出したらチー → ${Tiles.index34ToLabel(opt.discardIndex34)} を切る（$a）")
        }
        _uiState.value = _uiState.value.copy(
            headline = ssb,
            headlineColor = OverlayManager.COLOR_PON,
            summary = lines.joinToString("\n"),
            detail = lastReadingNotes.joinToString("\n"),
        )
    }

    private fun applyDiscardAnalysis(
        res: DiscardAnalysis,
        codes: List<String>,
        rects: List<Rect?>,
        buttons: CallButtonsDetected,
    ) {
        if (res.errorMessage != null) {
            hideOverlay()
            _uiState.value = _uiState.value.copy(
                headline = "枚数が合いません",
                headlineColor = 0xFFC01C28.toInt(),
                summary = res.errorMessage,
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }
        if (res.isAgari) {
            hideOverlay()
            _uiState.value = _uiState.value.copy(
                headline = "すでに上がり（和了）の形です！",
                headlineColor = OverlayManager.COLOR_CHI,
                summary = "今の状態：上がり",
                detail = lastReadingNotes.joinToString("\n"),
            )
            return
        }
        val best = res.bestCandidate ?: return
        val dRect = rects.getOrNull(best.handSlotIndex)
        lastDiscardRect = dRect

        // v19：テンパイ中（切ればテンパイの形も含む）はカンも案内しない
        val allowAnkan = _uiState.value.callAssistEnabled && res.currentShanten > 0 &&
            _uiState.value.targetYaku !in setOf(TargetYaku.RIICHI, TargetYaku.CHIITOI, TargetYaku.KOKUSHI)
        val ankanOk = if (allowAnkan) CallAdvisor.analyzeAnkan(codes).filter { it.isRecommended } else emptyList()
        val extraFrames = mutableListOf<OverlayFrameView.ColoredRect>()
        if (ankanOk.isNotEmpty()) {
            val okSet = ankanOk.map { it.tileIndex34 }.toSet()
            codes.forEachIndexed { idx, code ->
                if (Tiles.TILE_BY_CODE[code]?.index34 in okSet) {
                    rects[idx]?.let { extraFrames.add(OverlayFrameView.ColoredRect(it, OverlayManager.COLOR_KAN)) }
                }
            }
        }
        lastCallRects = extraFrames.map { it.rect }
        overlayManager.showFrames(dRect, extraFrames)

        when {
            buttons.hasRon -> overlayManager.showBanner("ロンしよう！（上がり！）", "ロンボタンを押して上がりましょう！", OverlayManager.COLOR_RIICHI, true)
            ankanOk.isNotEmpty() -> {
                val n = ankanOk.take(2).joinToString("・") { Tiles.shortLabel(it.tileIndex34) }
                overlayManager.showBanner("${n}はカンOK！", ankanOk.first().reason, OverlayManager.COLOR_KAN, buttons.hasKan)
            }
            _uiState.value.callAssistEnabled && buttons.hasKan ->
                overlayManager.showBanner("カンはしない（そのまま切る）", "赤い枠の牌を切るのが安全", OverlayManager.COLOR_SKIP, true)
            codes.size == 14 && (best.shantenAfter == 0 || buttons.hasRiichi) ->
                overlayManager.showBanner(
                    if (buttons.hasRiichi) "リーチしよう！（赤い枠の牌を切る）" else "リーチOK！（赤い枠の牌を切る）",
                    res.strategyNote,
                    OverlayManager.COLOR_RIICHI,
                    buttons.hasRiichi,
                )
            else -> overlayManager.hideBanner()
        }

        val suffix = if (res.adviceHeadline.isNotEmpty()) "（${res.adviceHeadline}）" else ""
        val discardTitle = "今切るべき牌：${Tiles.codeToLabel(best.tileCode)}$suffix"
        val headlineCs: CharSequence = if (ankanOk.isNotEmpty()) {
            val kanTag = "カンOK：${ankanOk.take(2).joinToString("・") { Tiles.shortLabel(it.tileIndex34) }}"
            SpannableStringBuilder().apply {
                append(discardTitle); setSpan(ForegroundColorSpan(OverlayManager.COLOR_DISCARD), 0, discardTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(" ／ ")
                val s = length
                append(kanTag); setSpan(ForegroundColorSpan(OverlayManager.COLOR_KAN), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            discardTitle
        }

        val useful = best.usefulTileIndices.take(8).joinToString("・") { Tiles.shortLabel(it) }
        val summary = buildString {
            append("今の状態：${if (res.currentShanten == 0) "テンパイ" else "${res.currentShanten}向聴"}\n")
            if (res.strategyNote.isNotEmpty()) append("${res.strategyNote}\n")
            append("切ったあと：${if (best.shantenAfter == 0) "テンパイ" else "${best.shantenAfter}向聴"} ／ 受け入れ：${best.ukeireCount}枚")
            if (useful.isNotEmpty()) append("（$useful）")
        }
        val detailLines = mutableListOf<String>()
        if (res.candidates.size > 1) {
            detailLines.add("その他の候補：")
            res.candidates.drop(1).take(3).forEachIndexed { idx, c ->
                detailLines.add("  ${idx + 2}. ${Tiles.codeToLabel(c.tileCode)}（受け入れ：${c.ukeireCount}枚）")
            }
        }
        detailLines.addAll(lastReadingNotes)
        _uiState.value = _uiState.value.copy(
            headline = headlineCs,
            headlineColor = OverlayManager.COLOR_DISCARD,
            summary = summary,
            detail = detailLines.joinToString("\n"),
        )
    }

    /**
     * 取り込みを止めて、重ね表示（赤枠・案内）を必ず消し、サービスも終わらせる。
     * 「画面取り込みを停止」・通知の「停止」・画面の共有を止めたとき・アプリを閉じたときに使う。
     */
    private fun stopEverything() {
        // 先に重ね表示を出せなくしてから消す（読み取り中の結果が後から枠を出さないように）
        overlayManager.enabled = false
        scanGeneration.incrementAndGet()
        stopAutoScan()
        scanJob?.cancel()
        notificationScanJob?.cancel()
        overlayManager.hideAll()
        overlayManager.destroy()
        captureManager.stop()
        lastDiscardRect = null
        lastCallRects = emptyList()
        _uiState.value = _uiState.value.copy(isCapturing = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 最近使ったアプリの一覧からアプリを閉じたときも、すべて止めて枠を消す。 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopEverything()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        overlayManager.enabled = false
        scanGeneration.incrementAndGet()
        stopAutoScan()
        scanJob?.cancel()
        notificationScanJob?.cancel()
        scope.cancel()
        overlayManager.destroy()
        captureManager.stop()
        instance = null
        super.onDestroy()
    }
}
