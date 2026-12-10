package com.libremobileos.freeform.server.ui

import android.annotation.SuppressLint
import android.util.Slog
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.libremobileos.freeform.server.SystemServiceHolder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Gesture velocity (px/s) from its start point/time to [event]. */
private fun gestureVelocity(
    fromX: Float,
    fromY: Float,
    fromTimeMs: Long,
    event: MotionEvent,
): Pair<Float, Float> {
    val dx = event.rawX - fromX
    val dy = event.rawY - fromY
    val dtMs = event.eventTime - fromTimeMs
    if (dtMs > 0) {
        return (dx * 1000f / dtMs) to (dy * 1000f / dtMs)
    }
    // Burst-injected events can share timestamps; long zero-time travel is a fling.
    val vx = if (abs(dx) > 250f) dx * 10_000f else 0f
    val vy = if (abs(dy) > 250f) dy * 10_000f else 0f
    return vx to vy
}

class MoveTouchListener(
    private val window: FreeformWindow
) : View.OnTouchListener{
    private var startX = 0.0f
    private var startY = 0.0f
    private var downX = 0.0f
    private var downY = 0.0f
    private var hasMoved = false
    private var downTimeMs = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimeMs = 0L
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                window.bringToFront()
                startX = event.rawX
                startY = event.rawY
                downX = event.rawX
                downY = event.rawY
                hasMoved = false
                downTimeMs = event.eventTime
                lastX = event.rawX
                lastY = event.rawY
                lastTimeMs = event.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                if (!hasMoved &&
                    (abs(event.rawX - downX) > ViewConfiguration.get(v.context).scaledTouchSlop ||
                        abs(event.rawY - downY) > ViewConfiguration.get(v.context).scaledTouchSlop)
                ) {
                    hasMoved = true
                }
                val newX = (window.windowParams.x + event.rawX - startX).roundToInt()
                val newY = (window.windowParams.y + event.rawY - startY).roundToInt()
                if (newX != window.windowParams.x || newY != window.windowParams.y) {
                    window.windowParams.x = newX
                    window.windowParams.y = newY
                    window.updateWindowLayout()
                }
                startX = event.rawX
                startY = event.rawY
                lastX = event.rawX
                lastY = event.rawY
                lastTimeMs = event.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val segmentDtMs = event.eventTime - lastTimeMs
                val (vx, vy) = if (segmentDtMs in 1..300) {
                    gestureVelocity(lastX, lastY, lastTimeMs, event)
                } else {
                    gestureVelocity(downX, downY, downTimeMs, event)
                }
                if (!hasMoved) {
                    // Tap on the top strip/handle toggles the action capsule.
                    window.toggleOverflowMenu()
                } else {
                    val flingThreshold = 550f * v.context.resources.displayMetrics.density
                    if (abs(vx) > flingThreshold && abs(vx) > abs(vy)) {
                        // Quick sideways swipe of the top handle hides to the edge tab.
                        window.postOnHandler { hideToEdge() }
                    } else {
                        // Stay where dropped (no edge snap); only clamp into the screen.
                        window.makeSureFreeformInScreen()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                window.makeSureFreeformInScreen()
            }
        }
        return true
    }
}

class CloseClickListener(private val window: FreeformWindow) : View.OnClickListener {
    override fun onClick(v: View) {
        window.bringToFront()
        window.close()
    }

}

/**
 * maximize freeform screen
 */
