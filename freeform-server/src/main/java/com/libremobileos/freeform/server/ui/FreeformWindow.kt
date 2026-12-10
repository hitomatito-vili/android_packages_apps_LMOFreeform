package com.libremobileos.freeform.server.ui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Process
import android.util.Slog
import android.view.Choreographer
import android.view.Display
import android.view.DisplayInfo
import android.view.InputDevice
import android.view.IRotationWatcher
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import com.android.internal.policy.SystemBarUtils
import com.android.server.LocalServices
import com.android.server.ServiceThread
import com.android.server.wm.WindowManagerInternal
import com.libremobileos.freeform.ILMOFreeformDisplayCallback
import com.libremobileos.freeform.server.util.Debug.dlog
import com.libremobileos.freeform.server.LMOFreeformServiceHolder
import com.libremobileos.freeform.server.SystemServiceHolder
import com.libremobileos.freeform.server.util.dpToPx
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class FreeformWindow(
    private val handler: Handler,
    val context: Context,
    private val appConfig: AppConfig,
    val freeformConfig: FreeformConfig
): TextureView.SurfaceTextureListener, ILMOFreeformDisplayCallback.Stub(), View.OnTouchListener,
    WindowManagerInternal.DisplaySecureContentListener {

    var freeformTaskStackListener: FreeformTaskStackListener? = null
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val windowManagerInt = LocalServices.getService(WindowManagerInternal::class.java)
    val windowParams = WindowManager.LayoutParams()
    private val resourceHolder = RemoteResourceHolder(context, FREEFORM_PACKAGE)
    lateinit var freeformLayout: ViewGroup
    public lateinit var freeformRootView: ViewGroup
    lateinit var freeformView: TextureView
    private lateinit var topBarView: View
    private lateinit var minimizedIconContainer: View
    private lateinit var minimizedIconImage: ImageView
    private var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    private val defaultDisplayInfo = DisplayInfo()
    private val touchScaleMatrix = Matrix()
    private var lastBufferWidth = 0
    private var lastBufferHeight = 0
    private val destroyRunnable = Runnable { destroy("destroyRunnable", true) }
    private val releaseDisplayRunnable = Runnable {
        LMOFreeformServiceHolder.releaseFreeform(this@FreeformWindow)
        workerThread.quitSafely()
    }
    /**
     * For calls into the activity task manager and the display manager: those are synchronous and
     * can block for seconds while the window manager lock is held. Running them on [handler] would
     * stop us from reading this window's input channel, which ANRs the window.
     */
    private val workerThread =
        ServiceThread("FreeformWindow", Process.THREAD_PRIORITY_DISPLAY, false /*allowIo*/)
            .apply { start() }
    private val workerHandler = workerThread.threadHandler

    private val rotationWatcher = object : IRotationWatcher.Stub() {
        override fun onRotationChanged(rotation: Int) {
            dlog(TAG, "onRotationChanged($rotation)")
            updateDefaultDisplaySize()
            val generation = ++rotationGeneration
            if (followsDisplayOrientation) {
                appIsLandscape = isDisplayLandscape()
            }
            resizeForOrientationChange()
            if (freeformConfig.isHangUp) {
                FreeformWindowManager.runWhenHostMatchesSize(
                    defaultDisplayWidth,
                    defaultDisplayHeight
                ) {
                    handler.post {
                        if (freeformConfig.isHangUp && rotationGeneration == generation) {
                            toMinimizedIcon()
                        }
                    }
                }
            } else {
                handler.post { makeSureFreeformInScreen() }
            }
        }
    }
    private var appIcon: Drawable? = null
    private var appIsLandscape = false
    private var followsDisplayOrientation = true
    private var hangUpAnimationRunning = false
    private var pendingRestore = false
    private var rotationGeneration = 0
    private var cascadeOffsetX = 0
    private var cascadeOffsetY = 0
    private val destroyed = java.util.concurrent.atomic.AtomicBoolean(false)
    private var taskStackListenerRegistered = false
    private var secureContentListenerRegistered = false
    private var rotationWatcherRegistered = false
    // Referencias a los botones de la barra de título (asignadas en addFreeformView).
    private lateinit var overflowMenuView: View
    private lateinit var bottomHandleView: View
    private lateinit var bottomBarView: View

    companion object {
        private const val TAG = "LMOFreeform/FreeformWindow"
        private const val FREEFORM_PACKAGE = "com.libremobileos.freeform"
        private const val FREEFORM_LAYOUT = "view_freeform"
        private const val WINDOW_DESTROY_WAIT_MS = 10000L
        // Long enough for the transition that moves the task off this display to finish.
        private const val DISPLAY_RELEASE_DELAY_MS = 500L
        private const val MINIMIZED_CONTAINER_WIDTH_DP = 56
        private const val MINIMIZED_CONTAINER_HEIGHT_DP = 56
        private const val MINIMIZED_PEEK_OFFSET_DP = 28
        private const val MINIMIZED_DOCK_GAP_DP = 8
        private const val MINIMIZED_DOCK_TOP_MARGIN_DP = 48
        private const val MAX_WINDOW_HEIGHT_FRACTION = 0.9f
        // App icon, four 40dp actions, and their margins in the top bar need ~208dp;
        // leave some room for the window title.
        private const val MIN_WINDOW_WIDTH_DP = 240
    }

    init {
        if (LMOFreeformServiceHolder.ping()) {
            Slog.i(TAG, "FreeformWindow init")
            extractPackageInfo()
            populateFreeformConfig()
            handler.post { if (!addFreeformView()) destroy("init:addFreeform failed") }
        } else {
            destroy("init:service not running")
            // NOT RUNNING !!!
        }
    }

    override fun onDisplayPaused() {
        //NOT USED
    }

    override fun onDisplayResumed() {
        //NOT USED
    }

    override fun onDisplayStopped() {
        //NOT USED
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        dlog(TAG, "onSurfaceTextureAvailable width:$width height:$height")
        if (displayId < 0) {
            LMOFreeformServiceHolder.createDisplay(freeformConfig, appConfig, Surface(surfaceTexture), this)
        }
        lastBufferWidth = 0
        lastBufferHeight = 0
        applyDefaultBufferSize(surfaceTexture, freeformConfig.freeformWidth, freeformConfig.freeformHeight)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        applyDefaultBufferSize(surfaceTexture, freeformConfig.freeformWidth, freeformConfig.freeformHeight)
    }

    /** Avoids redundant gralloc reallocations when the buffer size is unchanged. */
    private fun applyDefaultBufferSize(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        if (width == lastBufferWidth && height == lastBufferHeight) return
        lastBufferWidth = width
        lastBufferHeight = height
        surfaceTexture.setDefaultBufferSize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        //NOT USED
    }

    override fun onDisplayAdd(displayId: Int) {
        Slog.i(TAG, "onDisplayAdd displayId=$displayId, $appConfig")
        handler.post {
            this.displayId = displayId
            freeformTaskStackListener = FreeformTaskStackListener(displayId, this)
            SystemServiceHolder.activityTaskManager.registerTaskStackListener(freeformTaskStackListener)
            taskStackListenerRegistered = true
            // Keep the IME on this virtual display so the keyboard opens inside the
            // window (default policy renders it on the main display instead). Queued
            // ahead of the move/start block below on this same worker thread; the
            // binder call itself synchronizes on the WM lock, so keep it off the UI
            // handler.
            workerHandler.post {
                runCatching {
                    SystemServiceHolder.windowManager.setDisplayImePolicy(
                        displayId,
                        WindowManager.DISPLAY_IME_POLICY_LOCAL,
                    )
                }.onFailure { Slog.e(TAG, "setDisplayImePolicy failed: $it") }
            }
            // AM/display binder calls can block; keep them off the UI handler.
            workerHandler.post {
                if (appConfig.taskId != -1) {
                    dlog(TAG, "moving taskId=${appConfig.taskId} to freeform display")
                    freeformTaskStackListener!!.taskId = appConfig.taskId
                    runCatching {
                        // TODO: find a new way for this since getTaskDescription was removed in fwb commit a7cae90a991e
                        // if (SystemServiceHolder.activityTaskManager.getTaskDescription(appConfig.taskId) == null) {
                        //     throw Exception("stale task")
                        // }
                        SystemServiceHolder.activityTaskManager.moveRootTaskToDisplay(appConfig.taskId, displayId)
                    }.onFailure { e ->
                        Slog.e(TAG, "failed to move task ${appConfig.taskId}: $e, fallback to startApp")
                        startApp()
                    }
                } else if (appConfig.userId == -100) {
                    if (appConfig.pendingIntent == null) destroy("onDisplayAdd:userId=-100, but pendingIntent is null")
                    else {
                        LMOFreeformServiceHolder.startPendingIntent(appConfig.pendingIntent, displayId)
                    }
                } else {
                    startApp()
                }
            }

            // A restored position may be stale after a rotation or display-size change.
            // Wait for layout so makeSureFreeformInScreen sees real dimensions.
            freeformLayout.post { makeSureFreeformInScreen() }
        }
    }

    private fun startApp() {
        if (displayId == Display.INVALID_DISPLAY) {
            Slog.e(TAG, "cannot startApp: displayId not yet set!")
            return
        }
        if (LMOFreeformServiceHolder.startApp(context, appConfig, displayId).not())
            destroy("startApp failed")
    }

    override fun onDisplayHasSecureWindowOnScreenChanged(displayId: Int, hasSecureWindowOnScreen: Boolean) {
        if (displayId != this.displayId) return;
        dlog(TAG, "onDisplayHasSecureWindowOnScreenChanged: $hasSecureWindowOnScreen")
        handler.post {
            windowParams.flags = if (hasSecureWindowOnScreen) {
                windowParams.flags or WindowManager.LayoutParams.FLAG_SECURE
            } else {
                windowParams.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
            }
            runCatching { FreeformWindowManager.updateWindowSecurity(this@FreeformWindow) }
                .onFailure { Slog.e(TAG, "updateViewLayout failed: $it") }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            bringToFront()
            hideOverflowMenu()
        }
        val newEvent = MotionEvent.obtain(event)
        touchScaleMatrix.reset()
        touchScaleMatrix.setScale(freeformConfig.scale, freeformConfig.scale)
        newEvent.transform(touchScaleMatrix)
        newEvent.setSource(InputDevice.SOURCE_TOUCHSCREEN)
        LMOFreeformServiceHolder.touch(newEvent, displayId)
        newEvent.recycle()
        return true
    }

    /**
     * get freeform screen dimen / freeform view dimen
     */
    private fun populateFreeformConfig() {
        measureSize()
        measureScale()
        context.display.getDisplayInfo(defaultDisplayInfo)
        freeformConfig.apply {
            refreshRate = defaultDisplayInfo.refreshRate
            presentationDeadlineNanos = defaultDisplayInfo.presentationDeadlineNanos
            dlog(TAG, "populateFreeformConfig: $this")
        }
    }

    fun measureSize() {
        val aspectRatio = targetAspectRatio()
        val maxHeight = defaultDisplayHeight * MAX_WINDOW_HEIGHT_FRACTION
        val maxWidth = defaultDisplayWidth * 0.95f
        val isDeviceLandscape = defaultDisplayWidth > defaultDisplayHeight
        val shortSide = min(defaultDisplayWidth, defaultDisplayHeight).toFloat()
        val longSide = max(defaultDisplayWidth, defaultDisplayHeight).toFloat()
        val (preferredWidth, preferredHeight) = if (appIsLandscape) {
            val w = if (isDeviceLandscape) {
                min(longSide * 0.50f, maxWidth)
            } else {
                min(defaultDisplayWidth * 0.92f, maxWidth)
            }
            w to (w / aspectRatio)
        } else {
            val w = if (isDeviceLandscape) {
                min(shortSide * 0.42f, maxWidth)
            } else {
                min(defaultDisplayWidth * 0.90f, maxWidth)
            }
            val h = min(defaultDisplayHeight * (if (isDeviceLandscape) 0.82f else 0.64f), w / aspectRatio)
            w to h
        }
        var width = preferredWidth
        var height = preferredHeight
        if (height > maxHeight) {
            height = maxHeight
            width = height * aspectRatio
        }
        val (constrainedWidth, constrainedHeight) = constrainSize(width.toDouble(), height.toDouble())
        freeformConfig.apply {
            this.width = constrainedWidth
            this.height = constrainedHeight
            dlog(
                TAG,
                "measureSize: appIsLandscape=$appIsLandscape deviceLandscape=$isDeviceLandscape " +
                    "aspectRatio=$aspectRatio width=${this.width} height=${this.height}"
            )
        }
    }

    fun resizeFreeformTo(
        requestedWidth: Float,
        requestedHeight: Float,
        isRight: Boolean,
        startWidth: Int,
        startHeight: Int,
        startLayoutWidth: Int,
        startLayoutHeight: Int,
        startWindowX: Int,
        startWindowY: Int
    ) {
        val (constrainedWidth, constrainedHeight) = constrainSize(
            requestedWidth.toDouble(),
            requestedHeight.toDouble()
        )
        val prevRootWidth = freeformRootView.layoutParams.width
        val prevRootHeight = freeformRootView.layoutParams.height
        val prevWindowX = windowParams.x
        val prevWindowY = windowParams.y
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            this.width = constrainedWidth
            this.height = constrainedHeight
        }
        val targetLayoutWidth = startLayoutWidth + constrainedWidth - startWidth
        val targetLayoutHeight = startLayoutHeight + constrainedHeight - startHeight
        val hostWidth = FreeformWindowManager.getHostWidth().takeIf { it > 0 }
            ?: defaultDisplayWidth
        val hostHeight = FreeformWindowManager.getHostHeight().takeIf { it > 0 }
            ?: defaultDisplayHeight
        val startLeft = (hostWidth - startLayoutWidth) / 2 + startWindowX
        val startTop = (hostHeight - startLayoutHeight) / 2 + startWindowY
        val targetLeft = if (isRight) {
            startLeft
        } else {
            startLeft + startLayoutWidth - targetLayoutWidth
        }
        windowParams.apply {
            // FrameLayout centers children using integer division. Recalculate the translation
            // from the fixed opposite corner so width/height parity cannot move that corner.
            x = targetLeft - (hostWidth - targetLayoutWidth) / 2
            y = startTop - (hostHeight - targetLayoutHeight) / 2
        }
        if (freeformRootView.layoutParams.width != prevRootWidth ||
            freeformRootView.layoutParams.height != prevRootHeight ||
            windowParams.x != prevWindowX || windowParams.y != prevWindowY
        ) {
            updateWindowLayout()
        }
    }

    fun updateWindowLayout() {
        FreeformWindowManager.updateWindowLayout(this)
    }

    fun bringToFront() {
        FreeformWindowManager.bringToFront(this)
    }

    /**
     * Called from a binder thread: brings this window to front on the UI thread and restores it
     * from the minimized dock if needed.
     */
    fun bringToFrontFromBinder() {
        handler.post {
            // The window can be reached from the service map before its view is attached.
            if (!this::freeformLayout.isInitialized) return@post
            bringToFront()
            if (freeformConfig.isHangUp) {
                handleHangUp()
            }
        }
    }

    fun isMinimized(): Boolean = freeformConfig.isHangUp

    fun minimizeFromBinder() {
        handler.post {
            if (!this::freeformLayout.isInitialized) return@post
            if (freeformConfig.isHangUp) return@post
            handleHangUp()
        }
    }

    fun onActivityRequestedOrientationChanged(requestedOrientation: Int) {
        val fixedLandscape = requestedOrientation.toFixedLandscape()
        val followsDisplay = fixedLandscape == null
        val isLandscape = fixedLandscape ?: isDisplayLandscape()
        if (followsDisplayOrientation == followsDisplay && appIsLandscape == isLandscape) return
        followsDisplayOrientation = followsDisplay
        appIsLandscape = isLandscape
        resizeForOrientationChange()
    }

    private fun resizeForOrientationChange() {
        handler.post {
            val currentArea = freeformConfig.width.toDouble() * freeformConfig.height
            val aspectRatio = targetAspectRatio().toDouble()
            val height = sqrt(currentArea / aspectRatio)
            val (width, constrainedHeight) = constrainWidth(height * aspectRatio)
            freeformConfig.width = width
            freeformConfig.height = constrainedHeight
            measureScale()
            changeOrientation()
            resizeFreeformDisplay()
        }
    }

    private fun targetAspectRatio(): Float {
        val shortSide = min(defaultDisplayWidth, defaultDisplayHeight).toFloat()
        val longSide = max(defaultDisplayWidth, defaultDisplayHeight).toFloat()
        return if (appIsLandscape) longSide / shortSide else shortSide / longSide
    }

    private fun constrainSize(width: Double, height: Double): Pair<Int, Int> {
        val maxHeight = defaultDisplayHeight.toDouble() * MAX_WINDOW_HEIGHT_FRACTION
        val maxWidth = defaultDisplayWidth.toDouble() * 0.95
        val minWidth = min(MIN_WINDOW_WIDTH_DP.dpToPx(context).toDouble(), maxWidth)
        val minHeight = min((MIN_WINDOW_WIDTH_DP + 120).dpToPx(context).toDouble(), maxHeight)
        val constrainedWidth = width.coerceIn(minWidth, maxWidth)
        val constrainedHeight = height.coerceIn(minHeight, maxHeight)
        return constrainedWidth.roundToInt() to constrainedHeight.roundToInt()
    }

    private fun constrainWidth(width: Double): Pair<Int, Int> {
        val aspectRatio = targetAspectRatio().toDouble()
        val maxHeight = defaultDisplayHeight.toDouble() * MAX_WINDOW_HEIGHT_FRACTION
        val displayWidthCap = if (isDisplayLandscape()) defaultDisplayWidth.toDouble() * 0.75 else defaultDisplayWidth.toDouble() * 0.95
        val maxWidth = min(displayWidthCap, maxHeight * aspectRatio)
        val minWidth = min(MIN_WINDOW_WIDTH_DP.dpToPx(context).toDouble(), maxWidth)
        val constrainedWidth = width.coerceIn(minWidth, maxWidth)
        return constrainedWidth.roundToInt() to (constrainedWidth / aspectRatio).roundToInt()
    }

    private fun isDisplayLandscape(): Boolean = defaultDisplayWidth > defaultDisplayHeight

    private fun Int.toFixedLandscape(): Boolean? = when {
        ActivityInfo.isFixedOrientationLandscape(this) -> true
        ActivityInfo.isFixedOrientationPortrait(this) -> false
        else -> null
    }

    fun measureScale(updateDisplaySize: Boolean = true) {
        freeformConfig.apply {
            val widthScale = min(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / min(width, height)
            val heightScale = max(defaultDisplayWidth, defaultDisplayHeight) * 1.0f / max(width, height)
            scale = min(widthScale, heightScale)
            if (updateDisplaySize) {
                freeformWidth = (width * scale).roundToInt()
                freeformHeight = (height * scale).roundToInt()
            }
            dlog(TAG, "measureScale: $scale freeformWidth=$freeformWidth freeformHeight=$freeformHeight")
        }
    }

    private fun addFreeformView(): Boolean {
        dlog(TAG, "addFreeformView")
        val tmpFreeformLayout = resourceHolder.getLayout(FREEFORM_LAYOUT)!! ?: return false
        freeformLayout = tmpFreeformLayout
        freeformRootView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(freeformLayout, "freeform_root") ?: return false
        topBarView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "topBarView") ?: return false
        bottomBarView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "bottomBarView") ?: return false
        minimizedIconContainer = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconContainer") ?: return false
        minimizedIconImage = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconImage") ?: return false
        val moveTouchListener = MoveTouchListener(this)
        // The window drags from the thin invisible strip along its top edge (and by
        // dragging the overflow button); everything else belongs to the app.
        val dragStripView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "dragStripView") ?: topBarView
        dragStripView.setOnTouchListener(moveTouchListener)
        bottomHandleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "bottomHandleView") ?: return false
        bottomHandleView.setOnTouchListener(HandleTouchListener(this))
        overflowMenuView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "overflowMenu") ?: return false
        val overflowBackRow = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "capsuleBackView") ?: return false
        val overflowMinimizeRow = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "capsuleMinimizeView") ?: return false
        val overflowMaximizeRow = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "capsuleMaximizeView") ?: return false
        val overflowCloseRow = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "capsuleCloseView") ?: return false
        overflowBackRow.setOnClickListener { hideOverflowMenu(); performBack() }
        overflowMinimizeRow.setOnClickListener { hideOverflowMenu(); MinimizeClickListener(this).onClick(it) }
        overflowMaximizeRow.setOnClickListener { hideOverflowMenu(); MaximizeClickListener(this).onClick(it) }
        overflowCloseRow.setOnClickListener { hideOverflowMenu(); CloseClickListener(this).onClick(it) }
        val leftScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "leftScaleView") ?: return false
        val rightScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "rightScaleView") ?: return false
        // HyperOS style: no title/logo chrome. Corner resize grips stay always visible
        // but small (28dp at the extreme corners) so they never cover app controls.
        leftScaleView.setOnTouchListener(ScaleTouchListener(this, isRight = false))
        rightScaleView.setOnTouchListener(ScaleTouchListener(this, isRight = true))

        freeformView = FreeformTextureView(context).apply {
            setOnTouchListener(this@FreeformWindow)
            surfaceTextureListener = this@FreeformWindow
        }
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
        freeformRootView.addView(freeformView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        windowParams.apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
            format = PixelFormat.RGBA_8888
            windowAnimations = android.R.style.Animation_Dialog
            // Cascade new windows instead of stacking all of them at the exact center.
            x = cascadeOffsetX
            y = cascadeOffsetY
        }
        runCatching {
            check(FreeformWindowManager.attachWindowView(this))
            SystemServiceHolder.windowManager.watchRotation(rotationWatcher, Display.DEFAULT_DISPLAY)
            rotationWatcherRegistered = true
            windowManagerInt.registerDisplaySecureContentListener(this)
            secureContentListenerRegistered = true
        }.onFailure {
            Slog.e(TAG, "addView failed: $it")
            return false
        }
        freeformLayout.post {
            if (!destroyed.get()) {
                FreeformAnimation.enter(freeformLayout)
            }
        }
        return true
    }

    /**
     * Called in system handler
     */
    fun handleHangUp() {
        dlog(TAG, "handleHangUp isHangUp=${freeformConfig.isHangUp}")
        if (hangUpAnimationRunning) {
            // A toggle request can arrive mid-flight (e.g. tapping the window list while
            // it is minimizing). Remember it and honor it once the flight finishes:
            // after a minimize flight the window is hung up, after a restore flight it
            // is not -- either way handleHangUp() toggles to the requested state.
            pendingRestore = true
            return
        }
        if (freeformConfig.isHangUp) {
            hangUpAnimationRunning = true
            animateRestoreFromEdge()
        } else {
            hideToEdge()
        }
    }

    private fun finishAnimationFlight() {
        hangUpAnimationRunning = false
        finishPendingRestore()
    }

    private fun resetLayoutTransform() {
        freeformLayout.apply {
            translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f; alpha = 1f
        }
    }

    /** Expands from the half-hidden edge icon back to the saved floating bounds. */
    private fun animateRestoreFromEdge() {
        val layout = freeformLayout
        if (layout.width == 0 || layout.height == 0) {
            restoreFromMinimized()
            finishAnimationFlight()
            return
        }
        val iconWidth = layout.width
        val iconHeight = layout.height
        val iconCenterX = layout.left + layout.width / 2f
        val iconCenterY = layout.top + layout.height / 2f
        restoreFromMinimized()
        Choreographer.getInstance().postFrameCallback {
            if (destroyed.get()) return@postFrameCallback
            val hostWidth = FreeformWindowManager.getHostWidth().takeIf { it > 0 } ?: defaultDisplayWidth
            val hostHeight = FreeformWindowManager.getHostHeight().takeIf { it > 0 } ?: defaultDisplayHeight
            if (layout.width > 0 && layout.height > 0) {
                layout.pivotX = layout.width / 2f
                layout.pivotY = layout.height / 2f
                layout.scaleX = iconWidth / layout.width.toFloat()
                layout.scaleY = iconHeight / layout.height.toFloat()
                layout.translationX = iconCenterX - (hostWidth / 2f + windowParams.x)
                layout.translationY = iconCenterY - (hostHeight / 2f + windowParams.y)
            }
            FreeformAnimation.flyFrom(layout, 260) {
                resetLayoutTransform()
                finishAnimationFlight()
            }
        }
    }

    private fun finishPendingRestore() {
        if (!pendingRestore) return
        pendingRestore = false
        handleHangUp()
    }

    fun toggleOverflowMenu() {
        if (!::overflowMenuView.isInitialized) return
        if (overflowMenuView.visibility == View.VISIBLE) {
            hideOverflowMenu()
        } else {
            overflowMenuView.visibility = View.VISIBLE
            overflowMenuView.animate().cancel()
            overflowMenuView.scaleX = 0.8f
            overflowMenuView.scaleY = 0.8f
            overflowMenuView.translationY = -6f * context.resources.displayMetrics.density
            overflowMenuView.alpha = 0f
            overflowMenuView.animate()
                .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(160)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                .start()
        }
    }

    fun hideOverflowMenu() {
        if (!::overflowMenuView.isInitialized) return
        overflowMenuView.animate().cancel()
        overflowMenuView.visibility = View.GONE
    }

    fun performBack() {
        if (displayId != Display.INVALID_DISPLAY) {
            LMOFreeformServiceHolder.back(displayId)
        }
    }

    private fun restoreFromMinimized() {
        FreeformWindowManager.releaseMinimizedSlot(getFreeformId())
        freeformConfig.apply {
            inHangUpX = windowParams.x
            inHangUpY = windowParams.y
        }
        windowParams.apply {
            x = freeformConfig.notInHangUpX
            y = freeformConfig.notInHangUpY
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = flags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        }
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
        updateWindowLayout()
        minimizedIconContainer.setOnTouchListener(null)
        minimizedIconContainer.visibility = View.GONE
        freeformRootView.visibility = View.VISIBLE
        topBarView.visibility = View.VISIBLE
        if (::bottomBarView.isInitialized) bottomBarView.visibility = View.VISIBLE
        freeformConfig.isHangUp = false
        freeformView.setOnTouchListener(this)
    }

    private fun minimizeToIcon() {
        freeformConfig.apply {
            notInHangUpX = windowParams.x
            notInHangUpY = windowParams.y
        }
        hideOverflowMenu()
        topBarView.visibility = View.GONE
        if (::bottomBarView.isInitialized) bottomBarView.visibility = View.GONE
        freeformRootView.visibility = View.GONE
        minimizedIconContainer.visibility = View.VISIBLE
        minimizedIconContainer.setOnTouchListener(MinimizedIconTouchListener(this))
        windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        freeformConfig.isHangUp = true
        toMinimizedIcon()
    }

    /** HyperOS "hide" state: fly to the dock slot and collapse to the edge icon. */
    fun hideToEdge() {
        if (freeformConfig.isHangUp || hangUpAnimationRunning) return
        hangUpAnimationRunning = true
        val layout = freeformLayout
        if (layout.width == 0 || layout.height == 0) {
            minimizeToIcon()
            finishAnimationFlight()
            return
        }
        val slot = FreeformWindowManager.acquireMinimizedSlot(getFreeformId())
        val containerWidth = MINIMIZED_CONTAINER_WIDTH_DP.dpToPx(context).roundToInt()
        val containerHeight = MINIMIZED_CONTAINER_HEIGHT_DP.dpToPx(context).roundToInt()
        val displayWidth = getFreeformDisplayWidth()
        val displayHeight = getFreeformDisplayHeight()
        val maxX = displayWidth / 2 - containerWidth / 2
        val minY = -displayHeight / 2 + containerHeight / 2
        val maxY = displayHeight / 2 - containerHeight / 2
        val targetWindowY = (minY + MINIMIZED_DOCK_TOP_MARGIN_DP.dpToPx(context).roundToInt() +
            slot * (containerHeight + MINIMIZED_DOCK_GAP_DP.dpToPx(context).roundToInt()))
            .coerceIn(minY, maxY)
        val targetCenterX = displayWidth / 2f + maxX + MINIMIZED_PEEK_OFFSET_DP.dpToPx(context)
        val targetCenterY = displayHeight / 2f + targetWindowY
        val deltaX = targetCenterX - (layout.left + layout.width / 2f)
        val deltaY = targetCenterY - (layout.top + layout.height / 2f)
        FreeformAnimation.flyTo(
            layout,
            containerWidth / layout.width.toFloat(),
            containerHeight / layout.height.toFloat(),
            deltaX, deltaY, 260,
        ) {
            resetLayoutTransform()
            minimizeToIcon()
            freeformLayout.post {
                if (!destroyed.get()) {
                    FreeformAnimation.enter(freeformLayout, fromScale = 0.7f, duration = 160)
                }
            }
            finishAnimationFlight()
        }
    }

    /**
     * Called in system handler
     */
    fun toMinimizedIcon() {
        toMinimizedIcon(FreeformWindowManager.acquireMinimizedSlot(getFreeformId()))
    }

    /**
     * Moves a minimized icon to its dock slot after another icon was restored or closed.
     */
    fun repositionMinimizedIcon(slot: Int) {
        handler.post {
            if (freeformConfig.isHangUp) {
                toMinimizedIcon(slot)
            }
        }
    }

    private fun toMinimizedIcon(slot: Int) {
        val icon = appIcon ?: runCatching { context.packageManager.getApplicationIcon(appConfig.packageName) }
            .getOrElse { err ->
                Slog.e(TAG, "failed to load app icon: $err")
                context.packageManager.defaultActivityIcon
            }
        val containerWidth = MINIMIZED_CONTAINER_WIDTH_DP.dpToPx(context).roundToInt()
        val containerHeight = MINIMIZED_CONTAINER_HEIGHT_DP.dpToPx(context).roundToInt()
        val peekOffset = MINIMIZED_PEEK_OFFSET_DP.dpToPx(context).roundToInt()
        val dockGap = MINIMIZED_DOCK_GAP_DP.dpToPx(context).roundToInt()
        val dockTopMargin = MINIMIZED_DOCK_TOP_MARGIN_DP.dpToPx(context).roundToInt()
        val displayWidth = getFreeformDisplayWidth()
        val displayHeight = getFreeformDisplayHeight()
        val maxX = displayWidth / 2 - containerWidth / 2
        val minY = -displayHeight / 2 + containerHeight / 2
        val maxY = displayHeight / 2 - containerHeight / 2
        minimizedIconImage.setImageDrawable(icon)
        windowParams.apply {
            width = containerWidth
            height = containerHeight
            x = maxX + peekOffset
            // Stack minimized icons in a dock column instead of letting them overlap.
            y = (minY + dockTopMargin + slot * (containerHeight + dockGap)).coerceIn(minY, maxY)
        }
        runCatching { updateWindowLayout() }
            .onFailure { Slog.e(TAG, "$it") }
    }

    private fun getFreeformDisplayWidth(): Int {
        context.display.getDisplayInfo(defaultDisplayInfo)
        return defaultDisplayInfo.logicalWidth.takeIf { it > 0 }
            ?: defaultDisplayWidth
    }

    fun getFreeformDisplayHeight(): Int {
        context.display.getDisplayInfo(defaultDisplayInfo)
        return defaultDisplayInfo.logicalHeight.takeIf { it > 0 }
            ?: defaultDisplayHeight
    }

    private fun updateDefaultDisplaySize() {
        context.display.getDisplayInfo(defaultDisplayInfo)
        defaultDisplayWidth = defaultDisplayInfo.logicalWidth.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        defaultDisplayHeight = defaultDisplayInfo.logicalHeight.takeIf { it > 0 }
            ?: context.resources.displayMetrics.heightPixels
    }

    fun makeSureFreeformInScreen() {
        if (freeformConfig.isHangUp) return
        val (width, height) = constrainSize(
            freeformRootView.layoutParams.width.toDouble(),
            freeformRootView.layoutParams.height.toDouble()
        )
        if (freeformRootView.layoutParams.width != width || freeformRootView.layoutParams.height != height) {
            freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
                this.width = width
                this.height = height
            }
        }
        val layoutWidth = freeformLayout.width.takeIf { it > 0 } ?: return
        val layoutHeight = freeformLayout.height.takeIf { it > 0 } ?: return
        val hostWidth = FreeformWindowManager.getHostWidth().takeIf { it > 0 }
            ?: defaultDisplayWidth
        val hostHeight = FreeformWindowManager.getHostHeight().takeIf { it > 0 }
            ?: defaultDisplayHeight
        val systemBarInsets = FreeformWindowManager.getHostWindowInsets()
            ?.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            )
        val statusBarHeight = systemBarInsets?.top?.takeIf { it > 0 }
            ?: SystemBarUtils.getStatusBarHeight(context)
        val navigationBarHeight = systemBarInsets?.bottom?.takeIf { it > 0 }
            ?: context.resources.getDimensionPixelSize(com.android.internal.R.dimen.navigation_bar_height)
        val maxX = (hostWidth - layoutWidth).coerceAtLeast(0) / 2
        val minY = -hostHeight / 2 + statusBarHeight + layoutHeight / 2
        val maxY = hostHeight / 2 - navigationBarHeight - layoutHeight / 2
        val (lowerY, upperY) = if (minY <= maxY) minY to maxY else {
            val safeAreaCenter = (statusBarHeight - navigationBarHeight) / 2
            safeAreaCenter to safeAreaCenter
        }
        if (windowParams.x < -maxX) FreeformAnimation.moveInScreenAnimator(windowParams.x, -maxX, 300, true, this)
        else if (windowParams.x > maxX) FreeformAnimation.moveInScreenAnimator(windowParams.x, maxX, 300, true, this)
        if (windowParams.y < lowerY) FreeformAnimation.moveInScreenAnimator(windowParams.y, lowerY, 300, false, this)
        else if (windowParams.y > upperY) FreeformAnimation.moveInScreenAnimator(windowParams.y, upperY, 300, false, this)
    }

    fun resizeFreeformDisplay() {
        val width = freeformConfig.freeformWidth
        val height = freeformConfig.freeformHeight
        val dpi = freeformConfig.densityDpi
        workerHandler.post {
            LMOFreeformServiceHolder.resizeFreeform(
                this@FreeformWindow,
                width,
                height,
                dpi
            )
        }
        handler.post {
            runCatching {
                if (this::freeformView.isInitialized) {
                    freeformView.surfaceTexture?.let { applyDefaultBufferSize(it, width, height) }
                }
            }.onFailure { Slog.e(TAG, "setDefaultBufferSize failed: $it") }
        }
    }

    /**
     * Change freeform orientation
     * Called in system handler
     */
    fun changeOrientation() {
        if (freeformConfig.isHangUp) return
        freeformRootView.layoutParams = freeformRootView.layoutParams.apply {
            width = freeformConfig.width
            height = freeformConfig.height
        }
    }

    fun getFreeformId(): String {
        return "${appConfig.packageName},${appConfig.activityName},${appConfig.userId}"
    }

    fun setCascadeOffset(x: Int, y: Int) {
        cascadeOffsetX = x
        cascadeOffsetY = y
    }

    /**
     * Runs [action] on the thread that owns this window's views.
     */
    fun postOnHandler(action: FreeformWindow.() -> Unit) {
        handler.post { action() }
    }

    fun postOnHandlerDelayed(delayMs: Long, action: FreeformWindow.() -> Unit) {
        handler.postDelayed({ action() }, delayMs)
    }

    /**
     * Runs [action] off the window handler, for calls that can block. See [workerThread].
     */
    fun postOnWorkerHandler(action: FreeformWindow.() -> Unit) {
        workerHandler.post { action() }
    }

    fun close() {
        dlog(TAG, "close()")
        workerHandler.post {
            val taskId = freeformTaskStackListener?.taskId ?: -1
            if (taskId == -1) {
                destroy("window.close() no-task", shouldRemoveTask = false)
                return@post
            }
            runCatching {
                SystemServiceHolder.activityTaskManager.removeTask(taskId)
            }.onFailure { exception ->
                Slog.e(TAG, "removeTask failed: ", exception)
            }
            // Always tear down UI/state; task removal listener may also call destroy().
            destroy("window.close()", shouldRemoveTask = false)
        }
    }

    fun removeView(runDestroy: Boolean = true) {
        dlog(TAG, "removeView($runDestroy)")
        handler.post {
            handler.removeCallbacks(destroyRunnable)
            runCatching {
                if (this::freeformLayout.isInitialized) {
                    FreeformWindowManager.detachWindowView(this@FreeformWindow)
                    dlog(TAG, "removeView success")
                }
            }.onFailure { exception ->
                Slog.e(TAG, "removeView failed $exception")
            }
            // wait for onTaskRemoved(), but take it into our own hands in case its never triggered.
            if (runDestroy && !destroyed.get()) {
                handler.postDelayed(destroyRunnable, WINDOW_DESTROY_WAIT_MS)
            }
        }
    }

    @JvmOverloads
    fun destroy(
        callReason: String,
        shouldRemoveTask: Boolean = false,
        delayDisplayRelease: Boolean = false,
    ) {
        if (!destroyed.compareAndSet(false, true)) return
        Slog.i(TAG, "destroy ${getFreeformId()}, displayId=$displayId callReason: $callReason")
        val taskId = freeformTaskStackListener?.taskId ?: -1

        handler.post {
            handler.removeCallbacks(destroyRunnable)
            runCatching {
                if (this::freeformLayout.isInitialized) {
                    FreeformWindowManager.detachWindowView(this@FreeformWindow)
                }
            }.onFailure { Slog.e(TAG, "detachWindowView failed: $it") }
        }

        if (taskStackListenerRegistered) {
            runCatching {
                SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(freeformTaskStackListener)
            }.onFailure { Slog.e(TAG, "unregisterTaskStackListener failed: $it") }
            taskStackListenerRegistered = false
        }
        if (rotationWatcherRegistered) {
            runCatching {
                SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
            }.onFailure { Slog.e(TAG, "removeRotationWatcher failed: $it") }
            rotationWatcherRegistered = false
        }
        runCatching { FreeformWindowManager.releaseMinimizedSlot(getFreeformId()) }
            .onFailure { Slog.e(TAG, "releaseMinimizedSlot failed: $it") }
        runCatching { FreeformWindowManager.removeWindow(this) }
            .onFailure { Slog.e(TAG, "removeWindow failed: $it") }
        if (secureContentListenerRegistered) {
            runCatching { windowManagerInt.unregisterDisplaySecureContentListener(this) }
                .onFailure { Slog.e(TAG, "unregisterDisplaySecureContentListener failed: $it") }
            secureContentListenerRegistered = false
        }

        // Binder calls can block: keep them off the UI handler.
        workerHandler.removeCallbacks(releaseDisplayRunnable)
        if (taskId != -1 && shouldRemoveTask) {
            Slog.i(TAG, "destroy: remove taskId $taskId again")
            workerHandler.post {
                runCatching { SystemServiceHolder.activityTaskManager.removeTask(taskId) }
                    .onFailure { Slog.e(TAG, "removeTask failed: $it") }
            }
        }
        // A task moving to another display still hangs from this display's hierarchy until the
        // transition finishes, so let that settle before pulling the display out from under it.
        workerHandler.postDelayed(releaseDisplayRunnable,
            if (delayDisplayRelease) DISPLAY_RELEASE_DELAY_MS else 0)
    }

    private fun extractPackageInfo() {
        try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(appConfig.packageName, 0)
            appIcon = pm.getApplicationIcon(ai)
        } catch (e: Exception) {
            Slog.e(TAG, "Failed to retrieve app info: ${e.message}")
            appIcon = null
        }
        val requestedOrientation = runCatching {
            context.packageManager.getActivityInfo(
                ComponentName(appConfig.packageName, appConfig.activityName),
                0
            ).screenOrientation
        }.getOrElse { error ->
            dlog(TAG, "Failed to determine initial activity orientation: $error")
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val fixedLandscape = requestedOrientation.toFixedLandscape()
        followsDisplayOrientation = fixedLandscape == null
        appIsLandscape = fixedLandscape ?: isDisplayLandscape()
    }
}
