package com.paopao.paolink.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import com.paopao.paolink.core.LinkPrefs

/**
 * 设置：一整列分组列表，样式跟 PaoPlay 一样。画面两项写进 SDK 的初始化配置，
 * SDK 一个进程只初始化一次，所以改了要下次打开 PaoLink 才生效。
 */
internal class SettingsPage(
    private val ui: Ui,
    private val prefs: LinkPrefs,
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    private val versionName: String,
    private val connected: Boolean,
    private val onBack: () -> Unit,
    private val onDisconnect: () -> Unit,
) {
    private val wide = ui.tier == Tier.WIDE
    private lateinit var banner: View
    private val initialFingerprint = fingerprint()
    val view: View = build()

    private fun fingerprint() = "${prefs.fps}/${prefs.scalePercent}"

    private fun build(): View {
        val t = ui.tier
        val root = ui.vertical().apply { setBackgroundColor(Palette.BG); isClickable = true }
        val header = ui.vertical(20).apply { setPadding(ui.dp(t.pad), ui.dp(t.pad * 5 / 8), ui.dp(t.pad), ui.dp(20)) }
        val titleRow = ui.horizontal(20)
        titleRow.addView(ui.roundIconButton(Icon.BACK, "返回", onBack))
        titleRow.addView(ui.text("设置", t.title - 8, Palette.TEXT, true))
        titleRow.addView(ui.space())
        banner = ui.text("下次打开 PaoLink 生效", t.body - 2, Palette.WARN_TEXT).apply {
            background = ui.pill(Palette.WARN_BG)
            setPadding(ui.dp(26), ui.dp(14), ui.dp(26), ui.dp(14))
        }
        if (wide) titleRow.addView(banner) else header.addView(banner, ui.wrap())
        header.addView(titleRow, 0, ui.matchWidth())
        root.addView(header, ui.matchWidth())

        val list = ui.vertical(if (wide) 36 else 30).apply { setPadding(ui.dp(t.pad), ui.dp(8), ui.dp(t.pad), ui.dp(t.pad)) }
        list.addView(section("画面", listOf(
            scaleRow(),
            choiceRow("帧率", listOf(30 to "30", 60 to "60"), prefs.fps) { prefs.fps = it; refreshBanner() },
        )))
        if (connected) {
            list.addView(section("连接", listOf(navRow("断开当前手机", "", onDisconnect))))
        }
        list.addView(section("关于", listOf(
            infoRow("PaoLink $versionName", "基于开源项目 MiAuto（AGPL-3.0），连接协议为 ICCOA Carlink"),
        )))

        val column = LinearLayout(ui.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(list, LinearLayout.LayoutParams(if (wide) ui.dp(1180) else -1, -2))
        }
        root.addView(ScrollView(ui.context).apply { isVerticalScrollBarEnabled = false; addView(column) },
            ui.weight(1f, horizontal = false))
        refreshBanner()
        return root
    }

    private fun refreshBanner() {
        banner.visibility = if (fingerprint() != initialFingerprint) View.VISIBLE else View.GONE
    }

    private fun section(title: String, rows: List<View>): View {
        val box = ui.vertical(14)
        box.addView(ui.text(title, ui.tier.body - 2, Palette.TEXT_3).apply { setPadding(ui.dp(8), 0, 0, 0) })
        val card = ui.vertical().apply {
            background = ui.rounded(Palette.SURFACE, ui.tier.radius - 2)
            clipToOutline = true
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) card.addView(View(ui.context).apply { setBackgroundColor(Palette.DIVIDER) }, ui.matchWidth(1))
            card.addView(row, ui.matchWidth())
        }
        box.addView(card, ui.matchWidth())
        return box
    }

    private fun rowShell(): LinearLayout = ui.horizontal(16).apply {
        minimumHeight = ui.dp(ui.tier.row)
        setPadding(ui.dp(if (wide) 36 else 30), ui.dp(16), ui.dp(if (wide) 36 else 30), ui.dp(16))
    }

    private fun label(title: String, subtitle: String?): View {
        val texts = ui.vertical(4)
        texts.addView(ui.text(title, ui.tier.body + 2, Palette.TEXT))
        if (subtitle != null) texts.addView(ui.text(subtitle, ui.tier.body - 4, Palette.TEXT_3))
        return texts
    }

    private fun navRow(title: String, value: String, onClick: () -> Unit): View = rowShell().apply {
        isClickable = true
        background = ui.pressable(ui.rounded(Palette.SURFACE, 0), 0)
        setOnClickListener { onClick() }
        addView(label(title, null), LinearLayout.LayoutParams(0, -2, 1f))
        if (value.isNotEmpty()) addView(ui.text(value, ui.tier.body, Palette.TEXT_3))
        addView(IconView(ui.context, Icon.CHEVRON, Palette.TEXT_4), LinearLayout.LayoutParams(ui.dp(26), ui.dp(26)))
    }

    private fun infoRow(title: String, subtitle: String): View = rowShell().apply {
        addView(label(title, subtitle), LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun <T> choiceRow(title: String, options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit): View {
        val segmented = Segmented(ui, options, value, stretch = !wide, onChange = onChange)
        return if (wide) {
            rowShell().apply {
                addView(label(title, null), LinearLayout.LayoutParams(0, -2, 1f))
                addView(segmented.view)
            }
        } else {
            ui.vertical(16).apply {
                setPadding(ui.dp(30), ui.dp(24), ui.dp(30), ui.dp(24))
                addView(ui.text(title, ui.tier.body + 2, Palette.TEXT))
                addView(segmented.view, ui.matchWidth())
            }
        }
    }

    private fun scaleRow(): View {
        val pad = if (wide) 36 else 30
        val box = ui.vertical(18).apply { setPadding(ui.dp(pad), ui.dp(28), ui.dp(pad), ui.dp(24)) }
        val head = ui.horizontal()
        head.addView(ui.text("清晰度", ui.tier.body + 2, Palette.TEXT), LinearLayout.LayoutParams(0, -2, 1f))
        val value = ui.text("", ui.tier.body, Palette.TEXT_3)
        head.addView(value)
        box.addView(head, ui.matchWidth())
        fun describe(percent: Int): String {
            if (canvasWidth <= 0) return "$percent%"
            return "$percent%  ·  ${evenScale(canvasWidth, percent)} × ${evenScale(canvasHeight, percent)}"
        }
        value.text = describe(prefs.scalePercent)
        box.addView(StepSlider(ui, LinkPrefs.MIN_SCALE, LinkPrefs.MAX_SCALE, LinkPrefs.SCALE_STEP, prefs.scalePercent) {
            prefs.scalePercent = it
            value.text = describe(it)
            refreshBanner()
        })
        val ends = ui.horizontal()
        ends.addView(ui.text("更流畅", ui.tier.body - 4, Palette.TEXT_4), LinearLayout.LayoutParams(0, -2, 1f))
        ends.addView(ui.text("更清晰", ui.tier.body - 4, Palette.TEXT_4))
        box.addView(ends, ui.matchWidth())
        return box
    }
}

/** 编码器要偶数宽高。 */
internal fun evenScale(size: Int, percent: Int): Int = (size * percent / 100 / 2) * 2
