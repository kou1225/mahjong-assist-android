package com.mahjongassist.ui

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/**
 * このアプリ自身の画面（メイン・範囲設定・牌登録）が前に出ているかどうか。
 * スマホでは同時に1つのアプリしか見えないので、アプリの画面が出ている間に取り込んだ画像は
 * ゲーム画面ではない。その画像で読み取ったり範囲を決めたりしないために使う。
 */
object AppVisibility {
    private val resumedCount = AtomicInteger(0)

    @Volatile
    var lastShownAtMs: Long = 0L
        private set

    @Volatile
    var lastHiddenAtMs: Long = 0L
        private set

    fun onResumed() {
        resumedCount.incrementAndGet()
        lastShownAtMs = SystemClock.elapsedRealtime()
    }

    fun onPaused() {
        if (resumedCount.decrementAndGet() < 0) resumedCount.set(0)
        lastHiddenAtMs = SystemClock.elapsedRealtime()
    }

    /** アプリの画面が出ている（または閉じたばかりで切り替えの動きが残っている）なら true。 */
    fun isAppUiOnScreen(graceMs: Long = 700L): Boolean {
        if (resumedCount.get() > 0) return true
        return SystemClock.elapsedRealtime() - lastHiddenAtMs < graceMs
    }
}
