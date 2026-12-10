package com.libremobileos.sidebar.service

import android.app.Application
import android.app.prediction.AppPredictionContext
import android.app.prediction.AppPredictionManager
import android.app.prediction.AppPredictor
import android.app.prediction.AppTarget
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.Intent.ACTION_PROFILE_AVAILABLE
import android.content.Intent.ACTION_PROFILE_UNAVAILABLE
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.HandlerExecutor
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.appcompat.content.res.AppCompatResources
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.bean.AppInfo
import com.libremobileos.sidebar.room.DatabaseRepository
import com.libremobileos.sidebar.room.SidebarAppsEntity
import com.libremobileos.sidebar.ui.sidebar.SidebarSettingsActivity
import com.libremobileos.sidebar.utils.AppIconCache
import com.libremobileos.sidebar.utils.Logger
import com.libremobileos.sidebar.utils.getBadgedIcon
import com.libremobileos.sidebar.utils.getInfo
import com.libremobileos.sidebar.utils.isResizeableActivity
import com.libremobileos.sidebar.utils.isSidebarUserAllowed
import com.libremobileos.sidebar.utils.packageManagerForUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Sidebar content split so the panel can render pinned and suggested apps as separate sections.
 */
data class SidebarApps(
    val pinned: List<AppInfo> = emptyList(),
    val suggested: List<AppInfo> = emptyList(),
)

/**
 * A freeform window that is currently open, resolved to a launchable app entry.
 */
data class RunningWindow(
    val freeformId: String,
    val appInfo: AppInfo,
    val isMinimized: Boolean = false,
)

/**
 * @author KindBrave
 * @since 2023/8/25
 */
class ServiceViewModel(private val application: Application) : AndroidViewModel(application) {
    private val logger = Logger("ServiceViewModel")

    private val repository = DatabaseRepository(application)

    val sidebarAppsFlow: StateFlow<SidebarApps>
        get() = _sidebarApps.asStateFlow()
    private val _sidebarApps = MutableStateFlow(SidebarApps())

    private val predictedAppList = MutableStateFlow<List<AppInfo>>(emptyList())
    private val profileGeneration = MutableStateFlow(0)

    val runningWindowsFlow: StateFlow<List<RunningWindow>>
        get() = _runningWindows.asStateFlow()
    private val _runningWindows = MutableStateFlow<List<RunningWindow>>(emptyList())

    // One-shot window actions must survive the panel closing.
    private val actionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningWindowInfoCache = ConcurrentHashMap<String, AppInfo>()

    @Volatile
    var pollingIntervalMs: Long = 1_500L
        private set

