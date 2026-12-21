package com.mahjongassist.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mahjongassist.R
import com.mahjongassist.data.AutoRegister
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.engine.CallAdvisor
import com.mahjongassist.model.Tiles
import com.mahjongassist.service.AssistForegroundService
import com.mahjongassist.vision.AiRecognizer
import com.mahjongassist.vision.ScanRegion
import com.mahjongassist.vision.TemplateMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 牌画像（37種）と鳴き／リーチ／ロンボタン（5種）を指で囲んで登録する画面。
 */
class TileRegisterActivity : AppCompatActivity() {
    private lateinit var profileStore: GameProfileStore
    private lateinit var ivScreen: ImageView
    private lateinit var viewBox: View
    private lateinit var ivPreview: ImageView
    private lateinit var spinnerItem: Spinner
    private lateinit var tvItemInfo: TextView

    private val items: List<Pair<String, String>> =
        Tiles.ALL_TILES.map { it.code to it.label } + CallAdvisor.CALL_BUTTON_ITEMS

    private var captured: Bitmap? = null
    private var startX = 0f
    private var startY = 0f
    private var selectedBox: ScanRegion? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tile_register)
        profileStore = GameProfileStore(this)

        val profile = profileStore.getCurrent()
        findViewById<TextView>(R.id.tvRegGame).text = "牌の画像を登録する（${profile.name}）"

        ivScreen = findViewById(R.id.ivRegScreen)
        viewBox = findViewById(R.id.viewRegBox)
        ivPreview = findViewById(R.id.ivRegPreview)
        spinnerItem = findViewById(R.id.spinnerRegItem)
        tvItemInfo = findViewById(R.id.tvRegItemInfo)

        // 開いた瞬間の画面はこのアプリ自身なので、その前に見えていたゲーム画面を使う
        captured = AssistForegroundService.instance?.getLastGameFrame()
        if (captured != null) {
            ivScreen.setImageBitmap(captured)
        } else {
            Toast.makeText(this, "「画面取り込みを開始」して麻雀ゲームの画面を一度表示してから開くと、牌を切り抜けます。", Toast.LENGTH_LONG).show()
        }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, items.map { it.second })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerItem.adapter = adapter
        spinnerItem.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                refreshPreview()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        ivScreen.setOnTouchListener { _, event ->
            val bmp = captured ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    viewBox.visibility = View.VISIBLE
                    updateBox(startX, startY, startX, startY)
                    true
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    updateBox(startX, startY, event.x, event.y)
                    selectedBox = mapViewRectToBitmap(bmp, startX, startY, event.x, event.y)
                    true
                }
                else -> false
            }
        }

        findViewById<Button>(R.id.btnRegSave).setOnClickListener { saveSelected() }
        findViewById<Button>(R.id.btnRegDelete).setOnClickListener { deleteSelected() }
        findViewById<Button>(R.id.btnRegAutoBatch).setOnClickListener { runAutoBatchRegister() }
    }

    private fun currentCode(): String = items[spinnerItem.selectedItemPosition.coerceIn(items.indices)].first

    private fun refreshPreview() {
        val profile = profileStore.getCurrent()
        val file = File(profile.templatesDir, "${currentCode()}.png")
        if (file.isFile) {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            ivPreview.setImageBitmap(bmp)
            tvItemInfo.text = if (bmp != null) "登録済み（${bmp.width}×${bmp.height}px）" else "登録済み"
        } else {
            ivPreview.setImageDrawable(null)
            tvItemInfo.text = "未登録"
        }
    }

    private fun saveSelected() {
        val bmp = captured ?: run {
            Toast.makeText(this, "先に画面を取り込んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        val box = selectedBox ?: run {
            Toast.makeText(this, "牌またはボタンを指で囲んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        if (box.width < 8 || box.height < 8) {
            Toast.makeText(this, "もう少し広く囲んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        val crop = Bitmap.createBitmap(bmp, box.x, box.y, box.width, box.height)
        val profile = profileStore.getCurrent()
        AutoRegister.saveTileTemplate(profile.templatesDir, currentCode(), crop)
        TemplateMatcher.clearTemplateCaches()
        AssistForegroundService.instance?.updateStatusInfo()
        refreshPreview()
        Toast.makeText(this, "保存しました。", Toast.LENGTH_SHORT).show()
    }

    private fun deleteSelected() {
        val profile = profileStore.getCurrent()
        val file = File(profile.templatesDir, "${currentCode()}.png")
        if (file.isFile) {
            file.delete()
            TemplateMatcher.clearTemplateCaches()
            AssistForegroundService.instance?.updateStatusInfo()
            refreshPreview()
            Toast.makeText(this, "削除しました。", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runAutoBatchRegister() {
        val bmp = captured ?: run {
            Toast.makeText(this, "先に画面を取り込んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        val profile = profileStore.getCurrent()
        val region = profileStore.loadScanRegion(profile.scanRegionFile)
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.Default) {
                val reading = AiRecognizer.recognizeHandAi(
                    this@TileRegisterActivity, bmp, searchRegion = region, useBandHint = false,
                )
                AutoRegister.autoRegisterFromTiles(bmp, reading.tiles, profile.templatesDir)
            }
            TemplateMatcher.clearTemplateCaches()
            AssistForegroundService.instance?.updateStatusInfo()
            refreshPreview()
            val msg = if (saved.isNotEmpty()) {
                "未登録の牌を ${saved.size} 種まとめて登録しました（既存は上書きなし）。"
            } else {
                "新しく登録できる未登録の牌は見つかりませんでした。"
            }
            Toast.makeText(this@TileRegisterActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        AppVisibility.onResumed()
    }

    override fun onPause() {
        AppVisibility.onPaused()
        super.onPause()
    }

    private fun updateBox(x1: Float, y1: Float, x2: Float, y2: Float) {
        val left = min(x1, x2).roundToInt()
        val top = min(y1, y2).roundToInt()
        val w = max(1, (max(x1, x2) - left).roundToInt())
        val h = max(1, (max(y1, y2) - top).roundToInt())
        viewBox.layoutParams = FrameLayout.LayoutParams(w, h).apply {
            leftMargin = left
            topMargin = top
        }
    }

    private fun mapViewRectToBitmap(bmp: Bitmap, x1: Float, y1: Float, x2: Float, y2: Float): ScanRegion? {
        val vw = ivScreen.width.toFloat()
        val vh = ivScreen.height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val scale = min(vw / bmp.width, vh / bmp.height)
        val offX = (vw - bmp.width * scale) / 2f
        val offY = (vh - bmp.height * scale) / 2f
        val bx1 = ((min(x1, x2) - offX) / scale).roundToInt().coerceIn(0, bmp.width - 1)
        val by1 = ((min(y1, y2) - offY) / scale).roundToInt().coerceIn(0, bmp.height - 1)
        val bx2 = ((max(x1, x2) - offX) / scale).roundToInt().coerceIn(bx1 + 1, bmp.width)
        val by2 = ((max(y1, y2) - offY) / scale).roundToInt().coerceIn(by1 + 1, bmp.height)
        return ScanRegion(bx1, by1, bx2 - bx1, by2 - by1)
    }
}
