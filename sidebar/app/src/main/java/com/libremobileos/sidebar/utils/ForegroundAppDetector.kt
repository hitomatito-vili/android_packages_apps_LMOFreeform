/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.libremobileos.sidebar.utils

import android.app.ActivityManager
import android.app.ActivityTaskManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.Display

/**
 * Utility class to detect the currently running foreground app on the default display.
 */
object ForegroundAppDetector {
    private const val TAG = "ForegroundAppDetector"
    private val logger = Logger(TAG)
    private val lock = Any()
    private var lastKnownPackage = ""
    private var lastUpdateTime = 0L
    private const val CACHE_TIMEOUT = 250L

    /**
     * Get the package name of the currently running foreground app on the default display.
     */
    fun getForegroundPackageName(context: Context): String {
        val currentTime = System.currentTimeMillis()
        synchronized(lock) {
            if (currentTime - lastUpdateTime < CACHE_TIMEOUT && lastKnownPackage.isNotEmpty()) {
                return lastKnownPackage
            }
        }

        val pkg = tryActivityTaskManager() ?: tryUsageStats(context) ?: tryGetRunningTasks(context)

        synchronized(lock) {
            if (!pkg.isNullOrEmpty()) {
                lastKnownPackage = pkg
                lastUpdateTime = currentTime
                return pkg
            }
            return lastKnownPackage
        }
    }

    private fun tryActivityTaskManager(): String? {
        return try {
            val tasks = ActivityTaskManager.getService().getTasks(
                1,
                /* filterOnlyVisibleRecents = */ false,
                /* keepIntentExtra = */ false,
                Display.DEFAULT_DISPLAY,
            )
            tasks?.firstOrNull()?.topActivity?.packageName
        } catch (e: Exception) {
            logger.w("ActivityTaskManager.getTasks failed: ${e.message}")
            null
        }
    }

    private fun tryGetRunningTasks(context: Context): String? {
        return try {
            if (context.checkSelfPermission("android.permission.GET_TASKS") == PackageManager.PERMISSION_GRANTED) {
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                @Suppress("DEPRECATION")
                val tasks = activityManager.getRunningTasks(1)
                tasks.firstOrNull()?.topActivity?.packageName
            } else {
                null
            }
        } catch (e: Exception) {
            logger.e("Error getting running tasks", e)
            null
        }
    }

    private fun tryUsageStats(context: Context): String? {
        return try {
            val usageStatsManager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return null
            val end = System.currentTimeMillis()
            val begin = end - 60_000L

            val events = usageStatsManager.queryEvents(begin, end)
            val event = UsageEvents.Event()
            var lastPackage: String? = null
            var lastTime = Long.MIN_VALUE
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED &&
                    event.timeStamp >= lastTime
                ) {
                    lastTime = event.timeStamp
                    lastPackage = event.packageName
                }
            }
            lastPackage
        } catch (e: Exception) {
            logger.e("Error getting usage stats", e)
            null
        }
    }
}
