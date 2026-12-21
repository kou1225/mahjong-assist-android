package com.mahjongassist.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.mahjongassist.R
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.service.AssistForegroundService
import com.mahjongassist.vision.ScanRegion
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 読み取り範囲を指でなぞって設定する画面。
 */
class RegionSelectorActivity : AppCompatActivity() {
    private lateinit var profileStore: GameProfileStore
    private lateinit var ivScreen: ImageView
    private lateinit var viewBox: View
    private lateinit var tvHint: TextView

    private var captured: Bitmap? = null
    private var startX = 0f
    private var startY = 0f
    private var selectedRegion: ScanRegion? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_region_selector)
        profileStore = GameProfileStore(this)

        ivScreen = findViewById(R.id.ivRegionScreen)
        viewBox = findViewById(R.id.viewRegionBox)
        tvHint = findViewById(R.id.tvRegionHint)

        // 開いた瞬間の画面はこのアプリ自身なので、その前に見えていたゲーム画面を使う
        captured = AssistForegroundService.instance?.getLastGameFrame()
        if (captured == null) {
            Toast.makeText(this, "先に「画面取り込みを開始」して、麻雀ゲームの画面を一度表示してから開いてください。", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        ivScreen.setImageBitmap(captured)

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
                    selectedRegion = mapViewRectToBitmap(bmp, startX, startY, event.x, event.y)
                    selectedRegion?.let {
                        tvHint.text = "選択中：${it.width}×${it.height}px（「この範囲を保存」で確定）"
                    }
                    true
                }
                else -> false
            }
        }

        findViewById<Button>(R.id.btnRegionSave).setOnClickListener {
            val reg = selectedRegion
            if (reg == null || reg.width < 20 || reg.height < 20) {
                Toast.makeText(this, "もう少し広く囲んでください。", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val profile = profileStore.getCurrent()
            profileStore.saveScanRegion(profile.scanRegionFile, reg)
            AssistForegroundService.instance?.onProfileOrRegionChanged()
            Toast.makeText(this, "読み取り範囲を保存しました。", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<Button>(R.id.btnRegionClear).setOnClickListener {
            val profile = profileStore.getCurrent()
            profileStore.saveScanRegion(profile.scanRegionFile, null)
            AssistForegroundService.instance?.onProfileOrRegionChanged()
            Toast.makeText(this, "画面全体に戻しました。", Toast.LENGTH_SHORT).show()
            finish()
        }

        findViewById<Button>(R.id.btnRegionCancel).setOnClickListener { finish() }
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
        val lp = FrameLayout.LayoutParams(w, h).apply {
            leftMargin = left
            topMargin = top
        }
        viewBox.layoutParams = lp
    }

    private fun mapViewRectToBitmap(bmp: Bitmap, x1: Float, y1: Float, x2: Float, y2: Float): ScanRegion? {
        val vw = ivScreen.width.toFloat()
        val vh = ivScreen.height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val scale = min(vw / bmp.width, vh / bmp.height)
        val dispW = bmp.width * scale
        val dispH = bmp.height * scale
        val offX = (vw - dispW) / 2f
        val offY = (vh - dispH) / 2f

        val bx1 = ((min(x1, x2) - offX) / scale).roundToInt().coerceIn(0, bmp.width - 1)
        val by1 = ((min(y1, y2) - offY) / scale).roundToInt().coerceIn(0, bmp.height - 1)
        val bx2 = ((max(x1, x2) - offX) / scale).roundToInt().coerceIn(bx1 + 1, bmp.width)
        val by2 = ((max(y1, y2) - offY) / scale).roundToInt().coerceIn(by1 + 1, bmp.height)
        return ScanRegion(bx1, by1, bx2 - bx1, by2 - by1)
    }
}
