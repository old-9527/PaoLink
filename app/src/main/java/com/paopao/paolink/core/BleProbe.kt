package com.paopao.paolink.core

import android.os.SystemClock

/**
 * 手机最近一次蓝牙连上车机的时间（tools/build-sdk.sh 改的字节码：SDK 的 GATT 服务连接状态一变就调 [onGattState]）。
 * OPPO 等手机会先连上来读车机信息、断开，再在手机上让用户确认；这段时间里车机自动换配对码会让手机拿到的信息过期。
 */
object BleProbe {
    @Volatile private var lastConnectedAt = 0L

    @JvmStatic
    fun onGattState(newState: Int) {
        if (newState == 2) lastConnectedAt = SystemClock.elapsedRealtime()
    }

    /** [windowMs] 内有手机蓝牙连上过车机。 */
    @JvmStatic
    fun probedWithin(windowMs: Long): Boolean =
        lastConnectedAt != 0L && SystemClock.elapsedRealtime() - lastConnectedAt < windowMs
}
