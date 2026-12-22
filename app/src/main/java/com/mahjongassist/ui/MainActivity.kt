package com.mahjongassist.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.mahjongassist.R
import com.mahjongassist.data.GameProfile
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.engine.TargetYaku
import com.mahjongassist.model.Tiles
import com.mahjongassist.service.AssistForegroundService
import com.mahjongassist.service.HandSlotState
import com.mahjongassist.vision.ReadingMode
import kotlinx.coroutines.launch

/**
 * メイン画面（初心者向けの日本語UI）。
 * PC版 v10 の全機能（ハイブリッド／AI／登録画像、狙う役8種、鳴き補助ON/OFF、
 * ゲーム別プロファイル、リセット（再起動）、手動修正、自動読み込み約0.5秒ごと）を搭載。
 */
class MainActivity : AppCompatActivity() {
    private lateinit var profileStore: GameProfileStore
    private lateinit var tvHeadline: TextView
    private lateinit var tvSummary: TextView
    private lateinit var tvDetail: TextView
    private lateinit var tvPermissionStatus: TextView
    private lateinit var tvStatusInfo: TextView
    private lateinit var btnToggleCapture: Button
    private lateinit var spinnerGame: Spinner
    private lateinit var spinnerTargetYaku: Spinner
    private lateinit var cbCallAssist: CheckBox
    private lateinit var rgMode: RadioGroup
    private lateinit var cbAutoScan: CheckBox
    private lateinit var cbAutoRegister: CheckBox
    private lateinit var llHandSlots: LinearLayout

