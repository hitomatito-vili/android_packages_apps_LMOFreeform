package com.libremobileos.sidebar.service

import android.annotation.SuppressLint
import android.app.IActivityManager
import android.app.Service
import android.app.UserSwitchObserver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ServiceManager
import android.os.UserHandle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import androidx.appcompat.content.res.AppCompatResources
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.utils.Logger

class SidebarService : Service(), SharedPreferences.OnSharedPreferenceChangeListener,
    GestureListener.Callback {
    private val logger = Logger(TAG)
    private lateinit var viewModel: ServiceViewModel
    private lateinit var windowManager: WindowManager
    private lateinit var iActivityManager: IActivityManager
    private lateinit var sharedPrefs: SharedPreferences
    private var userId = 0
    private var serviceStarted = false
    private var showSideline = false
    private var isShowingSidebar = false
    private var isShowingSideline = false
    private var sidelinePositionX = 1
    private var sidelinePositionY = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var lastUiModeNight = 0
    private val layoutParams = LayoutParams()
    private val handler = Handler(Looper.getMainLooper())
    private val hideSidelineRunnable = Runnable { hideSidelineForInactivity() }

    private var gestureListener: GestureListener? = null
    private lateinit var sideLinePill: View
    private val sideLineView by lazy {
        val listener = GestureListener(this@SidebarService, this@SidebarService).also {
            gestureListener = it
        }
        val gestureManager = MGestureManager(this@SidebarService, listener)
        sideLinePill = View(this).apply {
            background = AppCompatResources.getDrawable(this@SidebarService, R.drawable.ic_line)
        }
        FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = this@SidebarService.getString(R.string.sidebar_label)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(sideLinePill)
            setOnTouchListener { _, event ->
                noteSidelineInteraction()
                gestureManager.onTouchEvent(event)
                true
            }
        }
    }

    private var sidebarView: SidebarView? = null

    private val userSwitchObserver = object : UserSwitchObserver() {
        override fun onUserSwitchComplete(newUserId: Int) {
            logger.d("onUserSwitchComplete(newUserId=$newUserId, ownerUserId=$userId)")
            runOnMain {
                val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
                val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
                if (!(masterEnabled || autoEnabled)) return@runOnMain
                if (newUserId != userId) {
                    removeView()
                } else {
                    showView()
                }
            }
        }
    }

    private var isGameSpaceActive = false

    private val isPortrait: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    companion object {
        private const val TAG = "SidebarService"
        private const val SIDELINE_WIDTH_DP = 20
        private const val SIDELINE_MOVE_WIDTH_DP = 56
        private const val DEFAULT_SIDELINE_HEIGHT_DP = 200
        private const val SIDELINE_AUTO_HIDE_DELAY_MS = 5_000L

        const val SLIDER_TRANSPARENCY = "slider_transparency"
        const val SLIDER_LENGTH = "slider_length"
        const val SLIDER_WIDTH = "slider_width"
        const val SIDEBAR_COLUMNS = "sidebar_columns"
        const val SIDEBAR_ICON_SIZE = "sidebar_icon_size"
        const val SIDEBAR_ICON_PADDING = "sidebar_icon_padding"
        const val SIDEBAR_COLUMN_SPACING = "sidebar_column_spacing"
        const val SIDEBAR_CORNER_RADIUS = "sidebar_corner_radius"
        const val SIDEBAR_BACKGROUND_TRANSPARENCY = "sidebar_background_transparency"
        const val SIDEBAR_TAP_TO_OPEN = "sidebar_tap_to_open"
        const val SIDEBAR_SWIPE_TO_OPEN = "sidebar_swipe_to_open"
        const val SIDEBAR_HIDE_ON_GAMESPACE = "sidebar_hide_on_gamespace"
        const val ACTION_GAME_START = "io.chaldeaprjkt.gamespace.action.GAME_START"
        const val ACTION_GAME_STOP = "io.chaldeaprjkt.gamespace.action.GAME_STOP"

        const val SIDELINE = "sideline"
        const val SIDELINE_POSITION_X = "sideline_position_x"
        const val SIDELINE_POSITION_Y_PORTRAIT = "sideline_position_y_portrait"
        const val SIDELINE_POSITION_Y_LANDSCAPE = "sideline_position_y_landscape"
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        userId = UserHandle.myUserId()
        if (userId != 0) {
            logger.d("not starting for non-system user $userId")
            stopSelf()
            return START_STICKY
        }

        if (serviceStarted) {
            handleGameSpaceAction(intent)
            return START_STICKY
        }

        logger.d("starting service for user $userId")
        viewModel = ServiceViewModel(application)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        iActivityManager = IActivityManager.Stub.asInterface(ServiceManager.getService(Context.ACTIVITY_SERVICE))
        updateScreenBounds()
        lastUiModeNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        sharedPrefs = application.applicationContext.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
        if (sharedPrefs.getBoolean(SIDELINE, false) &&
            sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        ) {
            sharedPrefs.edit().putBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false).apply()
        }
        sharedPrefs.registerOnSharedPreferenceChangeListener(this)
        runCatching { iActivityManager.registerUserSwitchObserver(userSwitchObserver, TAG) }
            .onFailure { logger.e("failed to register user switch observer", it) }
        runCatching { viewModel.registerCallbacks() }
            .onFailure { logger.e("failed to register viewModel callbacks", it) }
        serviceStarted = true

        isShowingSidebar = false
        showSideline = sharedPrefs.getBoolean(SIDELINE, false)
        val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        val shouldShow = showSideline || autoEnabled
        logger.d("screenWidth=$screenWidth screenHeight=$screenHeight showSideline=$showSideline autoEnabled=$autoEnabled")
        handleGameSpaceAction(intent)
        if (shouldShow) showView()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (nightMode != lastUiModeNight) {
            lastUiModeNight = nightMode
            if (::sideLinePill.isInitialized) {
                sideLinePill.background = AppCompatResources.getDrawable(this, R.drawable.ic_line)
            }
        }

        val prevWidth = screenWidth
        val prevHeight = screenHeight
        updateScreenBounds()
        if (screenWidth == prevWidth && screenHeight == prevHeight) {
            return
        }
        logger.d("onConfigChanged: screenWidth=$screenWidth height=$screenHeight" +
                " isShowingSideline=$isShowingSideline isShowingSidebar=$isShowingSidebar")

        val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
        val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        val shouldShow = masterEnabled || autoEnabled
        if (shouldShow) {
            if (!isShowingSideline) {
                showView()
            } else {
                updateSidelinePosition()
                if (!isShowingSidebar) {
                    restoreSidelineVisualState(scheduleAutoHide = true)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!serviceStarted) return
        handler.removeCallbacksAndMessages(null)
        gestureListener?.destroy()
        if (::sharedPrefs.isInitialized) {
            sharedPrefs.unregisterOnSharedPreferenceChangeListener(this)
        }
        if (::iActivityManager.isInitialized) {
            runCatching { iActivityManager.unregisterUserSwitchObserver(userSwitchObserver) }
                .onFailure { logger.e("failed to unregister user switch observer", it) }
        }
        removeView()
        if (::viewModel.isInitialized) {
            runCatching { viewModel.unregisterCallbacks() }
                .onFailure { logger.e("failed to unregister viewModel callbacks", it) }
            viewModel.destroy()
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        when (key) {
            SIDELINE -> {
                showSideline = sharedPrefs.getBoolean(SIDELINE, false)
                var autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
                if (showSideline && autoEnabled) {
                    sharedPrefs.edit().putBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false).apply()
                    autoEnabled = false
                }
                val shouldShow = showSideline || autoEnabled
                if (shouldShow) {
                    showView()
                } else {
                    removeView()
                }
            }
            SidebarMonitorService.KEY_AUTO_ENABLED_TEMP -> {
                val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
                val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
                val shouldShow = masterEnabled || autoEnabled
                if (shouldShow) {
                    showView()
                } else {
                    removeView()
                }
            }
            SLIDER_TRANSPARENCY -> {
                if (isShowingSideline) {
                    restoreSidelineVisualState(scheduleAutoHide = !isShowingSidebar)
                }
            }
            SLIDER_LENGTH, SLIDER_WIDTH, SIDELINE_POSITION_X, SIDELINE_POSITION_Y_PORTRAIT, SIDELINE_POSITION_Y_LANDSCAPE -> {
                if (isShowingSideline) {
                    layoutParams.width = getSliderWidth()
                    layoutParams.height = getSliderLength()
                    sideLineView.setSystemGestureExclusionRects(
                        listOf(Rect(0, 0, layoutParams.width, layoutParams.height))
                    )
                    updateSidelinePosition()
                    if (!isShowingSidebar) {
                        restoreSidelineVisualState(scheduleAutoHide = true)
                    } else {
                        updateViewLayout()
                    }
                } else {
                    val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
                    val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
                    if (masterEnabled || autoEnabled) {
                        showView()
                    }
                }
            }
            SIDEBAR_COLUMNS, SIDEBAR_ICON_SIZE, SIDEBAR_ICON_PADDING, SIDEBAR_COLUMN_SPACING, SIDEBAR_CORNER_RADIUS, SIDEBAR_BACKGROUND_TRANSPARENCY -> {
                logger.d("Sidebar appearance setting changed: $key")
            }
            SIDEBAR_HIDE_ON_GAMESPACE -> {
                updateSidebarVisibility()
            }
        }
    }

    override fun showSidebar() {
        logger.d("showSidebar")
        if (isShowingSidebar) return
        handler.removeCallbacks(hideSidelineRunnable)
        sideLineView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        sidebarView = createView().apply { showView() }
        isShowingSidebar = true
        animateHideSideline()
    }

    override fun onSwipeToOpen() {
        if (sharedPrefs.getBoolean(SIDEBAR_SWIPE_TO_OPEN, true)) {
            logger.d("onSwipeToOpen: showing sidebar")
            showSidebar()
        }
    }

    override fun beginMoveSideline() {
        logger.d("beginMoveSideline")
        sideLineView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        handler.removeCallbacks(hideSidelineRunnable)
        sideLineView.animate().cancel()
        sideLineView.alpha = sharedPrefs.getFloat(SLIDER_TRANSPARENCY, 0.4f).coerceAtLeast(0.6f)
        sideLineView.translationX = 0f
        layoutParams.width = dp(SIDELINE_MOVE_WIDTH_DP)
        updateViewLayout()
    }

    override fun moveSideline(xChanged: Int, yChanged: Int, positionX: Int, positionY: Int) {
        val newSide = if (positionX > screenWidth / 2) 1 else -1
        val sideChanged = newSide != sidelinePositionX
        sidelinePositionX = newSide
        layoutParams.apply {
            gravity =
                (if (sidelinePositionX >= 0) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            x = 0
            y = layoutParams.y + yChanged
        }
        if (sideChanged) {
            updateSidelinePillLayout()
        }
        updateViewLayout()
    }

    override fun endMoveSideline() {
        logger.d("endMoveSideline")
        layoutParams.apply {
            width = getSliderWidth()
            gravity =
                (if (sidelinePositionX >= 0) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            x = 0
            y = constrainY(y)
        }
        updateSidelinePillLayout()
        updateViewLayout()
        setIntSp(SIDELINE_POSITION_X, sidelinePositionX)
        if (isPortrait) {
            setIntSp(SIDELINE_POSITION_Y_PORTRAIT, layoutParams.y)
        } else {
            setIntSp(SIDELINE_POSITION_Y_LANDSCAPE, layoutParams.y)
        }
        restoreSidelineVisualState(scheduleAutoHide = true)
    }

    override fun onSingleTapUp() {
        if (sharedPrefs.getBoolean(SIDEBAR_TAP_TO_OPEN, false)) {
            logger.d("onSingleTapUp: showing sidebar")
            showSidebar()
        }
    }

    private fun updateScreenBounds() {
        val bounds = windowManager.currentWindowMetrics.bounds
        screenWidth = bounds.width()
        screenHeight = bounds.height()
    }

    private fun constrainY(y: Int): Int {
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val totalHeight = metrics.bounds.height()
        val half = getSliderLength() / 2
        val minVal = -(totalHeight / 2 - insets.top - half)
        val maxVal = (totalHeight / 2 - insets.bottom - half).coerceAtLeast(minVal)
        return y.coerceIn(minVal, maxVal)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun getSliderLength(): Int =
        dp(sharedPrefs.getInt(SLIDER_LENGTH, DEFAULT_SIDELINE_HEIGHT_DP).coerceIn(50, 500))

    private fun getSliderWidth(): Int =
        dp(sharedPrefs.getInt(SLIDER_WIDTH, SIDELINE_WIDTH_DP).coerceIn(12, 60))

    private fun getPillWidth(): Int {
        val configuredDp = sharedPrefs.getInt(SLIDER_WIDTH, SIDELINE_WIDTH_DP).coerceIn(12, 60)
        val pillDp = (configuredDp * 0.25f).toInt().coerceIn(4, 12)
        return dp(pillDp)
    }

    private fun createView() =
        SidebarView(this@SidebarService, viewModel, object : SidebarView.Callback {
            override fun onRemove() {
                logger.d("sidebar view removed")
                sidebarView = null
                val wasShowingSidebar = isShowingSidebar
                isShowingSidebar = false
                val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
                val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
                val shouldShowService = masterEnabled || autoEnabled
                val hideOnGameSpace = sharedPrefs.getBoolean(SIDEBAR_HIDE_ON_GAMESPACE, false)
                if (wasShowingSidebar && shouldShowService && !(isGameSpaceActive && hideOnGameSpace)) {
                    animateShowSideline()
                }
            }
        })

    @SuppressLint("ClickableViewAccessibility")
    private fun showView() {
        runOnMain {
            if (isShowingSideline) {
                if (!isShowingSidebar) {
                    restoreSidelineVisualState(scheduleAutoHide = true)
                }
                return@runOnMain
            }
            if (isGameSpaceActive && sharedPrefs.getBoolean(SIDEBAR_HIDE_ON_GAMESPACE, false)) {
                logger.d("showView: GameSpace is active and hide toggle is on, skipping")
                return@runOnMain
            }

            logger.d("showView")
            // Ensure lazy sideLineView & sideLinePill are initialized before positioning.
            val view = sideLineView

            layoutParams.apply {
                type = LayoutParams.TYPE_APPLICATION_OVERLAY
                width = getSliderWidth()
                height = getSliderLength()
                flags = LayoutParams.FLAG_NOT_FOCUSABLE or
                        LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        LayoutParams.FLAG_HARDWARE_ACCELERATED
                privateFlags = LayoutParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS or
                        LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        LayoutParams.PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY
                format = PixelFormat.RGBA_8888
                windowAnimations = android.R.style.Animation_Dialog
            }

            val transparency = sharedPrefs.getFloat(SLIDER_TRANSPARENCY, 0.4f)
            view.alpha = transparency
            view.translationX = 0f

            view.setSystemGestureExclusionRects(
                listOf(Rect(0, 0, layoutParams.width, layoutParams.height))
            )

            updateSidelinePosition()

            runCatching {
                windowManager.addView(view, layoutParams)
                isShowingSideline = true
                restoreSidelineVisualState(scheduleAutoHide = true)
            }.onFailure { e ->
                logger.e("failed to add sideline view: ", e)
                isShowingSideline = false
                runCatching { windowManager.removeViewImmediate(view) }
            }
        }
    }

    private fun updateSidelinePillLayout() {
        if (!::sideLinePill.isInitialized) return
        // Landscape: sit closer to the screen edge (less accidental reach-away while gaming).
        val edgeMargin = if (isPortrait) dp(3) else dp(1)
        val verticalMargin = if (isPortrait) dp(8) else dp(4)
        val pillGravity = (if (sidelinePositionX > 0) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
        sideLinePill.layoutParams = FrameLayout.LayoutParams(
            getPillWidth(),
            FrameLayout.LayoutParams.MATCH_PARENT,
            pillGravity,
        ).apply {
            if (sidelinePositionX > 0) {
                setMargins(0, verticalMargin, edgeMargin, verticalMargin)
            } else {
                setMargins(edgeMargin, verticalMargin, 0, verticalMargin)
            }
        }
    }

    private fun updateSidelinePosition() {
        sidelinePositionX = if (sharedPrefs.getInt(SIDELINE_POSITION_X, 1) >= 0) 1 else -1
        sidelinePositionY =
            if (isPortrait)
                sharedPrefs.getInt(SIDELINE_POSITION_Y_PORTRAIT, -screenHeight / 6)
            else
                sharedPrefs.getInt(SIDELINE_POSITION_Y_LANDSCAPE, -screenHeight / 6)

        layoutParams.apply {
            // Edge gravity + x=0: the window's outer edge sits flush with the screen
            // edge for any configured width (no center-offset math to drift).
            gravity =
                (if (sidelinePositionX >= 0) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            x = 0
            y = constrainY(sidelinePositionY)

            if (isPortrait) {
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                flags = (flags and LayoutParams.FLAG_LAYOUT_IN_SCREEN.inv()) or
                    LayoutParams.FLAG_LAYOUT_NO_LIMITS
            } else {
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                flags = (flags and LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()) or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN
            }
        }

        updateSidelinePillLayout()

        if (isShowingSideline) {
            updateViewLayout()
        }
    }

    private fun updateViewLayout() {
        runOnMain {
            if (!isShowingSideline) return@runOnMain
            runCatching {
                windowManager.updateViewLayout(sideLineView, layoutParams)
            }.onFailure { e ->
                logger.e("failed to updateViewLayout: ", e)
            }
        }
    }

    private fun removeView() {
        runOnMain {
            logger.d("removeView")
            handler.removeCallbacks(hideSidelineRunnable)
            if (isShowingSideline) {
                sideLineView.animate().cancel()
                isShowingSideline = false
                runCatching {
                    windowManager.removeViewImmediate(sideLineView)
                }.onFailure { e ->
                    logger.e("failed to remove sideline view: ${e.message}")
                }
                sideLineView.translationX = 0f
            }

            sidebarView?.removeView()
            isShowingSidebar = false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post(block)
        }
    }

    private fun handleGameSpaceAction(intent: Intent?) {
        when (intent?.action) {
            ACTION_GAME_START -> {
                logger.d("onStartCommand: GameSpace started")
                isGameSpaceActive = true
                updateSidebarVisibility()
            }
            ACTION_GAME_STOP -> {
                logger.d("onStartCommand: GameSpace stopped")
                isGameSpaceActive = false
                updateSidebarVisibility()
            }
        }
    }

    private fun updateSidebarVisibility() {
        val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
        val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        val shouldShow = masterEnabled || autoEnabled

        if (!sharedPrefs.getBoolean(SIDEBAR_HIDE_ON_GAMESPACE, false)) {
            if (!isGameSpaceActive && shouldShow) {
                showView()
            }
            return
        }

        if (isGameSpaceActive) {
            logger.d("updateSidebarVisibility: GameSpace active, removing view")
            removeView()
        } else {
            logger.d("updateSidebarVisibility: GameSpace stopped, restoring view if needed")
            if (shouldShow) {
                showView()
            }
        }
    }

    private fun animateHideSideline() {
        logger.d("animateHideSideline")
        handler.removeCallbacks(hideSidelineRunnable)
        sideLineView.animate().cancel()
        sideLineView.animate()
            .translationX(sidelinePositionX * 1.0f * getSliderWidth())
            .setDuration(250)
            .start()
    }

    private fun animateShowSideline() {
        logger.d("animateShowSideline")
        restoreSidelineVisualState(scheduleAutoHide = true)
    }

    private fun noteSidelineInteraction() {
        if (!isShowingSideline || isShowingSidebar) return
        showSidelineForInteraction()
    }

    private fun showSidelineForInteraction() {
        if (!isShowingSideline || isShowingSidebar) return
        restoreSidelineVisualState(scheduleAutoHide = true)
    }

    private fun restoreSidelineVisualState(scheduleAutoHide: Boolean) {
        if (!isShowingSideline || isShowingSidebar) return

        handler.removeCallbacks(hideSidelineRunnable)
        val transparency = sharedPrefs.getFloat(SLIDER_TRANSPARENCY, 0.4f)
        sideLineView.animate().cancel()
        sideLineView.alpha = transparency
        sideLineView.translationX = 0f

        val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
        val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        if (scheduleAutoHide && (masterEnabled || autoEnabled)) {
            handler.postDelayed(hideSidelineRunnable, SIDELINE_AUTO_HIDE_DELAY_MS)
        }
    }

    private fun hideSidelineForInactivity() {
        val masterEnabled = sharedPrefs.getBoolean(SIDELINE, false)
        val autoEnabled = sharedPrefs.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLED_TEMP, false)
        if (!(masterEnabled || autoEnabled) || !isShowingSideline || isShowingSidebar) return

        logger.d("hideSidelineForInactivity")
        val transparency = sharedPrefs.getFloat(SLIDER_TRANSPARENCY, 0.4f)
        val inactiveAlpha = (transparency * 0.35f)
            .coerceIn(0.10f, 0.45f)
            .coerceAtMost(transparency)
        sideLineView.animate().cancel()
        sideLineView.animate()
            .translationX(0f)
            .alpha(inactiveAlpha)
            .setDuration(250)
            .start()
    }

    private fun setIntSp(name: String, value: Int) {
        sharedPrefs.edit().apply {
            putInt(name, value)
            apply()
        }
    }
}
