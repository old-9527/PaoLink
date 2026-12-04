package com.paopao.paolink.audio

import kotlin.math.abs
import kotlin.math.sign

/**
 * 一条音轨在喇叭里放出来的声音（单声道、已换成麦克风采样率），给回声消除当参考。照搬 PaoPlay：
 * 每写一块记下还排在喇叭前面的量，得出喇叭时钟，麦克风按自己录到的时间段来取同一段。
 *
 * 喇叭时钟估计会抖 5–20ms，回声滤波器跟不上跳来跳去的参考，所以连续取时接着上一段往下取，
 * 估计值只用来校准：误差平均稳定后对齐一次，慢慢漂开时一次挪一个样点，差太多（停了重放）才整体重对。
 */
internal class EchoReference(val sampleRate: Int, capacityMillis: Int = 2_000) {
    private val ring = ShortArray(sampleRate * capacityMillis / 1000)
    private var written = 0L
    private var anchorSample = NOT_PLAYING
    private var anchorNs = 0L
    private var cursor = NOT_PLAYING
    private var settled = false
    private val errors = LongArray(ERROR_WINDOW)
    private var errorAt = 0
    private var errorCount = 0

    /** [mono] 前 [count] 个样点刚写进音轨；[pendingSamples] 是写完后还排在喇叭前面的量，null 表示没在放。 */
    @Synchronized
    fun append(mono: ShortArray, count: Int, pendingSamples: Long?, nowNs: Long) {
        for (i in 0 until count) {
            ring[(written % ring.size).toInt()] = mono[i]
            written++
        }
        if (pendingSamples == null) {
            anchorSample = NOT_PLAYING
        } else {
            anchorSample = written - pendingSamples.coerceIn(0L, written)
            anchorNs = nowNs
        }
    }

    /** 把截至 [endNs] 那一段喇叭声音叠加进 [out]；这段没在放时返回 false、不动 [out]。 */
    @Synchronized
    fun mixInto(out: ShortArray, endNs: Long): Boolean {
        if (anchorSample == NOT_PLAYING) {
            cursor = NOT_PLAYING
            return false
        }
        val estimate = anchorSample + Math.floorDiv((endNs - anchorNs) * sampleRate, 1_000_000_000L) - out.size
        val start = steer(estimate)
        cursor = start + out.size
        val oldest = maxOf(0L, written - ring.size)
        var heard = false
        for (i in out.indices) {
            val sample = start + i
            if (sample in oldest until written) {
                heard = true
                out[i] = (out[i] + ring[(sample % ring.size).toInt()]).coerceIn(-32_768, 32_767).toShort()
            }
        }
        return heard
    }

    private fun steer(estimate: Long): Long {
        if (cursor == NOT_PLAYING) {
            cursor = estimate
            settled = false
            errorCount = 0
            return cursor
        }
        errors[errorAt] = estimate - cursor
        errorAt = (errorAt + 1) % errors.size
        if (errorCount < errors.size) errorCount++
        if (errorCount == errors.size) {
            val mean = errors.sum() / errors.size
            when {
                abs(mean) > sampleRate * RESYNC_MILLIS / 1000L -> {
                    cursor = estimate
                    settled = false
                    errorCount = 0
                }
                !settled -> {
                    cursor += mean
                    settled = true
                    errorCount = 0
                }
                abs(mean) > sampleRate * SLEW_MILLIS / 1000L -> cursor += mean.sign
            }
        }
        return cursor
    }

    private companion object {
        const val NOT_PLAYING = Long.MIN_VALUE
        const val ERROR_WINDOW = 10
        const val SLEW_MILLIS = 5
        const val RESYNC_MILLIS = 20
    }
}
