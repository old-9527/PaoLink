package com.paopao.paolink.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import com.andrerinas.openheadunit.connection.IcocaBridge
import kotlin.math.abs

/**
 * 手机画面层：一块 SurfaceView，SDK 解码直接往上画。缓冲区按投屏尺寸固定，按投屏比例居中放进分区，
 * 分区比例变了就留黑边、不拉伸。触摸按画面区域换算后转给手机；三指下滑打开设置。
 */
@SuppressLint("ViewConstructor")
class ProjectionLayer(
    context: Context,
    private val bridge: IcocaBridge,
    private val onSizeSettled: (Int, Int) -> Unit,
    private val onSettingsGesture: () -> Unit,
) : FrameLayout(context) {
    private val surfaceView = SurfaceView(context)
    private var videoWidth = 0
    private var videoHeight = 0
    private val settle = Runnable { if (width > 0 && height > 0) onSizeSettled(width, height) }
    private var gestureActive = false
    private var gestureStartX = 0f
    private var gestureStartY = 0f

    init {
        setBackgroundColor(Color.BLACK)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = bridge.setSurface(holder.surface)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                bridge.setSurface(holder.surface)
            override fun surfaceDestroyed(holder: SurfaceHolder) = bridge.clearSurface()
        })
        addView(surfaceView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 投屏尺寸定下来后把缓冲区钉成这个大小，画面按这个比例摆。 */
    fun setVideoSize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        surfaceView.holder.setFixedSize(width, height)
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        if (videoWidth <= 0 || videoHeight <= 0 || w <= 0 || h <= 0) {
            surfaceView.layout(0, 0, w, h)
            return
        }
        // 按投屏比例放到最大并居中。
        val scale = minOf(w.toFloat() / videoWidth, h.toFloat() / videoHeight)
        val fitW = (videoWidth * scale).toInt()
        val fitH = (videoHeight * scale).toInt()
        val l = (w - fitW) / 2
        val t = (h - fitH) / 2
        surfaceView.layout(l, t, l + fitW, t + fitH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        removeCallbacks(settle)
        postDelayed(settle, if (oldw == 0 && oldh == 0) 0L else 500L)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> gestureActive = false
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 3) {
                gestureActive = true
                gestureStartX = centroid(event, true)
                gestureStartY = centroid(event, false)
                // 手机那边已经按下的两指要抬起来，否则会卡成长按。
                sendToPhone(MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL })
                return true
            }
        }
        if (gestureActive) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 3) {
                val dy = centroid(event, false) - gestureStartY
                val dx = abs(centroid(event, true) - gestureStartX)
                if (dy > 72 * resources.displayMetrics.density && dy > dx * 1.15f) {
                    gestureActive = false
                    onSettingsGesture()
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                gestureActive = false
            }
            return true
        }
        sendToPhone(event)
        return true
    }

    /** 坐标换到画面区域里再发；黑边上的点会落到边缘以外，SDK 按画面尺寸夹住。 */
    private fun sendToPhone(event: MotionEvent) {
        val local = MotionEvent.obtain(event)
        local.offsetLocation(-surfaceView.left.toFloat(), -surfaceView.top.toFloat())
        bridge.sendTouch(local, surfaceView.width, surfaceView.height)
        local.recycle()
    }

    private fun centroid(event: MotionEvent, horizontal: Boolean): Float {
        var total = 0f
        for (i in 0 until event.pointerCount) total += if (horizontal) event.getX(i) else event.getY(i)
        return total / event.pointerCount
    }
}
