package com.libremobileos.sidebar.ui.all_app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_PROFILE_AVAILABLE
import android.content.Intent.ACTION_PROFILE_UNAVAILABLE
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.libremobileos.sidebar.bean.AppInfo
import com.libremobileos.sidebar.room.DatabaseRepository
import com.libremobileos.sidebar.utils.AppIconCache
import com.libremobileos.sidebar.utils.Logger
import com.libremobileos.sidebar.utils.getInfo
import com.libremobileos.sidebar.utils.getSidebarFilteredUsers
import com.libremobileos.sidebar.utils.isResizeableActivity
import com.libremobileos.sidebar.utils.isSidebarUserAllowed
import com.libremobileos.sidebar.utils.packageManagerForUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Collator
import java.util.Collections

/**
 * @author KindBrave
 * @since 2023/10/25
 */
class AllAppViewModel(private val application: Application) : AndroidViewModel(application) {
    private val logger = Logger("AllAppViewModel")
    private val repository = DatabaseRepository(application)
    private val listMutex = Mutex()
    private val allAppList = ArrayList<AppInfo>()

    val appListFlow: StateFlow<List<AppInfo>>
        get() = _appList.asStateFlow()
    private val _appList = MutableStateFlow<List<AppInfo>>(emptyList())

    val pinnedKeysFlow: StateFlow<Set<String>> = repository.getAllSidebarAppsByFlow()
        .map { entities ->
            entities.orEmpty().mapTo(HashSet()) { "${it.packageName}/${it.activityName}/${it.userId}" }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val appComparator = AppComparator()
    private var initJob: Job? = null

    private val appContext = application.applicationContext
    private val userManager = application.getSystemService(Context.USER_SERVICE) as UserManager
    private val launcherApps = application.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps

    private val userProfileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            logger.d("userProfileReceiver received ${intent.action}")
            initAllAppList()
        }
    }

    private val launcherAppsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            logger.d("onPackageRemoved: $packageName")
            AppIconCache.invalidate(packageName, user.identifier)
            viewModelScope.launch(Dispatchers.IO) {
                listMutex.withLock {
                    allAppList.getInfo(packageName, user)?.let {
                        allAppList.remove(it)
                        _appList.value = allAppList.toList()
                    }
                }
            }
        }

        override fun onPackageAdded(packageName: String, user: UserHandle) {
            logger.d("onPackageAdded: $packageName")
            val userId = user.identifier
            AppIconCache.invalidate(packageName, userId)
            viewModelScope.launch(Dispatchers.IO) {
                if (!userManager.isSidebarUserAllowed(userId)) {
                    logger.d("onPackageAdded: $packageName userId=$userId not allowed")
                    return@launch
                }
                runCatching {
                    val pm = application.packageManagerForUser(userId)
                    val info = pm.getApplicationInfo(packageName, PackageManager.GET_ACTIVITIES)
                    val launchIntent = pm.getLaunchIntentForPackage(packageName)
                    val component = launchIntent?.component ?: return@launch
                    if (!application.isResizeableActivity(component, userId)) {
                        logger.d("onPackageAdded: activity not resizeable, skipped $component")
                        return@launch
                    }
                    val entry = AppInfo(
                        info.loadLabel(pm).toString(),
                        null,
                        info.packageName,
                        component.className,
                        userId,
                    )
                    listMutex.withLock {
                        allAppList.getInfo(packageName, user)?.let { allAppList.remove(it) }
                        allAppList.add(entry)
                        Collections.sort(allAppList, appComparator)
                        _appList.value = allAppList.toList()
                    }
                }.onFailure { e ->
                    logger.e("onPackageAdded: error in $packageName", e)
                }
            }
        }

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            logger.d("onPackageChanged: $packageName")
            AppIconCache.invalidate(packageName, user.identifier)
            runCatching {
                val pm = application.packageManagerForUser(user.identifier)
                val appInfo = pm.getApplicationInfo(packageName, 0)
                if (!appInfo.enabled) {
                    onPackageRemoved(packageName, user)
                }
            }.onFailure { e ->
                logger.e("onPackageChanged: error in $packageName", e)
            }
        }

        override fun onPackagesAvailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean,
        ) {
            packageNames?.forEach { AppIconCache.invalidate(it, user?.identifier ?: 0) }
        }

        override fun onPackagesUnavailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean,
        ) = Unit
    }

    init {
        logger.d("init")
        initAllAppList()
        launcherApps.registerCallback(launcherAppsCallback)
        appContext.registerReceiverAsUser(
            userProfileReceiver,
            UserHandle.CURRENT,
            IntentFilter().apply {
                addAction(ACTION_PROFILE_AVAILABLE)
                addAction(ACTION_PROFILE_UNAVAILABLE)
            },
            null,
            null,
        )
    }

    override fun onCleared() {
        logger.d("onCleared")
        runCatching { launcherApps.unregisterCallback(launcherAppsCallback) }
            .onFailure { logger.e("unregister LauncherApps callback failed", it) }
        runCatching { appContext.unregisterReceiver(userProfileReceiver) }
            .onFailure { logger.e("unregister user profile receiver failed", it) }
    }

    fun pinApp(appInfo: AppInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.insertSidebarApp(appInfo.packageName, appInfo.activityName, appInfo.userId)
        }
    }

    fun unpinApp(appInfo: AppInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSidebarApp(appInfo.packageName, appInfo.activityName, appInfo.userId)
        }
    }

    fun openAppInfo(appInfo: AppInfo) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:${appInfo.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
            .onFailure { logger.e("openAppInfo failed for ${appInfo.packageName}", it) }
    }

    private fun initAllAppList() {
        initJob?.cancel()
        initJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = ArrayList<AppInfo>()
            userManager.getSidebarFilteredUsers().forEach { userInfo ->
                val list = launcherApps.getActivityList(null, userInfo.userHandle)
                list.forEach { info ->
                    val component = info.componentName
                    if (!application.isResizeableActivity(component, userInfo.userId)) {
                        return@forEach
                    }
                    loaded.add(
                        AppInfo(
                            info.label.toString(),
                            null,
                            component.packageName,
                            component.className,
                            userInfo.userId,
                        )
                    )
                }
            }
            Collections.sort(loaded, appComparator)
            listMutex.withLock {
                allAppList.clear()
                allAppList.addAll(loaded)
                _appList.value = loaded.toList()
            }
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                AllAppViewModel(
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
                )
            }
        }
    }

    private inner class AppComparator : Comparator<AppInfo> {
        private val collator = Collator.getInstance()
        override fun compare(p0: AppInfo, p1: AppInfo): Int =
            collator.compare(p0.label, p1.label)
    }
}
