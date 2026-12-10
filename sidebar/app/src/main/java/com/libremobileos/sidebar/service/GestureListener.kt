package com.libremobileos.sidebar.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.libremobileos.sidebar.utils.Logger
import kotlin.math.hypot

/**
 * @author KindBrave
 * @since 2023/9/27
 */
class GestureListener(
    context: Context,
    private val callback: Callback,
) : MGestureManager.MGestureListener {
    private val logger = Logger(TAG)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0.0f
    private var downY = 0.0f
    private var initialTouchX = 0.0f
    private var initialTouchY = 0.0f
    private var isLongPress = false
    // A long-press drag ends with an ACTION_UP that the GestureDetector can report as a fling.
    // Consume that fling so releasing a dragged handle never opens the sidebar.
    private var suppressNextFling = false
    private val longPressHandler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        isLongPress = true
        callback.beginMoveSideline()
    }

    companion object {
        private const val TAG = "GestureListener"
        private const val LONG_PRESS_TIMEOUT_MS = 450L
    }

    override fun singleFingerSlipAction(
        gestureEvent: MGestureManager.GestureEvent?,
        startEvent: MotionEvent?,
        endEvent: MotionEvent?,
        velocity: Float
    ): Boolean {
        if (suppressNextFling) {
            suppressNextFling = false
            return true
        }
        if (gestureEvent != null) {
            if (gestureEvent == MGestureManager.GestureEvent.SINGLE_GINGER_LEFT_SLIP ||
                gestureEvent == MGestureManager.GestureEvent.SINGLE_GINGER_RIGHT_SLIP
            ) {
                callback.onSwipeToOpen()
            }
            return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent) {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                logger.d("ACTION_DOWN x=${event.rawX} y=${event.rawY}")
                downX = event.rawX
                downY = event.rawY
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                suppressNextFling = false
                isLongPress = false
                longPressHandler.removeCallbacks(longPressRunnable)
                longPressHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isLongPress) {
                    callback.moveSideline(
                        (event.rawX - initialTouchX).toInt(),
                        (event.rawY - initialTouchY).toInt(),
                        event.rawX.toInt(),
                        event.rawY.toInt(),
                    )
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                } else if (hypot(event.rawX - downX, event.rawY - downY) > touchSlop) {
                    // User started swiping before the long-press timeout; do not hijack as drag.
                    longPressHandler.removeCallbacks(longPressRunnable)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasLongPress = isLongPress
                // Only suppress the synthetic fling on a real UP; CANCEL has no fling to consume.
                if (event.action == MotionEvent.ACTION_UP && wasLongPress) {
                    suppressNextFling = true
                }
                longPressHandler.removeCallbacks(longPressRunnable)
                isLongPress = false
                if (wasLongPress) {
                    callback.endMoveSideline()
                }
            }
        }
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        callback.onSingleTapUp()
        return true
    }

    fun destroy() {
        longPressHandler.removeCallbacksAndMessages(null)
        isLongPress = false
        suppressNextFling = false
    }

    interface Callback {
        fun onSwipeToOpen()
        fun showSidebar()
        fun beginMoveSideline()
        fun moveSideline(xChanged: Int, yChanged: Int, touchX: Int, touchY: Int)
        fun endMoveSideline()
        fun onSingleTapUp()
    }
}
