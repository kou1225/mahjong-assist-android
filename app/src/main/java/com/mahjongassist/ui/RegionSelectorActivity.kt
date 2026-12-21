package com.mahjongassist.ui

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.mahjongassist.R
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.service.AssistForegroundService

/**
 * 読み取り範囲を指でなぞって設定する画面。
 */
class RegionSelectorActivity : AppCompatActivity() {
    private lateinit var profileStore: GameProfileStore
    private lateinit var ivScreen: ZoomSelectImageView
    private lateinit var tvHint: TextView

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val bmp = ImagePick.load(this, uri)
        if (bmp == null) {
            Toast.makeText(this, "画像を開けませんでした。", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        ivScreen.setImage(bmp)
        tvHint.text = "選んだ画像（${bmp.width}×${bmp.height}px）で手牌の範囲を囲んでください。"
        warnIfSizeDiffers(bmp)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_region_selector)
        profileStore = GameProfileStore(this)

        ivScreen = findViewById(R.id.ivRegionScreen)
        tvHint = findViewById(R.id.tvRegionHint)
        ivScreen.boxColor = 0xFF1C71D8.toInt()
        ivScreen.onSelectionChanged = { reg ->
            if (reg != null) tvHint.text = "選択中：${reg.width}×${reg.height}px（「この範囲を保存」で確定）"
        }

        // 開いた瞬間の画面はこのアプリ自身なので、その前に見えていたゲーム画面を使う
        val captured = AssistForegroundService.instance?.getLastGameFrame()
        if (captured != null) {
            ivScreen.setImage(captured)
        } else {
            Toast.makeText(this, "ゲーム画面がまだないので、「写真・ファイルから画像を選ぶ」でゲームのスクリーンショットを選べます。", Toast.LENGTH_LONG).show()
        }

        findViewById<Button>(R.id.btnRegionPickImage).setOnClickListener { pickImage.launch(ImagePick.MIME) }

        findViewById<Button>(R.id.btnRegionSave).setOnClickListener {
            val reg = ivScreen.getSelection()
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

    /** 範囲は「取り込んだ画面」の座標で使うので、画像の大きさが画面と違うとずれることを知らせる。 */
    private fun warnIfSizeDiffers(bmp: android.graphics.Bitmap) {
        val bounds = windowManager.maximumWindowMetricsCompat()
        val (sw, sh) = bounds
        val same = (bmp.width == sw && bmp.height == sh) || (bmp.width == sh && bmp.height == sw)
        if (!same) {
            Toast.makeText(
                this,
                "この画像の大きさ（${bmp.width}×${bmp.height}）はスマホの画面（${sw}×${sh}）と違うので、範囲がずれることがあります。このスマホで撮ったスクリーンショットを選んでください。",
                Toast.LENGTH_LONG,
            ).show()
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
}

/** 画面全体の大きさ（px、回転を反映）。 */
fun android.view.WindowManager.maximumWindowMetricsCompat(): Pair<Int, Int> =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        val b = maximumWindowMetrics.bounds
        b.width() to b.height()
    } else {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        defaultDisplay.getRealMetrics(dm)
        dm.widthPixels to dm.heightPixels
    }
