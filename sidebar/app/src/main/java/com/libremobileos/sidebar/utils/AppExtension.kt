package com.libremobileos.sidebar.utils

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.util.Log

private const val TAG = "AppExtension"

fun Context.packageManagerForUser(userId: Int): PackageManager {
    if (userId == UserHandle.myUserId()) return packageManager
    return runCatching {
        createContextAsUser(UserHandle.of(userId), 0).packageManager
    }.getOrDefault(packageManager)
}

fun Application.isResizeableActivity(
    component: ComponentName,
    userId: Int = UserHandle.myUserId(),
): Boolean {
    val pm = packageManagerForUser(userId)
    val info = runCatching { pm.getActivityInfo(component, /* flags */ 0) }
        .onFailure { Log.e(TAG, "failed to get activity info for $component (user=$userId): $it") }
        .getOrNull() ?: return true // lookup failed: avoid hiding/pruning known apps
    return ActivityInfo.isResizeableMode(info.resizeMode)
}

fun Application.isResizeableActivity(
    packageName: String,
    activityName: String,
    userId: Int = UserHandle.myUserId(),
): Boolean = isResizeableActivity(ComponentName(packageName, activityName), userId)

fun Application.getBadgedIcon(appInfo: ApplicationInfo, userHandle: UserHandle): Drawable {
    val pm = packageManagerForUser(userHandle.identifier)
    return packageManager.getUserBadgedIcon(
        appInfo.loadIcon(pm),
        userHandle,
    )
}

fun Application.getBadgedIcon(appInfo: ApplicationInfo, userId: Int): Drawable =
    getBadgedIcon(appInfo, UserHandle.of(userId))
