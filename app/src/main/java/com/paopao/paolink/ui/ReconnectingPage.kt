package com.paopao.paolink.ui

import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ProgressBar

/**
 * 分区大小变了、按新尺寸自动重连的那几秒：盖在画面层上说明正在重连，不然待连接页一出来用户以为断开了。
 * 手机连回来就移除；太久没连回来由 [LinkActivity] 换回待连接页。
 */
internal class ReconnectingPage(ui: Ui) {
    val view: View

    init {
        val t = ui.tier
        view = ui.vertical(t.gap).apply {
            setBackgroundColor(Palette.BG)
            gravity = Gravity.CENTER
            setPadding(ui.dp(t.pad), ui.dp(t.pad), ui.dp(t.pad), ui.dp(t.pad))
            isClickable = true
            addView(ProgressBar(ui.context).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(Palette.ACCENT_TOP)
            }, android.widget.LinearLayout.LayoutParams(ui.dp(t.icon), ui.dp(t.icon)))
            addView(ui.text("正在按新的分区大小重新连接", t.title, Palette.TEXT, true).apply {
                gravity = Gravity.CENTER
            }, ui.matchWidth())
            addView(ui.text("手机会自动连回来，几秒钟，不用操作", t.subtitle, Palette.TEXT_3).apply {
                gravity = Gravity.CENTER
            }, ui.matchWidth())
        }
    }
}