    private var profiles: List<GameProfile> = emptyList()
    private var suppressSpinnerCallback = false
    private var currentSlots: MutableList<HandSlotState> = mutableListOf()
    private var slotSpinners: MutableList<Spinner> = mutableListOf()
    /** 最後に読み取り結果から受け取った手牌。画面で直している途中の内容を、ほかの更新で消さないために使う。 */
    private var lastStateSlots: List<HandSlotState>? = null

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, AssistForegroundService::class.java).apply {
                action = AssistForegroundService.ACTION_START
                putExtra(AssistForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(AssistForegroundService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
        } else {
            Toast.makeText(this, "画面取り込みがキャンセルされました。", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        requestMediaProjection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        profileStore = GameProfileStore(this)

        bindViews()
        setupGameSpinner()
        setupTargetYakuSpinner()
        setupButtons()
        syncControlsFromState()
        observeServiceState()
    }

    /** 画面を開き直したときも、今の設定（読み取り方・狙う役など）を画面に正しく出す。 */
    private fun syncControlsFromState() {
        val st = AssistForegroundService.uiState.value
        spinnerTargetYaku.setSelection(TargetYaku.entries.indexOf(st.targetYaku).coerceAtLeast(0))
        cbCallAssist.isChecked = st.callAssistEnabled
        rgMode.check(
            when (st.readingMode) {
                ReadingMode.AI -> R.id.rbAi
                ReadingMode.TEMPLATE -> R.id.rbTemplate
                ReadingMode.HYBRID -> R.id.rbHybrid
            }
        )
        cbAutoScan.isChecked = st.autoScanEnabled
        cbAutoRegister.isChecked = st.autoRegisterEnabled
    }

    override fun onPause() {
        AppVisibility.onPaused()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        AppVisibility.onResumed()
        updatePermissionText(AssistForegroundService.uiState.value.isCapturing)
        AssistForegroundService.instance?.updateStatusInfo()
    }

    private fun bindViews() {
        tvHeadline = findViewById(R.id.tvHeadline)
        tvSummary = findViewById(R.id.tvSummary)
        tvDetail = findViewById(R.id.tvDetail)
        tvPermissionStatus = findViewById(R.id.tvPermissionStatus)
        tvStatusInfo = findViewById(R.id.tvStatusInfo)
        btnToggleCapture = findViewById(R.id.btnToggleCapture)
        spinnerGame = findViewById(R.id.spinnerGame)
        spinnerTargetYaku = findViewById(R.id.spinnerTargetYaku)
        cbCallAssist = findViewById(R.id.cbCallAssist)
        rgMode = findViewById(R.id.rgMode)
        cbAutoScan = findViewById(R.id.cbAutoScan)
        cbAutoRegister = findViewById(R.id.cbAutoRegister)
        llHandSlots = findViewById(R.id.llHandSlots)
    }

    private fun setupGameSpinner() {
        refreshGameSpinner()
        spinnerGame.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (suppressSpinnerCallback) return
                val selected = profiles.getOrNull(pos) ?: return
                if (selected.id != profileStore.getCurrent().id) {
                    profileStore.selectProfile(selected.id)
                    AssistForegroundService.instance?.onProfileOrRegionChanged()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun refreshGameSpinner() {
        suppressSpinnerCallback = true
        profiles = profileStore.listProfiles()
        val current = profileStore.getCurrent()
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, profiles.map { it.name })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerGame.adapter = adapter
        val idx = profiles.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
        spinnerGame.setSelection(idx)
        suppressSpinnerCallback = false
    }

    private fun setupTargetYakuSpinner() {
        val items = TargetYaku.entries.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerTargetYaku.adapter = adapter
        spinnerTargetYaku.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                val yaku = TargetYaku.entries.getOrNull(pos) ?: TargetYaku.AUTO
                AssistForegroundService.instance?.setTargetYaku(yaku)
                    ?: AssistForegroundService.updateSettings { it.copy(targetYaku = yaku) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "重ね表示は許可済みです。", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleCapture.setOnClickListener {
            val running = AssistForegroundService.uiState.value.isCapturing
            if (running) {
                val stopIntent = Intent(this, AssistForegroundService::class.java).apply {
                    action = AssistForegroundService.ACTION_STOP
                }
                startService(stopIntent)
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    requestMediaProjection()
                }
            }
        }

        findViewById<Button>(R.id.btnAddGame).setOnClickListener { showAddGameDialog() }
        findViewById<Button>(R.id.btnRenameGame).setOnClickListener { showRenameGameDialog() }
        findViewById<Button>(R.id.btnDeleteGame).setOnClickListener { confirmDeleteGame() }

        cbCallAssist.setOnCheckedChangeListener { _, checked ->
            AssistForegroundService.instance?.setCallAssistEnabled(checked)
                ?: AssistForegroundService.updateSettings { it.copy(callAssistEnabled = checked) }
        }

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbAi -> ReadingMode.AI
                R.id.rbTemplate -> ReadingMode.TEMPLATE
                else -> ReadingMode.HYBRID
            }
            AssistForegroundService.instance?.setReadingMode(mode)
                ?: AssistForegroundService.updateSettings { it.copy(readingMode = mode) }
        }

        cbAutoScan.setOnCheckedChangeListener { _, checked ->
            AssistForegroundService.instance?.setAutoScanEnabled(checked)
                ?: AssistForegroundService.updateSettings { it.copy(autoScanEnabled = checked) }
        }

        cbAutoRegister.setOnCheckedChangeListener { _, checked ->
            AssistForegroundService.instance?.setAutoRegisterEnabled(checked)
                ?: AssistForegroundService.updateSettings { it.copy(autoRegisterEnabled = checked) }
        }

        findViewById<Button>(R.id.btnScanNow).setOnClickListener {
            AssistForegroundService.instance?.triggerScanNow()
                ?: Toast.makeText(this, "先に「画面取り込みを開始」を押してください。", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnHideOverlay).setOnClickListener {
            AssistForegroundService.instance?.hideOverlay()
        }

        findViewById<Button>(R.id.btnReset).setOnClickListener {
            AssistForegroundService.instance?.resetAndRescan(rescan = true)
        }

        findViewById<Button>(R.id.btnRegion).setOnClickListener {
            startActivity(Intent(this, RegionSelectorActivity::class.java))
        }

        findViewById<Button>(R.id.btnRegister).setOnClickListener {
            startActivity(Intent(this, TileRegisterActivity::class.java))
        }

        findViewById<Button>(R.id.btnAddSlot).setOnClickListener {
            // v19：今選んでいる牌を先に覚えてから1枠足す（足すと、ほかの枠で選び直した牌が元に戻っていた）
            currentSlots = currentSlotsFromSpinners()
            currentSlots.add(HandSlotState(Tiles.ALL_TILES.first().code, null, edited = true))
            renderSlots()
        }

        findViewById<Button>(R.id.btnRecalc).setOnClickListener {
            val updated = mutableListOf<HandSlotState>()
            for (i in currentSlots.indices) {
                val sp = slotSpinners.getOrNull(i) ?: continue
                val label = sp.selectedItem as? String ?: continue
                if (label == Tiles.EXCLUDE_LABEL) continue
                val tile = Tiles.TILE_BY_LABEL[label] ?: continue
                updated.add(currentSlots[i].copy(code = tile.code))
            }
            val service = AssistForegroundService.instance
            if (service == null) {
                Toast.makeText(this, "先に「画面取り込みを開始」を押してください。", Toast.LENGTH_SHORT).show()
            } else {
                service.updateSlotsAndRecalculate(updated)
            }
        }
    }

    /** 画面の選択（直している途中の内容）を手牌のリストにする。「除外する」は空の牌として残す。 */
    private fun currentSlotsFromSpinners(): MutableList<HandSlotState> =
        currentSlots.mapIndexed { i, slot ->
            val label = slotSpinners.getOrNull(i)?.selectedItem as? String
            when {
                label == null -> slot
                label == Tiles.EXCLUDE_LABEL -> slot.copy(code = "", edited = true)
                else -> Tiles.TILE_BY_LABEL[label]?.let { slot.copy(code = it.code, edited = true) } ?: slot
            }
        }.toMutableList()

    private fun requestMediaProjection() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun observeServiceState() {
        lifecycleScope.launch {
            AssistForegroundService.uiState.collect { state ->
                tvHeadline.text = state.headline
                tvHeadline.setTextColor(state.headlineColor)
                tvSummary.text = state.summary
                tvDetail.text = state.detail
                if (state.statusInfo.isNotEmpty()) tvStatusInfo.text = state.statusInfo
                updatePermissionText(state.isCapturing)
                btnToggleCapture.text = getString(
                    if (state.isCapturing) R.string.btn_stop_capture else R.string.btn_start_capture
                )
                if (cbAutoScan.isChecked != state.autoScanEnabled) {
                    cbAutoScan.isChecked = state.autoScanEnabled
                }
                // v19：読み取り結果が新しくなった時だけ並べ直す。
                // 以前は見出しなどほかの表示が変わるたびに並べ直していて、手で足した枠や直した牌が消えていた。
                if (state.slots != lastStateSlots) {
                    lastStateSlots = state.slots
                    currentSlots = state.slots.toMutableList()
                    renderSlots()
                }
            }
        }
    }

    private fun updatePermissionText(capturing: Boolean) {
        val overlayTxt = if (Settings.canDrawOverlays(this)) "許可済み" else "未許可"
        val capTxt = if (capturing) "実行中" else "停止中"
        tvPermissionStatus.text = "重ね表示：$overlayTxt ／ 画面取り込み：$capTxt"
    }

    private fun renderSlots() {
        llHandSlots.removeAllViews()
        slotSpinners.clear()
        if (currentSlots.isEmpty()) {
            val tv = TextView(this).apply {
                text = "まだ牌を読み取っていません。"
                textSize = 12f
                setTextColor(0xFF5E5C64.toInt())
            }
            llHandSlots.addView(tv)
            return
        }
        val labels = listOf(Tiles.EXCLUDE_LABEL) + Tiles.ALL_TILES.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        currentSlots.forEachIndexed { idx, slot ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val tv = TextView(this).apply {
                text = "${idx + 1}枚目" + (if (slot.rect == null) "(手追加)" else "") + "："
                textSize = 12f
            }
            val sp = Spinner(this).apply {
                this.adapter = adapter
                val targetLabel = Tiles.codeToLabel(slot.code)
                val sel = labels.indexOf(targetLabel).coerceAtLeast(0)
                setSelection(sel)
            }
            row.addView(tv)
            row.addView(sp, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            llHandSlots.addView(row)
            slotSpinners.add(sp)
        }
    }

    private fun showAddGameDialog() {
        val input = EditText(this).apply { hint = "例：練習用ゲーム2" }
        AlertDialog.Builder(this)
            .setTitle("ゲームを追加する")
            .setView(input)
            .setPositiveButton("追加") { _, _ ->
                runCatching {
                    profileStore.addProfile(input.text.toString())
                }.onSuccess {
                    refreshGameSpinner()
                    AssistForegroundService.instance?.onProfileOrRegionChanged()
                }.onFailure {
                    Toast.makeText(this, it.message, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showRenameGameDialog() {
        val current = profileStore.getCurrent()
        val input = EditText(this).apply { setText(current.name) }
        AlertDialog.Builder(this)
            .setTitle("ゲーム名を変更する")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                runCatching {
                    profileStore.renameProfile(current.id, input.text.toString())
                }.onSuccess {
                    refreshGameSpinner()
                }.onFailure {
                    Toast.makeText(this, it.message, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun confirmDeleteGame() {
        val current = profileStore.getCurrent()
        if (current.id == GameProfileStore.DEFAULT_PROFILE_ID) {
            Toast.makeText(this, "最初の枠は削除できません。", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("ゲームを削除")
            .setMessage("「${current.name}」の登録画像・範囲設定をすべて消しますか？")
            .setPositiveButton("削除") { _, _ ->
                runCatching {
                    profileStore.deleteProfile(current.id)
                }.onSuccess {
                    refreshGameSpinner()
                    AssistForegroundService.instance?.onProfileOrRegionChanged()
                }.onFailure {
                    Toast.makeText(this, it.message, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }
}
