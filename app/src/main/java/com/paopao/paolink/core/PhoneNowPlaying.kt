package com.paopao.paolink.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.paopao.paolink.audio.CallPlayback
import com.ucar.vehiclesdk.UCarCommon
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * 把手机正在放的歌发布成系统媒体会话：跑跑桌面的音乐卡、歌词、方向盘按键都靠它（和 PaoPlay 一样）。
 * 声音本身由 SDK 播放、焦点也由 SDK 申请，这里只管「放的是什么」和「按键发回手机」。
 * 焦点被别的音乐永久拿走时 SDK 只把声音丢掉、手机照放，所以这里让手机暂停（同 PaoPlay）；
 * 用户再点播放（桌面音乐卡、方向盘或手机画面里）才允许 SDK 重新要焦点。
 * 只在歌名/封面变化时重发元数据，进度走播放状态，避免每秒往 system_server 塞封面。
 * 播没播以手机报的为准，再加上 SDK 实际在放音乐（[CallPlayback]）：OPPO 连上后只报一次「暂停」就不再报，
 * 只看手机的话桌面会一直以为它停着，方向盘按键和音乐卡都交给别的 App（日志 304460）。
 */
class PhoneNowPlaying(
    context: Context,
    private val sendKey: (UCarCommon.KeyCodeType) -> Unit,
    private val allowFocus: () -> Unit,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor { Thread(it, "paolink-cover") }
    private var session: MediaSession? = null
    private var title: String? = null
    private var artist: String? = null
    private var album: String? = null
    private var lyrics: String? = null
    private var durationMs = 0L
    private var positionMs = 0L
    private var positionAt = 0L
    private var playing = false
    /** SDK 正在往车机喇叭放手机的音乐。 */
    private var audible = false
    private var cover: Bitmap? = null
    /** 封面的来源（地址或字节长度），同一张不重复解码。 */
    private var coverKey: String? = null
    /** 焦点被别的音乐拿走了，等用户重新播放。 */
    private var focusLost = false

    /** 手机每次推歌曲信息都调；主线程。 */
    fun update(info: UCarCommon.MusicInfo?) {
        if (info == null || info.isDestroyed) {
            // 手机关了音乐 App：歌没了，但还连着，继续看 SDK 有没有在放声音。
            Log.i(TAG, "music info destroyed")
            clearTrack()
            return
        }
        val nextTitle = info.title?.takeIf { it.isNotBlank() }
        val nextArtist = info.artistName?.takeIf { it.isNotBlank() }
        val nextAlbum = info.albumName?.takeIf { it.isNotBlank() }
        val nextLyrics = info.lyrics?.takeIf { it.isNotBlank() }
        val nextDuration = info.totalTimesMs.coerceAtLeast(0L)
        val trackChanged = nextTitle != title || nextArtist != artist
        val metaChanged = trackChanged || nextAlbum != album || nextLyrics != lyrics || nextDuration != durationMs
        if (trackChanged) Log.i(TAG, "track title=$nextTitle artist=$nextArtist playing=${info.isPlaying}")
        title = nextTitle
        artist = nextArtist
        album = nextAlbum
        lyrics = nextLyrics
        durationMs = nextDuration
        // 焦点丢了之后用户在手机画面里点播放：手机从暂停变成播放，这时才让 SDK 重新要焦点。
        if (focusLost && !playing && info.isPlaying) regainFocus()
        playing = info.isPlaying
        positionMs = info.playingCurrentTimeMs.toLong().coerceAtLeast(0L)
        positionAt = SystemClock.elapsedRealtime()
        if (title == null && session == null) return
        ensureSession()
        loadCover(info, trackChanged)
        if (metaChanged) publishMetadata()
        publishState()
    }

    /** 连上手机后调：开始跟 SDK 实际放没放音乐。 */
    fun watchAudio() {
        CallPlayback.onMusicAudible = { main.post(::checkAudible) }
        main.post(::checkAudible)
    }

    /** 有声时每秒看一次停了没有；停了就不再轮询，等下次有声再被叫醒。 */
    private fun checkAudible() {
        main.removeCallbacks(audibleCheck)
        val now = System.nanoTime()
        val next = now - CallPlayback.lastMusicWriteNs <= CallPlayback.MUSIC_SILENCE_NS
        if (next) main.postDelayed(audibleCheck, AUDIBLE_CHECK_MS)
        if (next == audible) return
        audible = next
        Log.i(TAG, "audible=$audible phonePlaying=$playing")
        // 手机自己报的进度停在报的那一刻；按实际出声时刻重新起算，进度条才会走。
        if (audible && !playing) positionAt = SystemClock.elapsedRealtime()
        if (focusLost && audible) focusLost = false
        if (audible) ensureSession()
        publishState()
    }

    private val audibleCheck = Runnable { checkAudible() }

    /** 别的音乐开始放了：手机这边暂停让出来，桌面音乐卡就跟着换到那个 App。 */
    fun onFocusLost() {
        focusLost = true
        Log.i(TAG, "focus lost playing=$playing")
        if (playing || audible) sendKey(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE)
    }

    private fun regainFocus() {
        focusLost = false
        Log.i(TAG, "regain focus")
        allowFocus()
    }

    /** 连接断开：会话收起来，桌面音乐卡不再显示手机的歌。 */
    fun clear() {
        CallPlayback.onMusicAudible = null
        main.removeCallbacks(audibleCheck)
        audible = false
        clearTrack()
    }

    private fun clearTrack() {
        session?.apply { isActive = false; release() }
        session = null
        title = null
        artist = null
        album = null
        lyrics = null
        durationMs = 0L
        playing = false
        cover = null
        coverKey = null
        focusLost = false
    }

    private fun ensureSession() {
        if (session != null) return
        session = MediaSession(app, "PaoLink").apply {
            setCallback(callback, main)
            isActive = true
        }
    }

    private fun loadCover(info: UCarCommon.MusicInfo, trackChanged: Boolean) {
        val bytes = info.cover
        val url = info.coverArt?.takeIf { it.startsWith("http") }
        val key = when {
            bytes != null && bytes.isNotEmpty() -> "bytes:${bytes.size}:${bytes.contentHashCode()}"
            url != null -> url
            else -> null
        }
        if (key == coverKey) return
        coverKey = key
        if (trackChanged || key == null) cover = null
        if (key == null) return
        loader.execute {
            val bitmap = runCatching {
                if (bytes != null && bytes.isNotEmpty()) decode(bytes) else download(url!!)?.let(::decode)
            }.onFailure { Log.w(TAG, "cover failed: ${it.message}") }.getOrNull()
            main.post {
                if (coverKey != key || bitmap == null) return@post
                cover = bitmap
                publishMetadata()
            }
        }
    }

    private fun publishMetadata() {
        val target = session ?: return
        target.setMetadata(MediaMetadata.Builder().apply {
            putString(MediaMetadata.METADATA_KEY_TITLE, title)
            putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            putString(MediaMetadata.METADATA_KEY_ALBUM, album)
            if (durationMs > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
            cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
            // 跑跑桌面歌词中心认键名里带 lyric 的值。
            lyrics?.let { putString(LYRIC_KEY, it) }
        }.build())
    }

    private fun publishState() {
        val target = session ?: return
        val shownPlaying = playing || audible
        target.setPlaybackState(PlaybackState.Builder()
            .setActions(ACTIONS)
            .setState(
                if (shownPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                positionMs, if (shownPlaying) 1f else 0f, positionAt,
            )
            .build())
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() {
            if (focusLost) regainFocus()
            key(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PLAY)
        }
        override fun onPause() = key(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PAUSE)
        override fun onSkipToNext() = key(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_NEXT)
        override fun onSkipToPrevious() = key(UCarCommon.KeyCodeType.KEY_CODE_MEDIA_PREVIOUS)
    }

    private fun key(code: UCarCommon.KeyCodeType) {
        Log.i(TAG, "media key $code")
        sendKey(code)
    }

    private fun download(address: String): ByteArray? {
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_COVER_BYTES) return null
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    /** 按 384 像素边长采样解码，封面不进大图。 */
    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= ART_SIZE && bounds.outHeight / (sample * 2) >= ART_SIZE) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= ART_SIZE) return decoded
        val scale = ART_SIZE.toFloat() / longest
        return Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1), true)
    }

    private companion object {
        const val TAG = "PaoLinkMedia"
        const val ART_SIZE = 384
        const val AUDIBLE_CHECK_MS = 1_000L
        const val MAX_COVER_BYTES = 4 * 1024 * 1024
        const val LYRIC_KEY = "com.paopao.paolink.lyric"
        const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
    }
}