class MaximizeClickListener(private val window: FreeformWindow): View.OnClickListener {
    companion object {
        private const val TAG = "LMOFreeform/TouchListener"
    }
    override fun onClick(v: View) {
        window.bringToFront()
        val taskId = window.freeformTaskStackListener?.taskId ?: -1
        if (taskId == -1) {
            Slog.e(TAG, "taskId is -1, cannot move")
            return
        }
        // HyperOS-style fullscreen: move the task to the default display so the app
        // opens normally (real resolution/system bars), then drop the freeform window.
        window.postOnWorkerHandler {
            val moved = runCatching {
                SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(taskId, Display.DEFAULT_DISPLAY)
            }.onFailure {
                Slog.e(TAG, "moveRootTaskToDisplay failed: $it")
            }.isSuccess
            if (moved) {
                // Brief fade while the system transition opens the app fullscreen.
                postOnHandler {
                    freeformLayout.animate().alpha(0f).setDuration(120)
                        .withEndAction { destroy("window.maximize()", shouldRemoveTask = false, delayDisplayRelease = true) }
                        .start()
                }
            }
        }
    }
}

/**
 * Minimize the freeform window to its floating icon.
 */
class MinimizeClickListener(private val window: FreeformWindow): View.OnClickListener {
    override fun onClick(v: View) {
        window.bringToFront()
        window.postOnHandler {
            handleHangUp()
        }
    }
}

class ScaleTouchListener(
    private val window: FreeformWindow,
    private val isRight: Boolean = true,
    private val resizeWidth: Boolean = true,
    private val resizeHeight: Boolean = true,
): View.OnTouchListener {
    private var startX = 0.0f
    private var startY = 0.0f
    private var startWidth = 0
    private var startHeight = 0
    private var startLayoutWidth = 0
    private var startLayoutHeight = 0
    private var startWindowX = 0
    private var startWindowY = 0
    private var lastCommitTimeMs = 0L
    private var lastCommitWidth = 0
    private var lastCommitHeight = 0
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                window.bringToFront()
                startX = event.rawX
                startY = event.rawY
                startWidth = window.freeformRootView.layoutParams.width
                startHeight = window.freeformRootView.layoutParams.height
                startLayoutWidth = window.freeformLayout.width.takeIf { it > 0 } ?: startWidth
                startLayoutHeight = window.freeformLayout.height.takeIf { it > 0 } ?: startHeight
                startWindowX = window.windowParams.x
                startWindowY = window.windowParams.y
                lastCommitTimeMs = event.eventTime
                lastCommitWidth = startWidth
                lastCommitHeight = startHeight
            }
            MotionEvent.ACTION_MOVE -> {
                val xDelta = if (!resizeWidth) {
                    0f
                } else if (isRight) {
                    event.rawX - startX
                } else {
                    startX - event.rawX
                }
                val yDelta = if (resizeHeight) (event.rawY - startY) else 0f
                window.resizeFreeformTo(
                    startWidth + xDelta,
                    startHeight + yDelta,
                    isRight,
                    startWidth,
                    startHeight,
                    startLayoutWidth,
                    startLayoutHeight,
                    startWindowX,
                    startWindowY
                )
                // Live-commit throttled display resizes so the app relayouts during
                // the drag instead of only stretching a frozen texture until release.
                val currentWidth = window.freeformRootView.layoutParams.width
                val currentHeight = window.freeformRootView.layoutParams.height
                val minDeltaPx = (24 * v.context.resources.displayMetrics.density).toInt()
                if (event.eventTime - lastCommitTimeMs >= 180 &&
                    (abs(currentWidth - lastCommitWidth) > minDeltaPx ||
                        abs(currentHeight - lastCommitHeight) > minDeltaPx)
                ) {
                    lastCommitTimeMs = event.eventTime
                    lastCommitWidth = currentWidth
                    lastCommitHeight = currentHeight
                    window.freeformConfig.width = currentWidth
                    window.freeformConfig.height = currentHeight
                    window.measureScale(updateDisplaySize = true)
                    window.resizeFreeformDisplay()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (window.freeformView.surfaceTexture != null) {
                    window.freeformConfig.width = window.freeformRootView.layoutParams.width
                    window.freeformConfig.height = window.freeformRootView.layoutParams.height
                    window.postOnHandler { makeSureFreeformInScreen() }
                    // Update display/buffer on release so free resize keeps touch mapping and
                    // content aspect correct (apps relayout to the new window size). During
                    // the drag the texture simply stretches, so the resize is never blind.
                    window.measureScale(updateDisplaySize = true)
                    window.resizeFreeformDisplay()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                // Revert the view to the last committed display size.
                window.freeformRootView.layoutParams = window.freeformRootView.layoutParams.apply {
                    width = window.freeformConfig.width
                    height = window.freeformConfig.height
                }
                window.updateWindowLayout()
            }
        }
        return true
    }
}

