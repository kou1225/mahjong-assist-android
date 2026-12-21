package com.mahjongassist.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri

/** 写真・ファイルから選んだ画像を読み込む（登録画面・範囲設定で共通）。 */
object ImagePick {
    const val MIME = "image/*"

    fun load(context: Context, uri: Uri): Bitmap? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        }
    } catch (_: Exception) {
        null
    }
}
