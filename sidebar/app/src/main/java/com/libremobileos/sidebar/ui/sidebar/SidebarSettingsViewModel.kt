package com.libremobileos.sidebar.ui.sidebar

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_PROFILE_AVAILABLE
import android.content.Intent.ACTION_PROFILE_UNAVAILABLE
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.bean.SidebarAppInfo
import com.libremobileos.sidebar.room.DatabaseRepository
import com.libremobileos.sidebar.service.ServiceViewModel.Companion.KEY_SHOW_PREDICTED_APPS
import com.libremobileos.sidebar.service.SidebarMonitorService
import com.libremobileos.sidebar.service.SidebarService
import com.libremobileos.sidebar.utils.Logger
import com.libremobileos.sidebar.utils.contains
import com.libremobileos.sidebar.utils.getSidebarFilteredUsers
import com.libremobileos.sidebar.utils.isResizeableActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.Collator

/**
 * @author KindBrave
 * @since 2023/10/21
 */
class SidebarSettingsViewModel(private val application: Application) : AndroidViewModel(application) {
    private val logger = Logger("SidebarSettingsViewModel")
    private val repository = DatabaseRepository(application)
    private val rawAppList = MutableStateFlow<List<SidebarAppInfo>>(emptyList())
    private var initJob: Job? = null

    val isEnabled = UserHandle.myUserId() == 0
    private val appContext = application.applicationContext
    private lateinit var launcherApps: LauncherApps
    private lateinit var userManager: UserManager
    private lateinit var sp: SharedPreferences

    val appListFlow: StateFlow<List<SidebarAppInfo>> = combine(
        rawAppList,
        repository.getAllSidebarAppsByFlow(),
    ) { installed, pinnedEntities ->
        val pinnedList = pinnedEntities.orEmpty()
        installed.map { item ->
            val isPinned = pinnedList.contains(item.packageName, item.activityName, item.userId)
            if (item.isSidebarApp == isPinned) item else item.copy(isSidebarApp = isPinned)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val userProfileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            logger.d("userProfileReceiver received ${intent.action}")
            initAllAppList()
        }
    }

    init {
        if (isEnabled) {
            logger.d("init")
            launcherApps = application.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
            userManager = application.getSystemService(Context.USER_SERVICE) as UserManager
            sp = appContext.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)

            initAllAppList()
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
    }

    override fun onCleared() {
        logger.d("onCleared")
        if (!isEnabled) return
        runCatching { appContext.unregisterReceiver(userProfileReceiver) }
    }

    fun getSidebarEnabled(): Boolean =
        isEnabled && sp.getBoolean(SidebarService.SIDELINE, false)

    fun setSidebarEnabled(enabled: Boolean) =
        sp.edit()
            .putBoolean(SidebarService.SIDELINE, enabled)
            .apply()

    fun addSidebarApp(appInfo: SidebarAppInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.insertSidebarApp(appInfo.packageName, appInfo.activityName, appInfo.userId)
        }
    }

    fun deleteSidebarApp(appInfo: SidebarAppInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSidebarApp(appInfo.packageName, appInfo.activityName, appInfo.userId)
        }
    }

    fun getPredictedAppsEnabled(): Boolean =
        sp.getBoolean(KEY_SHOW_PREDICTED_APPS, true)

    fun setPredictedAppsEnabled(enabled: Boolean) =
        sp.edit()
            .putBoolean(KEY_SHOW_PREDICTED_APPS, enabled)
            .apply()

    fun getAutoEnableSelectedAppsEnabled(): Boolean =
        sp.getBoolean(SidebarMonitorService.KEY_AUTO_ENABLE_SELECTED_APPS, false)

    fun setAutoEnableSelectedAppsEnabled(enabled: Boolean) =
        sp.edit()
            .putBoolean(SidebarMonitorService.KEY_AUTO_ENABLE_SELECTED_APPS, enabled)
            .apply()

    fun getFreeformControlMode(): String =
        Settings.System.getString(
            appContext.contentResolver,
            FREEFORM_CONTROL_MODE,
        )?.let {
            when {
                it.equals(FREEFORM_BUTTON_MODE, ignoreCase = true) ||
                    it == LEGACY_BUTTON_MODE -> FREEFORM_BUTTON_MODE
                it.equals(FREEFORM_GESTURE_MODE, ignoreCase = true) ||
                    it == LEGACY_GESTURE_MODE -> FREEFORM_GESTURE_MODE
                else -> FREEFORM_GESTURE_MODE
            }
        } ?: FREEFORM_GESTURE_MODE

    fun setFreeformControlMode(mode: String) {
        Settings.System.putString(
            appContext.contentResolver,
            FREEFORM_CONTROL_MODE,
            mode,
        )
    }

    private fun initAllAppList() {
        initJob?.cancel()
        initJob = viewModelScope.launch(Dispatchers.IO) {
            val loaded = ArrayList<SidebarAppInfo>()
            val initialPinned = repository.getAllSidebarWithoutLiveData().orEmpty()
            userManager.getSidebarFilteredUsers().forEach { userInfo ->
                val list = launcherApps.getActivityList(null, userInfo.userHandle)
                list.forEach { info ->
                    val component = info.componentName
                    if (!application.isResizeableActivity(component, userInfo.userId)) {
                        return@forEach
                    }
                    loaded.add(
                        SidebarAppInfo(
                            label = "${info.label}${userInfo.suffix}",
                            packageName = component.packageName,
                            activityName = component.className,
                            userId = userInfo.userId,
                            isSidebarApp = initialPinned.contains(
                                component.packageName,
                                component.className,
                                userInfo.userId,
                            ),
                        )
                    )
                }
            }
            val collator = Collator.getInstance()
            loaded.sortWith { a, b ->
                when {
                    a.isSidebarApp != b.isSidebarApp -> if (a.isSidebarApp) -1 else 1
                    else -> collator.compare(a.label, b.label)
                }
            }
            rawAppList.value = loaded
            logger.d("emitted rawAppList: ${loaded.size} items")
        }
    }

    companion object {
        private const val FREEFORM_CONTROL_MODE = "freeform_control_mode"
        const val FREEFORM_BUTTON_MODE = "Button"
        const val FREEFORM_GESTURE_MODE = "Gesture"
        private const val LEGACY_BUTTON_MODE = "0"
        private const val LEGACY_GESTURE_MODE = "1"

        val Factory = viewModelFactory {
            initializer {
                SidebarSettingsViewModel(
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]!!
                )
            }
        }
    }
}
