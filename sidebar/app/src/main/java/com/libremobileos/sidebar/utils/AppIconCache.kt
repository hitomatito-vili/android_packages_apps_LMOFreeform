package com.libremobileos.sidebar.utils

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * In-memory LRU cache for app icons to avoid eager loading of all installed app drawables.
 */
object AppIconCache {
    private const val MAX_ENTRIES = 160
    private val cache = object : LruCache<String, Drawable>(MAX_ENTRIES) {}

    fun getCached(packageName: String, userId: Int): Drawable? =
        cache.get(key(packageName, userId))

    fun getOrLoad(context: Context, packageName: String, userId: Int): Drawable? {
        val k = key(packageName, userId)
        cache.get(k)?.let { return it }
        return runCatching {
            val pm = context.packageManagerForUser(userId)
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val rawIcon = appInfo.loadIcon(pm)
            val badged = if (userId != UserHandle.myUserId()) {
                context.packageManager.getUserBadgedIcon(rawIcon, UserHandle.of(userId))
            } else {
                rawIcon
            }
            cache.put(k, badged)
            badged
        }.getOrNull()
    }

    fun invalidate(packageName: String, userId: Int) {
        cache.remove(key(packageName, userId))
    }

    private fun key(packageName: String, userId: Int): String = "$packageName#$userId"
}

@Composable
fun rememberAppIcon(packageName: String, userId: Int): Drawable? {
    val context = LocalContext.current.applicationContext
    val cached = AppIconCache.getCached(packageName, userId)
    val icon by produceState(initialValue = cached, packageName, userId) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                AppIconCache.getOrLoad(context, packageName, userId)
            }
        }
    }
    return icon
}
