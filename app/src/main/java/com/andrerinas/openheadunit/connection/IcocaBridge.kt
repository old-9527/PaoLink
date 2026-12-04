package com.andrerinas.openheadunit.connection

import android.content.Context
import android.view.Surface
import com.andrerinas.openheadunit.utils.AppLog
import com.miauto.app.IccoaManager
import com.ucar.vehiclesdk.UCarCommon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Bridges the MiAuto ICCOA CarLink SDK (a plain Java facade, [IccoaManager]) into DiAuto's
 * reactive architecture.
 *
 * DiAuto drives every consumer from a single `StateFlow` (see `CommManager.connectionState`);
 * the ICCOA SDK instead pushes callbacks on worker threads. This class is the adapter between
 * the two: it implements [IccoaManager.Listener], folds the raw callbacks into one observable
 * [state], and exposes the navigation stream the BYD cluster / HUD outputs consume.
 *
 * MiAuto is ICCOA-only — there is no Android Auto path at runtime — so this bridge (not
 * `CommManager`) is the source of truth for both the home screen and the projection activity.
 */
class IcocaBridge(context: Context) : IccoaManager.Listener {

    /** Coarse connection phase, mapped from the SDK's numeric state. */
    enum class Phase {
        /** Not started, or stopped by the user. */
        Idle,

        /** BLE advertising; waiting for a phone to discover us. */
        Advertising,

        /** Phone found us and is pairing / negotiating (PIN exchanged, Wi-Fi or USB negotiated). */
        Pairing,

        /** Session established; the phone may now push video. */
        Connected,
    }

