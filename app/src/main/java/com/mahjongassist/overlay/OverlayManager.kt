package com.mahjongassist.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * ⑤ クリック透過・最前面の重ね表示（枠＋半透明の鳴き／リーチ／ロン案内バナー）。
 */
class OverlayManager(private val context: Context) {
    companion object {
        const val COLOR_DISCARD = 0xFFFF0000.toInt() // 赤：切る牌
        const val COLOR_PON = 0xFF1C71D8.toInt()     // 青：ポン
        const val COLOR_CHI = 0xFF26A269.toInt()     // 緑：チー
        const val COLOR_KAN = 0xFFFF2E93.toInt()     // ピンク：カン
        const val COLOR_RIICHI = 0xFFE66100.toInt()  // オレンジ：リーチ／ロン
        const val COLOR_SKIP = 0xFFE01B24.toInt()    // 赤：スルー
        const val BANNER_BG = 0xE01C2430.toInt()
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var frameView: OverlayFrameView? = null
    private var bannerLayout: LinearLayout? = null
    private var bannerTitle: TextView? = null
    private var bannerSub: TextView? = null

    /**
     * false の間は枠や案内を出さない。取り込みを止めた後に、読み取りの途中だった結果が
     * 遅れて届いて枠を出し直してしまう（止めたのに赤枠が残る）のを防ぐ。
     */
    @Volatile
    var enabled: Boolean = true

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun baseOverlayFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun ensureFrameView(): OverlayFrameView? {
        if (!canDrawOverlays()) return null
        frameView?.let { return it }
        val view = OverlayFrameView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseOverlayFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            // 切り欠き（カメラ穴）側やステータスバーの下にも枠を描けるようにする
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
            }
        }
        wm.addView(view, params)
        frameView = view
        return view
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    /** 今の画面の横幅（px、回転を反映）。 */
    private fun screenWidth(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds.width()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels
        }

    private fun ensureBannerView(): Triple<LinearLayout, TextView, TextView>? {
        if (!canDrawOverlays()) return null
        val existing = bannerLayout
        if (existing != null && bannerTitle != null && bannerSub != null) {
            return Triple(existing, bannerTitle!!, bannerSub!!)
        }
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 14, 24, 14)
            visibility = View.GONE
        }
        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            paint.isFakeBoldText = true
        }
        val sub = TextView(context).apply {
            setTextColor(0xFFD8E2EE.toInt())
            textSize = 12f
        }
        layout.addView(title)
        layout.addView(sub)

        // v18：案内はステータスバー（時計・電池）の下に、画面の中に収まるように出す。
        // 前は画面のいちばん上から48pxの所に出していたので、ステータスバーが出ているゲームでは上が隠れて見切れていた。
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // ステータスバー・ナビゲーションバー・切り欠きの内側に置く
                setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            }
        }
        wm.addView(layout, params)
        bannerLayout = layout
        bannerTitle = title
        bannerSub = sub
        return Triple(layout, title, sub)
    }

    fun showFrames(discardRect: Rect?, extraItems: List<OverlayFrameView.ColoredRect>) {
        if (!enabled) return
        mainHandler.post {
            if (!enabled) return@post
            val all = mutableListOf<OverlayFrameView.ColoredRect>()
            discardRect?.let { all.add(OverlayFrameView.ColoredRect(it, COLOR_DISCARD)) }
            all.addAll(extraItems)
            if (all.isEmpty()) {
                frameView?.clear()
                return@post
            }
            ensureFrameView()?.setRects(all)
        }
    }

    fun showBanner(titleText: CharSequence, subtitle: String, accentColor: Int, emphasized: Boolean) {
        if (!enabled) return
        mainHandler.post {
            if (!enabled) return@post
            val (layout, tvTitle, tvSub) = ensureBannerView() ?: return@post
            val bg = GradientDrawable().apply {
                setColor(BANNER_BG)
                cornerRadius = 14f
                setStroke(if (emphasized) 8 else 4, accentColor)
            }
            layout.background = bg
            // 長い案内は画面の横からはみ出さず、折り返して出す
            val maxTextWidth = (screenWidth() - dp(32) - layout.paddingLeft - layout.paddingRight).coerceAtLeast(dp(120))
            tvTitle.maxWidth = maxTextWidth
            tvSub.maxWidth = maxTextWidth
            tvTitle.text = titleText
            tvTitle.textSize = if (emphasized) 17f else 14f
            if (subtitle.isNotBlank()) {
                tvSub.text = subtitle
                tvSub.visibility = View.VISIBLE
            } else {
                tvSub.visibility = View.GONE
            }
            layout.visibility = View.VISIBLE
        }
    }

    fun hideBanner() {
        mainHandler.post {
            bannerLayout?.visibility = View.GONE
        }
    }

    fun hideAll() {
        mainHandler.post {
            frameView?.clear()
            bannerLayout?.visibility = View.GONE
        }
    }

    fun destroy() {
        enabled = false
        mainHandler.post {
            frameView?.let { runCatching { wm.removeView(it) } }
            bannerLayout?.let { runCatching { wm.removeView(it) } }
            frameView = null
            bannerLayout = null
            bannerTitle = null
            bannerSub = null
        }
    }
}
