package com.mahjongassist.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.app.AlertDialog
import android.os.Bundle
import android.widget.Button
import android.widget.GridView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mahjongassist.R
import com.mahjongassist.data.AutoRegister
import com.mahjongassist.data.GameProfileStore
import com.mahjongassist.engine.CallAdvisor
import com.mahjongassist.model.Tiles
import com.mahjongassist.service.AssistForegroundService
import com.mahjongassist.vision.AiRecognizer
import com.mahjongassist.vision.TemplateMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 牌画像（37種）と鳴き／リーチ／ロンボタン（5種）を指で囲んで登録する画面。
 */
class TileRegisterActivity : AppCompatActivity() {
    private lateinit var profileStore: GameProfileStore
    private lateinit var ivScreen: ZoomSelectImageView
    private lateinit var gridItems: GridView
    private lateinit var itemsAdapter: RegisteredItemsAdapter
    private lateinit var tvItemInfo: TextView
    private lateinit var tvCount: TextView
    private var selectedPos = 0

    private val items: List<Pair<String, String>> =
        Tiles.ALL_TILES.map { it.code to it.label } + CallAdvisor.CALL_BUTTON_ITEMS

    private var captured: Bitmap? = null

    /** 写真・ファイルから選んだ画像を使っているとき true（読み取り範囲は画面の座標なので使わない）。 */
    private var fromFile = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val bmp = ImagePick.load(this, uri)
        if (bmp == null) {
            Toast.makeText(this, "画像を開けませんでした。", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        captured = bmp
        fromFile = true
        ivScreen.setImage(bmp)
        Toast.makeText(this, "選んだ画像（${bmp.width}×${bmp.height}px）から牌を囲めます。", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tile_register)
        profileStore = GameProfileStore(this)

        val profile = profileStore.getCurrent()
        findViewById<TextView>(R.id.tvRegGame).text = "牌の画像を登録する（${profile.name}）"

        ivScreen = findViewById(R.id.ivRegScreen)
        gridItems = findViewById(R.id.gvRegItems)
        tvItemInfo = findViewById(R.id.tvRegItemInfo)
        tvCount = findViewById(R.id.tvRegCount)

        // 開いた瞬間の画面はこのアプリ自身なので、その前に見えていたゲーム画面を使う
        captured = AssistForegroundService.instance?.getLastGameFrame()
        if (captured != null) {
            ivScreen.setImage(captured)
        } else {
            Toast.makeText(this, "ゲーム画面がまだないので、「写真・ファイルから画像を選ぶ」でゲームのスクリーンショットを選べます。", Toast.LENGTH_LONG).show()
        }

        // 登録できるもの全部を、登録した画像つきの一覧で見せる（押すと選べる）
        itemsAdapter = RegisteredItemsAdapter(this, items.map { (code, label) -> code to shortName(label) })
        itemsAdapter.templatesDir = profile.templatesDir
        gridItems.adapter = itemsAdapter
        gridItems.setOnItemClickListener { _, _, pos, _ ->
            selectedPos = pos
            itemsAdapter.selectedIndex = pos
            refreshPreview()
        }
        refreshPreview()

        findViewById<Button>(R.id.btnRegPickImage).setOnClickListener { pickImage.launch(ImagePick.MIME) }

        findViewById<Button>(R.id.btnRegSave).setOnClickListener { saveSelected() }
        findViewById<Button>(R.id.btnRegDelete).setOnClickListener { deleteSelected() }
        findViewById<Button>(R.id.btnRegAutoBatch).setOnClickListener { runAutoBatchRegister() }
    }

    private fun currentCode(): String = items[selectedPos.coerceIn(items.indices)].first

    private fun currentLabel(): String = items[selectedPos.coerceIn(items.indices)].second

    /** 一覧に出す短い名前（例：「一萬（1マン）」→「一萬」、「【鳴きボタン】ポン」→「ポン」）。 */
    private fun shortName(label: String): String =
        label.substringAfter("】").substringBefore("（")

    /** 選んでいる種類と登録の状態、登録済みの数を出し直す。 */
    private fun refreshPreview() {
        val profile = profileStore.getCurrent()
        val file = File(profile.templatesDir, "${currentCode()}.png")
        val state = if (file.isFile) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, o)
            "登録済み（${o.outWidth}×${o.outHeight}px）。囲んで「保存」で登録し直せます。"
        } else {
            "未登録。画像の中で囲んで「保存」を押すと登録されます。"
        }
        tvItemInfo.text = "選んでいる種類：${currentLabel()} … $state"
        val tileCount = Tiles.ALL_TILES.count { File(profile.templatesDir, "${it.code}.png").isFile }
        val btnCount = CallAdvisor.CALL_BUTTON_ITEMS.count { (code, _) -> File(profile.templatesDir, "$code.png").isFile }
        tvCount.text = "登録した画像の一覧（牌：$tileCount/${Tiles.ALL_TILES.size}種、ボタン：$btnCount/${CallAdvisor.CALL_BUTTON_ITEMS.size}種）"
        itemsAdapter.refresh()
    }

    private fun saveSelected() {
        val bmp = captured ?: run {
            Toast.makeText(this, "先に画面を取り込んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        val box = ivScreen.getSelection() ?: run {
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
        Toast.makeText(this, "「${currentLabel()}」の画像を保存しました。", Toast.LENGTH_SHORT).show()
    }

    private fun deleteSelected() {
        val profile = profileStore.getCurrent()
        val file = File(profile.templatesDir, "${currentCode()}.png")
        if (!file.isFile) {
            Toast.makeText(this, "「${currentLabel()}」はまだ登録されていません。", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("登録した画像を消す")
            .setMessage("「${currentLabel()}」の登録した画像を消しますか？\n消したあとは、もう一度囲んで登録し直せます。")
            .setPositiveButton("消す") { _, _ ->
                file.delete()
                TemplateMatcher.clearTemplateCaches()
                AssistForegroundService.instance?.updateStatusInfo()
                refreshPreview()
                Toast.makeText(this, "消しました。", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun runAutoBatchRegister() {
        val bmp = captured ?: run {
            Toast.makeText(this, "先に画面を取り込んでください。", Toast.LENGTH_SHORT).show()
            return
        }
        val profile = profileStore.getCurrent()
        val region = if (fromFile) null else profileStore.loadScanRegion(profile.scanRegionFile)
        val button = findViewById<Button>(R.id.btnRegAutoBatch)
        button.isEnabled = false
        Toast.makeText(this, "AIで読み取っています…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val (reading, saved) = withContext(Dispatchers.Default) {
                val r = AiRecognizer.recognizeHandAi(
                    this@TileRegisterActivity, bmp, searchRegion = region, useBandHint = false,
                )
                r to AutoRegister.autoRegisterFromTiles(bmp, r.tiles, profile.templatesDir)
            }
            button.isEnabled = true
            TemplateMatcher.clearTemplateCaches()
            AssistForegroundService.instance?.updateStatusInfo()
            refreshPreview()
            val msg = if (saved.isNotEmpty()) {
                "未登録の牌を ${saved.size} 種まとめて登録しました（既存は上書きなし）。"
            } else {
                val sure = reading.tiles.count { it.score >= AutoRegister.AUTO_REGISTER_MIN_SCORE }
                "新しく登録できる未登録の牌は見つかりませんでした。" +
                    "（AIが読めた牌：${reading.tiles.size}枚、自信がある牌：${sure}枚）"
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
}
