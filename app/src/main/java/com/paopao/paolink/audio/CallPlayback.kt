package com.paopao.paolink.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import java.util.WeakHashMap

/**
 * SDK 播放器写音轨都改成走 [write]（tools/build-sdk.sh 改的字节码）：照常写进去，
 * 车机麦克风开着时顺手把这段声音记成回声参考。麦克风没开时只多一次判断，放歌不额外花 CPU。
 * 音乐音轨写进去时记下时间（[lastMusicWriteNs]）：有的手机（OPPO）连上后不再报播放状态，
 * 桌面音乐卡和方向盘按键就靠这里判断手机音乐是不是在放。
 */
object CallPlayback {
    private val tracks = WeakHashMap<AudioTrack, TrackEcho>()
    @Volatile private var targetRate = 0

    /** 最近一次往音乐音轨写进声音的时刻（System.nanoTime），从没写过是 0。 */
    @Volatile
    var lastMusicWriteNs = 0L
        private set

    /** 音乐从没声变成有声时调一次，在 SDK 播放线程上。 */
    @Volatile
    internal var onMusicAudible: (() -> Unit)? = null

    @JvmStatic
    fun write(track: AudioTrack, data: ByteArray, offset: Int, size: Int, mode: Int): Int {
        val written = track.write(data, offset, size, mode)
        if (written > 0 && isMusic(track)) {
            val now = System.nanoTime()
            val silentBefore = now - lastMusicWriteNs > MUSIC_SILENCE_NS
            lastMusicWriteNs = now
            if (silentBefore) onMusicAudible?.invoke()
        }
        val rate = targetRate
        if (written > 0 && rate > 0) {
            runCatching { echoFor(track, rate)?.append(track, data, offset, written) }
        }
        return written
    }

    /** 车机都是 Android 9 以上；更老的系统拿不到音轨用途，就不判断。 */
    private fun isMusic(track: AudioTrack): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            track.audioAttributes.usage == AudioAttributes.USAGE_MEDIA

    /** 音乐音轨停写超过这么久就算没在放（SDK 每次写几十毫秒的声音）。 */
    internal const val MUSIC_SILENCE_NS = 1_500_000_000L

    /** 麦克风开始录：参考统一换成 [sampleRate] 单声道，旧的作废。 */
    internal fun start(sampleRate: Int) {
        synchronized(tracks) { tracks.clear() }
        targetRate = sampleRate
    }

    internal fun stop() {
        targetRate = 0
        synchronized(tracks) { tracks.clear() }
    }

    /** 把所有音轨同一时段放的声音叠加成 [out]（喇叭出来的就是它们的和）；全都没在放时返回 false。 */
    internal fun read(out: ShortArray, endNs: Long): Boolean {
        out.fill(0)
        val echoes = synchronized(tracks) { tracks.values.toList() }
        var heard = false
        for (echo in echoes) heard = echo.reference.mixInto(out, endNs) or heard
        return heard
    }

    private fun echoFor(track: AudioTrack, rate: Int): TrackEcho? = synchronized(tracks) {
        tracks[track]?.takeIf { it.reference.sampleRate == rate } ?: run {
            if (track.audioFormat != AudioFormat.ENCODING_PCM_16BIT) return null
            TrackEcho(track.sampleRate, track.channelCount, rate).also { tracks[track] = it }
        }
    }

    /** 一条音轨：混成单声道、线性插值换到麦克风采样率，再记进参考。 */
    private class TrackEcho(private val sourceRate: Int, private val channels: Int, targetRate: Int) {
        val reference = EchoReference(targetRate)
        private val step = sourceRate.toDouble() / targetRate
        private var position = 0.0
        private var previous = 0
        private var framesWritten = 0L
        private var buffer = ShortArray(0)

        fun append(track: AudioTrack, pcm: ByteArray, offset: Int, length: Int) {
            val frameBytes = 2 * channels
            val frames = length / frameBytes
            if (frames <= 0) return
            val capacity = (frames / step).toInt() + 2
            if (buffer.size < capacity) buffer = ShortArray(capacity)
            var count = 0
            for (frame in 0 until frames) {
                val base = offset + frame * frameBytes
                var sum = 0
                for (channel in 0 until channels) {
                    val at = base + channel * 2
                    sum += (pcm[at + 1].toInt() shl 8) or (pcm[at].toInt() and 0xff)
                }
                val current = sum / channels
                // 输出样点落在 previous → current 之间的都插出来。
                while (position < 1.0 && count < buffer.size) {
                    buffer[count++] = (previous + (current - previous) * position).toInt().toShort()
                    position += step
                }
                position -= 1.0
                previous = current
            }
            framesWritten += frames
            val pending = if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                val played = track.playbackHeadPosition.toLong() and 0xffff_ffffL
                ((framesWritten - played).coerceAtLeast(0L) / step).toLong()
            } else {
                null
            }
            reference.append(buffer, count, pending, System.nanoTime())
        }
    }
}
