/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.libremobileos.sidebar.service

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.Service
import android.app.TaskStackListener
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.Display
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.ui.sidebar.SidebarPerAppConfigFragment
import com.libremobileos.sidebar.utils.ForegroundAppDetector
import com.libremobileos.sidebar.utils.Logger

/**
 * Service that monitors foreground apps via TaskStackListener (with background polling fallback)
 * and automatically enables/disables the sidebar based on per-app configuration.
 */
class SidebarMonitorService : Service() {
    private val logger = Logger("SidebarMonitorService")

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private val fallbackPollIntervalMs = 2_000L
    private val debounceDelayMs = 100L

    @Volatile
    private var isRunning = false
    private var usingTaskStackListener = false

    private lateinit var sharedPrefs: SharedPreferences
    private var lastForegroundApp = ""
    private var lastSidebarState = false

    private val checkForegroundRunnable = Runnable {
        monitorForegroundApp(explicitPackage = null)
        if (isRunning && !usingTaskStackListener) {
            scheduleFallbackPoll()
        }
    }

    private val taskStackListener = object : TaskStackListener() {
        override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
            if (!isRunning || taskInfo.displayId != Display.DEFAULT_DISPLAY) return
            val pkg = taskInfo.topActivity?.packageName
            workerHandler?.post {
                monitorForegroundApp(explicitPackage = pkg)
            }
        }

        override fun onTaskStackChanged() {
            if (!isRunning) return
            workerHandler?.let { handler ->
                handler.removeCallbacks(checkForegroundRunnable)
                handler.postDelayed(checkForegroundRunnable, debounceDelayMs)
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!isRunning) return@OnSharedPreferenceChangeListener
        if (key == SidebarService.SIDELINE ||
            key == KEY_AUTO_ENABLE_SELECTED_APPS ||
            key == SidebarPerAppConfigFragment.PREF_AUTO_APPS
        ) {
            workerHandler?.post {
                lastForegroundApp = ""
                monitorForegroundApp(explicitPackage = null)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        logger.d("onCreate")

        sharedPrefs = applicationContext.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
        if (sharedPrefs.getBoolean(KEY_AUTO_ENABLED_TEMP, false) &&
            !sharedPrefs.getBoolean(SidebarService.SIDELINE, false)
        ) {
            sharedPrefs.edit().putBoolean(KEY_AUTO_ENABLED_TEMP, false).apply()
        }

        workerThread = HandlerThread("SidebarMonitor").apply { start() }
        workerHandler = Handler(workerThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        logger.d("onStartCommand")
        if (!isRunning) {
            isRunning = true
            sharedPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
            usingTaskStackListener = runCatching {
                ActivityTaskManager.getService().registerTaskStackListener(taskStackListener)
                true
            }.onFailure { e ->
                logger.w("registerTaskStackListener failed, using background polling fallback: ${e.message}")
            }.getOrDefault(false)

            workerHandler?.post(checkForegroundRunnable)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        logger.d("onDestroy")
        isRunning = false

        runCatching { sharedPrefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        if (usingTaskStackListener) {
            runCatching {
                ActivityTaskManager.getService().unregisterTaskStackListener(taskStackListener)
            }.onFailure { logger.e("unregisterTaskStackListener failed", it) }
            usingTaskStackListener = false
        }

        workerHandler?.removeCallbacksAndMessages(null)
        workerThread?.quitSafely()
        workerHandler = null
        workerThread = null
        lastForegroundApp = ""
        lastSidebarState = false
    }

    private fun scheduleFallbackPoll() {
        workerHandler?.let { handler ->
            handler.removeCallbacks(checkForegroundRunnable)
            handler.postDelayed(checkForegroundRunnable, fallbackPollIntervalMs)
        }
    }

    private fun monitorForegroundApp(explicitPackage: String?) {
        try {
            if (!isRunning) return

            val masterEnabled = sharedPrefs.getBoolean(SidebarService.SIDELINE, false)
            if (masterEnabled) {
                if (lastSidebarState || sharedPrefs.getBoolean(KEY_AUTO_ENABLED_TEMP, false)) {
                    stopSidebarService()
                    lastSidebarState = false
                }
                lastForegroundApp = ""
                return
            }

            val autoEnableEnabled = sharedPrefs.getBoolean(KEY_AUTO_ENABLE_SELECTED_APPS, false)
            if (!autoEnableEnabled) {
                if (lastSidebarState || sharedPrefs.getBoolean(KEY_AUTO_ENABLED_TEMP, false)) {
                    stopSidebarService()
                    lastSidebarState = false
                }
                lastForegroundApp = ""
                return
            }

            val foregroundPackage = explicitPackage?.takeIf { it.isNotBlank() }
                ?: ForegroundAppDetector.getForegroundPackageName(this)
            if (foregroundPackage.isBlank()) return

            // Ignore our own overlay/settings activities so opening settings/all-apps doesn't flicker state.
            if (foregroundPackage == packageName) return

            if (foregroundPackage != lastForegroundApp) {
                val autoApps = sharedPrefs.getStringSet(
                    SidebarPerAppConfigFragment.PREF_AUTO_APPS,
                    emptySet(),
                ) ?: emptySet()
                val shouldShow = autoApps.contains(foregroundPackage)

                logger.d("Foreground=$foregroundPackage shouldShow=$shouldShow")

                if (shouldShow && !lastSidebarState) {
                    startSidebarService()
                    lastSidebarState = true
                } else if (!shouldShow && lastSidebarState) {
                    stopSidebarService()
                    lastSidebarState = false
                }

                lastForegroundApp = foregroundPackage
            }
        } catch (e: Exception) {
            logger.e("Error in monitorForegroundApp", e)
        }
    }

    private fun startSidebarService() {
        logger.d("Starting sidebar service for auto-enable")
        runCatching {
            sharedPrefs.edit().putBoolean(KEY_AUTO_ENABLED_TEMP, true).apply()
        }.onFailure { e ->
            logger.e("Error enabling temporary sidebar state", e)
        }
    }

    private fun stopSidebarService() {
        logger.d("Stopping sidebar service for auto-enable")
        runCatching {
            sharedPrefs.edit().putBoolean(KEY_AUTO_ENABLED_TEMP, false).apply()
        }.onFailure { e ->
            logger.e("Error disabling temporary sidebar state", e)
        }
    }

    companion object {
        const val KEY_AUTO_ENABLE_SELECTED_APPS = "sidebar_auto_enable_selected_apps"
        const val KEY_AUTO_ENABLED_TEMP = "sidebar_auto_enabled_temp"
    }
}