    data class State(
        val phase: Phase = Phase.Idle,
        /** Pairing code to show on screen, if the SDK handed one out. */
        val pinCode: String? = null,
        val carDeviceName: String? = null,
        /** The SDK reported a phone on the link (CONNECTING or later), not just a code issued while advertising. */
        val phoneOnLink: Boolean = false,
        /** 连着，但手机上点了「返回车机」（状态 6）：手机不再投画面，车机显示已连接页，等用户点回去。 */
        val parked: Boolean = false,
        /** Last raw SDK log line, kept for the diagnostics screen. */
        val lastLog: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _navigation = MutableStateFlow<UCarCommon.NavigationInfo?>(null)

    /** Latest navigation snapshot from the phone (ICCOA `NotifyNavigationInfo`). */
    val navigation: StateFlow<UCarCommon.NavigationInfo?> = _navigation.asStateFlow()

    /** The underlying SDK facade. Public so projection / navigation code can reach raw APIs. */
    val manager = IccoaManager(context.applicationContext, this)

    /** 手机正在放的歌 → 系统媒体会话，跑跑桌面音乐卡和方向盘按键用。 */
    private val nowPlaying = com.paopao.paolink.core.PhoneNowPlaying(
        context,
        sendKey = { manager.sendMediaKey(it) },
        allowFocus = { manager.allowMusicFocus() },
    )

    @Volatile
    private var started = false

    /** Starts (or restarts) the ICCOA link: SDK init once, then BLE advertising. */
    fun start() {
        if (started) {
            AppLog.i("ICCOA: start() ignored — already started; restarting advertise")
            manager.start() // init-once inside; falls through to reAdvertise()
            return
        }
        started = true
        AppLog.i("ICCOA: start()")
        updatePhase(Phase.Advertising)
        manager.start()
    }

    /** Stops advertising and tears the session down, keeping the SDK initialised for a restart. */
    fun stop() {
        if (!started) return
        started = false
        AppLog.i("ICCOA: stop()")
        manager.stop()
        nowPlaying.clear()
        _state.update { it.copy(phase = Phase.Idle, pinCode = null, parked = false) }
    }

    val isStarted: Boolean get() = started

    /**
     * Drops the current session but keeps the link alive and advertising, so the phone can come
     * straight back without the user restarting the app. Backs the projection screen's disconnect
     * affordance, which must not behave like a power-off.
     */
    fun disconnectSession() {
        AppLog.i("ICCOA: disconnectSession()")
        manager.disconnectSession()
        nowPlaying.clear()
        _state.update { it.copy(phase = Phase.Advertising, pinCode = null, parked = false) }
    }

    /** 已连接页上点「回到手机投屏」：让手机接着投，撤下已连接页。 */
    fun unpark() {
        AppLog.i("ICCOA: unpark()")
        manager.resumeCast()
        _state.update { it.copy(parked = false) }
    }

    /**
     * User-triggered "refresh pairing code": re-broadcasts immediately so the phone re-prompts,
     * instead of waiting for the 30-second watchdog. The stale code is cleared at once so the
     * screen never shows a code that is already dead.
     */
    fun refreshPairing() {
        AppLog.i("ICCOA: refreshPairing()")
        manager.refreshPairing()
        _state.update { it.copy(pinCode = null) }
    }

    fun setFps(fps: Int) = manager.setFps(fps)

    fun sendTouch(event: android.view.MotionEvent, viewWidth: Int, viewHeight: Int) =
        manager.sendTouch(event, viewWidth, viewHeight)

    /** Native screen size handed to the SDK; drives the negotiated stream resolution. */
    fun setScreenSize(width: Int, height: Int) = manager.setScreenSize(width, height)

    /**
     * Hands the projection [surface] to the SDK. Idempotent: the SDK ignores a repeated call for
     * an already-casting surface, and [IccoaManager] only starts the cast once.
     */
    fun setSurface(surface: Surface) = manager.setSurface(surface)

    fun clearSurface() = manager.clearSurface()

    /** Last PIN the SDK issued, or null. Useful when the projection activity opens late. */
    fun lastPinCode(): String? = manager.lastPinCode

    // ------------------------------------------------------------------
    // IccoaManager.Listener — called on SDK worker threads, hence the StateFlow.
    // ------------------------------------------------------------------

    override fun onLog(msg: String?) {
        AppLog.i("ICCOA: $msg")
        _state.update { it.copy(lastLog = msg) }
    }

    /** SDK 状态码：1 断开 / 2 已连接 / 3 失败 / 4 投屏通道已连 / 5 投屏通道断开 / 6 手机点了返回车机 / 7 手机回到投屏。 */
    override fun onConnectionState(stateCode: Int) {
        when (stateCode) {
            6 -> if (_state.value.phase == Phase.Connected) {
                AppLog.i("ICCOA: phone went back to car → parked")
                _state.update { it.copy(parked = true) }
                return
            }
            7 -> {
                _state.update { it.copy(parked = false) }
                return
            }
        }
        val phase = when (stateCode) {
            // SDK 先报 4（投屏通道已连）再报 2（已连接），已经出画面时 2 不能把页面退回配对。
            2 -> if (_state.value.phase == Phase.Connected) return else Phase.Pairing
            4 -> Phase.Connected
            1, 3, 5 -> Phase.Advertising
            else -> return
        }
        if (phase == Phase.Advertising) nowPlaying.clear()
        if (phase == Phase.Connected) nowPlaying.watchAudio()
        AppLog.i("ICCOA: connection state $stateCode -> $phase")
        _state.update { it.copy(phoneOnLink = stateCode == 2 || stateCode == 4) }
        updatePhase(phase)
    }

    override fun onPinCode(pinCode: String?, carDeviceName: String?) {
        AppLog.i("ICCOA: pinCode=$pinCode carDeviceName=$carDeviceName")
        _state.update {
            it.copy(phase = Phase.Pairing, pinCode = pinCode, carDeviceName = carDeviceName)
        }
    }

    override fun onCastStarted() {
        // 广播时会先交一次 Surface（那次建不出解码器），投屏通道连上后再交一次；画面出来以状态 4 为准。
        AppLog.i("ICCOA: cast surface handed to SDK")
    }

    override fun onMusic(info: UCarCommon.MusicInfo?) {
        nowPlaying.update(info)
    }

    override fun onMusicFocusLost() {
        nowPlaying.onFocusLost()
    }

    override fun onNavigation(info: UCarCommon.NavigationInfo?) {
        _navigation.value = info
    }

    /**
     * Moves the phase and keeps the stored PIN honest: a code only means something while the SDK is
     * still pairing.
     *
     * Leaving it up after the session opens would show a code that no longer matches anything, and
     * leaving it up after a drop is worse — the phone is about to be issued a *different* one, so
     * the screen would invite the user to type a code that is already dead. Clearing on every
     * non-pairing phase is what makes the code "refresh itself" across reconnects.
     */
    private fun updatePhase(phase: Phase) {
        _state.update { current ->
            current.copy(
                phase = phase,
                pinCode = if (phase == Phase.Pairing) current.pinCode else null,
                parked = current.parked && phase == Phase.Connected,
            )
        }
    }
}