/**
 * Centered handle pill (top/bottom): a tap toggles the action capsule; dragging it
 * once the touch slop is exceeded moves the window instead.
 */
class HandleTouchListener(
    private val window: FreeformWindow
) : View.OnTouchListener {
    private var startX = 0f
    private var startY = 0f
    private var startWindowX = 0
    private var startWindowY = 0
    private var hasMoved = false
    private var downTimeMs = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimeMs = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                window.bringToFront()
                startX = event.rawX
                startY = event.rawY
                startWindowX = window.windowParams.x
                startWindowY = window.windowParams.y
                hasMoved = false
                downTimeMs = event.eventTime
                lastX = event.rawX
                lastY = event.rawY
                lastTimeMs = event.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                if (!hasMoved &&
                    (abs(event.rawX - startX) > ViewConfiguration.get(v.context).scaledTouchSlop ||
                        abs(event.rawY - startY) > ViewConfiguration.get(v.context).scaledTouchSlop)
                ) {
                    hasMoved = true
                    }
                if (hasMoved) {
                    val newX = (startWindowX + event.rawX - startX).roundToInt()
                    val newY = (startWindowY + event.rawY - startY).roundToInt()
                    if (newX != window.windowParams.x || newY != window.windowParams.y) {
                        window.windowParams.x = newX
                        window.windowParams.y = newY
                        window.updateWindowLayout()
                    }
                }
                lastX = event.rawX
                lastY = event.rawY
                lastTimeMs = event.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val segmentDtMs = event.eventTime - lastTimeMs
                val (vx, vy) = if (segmentDtMs in 1..300) {
                    gestureVelocity(lastX, lastY, lastTimeMs, event)
                } else {
                    gestureVelocity(startX, startY, downTimeMs, event)
                }
                if (!hasMoved) {
                    window.toggleOverflowMenu()
                } else {
                    val flingThreshold = 550f * v.context.resources.displayMetrics.density
                    when {
                        // Dragging the bottom handle up throws the window into the mini corner state.
                        vy < -flingThreshold -> window.postOnHandler { handleHangUp() }
                        abs(vx) > flingThreshold && abs(vx) > abs(vy) -> window.postOnHandler { hideToEdge() }
                        else -> window.makeSureFreeformInScreen()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                window.makeSureFreeformInScreen()
            }
        }
        return true
    }
}

class MinimizedIconTouchListener(private val window: FreeformWindow) : View.OnTouchListener {
    private var startRawY = 0f
    private var startWindowY = 0
    private var hasMoved = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                window.bringToFront()
                startRawY = event.rawY
                startWindowY = window.windowParams.y
                hasMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.rawY - startRawY
                if (abs(dy) > ViewConfiguration.get(v.context).scaledTouchSlop) {
                    hasMoved = true
                }
                val iconSizePx = window.windowParams.height
                val displayHeight = window.getFreeformDisplayHeight()
                val maxY = displayHeight / 2 - iconSizePx / 2
                val minY = -(displayHeight / 2 - iconSizePx / 2)
                window.windowParams.apply {
                    y = (startWindowY + dy).roundToInt().coerceIn(minY, maxY)
                }
                window.updateWindowLayout()
            }
            MotionEvent.ACTION_UP -> {
                if (!hasMoved) {
                    window.postOnHandler { handleHangUp() }
                }
            }
        }
        return true
    }
}
