package com.paopao.paolink.ui

import android.view.Gravity
import android.view.View

/**
 * 已连接页：手机上点了「返回车机」，连接还在、手机不再投画面（和 PaoPlay 点 CarPlay 里的车机图标一样）。
 * 盖在画面层上，点「回到手机投屏」让手机接着投，点「断开连接」结束这次连接。
 */
internal class ParkedPage(
    ui: Ui,
    onResume: () -> Unit,
    onDisconnect: () -> Unit,
    onSettings: () -> Unit,
) {
    val view: View

    init {
        val t = ui.tier
        val root = ui.vertical(t.gap).apply {
            setBackgroundColor(Palette.BG)
            setPadding(ui.dp(t.pad), ui.dp(t.pad * 3 / 4), ui.dp(t.pad), ui.dp(t.pad))
            isClickable = true
        }
        val header = ui.horizontal(18)
        header.addView(logo(ui, if (t == Tier.TINY) 46 else 58))
        header.addView(ui.text("PaoLink", t.cardTitle - 2, Palette.TEXT, bold = true))
        header.addView(ui.space())
        header.addView(ui.roundIconButton(Icon.GEAR, "设置", onSettings))
        root.addView(header, ui.matchWidth())

        val body = ui.vertical(t.gap).apply { gravity = Gravity.CENTER }
        body.addView(ui.chip("已连接", true), ui.wrap())
        body.addView(ui.text("手机投屏已连接", t.title, Palette.TEXT, true).apply { gravity = Gravity.CENTER }, ui.matchWidth())
        body.addView(ui.text("连接没有断开，点「回到手机投屏」继续使用", t.subtitle, Palette.TEXT_3).apply {
            gravity = Gravity.CENTER
        }, ui.matchWidth())
        val buttons = ui.horizontal(20).apply { gravity = Gravity.CENTER }
        buttons.addView(ui.primaryButton("回到手机投屏", onResume))
        buttons.addView(ui.secondaryButton("断开连接", onDisconnect))
        body.addView(buttons, ui.matchWidth())
        root.addView(body, ui.weight(1f, horizontal = false))
        view = root
    }
}
