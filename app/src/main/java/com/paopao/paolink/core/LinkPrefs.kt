package com.paopao.paolink.core

import android.content.Context

/** PaoLink 自己的几项设置。SDK 的配置只在进程里初始化一次，所以改了要下次打开 PaoLink 才生效。 */
class LinkPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("paolink", Context.MODE_PRIVATE)

    var fps: Int
        get() = if (prefs.getInt("fps", 60) >= 60) 60 else 30
        set(value) = prefs.edit().putInt("fps", if (value >= 60) 60 else 30).apply()

    /** 投屏分辨率占分区像素的百分比：小一点更流畅，大一点更清楚。 */
    var scalePercent: Int
        get() = prefs.getInt("scale_percent", 100).coerceIn(MIN_SCALE, MAX_SCALE)
        set(value) = prefs.edit().putInt("scale_percent", value.coerceIn(MIN_SCALE, MAX_SCALE)).apply()

    companion object {
        const val MIN_SCALE = 50
        const val MAX_SCALE = 100
        const val SCALE_STEP = 10
    }
}
