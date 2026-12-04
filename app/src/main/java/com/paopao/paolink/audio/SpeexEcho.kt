package com.paopao.paolink.audio

import android.util.Log
import java.io.Closeable

/**
 * SpeexDSP 回声消除 + 降噪（和 PaoPlay 同一份原生代码），处理 16 位单声道通话录音。
 * 车机普通麦克风没有系统回声消除，不做的话对方会听到自己从车机喇叭出来的声音。
 */
class SpeexEcho private constructor(private var handle: Long, val frameSamples: Int) : Closeable {
    private val out = ShortArray(frameSamples)

    /** 按 [reference]（同一时段喇叭里放的声音）消掉 [frame] 里的回声，原地改写；false 时原样不动。 */
    @Synchronized
    fun process(frame: ShortArray, reference: ShortArray): Boolean {
        if (handle == 0L || frame.size < frameSamples || reference.size < frameSamples) return false
        if (!nativeProcess(handle, frame, reference, out)) return false
        out.copyInto(frame, 0, 0, frameSamples)
        return true
    }

    @Synchronized
    override fun close() {
        val current = handle
        handle = 0L
        if (current != 0L) nativeDestroy(current)
    }

    companion object {
        private const val SUPPRESS_DB = -40
        private const val SUPPRESS_ACTIVE_DB = -15

        private val available: Boolean by lazy {
            runCatching { System.loadLibrary("speex_echo"); true }
                .onFailure { Log.w(CarMic.TAG, "echo canceller library unavailable", it) }
                .getOrDefault(false)
        }

        /** 原生库缺失或起不来时返回 null，调用方就不做回声消除。 */
        fun create(frameSamples: Int, sampleRate: Int, tailMillis: Int): SpeexEcho? {
            if (!available || frameSamples <= 0) return null
            val filter = maxOf(frameSamples, sampleRate * tailMillis / 1000)
            val handle = runCatching {
                nativeCreate(frameSamples, filter, sampleRate, SUPPRESS_DB, SUPPRESS_ACTIVE_DB)
            }.getOrDefault(0L)
            return if (handle == 0L) null else SpeexEcho(handle, frameSamples)
        }

        @JvmStatic external fun nativeCreate(frame: Int, filter: Int, rate: Int, suppress: Int, suppressActive: Int): Long
        @JvmStatic external fun nativeProcess(handle: Long, mic: ShortArray, reference: ShortArray, out: ShortArray): Boolean
        @JvmStatic external fun nativeDestroy(handle: Long)
    }
}
