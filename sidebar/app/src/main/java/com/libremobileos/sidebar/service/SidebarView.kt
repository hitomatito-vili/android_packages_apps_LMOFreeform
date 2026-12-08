package com.libremobileos.sidebar.service

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
 * @author KindBrave
 * @since 2023/9/26
 */
class SidebarView(
    private val context: Context,
    private val viewModel: ServiceViewModel,
    private val callback: Callback
) : SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle get() = lifecycleRegistry

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    private val composeView: View
    private var isShowing = false
    private var isRemoved = false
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
                removeView()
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
                    backCallback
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
                        removeView()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }

            private var hasEverHadFocus = false

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus) {
                    hasEverHadFocus = true
                    return
                }
                // Outside touches pass through (NOT_TOUCH_MODAL); losing focus means the
                // user interacted outside the panel, so dismiss without a full-screen scrim.
                if (hasEverHadFocus && isShowing && !isRemoved) {
                    logger.d("window focus lost, dismissing sidebar")
                    removeView()
                }
            }

            @Composable
            override fun Content() {
                SidebarTheme {
                    SidebarComposeView(
                        viewModel = viewModel,
                        launchApp = { launchAppInFreeform(it) },
                        closeSidebar = { removeView() },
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

    fun showView() {
        if (isShowing || isRemoved) return

        val sharedPrefs = context.getSharedPreferences(
            com.libremobileos.sidebar.app.SidebarApplication.CONFIG,
            Context.MODE_PRIVATE
        )
        val side = sharedPrefs.getInt(com.libremobileos.sidebar.service.SidebarService.SIDELINE_POSITION_X, 1)

        layoutParams.apply {
            type = LayoutParams.TYPE_APPLICATION_OVERLAY
            width = LayoutParams.WRAP_CONTENT
            height = LayoutParams.WRAP_CONTENT
            gravity = if (side > 0) Gravity.END or Gravity.TOP else Gravity.START or Gravity.TOP
            // NOT_TOUCH_MODAL: touches outside the panel pass through to apps behind it.
            // The panel itself stays focusable so Back dismisses it; focus loss also dismisses.
            flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    LayoutParams.FLAG_HARDWARE_ACCELERATED
            privateFlags = LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                    LayoutParams.PRIVATE_FLAG_SYSTEM_APPLICATION_OVERLAY
            format = PixelFormat.RGBA_8888
            // No window animation: Compose handles slide-in/out for HyperOS-style feel.
            windowAnimations = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }

        isShowing = true

        handler.post {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) // this also emits ON_START
            runCatching {
                windowManager.addView(composeView, layoutParams)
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
        handler.post {
            runCatching {
                windowManager.removeViewImmediate(composeView)
            }.onFailure {
                logger.e("wm.removeViewImmediate failed", it)
            }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            callback.onRemove()
        }
    }

    interface Callback {
        fun onRemove()
    }
}