    private val appContext = application.applicationContext
    private val launcherApps = application.getSystemService(Context.LAUNCHER_APPS_SERVICE)!! as LauncherApps
    private val appPredictionManager = application.getSystemService(AppPredictionManager::class.java)
    private val userManager = application.getSystemService(UserManager::class.java)!!
    private val sharedPrefs = appContext.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)

    private var appPredictor: AppPredictor? = null
    private val handlerExecutor = HandlerExecutor(Handler(Looper.getMainLooper()))
    private var callbacksRegistered = false
    private var showPredictedApps = sharedPrefs.getBoolean(KEY_SHOW_PREDICTED_APPS, true)
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                registerAppPredictionCallback()
            } else {
                unregisterAppPredictionCallback()
                predictedAppList.value = emptyList()
            }
        }

    val allAppActivity = AppInfo(
        "",
        AppCompatResources.getDrawable(appContext, R.drawable.ic_all),
        ALL_APP_PACKAGE,
        ALL_APP_ACTIVITY,
        0,
    )

    private val launcherAppsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            logger.d("onPackageRemoved: $packageName user=${user.identifier}")
            AppIconCache.invalidate(packageName, user.identifier)
            (_sidebarApps.value.pinned + _sidebarApps.value.suggested)
                .getInfo(packageName, user)?.let {
                    viewModelScope.launch(Dispatchers.IO) {
                        repository.deleteSidebarApp(it.packageName, it.activityName, it.userId)
                    }
                }
        }

        override fun onPackageAdded(packageName: String, user: UserHandle) {
            AppIconCache.invalidate(packageName, user.identifier)
        }

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            logger.d("onPackageChanged: $packageName user=${user.identifier}")
            AppIconCache.invalidate(packageName, user.identifier)
            try {
                val pm = application.packageManagerForUser(user.identifier)
                val appInfo = pm.getApplicationInfo(packageName, 0)
                if (!appInfo.enabled) {
                    onPackageRemoved(packageName, user)
                }
            } catch (e: PackageManager.NameNotFoundException) {
                onPackageRemoved(packageName, user)
            } catch (e: Exception) {
                logger.e("Error checking package status", e)
            }
        }

        override fun onPackagesAvailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean,
        ) {
            packageNames?.forEach { pkg ->
                AppIconCache.invalidate(pkg, user?.identifier ?: 0)
            }
        }

        override fun onPackagesUnavailable(
            packageNames: Array<out String>?,
            user: UserHandle?,
            replacing: Boolean,
        ) {
            logger.d("onPackagesUnavailable: ${packageNames.contentToString()}, $user")
        }
    }

    private val appPredictionCallback = object : AppPredictor.Callback {
        override fun onTargetsAvailable(targets: List<AppTarget>) {
            if (!showPredictedApps) return
            logger.d("appPredictionCallback targets: ${targets.size}")
            viewModelScope.launch(Dispatchers.IO) {
                predictedAppList.value = targets
                    .take(MAX_PREDICTED_APPS)
                    .mapNotNull { target ->
                        runCatching {
                            val userId = target.user.identifier
                            if (!userManager.isSidebarUserAllowed(userId)) return@runCatching null
                            val pm = application.packageManagerForUser(userId)
                            val info = pm.getApplicationInfo(target.packageName, PackageManager.GET_ACTIVITIES)
                            val launchIntent = pm.getLaunchIntentForPackage(target.packageName)
                            val component = launchIntent?.component ?: return@runCatching null
                            if (!application.isResizeableActivity(component, userId)) {
                                null
                            } else {
                                AppInfo(
                                    info.loadLabel(pm).toString(),
                                    application.getBadgedIcon(info, target.user),
                                    info.packageName,
                                    component.className,
                                    userId,
                                )
                            }
                        }.onFailure { e ->
                            logger.e("failed to add $target: ", e)
                        }.getOrNull()
                    }
            }
        }
    }

    private val userProfileReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val user: UserHandle = intent.getParcelableExtra(Intent.EXTRA_USER) ?: return
            logger.d("userProfileReceiver received ${intent.action} $user")
            when (intent.action) {
                ACTION_PROFILE_AVAILABLE, ACTION_PROFILE_UNAVAILABLE -> {
                    profileGeneration.value++
                }
            }
        }
    }

    private val sharedPrefsListener = OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_SHOW_PREDICTED_APPS) {
            showPredictedApps = sharedPrefs.getBoolean(KEY_SHOW_PREDICTED_APPS, true)
        }
    }

    companion object {
        private const val ALL_APP_PACKAGE = "com.libremobileos.sidebar"
        private const val ALL_APP_ACTIVITY = "com.libremobileos.sidebar.ui.all_app.AllAppActivity"
        private const val MAX_PREDICTED_APPS = 6
        const val KEY_SHOW_PREDICTED_APPS = "sidebar_show_predicted_apps"
    }

    init {
        logger.d("init")
    }

    fun registerCallbacks() {
        if (callbacksRegistered) return
        logger.d("registerCallbacks")
        initSidebarAppList()
        launcherApps.registerCallback(launcherAppsCallback)
        if (showPredictedApps) registerAppPredictionCallback()
        sharedPrefs.registerOnSharedPreferenceChangeListener(sharedPrefsListener)
        registerUserProfileReceiver()
        callbacksRegistered = true
    }

    fun unregisterCallbacks() {
        if (!callbacksRegistered) return
        logger.d("unregisterCallbacks")
        runCatching { launcherApps.unregisterCallback(launcherAppsCallback) }
            .onFailure { logger.e("unregister LauncherApps callback failed", it) }
        runCatching { sharedPrefs.unregisterOnSharedPreferenceChangeListener(sharedPrefsListener) }
            .onFailure { logger.e("unregister sharedPrefs listener failed", it) }
        runCatching { unregisterAppPredictionCallback() }
            .onFailure { logger.e("unregister app prediction callback failed", it) }
        runCatching { appContext.unregisterReceiver(userProfileReceiver) }
            .onFailure { logger.e("unregister user profile receiver failed", it) }
        runCatching { viewModelScope.coroutineContext.cancelChildren() }
        callbacksRegistered = false
    }

    fun destroy() {
        logger.d("destroy")
        runCatching { unregisterCallbacks() }
        actionScope.cancel()
        runCatching { viewModelScope.cancel() }
    }

    fun setPollingInterval(intervalMs: Long) {
        pollingIntervalMs = intervalMs.coerceIn(500, 10_000)
    }

    fun openSidebarSettings() {
        appContext.startActivity(
            Intent(appContext, SidebarSettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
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

    suspend fun refreshRunningWindows() = withContext(Dispatchers.IO) {
        val ids = FreeformWindowsClient.getOpenWindowIds()
        runningWindowInfoCache.keys.retainAll(ids.toSet())
        val resolved = ids.mapNotNull { resolveRunningWindow(it) }
        if (_runningWindows.value != resolved) {
            _runningWindows.value = resolved
        }
    }

    fun bringRunningWindowToFront(window: RunningWindow) {
        actionScope.launch {
            FreeformWindowsClient.bringToFront(window.freeformId)
            refreshRunningWindows()
        }
    }

    fun minimizeRunningWindow(window: RunningWindow) {
        actionScope.launch {
            FreeformWindowsClient.minimize(window.freeformId)
            refreshRunningWindows()
        }
    }

    fun closeRunningWindow(window: RunningWindow) {
        actionScope.launch {
            FreeformWindowsClient.close(window.freeformId)
            refreshRunningWindows()
        }
    }

    fun closeAllRunningWindows() {
        actionScope.launch {
            val ids = FreeformWindowsClient.getOpenWindowIds()
            ids.forEach { FreeformWindowsClient.close(it) }
            runningWindowInfoCache.clear()
            _runningWindows.value = emptyList()
        }
    }

    private fun resolveRunningWindow(freeformId: String): RunningWindow? {
        val parts = freeformId.split(",", limit = 3)
        if (parts.size != 3) {
            logger.w("malformed freeformId: $freeformId")
            return null
        }
        val packageName = parts[0]
        val activityName = parts[1]
        val userId = parts[2].toIntOrNull() ?: 0
        return runCatching {
            val appInfo = runningWindowInfoCache.getOrPut(freeformId) {
                val userHandle = UserHandle.of(userId)
                val pm = application.packageManagerForUser(userId)
                val info = pm.getActivityInfo(ComponentName(packageName, activityName), 0)
                val appInfo = pm.getApplicationInfo(packageName, 0)
                AppInfo(
                    label = info.loadLabel(pm).toString(),
                    icon = application.getBadgedIcon(appInfo, userHandle),
                    packageName = packageName,
                    activityName = activityName,
                    userId = userId,
                )
            }
            RunningWindow(
                freeformId = freeformId,
                appInfo = appInfo,
                isMinimized = FreeformWindowsClient.isMinimized(freeformId),
            )
        }.onFailure {
            logger.w("failed to resolve $freeformId: $it")
        }.getOrNull()
    }

    private fun registerAppPredictionCallback() {
        if (appPredictionManager == null) {
            logger.e("appPredictionManager is null!")
            return
        }
        unregisterAppPredictionCallback()
        appPredictor = appPredictionManager.createAppPredictionSession(
            AppPredictionContext.Builder(appContext)
                .setUiSurface("hotseat")
                .setPredictedTargetCount(MAX_PREDICTED_APPS)
                .build()
        ).apply {
            registerPredictionUpdates(handlerExecutor, appPredictionCallback)
            requestPredictionUpdate()
        }
    }

    private fun unregisterAppPredictionCallback() {
        appPredictor?.let { predictor ->
            runCatching { predictor.unregisterPredictionUpdates(appPredictionCallback) }
            runCatching { predictor.destroy() }
        }
        appPredictor = null
    }

    private fun registerUserProfileReceiver() {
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

    private fun initSidebarAppList() {
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                repository.getAllSidebarAppsByFlow(),
                predictedAppList,
                profileGeneration,
            ) { sidebarApps, predictedApps, _ ->
                val pinned = sidebarApps.orEmpty().mapNotNull { entity ->
                    if (!userManager.isSidebarUserAllowed(entity.userId)) {
                        logger.w("initSidebarAppList: userid not allowed: $entity")
                        return@mapNotNull null
                    }
                    runCatching {
                        entity.toAppInfo()
                    }.onFailure { e ->
                        logger.w("initSidebarAppList: removing $entity: $e")
                        repository.deleteSidebarApp(entity.packageName, entity.activityName, entity.userId)
                    }.getOrNull()
                }
                val suggested = predictedApps.filter { predicted ->
                    pinned.none {
                        it.packageName == predicted.packageName &&
                            it.activityName == predicted.activityName &&
                            it.userId == predicted.userId
                    }
                }
                SidebarApps(pinned = pinned, suggested = suggested)
            }.collect { apps ->
                _sidebarApps.value = apps
            }
        }
    }

    private fun SidebarAppsEntity.toAppInfo(): AppInfo {
        if (!application.isResizeableActivity(packageName, activityName, userId)) {
            throw Exception("activity is not resizeable")
        }
        val pm = application.packageManagerForUser(userId)
        val info = pm.getApplicationInfo(
            packageName,
            PackageManager.GET_ACTIVITIES,
        )
        if (!info.enabled) {
            throw Exception("package is disabled.")
        }
        return AppInfo(
            info.loadLabel(pm).toString(),
            application.getBadgedIcon(info, userId),
            packageName,
            activityName,
            userId,
        )
    }
}
