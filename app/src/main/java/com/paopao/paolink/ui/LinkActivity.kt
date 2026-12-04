package com.paopao.paolink.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.FrameLayout
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.connection.IcocaBridge
import com.andrerinas.openheadunit.connection.IcocaBridge.Phase
import com.andrerinas.openheadunit.utils.AppLog
import com.paopao.paolink.core.LinkPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * PaoLink 的唯一页面：手机画面层一直在最底下，待连接页和设置页盖在上面；画面投出来后待连接页整个移除。
 * 投屏尺寸按分区像素算。分区改尺寸、停稳后按新尺寸重建投屏通道，手机重新排版；拖动过程中先按比例缩放。
 */
class LinkActivity : Activity() {
    private lateinit var prefs: LinkPrefs
    private lateinit var bridge: IcocaBridge
    private lateinit var root: FrameLayout
    private lateinit var projection: ProjectionLayer
    private var waiting: WaitingPage? = null
    private var reconnecting: ReconnectingPage? = null
    /** 手机上点了「返回车机」：显示已连接页，等用户点回手机投屏。 */
    private var parked: ParkedPage? = null
    /** 改分区尺寸后断开、等手机按新尺寸连回来：用重连页代替待连接页。 */
    private val reconnectTimeout = Runnable { stopReconnecting() }
    /** 断开后状态流可能还会再报一次「已连接」；见过一次断开后的「已连接」才算连回来了。 */
    private var reconnectSawDrop = false
    private var settings: SettingsPage? = null
    private var stateJob: Job? = null
    private var canvasWidth = 0
    private var canvasHeight = 0
    private var permissionsAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = LinkPrefs(this)
        bridge = App.provide(this).icocaBridge
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Palette.BG) }
        setContentView(root)
        projection = ProjectionLayer(this, bridge, onSizeSettled = { w, h ->
            canvasWidth = w
            canvasHeight = h
            maybeStart()
        }, onSettingsGesture = { openSettings() })
        root.addView(projection, FrameLayout.LayoutParams(-1, -1))
        render(bridge.state.value)
        stateJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            bridge.state.collectLatest { render(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!permissionsAsked) requestMissingPermissions() else maybeStart()
    }

    override fun onDestroy() {
        root.removeCallbacks(reconnectTimeout)
        stateJob?.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 分区大小一变就按新的一档重排；画面层不动。
        waiting?.let { showWaiting() }
        reconnecting?.let { old ->
            root.removeView(old.view)
            reconnecting = ReconnectingPage(ui()).also { root.addView(it.view, 1, FrameLayout.LayoutParams(-1, -1)) }
        }
        parked?.let { showParked() }
        if (settings != null) openSettings()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (settings != null) closeSettings() else moveTaskToBack(true)
    }

    private fun ui() = Ui(this, Tier.of(resources.configuration.screenWidthDp, resources.configuration.screenHeightDp))

    private fun render(state: IcocaBridge.State) {
        val casting = state.phase == Phase.Connected
        if (reconnecting != null && !casting) reconnectSawDrop = true
        if (casting && reconnecting != null && !reconnectSawDrop) return
        if (!casting) hideParked()
        if (casting) {
            waiting?.view?.let(root::removeView)
            waiting = null
            if (reconnecting != null) {
                root.removeCallbacks(reconnectTimeout)
                reconnecting?.view?.let(root::removeView)
                reconnecting = null
            }
            if (state.parked) {
                if (parked == null) showParked()
            } else {
                hideParked()
            }
        } else if (reconnecting == null) {
            if (waiting == null) showWaiting() else waiting?.render(state)
        }
    }

    private fun startReconnecting() {
        if (reconnecting == null) {
            val page = ReconnectingPage(ui())
            reconnecting = page
            root.addView(page.view, 1, FrameLayout.LayoutParams(-1, -1))
        }
        reconnectSawDrop = false
        root.removeCallbacks(reconnectTimeout)
        root.postDelayed(reconnectTimeout, RECONNECT_TIMEOUT_MS)
    }

    /** 太久没连回来：换回待连接页，让用户看到配对码、能手动重连。 */
    private fun stopReconnecting() {
        reconnecting?.view?.let(root::removeView)
        reconnecting = null
        render(bridge.state.value)
    }

    private fun showParked() {
        parked?.view?.let(root::removeView)
        val page = ParkedPage(ui(), onResume = { bridge.unpark() }, onDisconnect = { bridge.disconnectSession() },
            onSettings = { openSettings() })
        parked = page
        root.addView(page.view, 1, FrameLayout.LayoutParams(-1, -1))
    }

    private fun hideParked() {
        parked?.view?.let(root::removeView)
        parked = null
    }

    private fun showWaiting() {
        waiting?.view?.let(root::removeView)
        val page = WaitingPage(ui(), onSettings = { openSettings() }, onRefresh = { bridge.refreshPairing() })
        waiting = page
        root.addView(page.view, 1, FrameLayout.LayoutParams(-1, -1))
        page.render(bridge.state.value)
    }

    private var castWidth = 0
    private var castHeight = 0

    private fun maybeStart() {
        if (canvasWidth <= 0 || !bluetoothGranted()) return
        val w = evenScale(canvasWidth, prefs.scalePercent)
        val h = evenScale(canvasHeight, prefs.scalePercent)
        if (bridge.isStarted) {
            // 分区尺寸变了：投屏分辨率只在建投屏通道时定一次，下一次连接用新尺寸。
            // 已连上就断开当前会话，手机按新尺寸自动重连（只重建视频通道手机端会当成连接结束）。
            if (w == castWidth && h == castHeight) return
            // 分区边框动画、系统栏让位会让尺寸抖一两个像素；差这么点按比例摆着就行，不值得断开重连。
            if (abs(w - castWidth) < RESIZE_TOLERANCE_PX && abs(h - castHeight) < RESIZE_TOLERANCE_PX) {
                AppLog.i("PaoLink: pane ${canvasWidth}x$canvasHeight ≈ cast ${castWidth}x$castHeight, keep")
                return
            }
            castWidth = w
            castHeight = h
            projection.setVideoSize(w, h)
            bridge.setScreenSize(w, h)
            if (bridge.state.value.phase == Phase.Connected) {
                AppLog.i("PaoLink: pane ${canvasWidth}x$canvasHeight → reconnect at ${w}x$h")
                startReconnecting()
                bridge.disconnectSession()
            }
            return
        }
        castWidth = w
        castHeight = h
        projection.setVideoSize(w, h)
        bridge.setScreenSize(w, h)
        bridge.setFps(prefs.fps)
        AppLog.i("PaoLink: pane ${canvasWidth}x$canvasHeight → cast ${w}x$h @${prefs.fps}fps")
        bridge.start()
    }

    // ---------- 设置 ----------

    private fun openSettings() {
        settings?.view?.let(root::removeView)
        val page = SettingsPage(
            ui(), prefs, canvasWidth, canvasHeight,
            packageManager.getPackageInfo(packageName, 0).versionName ?: "",
            connected = bridge.state.value.phase == Phase.Connected,
            onBack = { closeSettings() },
            onDisconnect = {
                closeSettings()
                bridge.disconnectSession()
            },
        )
        settings = page
        root.addView(page.view, FrameLayout.LayoutParams(-1, -1))
    }

    private fun closeSettings() {
        settings?.view?.let(root::removeView)
        settings = null
    }

    // ---------- 权限 ----------

    /** 广播要「附近设备」（A12+）或位置（A11 及以前）；麦克风给手机语音助手和通话用，可以拒绝。 */
    private fun neededPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.RECORD_AUDIO)
    }

    private fun bluetoothGranted(): Boolean = neededPermissions()
        .filter { it != Manifest.permission.RECORD_AUDIO }
        .all(::granted)

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun requestMissingPermissions() {
        permissionsAsked = true
        val missing = neededPermissions().filterNot(::granted)
        if (missing.isEmpty()) maybeStart() else requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) maybeStart()
    }

    private companion object {
        const val REQUEST_PERMISSIONS = 1
        const val RESIZE_TOLERANCE_PX = 16
        const val RECONNECT_TIMEOUT_MS = 20_000L
    }
}
