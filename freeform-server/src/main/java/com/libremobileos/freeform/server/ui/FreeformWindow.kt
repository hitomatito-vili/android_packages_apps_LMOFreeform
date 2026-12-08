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
import android.provider.Settings
import android.util.Slog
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
import android.widget.TextView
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
    lateinit var veilView: ViewGroup
    private var displayId = Display.INVALID_DISPLAY
    var defaultDisplayWidth = context.resources.displayMetrics.widthPixels
    var defaultDisplayHeight = context.resources.displayMetrics.heightPixels
    private val defaultDisplayInfo = DisplayInfo()
    private val touchScaleMatrix = Matrix()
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
    private lateinit var appPackageName: String
    private var appIcon: Drawable? = null
    private var appIsLandscape = false
    private var followsDisplayOrientation = true
    private var hangUpAnimationRunning = false
    private var pendingRestore = false
    private var rotationGeneration = 0
    // Los controles de la barra (atrás/minimizar/maximizar/cerrar) empiezan ocultos para
    // mantener una ventana flotante limpia y profesional. Se muestran al tocar la ventana
    // y se ocultan solos tras unos segundos.
    private var windowControlsVisible = false
    private val hideControlsRunnable = Runnable { setWindowControlsVisible(false) }
    private var cascadeOffsetX = 0
    private var cascadeOffsetY = 0
    private val destroyed = java.util.concurrent.atomic.AtomicBoolean(false)
    private var taskStackListenerRegistered = false
    private var secureContentListenerRegistered = false
    private var rotationWatcherRegistered = false
    // Referencias a los botones de la barra de título (asignadas en addFreeformView).
    private var topBarArrowBack: View? = null
    private lateinit var topBarMinimizeView: View
    private lateinit var topBarMaximizeView: View
    private lateinit var topBarCloseView: View

    companion object {
        private const val TAG = "LMOFreeform/FreeformWindow"
        private const val FREEFORM_PACKAGE = "com.libremobileos.freeform"
        private const val FREEFORM_LAYOUT = "view_freeform"
        private const val WINDOW_DESTROY_WAIT_MS = 10000L
        // Long enough for the transition that moves the task off this display to finish.
        private const val DISPLAY_RELEASE_DELAY_MS = 500L
        private const val SIDEBAR_PACKAGE = "com.libremobileos.sidebar"
        private const val ALL_APP_ACTIVITY = "com.libremobileos.sidebar.ui.all_app.AllAppActivity"
        private const val MINIMIZED_CONTAINER_WIDTH_DP = 88
        private const val MINIMIZED_CONTAINER_HEIGHT_DP = 72
        private const val MINIMIZED_PEEK_OFFSET_DP = 24
        private const val MINIMIZED_DOCK_GAP_DP = 8
        private const val MINIMIZED_DOCK_TOP_MARGIN_DP = 48
        private const val MAX_WINDOW_HEIGHT_FRACTION = 0.9f
        private const val SNAP_THRESHOLD_DP = 24
        // App icon, four 40dp actions, and their margins in the top bar need ~208dp;
        // leave some room for the window title.
        private const val MIN_WINDOW_WIDTH_DP = 240
        private const val CONTROL_MODE_SETTING = "freeform_control_mode"
        private const val CONTROL_MODE_BUTTON = "Button"
        private const val CONTROL_MODE_GESTURE = "Gesture"
        private const val LEGACY_BUTTON_MODE = "0"
        private const val LEGACY_GESTURE_MODE = "1"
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
        surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        surfaceTexture.setDefaultBufferSize(freeformConfig.freeformWidth, freeformConfig.freeformHeight)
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

            val arrowBack = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "arrowBack")
            if (null == arrowBack) {
                Slog.e(TAG, "right&rightScale view is null")
                destroy("onDisplayAdd:backView is null")
                return@post
            }
            arrowBack.setOnClickListener(RightViewClickListener(displayId))
            topBarArrowBack = arrowBack
            topBarArrowBack?.visibility = View.GONE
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
            setWindowControlsVisible(true)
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
        val (preferredWidth, preferredHeight) = if (appIsLandscape) {
            val w = min(defaultDisplayWidth * 0.92f, maxWidth)
            w to (w / aspectRatio)
        } else {
            val w = min(defaultDisplayWidth * 0.90f, maxWidth)
            val h = min(defaultDisplayHeight * 0.64f, w / aspectRatio)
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
                "measureSize: appIsLandscape=$appIsLandscape aspectRatio=$aspectRatio " +
                    "width=${this.width} height=${this.height}"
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
        updateWindowLayout()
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
        val maxWidth = min(defaultDisplayWidth.toDouble(), maxHeight * aspectRatio)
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

    /**
     * Called in system handler
     */
    @SuppressLint("WrongConstant")
    private fun isButtonControlMode(): Boolean {
        val mode = Settings.System.getString(context.contentResolver, CONTROL_MODE_SETTING)
        return when {
            mode.equals(CONTROL_MODE_BUTTON, ignoreCase = true) || mode == LEGACY_BUTTON_MODE -> true
            mode.equals(CONTROL_MODE_GESTURE, ignoreCase = true) || mode == LEGACY_GESTURE_MODE -> false
            else -> false
        }
    }

    private fun addFreeformView(): Boolean {
        dlog(TAG, "addFreeformView")
        val tmpFreeformLayout = resourceHolder.getLayout(FREEFORM_LAYOUT)!! ?: return false
        freeformLayout = tmpFreeformLayout
        freeformRootView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(freeformLayout, "freeform_root") ?: return false
        veilView = resourceHolder.getLayoutChildViewByTag<FrameLayout>(freeformLayout, "veilView") ?: return false
        topBarView = resourceHolder.getLayoutChildViewByTag(freeformLayout, "topBarView") ?: return false
        minimizedIconContainer = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconContainer") ?: return false
        minimizedIconImage = resourceHolder.getLayoutChildViewByTag(freeformLayout, "minimizedIconImage") ?: return false
        val moveTouchListener = MoveTouchListener(this)
        topBarView.setOnTouchListener(moveTouchListener)
        // Long-press en la barra de título también muestra los controles (además del toque en cualquier parte).
        topBarView.setOnLongClickListener { setWindowControlsVisible(true); true }
        val appIconView = resourceHolder.getLayoutChildViewByTag<ImageView>(freeformLayout, "appIcon") ?: return false
        val packageNameView = resourceHolder.getLayoutChildViewByTag<TextView>(freeformLayout, "packageName") ?: return false
        val maximizeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "maximizeView") ?: return false
        val minimizeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "minimizeView") ?: return false
        val closeView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "closeView") ?: return false
        topBarMaximizeView = maximizeView
        topBarMinimizeView = minimizeView
        topBarCloseView = closeView
        val leftScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "leftScaleView") ?: return false
        val rightScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "rightScaleView") ?: return false
        val bottomScaleView = resourceHolder.getLayoutChildViewByTag<View>(freeformLayout, "bottomScaleView")
        val veilAppIconView = resourceHolder.getLayoutChildViewByTag<ImageView>(freeformLayout, "veilAppIcon") ?: return false
        veilAppIconView.setImageDrawable(appIcon)
        appIconView.setImageDrawable(appIcon)
        packageNameView.text = appPackageName
        topBarMinimizeView.setOnClickListener(MinimizeClickListener(this))
        topBarMaximizeView.setOnClickListener(MaximizeClickListener(this))
        topBarCloseView.setOnClickListener(CloseClickListener(this))
        // Los controles de ventana empiezan ocultos: diseño flotante limpio y profesional.
        // Se muestran al tocar la ventana y se ocultan automáticamente.
        // En modo "Button" (Infinity X) se muestran siempre.
        val showControls = isButtonControlMode()
        windowControlsVisible = showControls
        topBarMinimizeView.visibility = if (showControls) View.VISIBLE else View.GONE
        topBarMaximizeView.visibility = if (showControls) View.VISIBLE else View.GONE
        topBarCloseView.visibility = if (showControls) View.VISIBLE else View.GONE
        leftScaleView.setOnTouchListener(ScaleTouchListener(this, isRight = false))
        rightScaleView.setOnTouchListener(ScaleTouchListener(this, isRight = true))
        bottomScaleView?.setOnTouchListener(
            ScaleTouchListener(this, isRight = true, resizeWidth = false, resizeHeight = true)
        )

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
        return true
    }

    /**
     * Called in system handler
     */
    fun handleHangUp() {
        dlog(TAG, "handleHangUp isHangUp=${freeformConfig.isHangUp}")
        if (hangUpAnimationRunning) {
            // A restore request can arrive mid-animation (e.g. tapping the window list while
            // it is minimizing). Remember it and honor it once the animation finishes.
            if (freeformConfig.isHangUp) pendingRestore = true
            return
        }
        if (freeformConfig.isHangUp) {
            hangUpAnimationRunning = true
            FreeformAnimation.scaleOut(freeformLayout, 120) {
                restoreFromMinimized()
                FreeformAnimation.scaleIn(freeformLayout, 180) {
                    hangUpAnimationRunning = false
                    finishPendingRestore()
                }
            }
        } else {
            hangUpAnimationRunning = true
            FreeformAnimation.scaleOut(freeformLayout, 150) {
                minimizeToIcon()
                FreeformAnimation.scaleIn(freeformLayout, 180) {
                    hangUpAnimationRunning = false
                    finishPendingRestore()
                }
            }
        }
    }

    private fun finishPendingRestore() {
        if (!pendingRestore) return
        pendingRestore = false
        if (freeformConfig.isHangUp) handleHangUp()
    }

    /**
     * Muestra u oculta los controles de la barra superior (atrás, minimizar, maximizar, cerrar).
     * Empiezan ocultos para una ventana flotante limpia; al tocar la ventana se muestran y se
     * ocultan solos tras 3 segundos con una animación fade suave.
     */
    private fun setWindowControlsVisible(visible: Boolean) {
        val buttonMode = isButtonControlMode()
        val effectiveVisible = if (buttonMode) true else visible
        if (windowControlsVisible == effectiveVisible) {
            // In button mode keep the auto-hide disabled.
            if (buttonMode) handler.removeCallbacks(hideControlsRunnable)
            return
        }
        windowControlsVisible = effectiveVisible
        handler.post {
            val controls = buildList {
                if (::topBarMinimizeView.isInitialized) add(topBarMinimizeView)
                if (::topBarMaximizeView.isInitialized) add(topBarMaximizeView)
                if (::topBarCloseView.isInitialized) add(topBarCloseView)
                topBarArrowBack?.let { add(it) }
            }
            if (controls.isEmpty()) return@post
            if (effectiveVisible) {
                // Fade-in: poner en VISIBLE con alpha 0, animar a 1.
                controls.forEach { it.visibility = View.VISIBLE; it.alpha = 0f }
                controls.forEach { it.animate().cancel(); it.animate().alpha(1f).setDuration(150).start() }
                handler.removeCallbacks(hideControlsRunnable)
                if (!buttonMode) {
                    handler.postDelayed(hideControlsRunnable, 3000)
                }
            } else {
                // Fade-out: animar a 0, luego poner en GONE.
                controls.forEach { it.animate().cancel(); it.animate().alpha(0f).setDuration(150).withEndAction { it.visibility = View.GONE }.start() }
                handler.removeCallbacks(hideControlsRunnable)
            }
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
        freeformConfig.isHangUp = false
        freeformView.setOnTouchListener(this)
    }

    private fun minimizeToIcon() {
        freeformConfig.apply {
            notInHangUpX = windowParams.x
            notInHangUpY = windowParams.y
        }
        topBarView.visibility = View.GONE
        freeformRootView.visibility = View.GONE
        minimizedIconContainer.visibility = View.VISIBLE
        minimizedIconContainer.setOnTouchListener(MinimizedIconTouchListener(this))
        windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        freeformConfig.isHangUp = true
        toMinimizedIcon()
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

    /**
     * Snaps the window flush to the nearest screen edges when it is dropped close to them.
     */
    fun snapToNearestEdge() {
        if (freeformConfig.isHangUp) return
        val layoutWidth = freeformLayout.width.takeIf { it > 0 } ?: return
        val layoutHeight = freeformLayout.height.takeIf { it > 0 } ?: return
        val hostWidth = FreeformWindowManager.getHostWidth().takeIf { it > 0 }
            ?: defaultDisplayWidth
        val hostHeight = FreeformWindowManager.getHostHeight().takeIf { it > 0 }
            ?: defaultDisplayHeight
        val maxX = (hostWidth - layoutWidth).coerceAtLeast(0) / 2
        val maxY = (hostHeight - layoutHeight).coerceAtLeast(0) / 2
        val threshold = SNAP_THRESHOLD_DP.dpToPx(context)
        val newX = when {
            windowParams.x <= -maxX + threshold -> -maxX
            windowParams.x >= maxX - threshold -> maxX
            else -> windowParams.x
        }
        val newY = when {
            windowParams.y <= -maxY + threshold -> -maxY
            windowParams.y >= maxY - threshold -> maxY
            else -> windowParams.y
        }
        if (newX != windowParams.x || newY != windowParams.y) {
            windowParams.x = newX
            windowParams.y = newY
            updateWindowLayout()
        }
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
        workerHandler.post {
            LMOFreeformServiceHolder.resizeFreeform(
                this@FreeformWindow,
                freeformConfig.freeformWidth,
                freeformConfig.freeformHeight,
                freeformConfig.densityDpi
            )
            freeformView.surfaceTexture?.setDefaultBufferSize(
                freeformConfig.freeformWidth,
                freeformConfig.freeformHeight
            )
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
                removeView()
                return@post
            }
            runCatching {
                SystemServiceHolder.activityTaskManager.removeTask(taskId)
                removeView()
            }.onFailure { exception ->
                Slog.e(TAG, "removeTask failed: ", exception)
                destroy("window.close() fallback")
            }
        }
    }

    fun removeView(runDestroy: Boolean = true) {
        dlog(TAG, "removeView($runDestroy)")
        handler.removeCallbacks(destroyRunnable)
        handler.post {
            runCatching {
                FreeformWindowManager.detachWindowView(this@FreeformWindow)
                dlog(TAG, "removeView success")
            }.onFailure { exception ->
                Slog.e(TAG, "removeView failed $exception")
            }
        }
        // wait for onTaskRemoved(), but take it into our own hands in case its never triggered.
        if (runDestroy)
            handler.postDelayed(destroyRunnable, WINDOW_DESTROY_WAIT_MS)
    }

    @JvmOverloads
    fun destroy(
        callReason: String,
        shouldRemoveTask: Boolean = false,
        delayDisplayRelease: Boolean = false,
    ) {
        if (!destroyed.compareAndSet(false, true)) return
        Slog.i(TAG, "destroy ${getFreeformId()}, displayId=$displayId callReason: $callReason")
        removeView(false)
        handler.removeCallbacks(destroyRunnable)
        handler.removeCallbacks(hideControlsRunnable)
        if (taskStackListenerRegistered) {
            SystemServiceHolder.activityTaskManager.unregisterTaskStackListener(freeformTaskStackListener)
            taskStackListenerRegistered = false
        }
        if (rotationWatcherRegistered) {
            SystemServiceHolder.windowManager.removeRotationWatcher(rotationWatcher)
            rotationWatcherRegistered = false
        }
        FreeformWindowManager.releaseMinimizedSlot(getFreeformId())
        FreeformWindowManager.removeWindow(this)
        if (secureContentListenerRegistered) {
            windowManagerInt.unregisterDisplaySecureContentListener(this)
            secureContentListenerRegistered = false
        }
        // A task moving to another display still hangs from this display's hierarchy until the
        // transition finishes, so let that settle before pulling the display out from under it.
        workerHandler.removeCallbacks(releaseDisplayRunnable)
        workerHandler.postDelayed(releaseDisplayRunnable,
            if (delayDisplayRelease) DISPLAY_RELEASE_DELAY_MS else 0)
        val taskId = freeformTaskStackListener?.taskId ?: -1
        if (taskId != -1 && shouldRemoveTask) {
            Slog.i(TAG, "destroy: remove taskId $taskId again")
            runCatching { SystemServiceHolder.activityTaskManager.removeTask(taskId) }
        }
    }

    private fun extractPackageInfo() {
        try {
            val pm = context.packageManager
            val ai = pm.getApplicationInfo(appConfig.packageName, 0)
            // Prefer the activity label: several activities of one app can share a package name.
            val activityLabel = runCatching {
                pm.getActivityInfo(
                    ComponentName(appConfig.packageName, appConfig.activityName),
                    0
                ).loadLabel(pm).toString()
            }.getOrNull()
            appPackageName = activityLabel?.takeIf { it.isNotBlank() }
                ?: pm.getApplicationLabel(ai).toString()
            appIcon = pm.getApplicationIcon(ai)
        } catch (e: Exception) {
            Slog.e(TAG, "Failed to retrieve app info: ${e.message}")
            appPackageName = ""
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
