package com.mahjongassist.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * 登録できるもの（牌37種・ボタン5種）を、登録した画像つきで並べる一覧。
 * 登録済みは緑の枠と画像、未登録は灰色で「未登録」と出す。選んでいるものは太い青枠。
 */
class RegisteredItemsAdapter(
    private val context: Context,
    /** (コード, 一覧に出す短い名前) */
    private val items: List<Pair<String, String>>,
) : BaseAdapter() {

    var templatesDir: File? = null
        set(value) {
            field = value
            thumbs.clear()
            notifyDataSetChanged()
        }

    var selectedIndex: Int = 0
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    private val thumbs = HashMap<String, Bitmap?>()
    private val density = context.resources.displayMetrics.density

    fun fileOf(code: String): File? = templatesDir?.let { File(it, "$code.png") }

    fun isRegistered(code: String): Boolean = fileOf(code)?.isFile == true

    fun registeredCount(): Int = items.count { isRegistered(it.first) }

    /** 登録や削除のあとに呼ぶ（画像を読み直す）。 */
    fun refresh() {
        thumbs.clear()
        notifyDataSetChanged()
    }

    private fun thumbOf(code: String): Bitmap? {
        if (thumbs.containsKey(code)) return thumbs[code]
        val f = fileOf(code)
        val bmp = if (f != null && f.isFile) BitmapFactory.decodeFile(f.absolutePath) else null
        thumbs[code] = bmp
        return bmp
    }

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): Any = items[position]
    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val (code, name) = items[position]
        val cell = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (3 * density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (46 * density).toInt()))
            addView(TextView(context).apply {
                textSize = 10f
                gravity = Gravity.CENTER
                maxLines = 1
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(TextView(context).apply {
                textSize = 9f
                gravity = Gravity.CENTER
                maxLines = 1
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val iv = cell.getChildAt(0) as ImageView
        val tvName = cell.getChildAt(1) as TextView
        val tvState = cell.getChildAt(2) as TextView

        val bmp = thumbOf(code)
        val registered = bmp != null || isRegistered(code)
        iv.setImageBitmap(bmp)
        iv.setBackgroundColor(if (bmp == null) 0xFFEDEDED.toInt() else Color.TRANSPARENT)
        tvName.text = name
        tvName.setTextColor(0xFF1F2328.toInt())
        tvState.text = if (registered) "登録済み" else "未登録"
        tvState.setTextColor(if (registered) 0xFF26A269.toInt() else 0xFF9A9996.toInt())

        val selected = position == selectedIndex
        cell.background = GradientDrawable().apply {
            setColor(if (selected) 0xFFE3EEFB.toInt() else Color.WHITE)
            cornerRadius = 6 * density
            setStroke(
                ((if (selected) 3 else 1) * density).toInt(),
                when {
                    selected -> 0xFF1A5FB4.toInt()
                    registered -> 0xFF26A269.toInt()
                    else -> 0xFFC0BFBC.toInt()
                },
            )
        }
        return cell
    }
}
