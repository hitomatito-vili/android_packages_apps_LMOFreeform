package com.libremobileos.sidebar.service

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.libremobileos.sidebar.bean.AppInfo
import com.libremobileos.sidebar.ui.theme.SidebarTheme
import com.libremobileos.sidebar.utils.Logger

/**
 * Overlay window hosting the Jetpack Compose sidebar panel.
 *
 * @author KindBrave
 * @since 2023/9/26
 */
class SidebarView(
    private val context: Context,
    private val viewModel: ServiceViewModel,
    private val callback: Callback,
) : SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle get() = lifecycleRegistry

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private val composeView: View
    private var isShowing = false
    private var isRemoved = false
    private var closeRequested by mutableStateOf(false)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val layoutParams = LayoutParams()
    private val logger = Logger(TAG)
    private val handler = Handler(Looper.getMainLooper())

    companion object {
        private const val PACKAGE = "com.libremobileos.freeform"
        private const val ACTION = "com.libremobileos.freeform.START_FREEFORM"
        private const val TAG = "SidebarView"
    }

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        composeView = object : AbstractComposeView(context) {
            private val backCallback = OnBackInvokedCallback {
                logger.d("onBackInvoked")
                requestAnimatedClose()
            }

            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                isFocusable = true
                isFocusableInTouchMode = true
                requestFocus()
                val dispatcher = findOnBackInvokedDispatcher()
                if (dispatcher == null) {
                    logger.e("no OnBackInvokedDispatcher after attach")
                    return
                }
                dispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    backCallback,
                )
            }

            override fun onDetachedFromWindow() {
                findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(backCallback)
                super.onDetachedFromWindow()
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        logger.d("KEYCODE_BACK")
                        requestAnimatedClose()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    // Standard PopupWindow pattern: the touch also reaches the window
                    // behind, and we close without any full-screen catcher/veil.
                    logger.d("outside touch, dismissing sidebar")
                    requestAnimatedClose()
                    return true
                }
                return super.dispatchTouchEvent(event)
            }

            private var hasEverHadFocus = false

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) {
                    hasEverHadFocus = true
                    return
                }
                // Losing window focus (e.g. home gesture / dialog / notification shade) dismisses.
                if (hasEverHadFocus && isShowing && !isRemoved) {
                    logger.d("window focus lost, dismissing sidebar")
                    requestAnimatedClose()
                }
            }

            @Composable
            override fun Content() {
                SidebarTheme {
                    SidebarComposeView(
                        viewModel = viewModel,
                        closeRequested = closeRequested,
                        launchApp = { launchAppInFreeform(it) },
                        finishClose = { removeView() },
                    )
                }
            }
        }.apply {
            setViewTreeLifecycleOwner(this@SidebarView)
            setViewTreeSavedStateRegistryOwner(this@SidebarView)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
    }

    private fun launchAppInFreeform(appInfo: AppInfo) {
        val intent = Intent(ACTION).apply {
            setPackage(PACKAGE)
            putExtra("packageName", appInfo.packageName)
            putExtra("activityName", appInfo.activityName)
            putExtra("userId", appInfo.userId)
        }
        context.sendBroadcast(intent)
        removeView()
    }

    private fun requestAnimatedClose() {
        if (isRemoved || !isShowing) return
        closeRequested = true
    }

    fun showView() {
        if (isShowing || isRemoved) return

        val side = context.getSharedPreferences(
            com.libremobileos.sidebar.app.SidebarApplication.CONFIG,
            Context.MODE_PRIVATE,
        ).getInt(SidebarService.SIDELINE_POSITION_X, 1)

        layoutParams.apply {
            type = LayoutParams.TYPE_APPLICATION_OVERLAY
            width = LayoutParams.WRAP_CONTENT
            height = LayoutParams.WRAP_CONTENT
            gravity = (if (side >= 0) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            // Small non-modal window only: outside touches pass to the app behind AND
            // arrive here as ACTION_OUTSIDE (PopupWindow pattern) to dismiss. No veil.
            flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_HARDWARE_ACCELERATED
            privateFlags = LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                    LayoutParams.PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY
            format = PixelFormat.RGBA_8888
            // Compose drives the edge slide-in/out transition.
            windowAnimations = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        isShowing = true

        runOnMain {
            if (isRemoved) return@runOnMain
            runCatching {
                windowManager.addView(composeView, layoutParams)
                if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                    lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                }
            }.onFailure {
                logger.e("wm.addView failed, bail out", it)
                removeView()
            }
        }
    }

    fun removeView() {
        if (isRemoved) return

        logger.d("removeView")
        isRemoved = true
        isShowing = false
        runOnMain {
            if (composeView.isAttachedToWindow) {
                runCatching {
                    windowManager.removeViewImmediate(composeView)
                }.onFailure {
                    logger.e("wm.removeViewImmediate failed", it)
                }
            }
            stepLifecycleToDestroyed()
            callback.onRemove()
        }
    }

    private fun stepLifecycleToDestroyed() {
        val state = lifecycleRegistry.currentState
        if (state == Lifecycle.State.DESTROYED) return
        if (state.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post(block)
        }
    }

    interface Callback {
        fun onRemove()
    }
}
