/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
 
package com.libremobileos.sidebar.utils

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager

/**
 * Utility class to detect the currently running foreground app.
 */
object ForegroundAppDetector {
    private const val TAG = "ForegroundAppDetector"
    private val logger = Logger(TAG)
    private var lastKnownPackage = ""
    private var lastUpdateTime = 0L
    private const val CACHE_TIMEOUT = 500L // 500ms cache timeout
    
    /**
     * Get the package name of the currently running foreground app.
     */
    fun getForegroundPackageName(context: Context): String {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastUpdateTime < CACHE_TIMEOUT && lastKnownPackage.isNotEmpty()) {
            return lastKnownPackage
        }

        val pkg = tryUsageStats(context) ?: tryGetRunningTasks(context)
        
        if (!pkg.isNullOrEmpty()) {
            lastKnownPackage = pkg
            lastUpdateTime = currentTime
            return pkg
        }
        
        return lastKnownPackage
    }

    private fun tryGetRunningTasks(context: Context): String? {
        return try {
            if (context.checkSelfPermission("android.permission.GET_TASKS") == PackageManager.PERMISSION_GRANTED) {
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                @Suppress("DEPRECATION")
                val tasks = activityManager.getRunningTasks(1)
                tasks.firstOrNull()?.topActivity?.packageName
            } else {
                logger.w("GET_TASKS permission not granted")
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
            if (!lastPackage.isNullOrEmpty()) return lastPackage

            val stats = usageStatsManager.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, begin, end)
            stats?.maxByOrNull { it.lastTimeUsed }?.packageName
        } catch (e: Exception) {
            logger.e("Error getting usage stats", e)
            null
        }
    }
}
