package com.libremobileos.sidebar.service

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.framework.compose.rememberDrawablePainter
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.bean.AppInfo
import com.libremobileos.sidebar.utils.rememberAppIcon
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/** Wrap-content edge panel (icons only). No full-screen scrim/veil. */
@Composable
fun SidebarComposeView(
    viewModel: ServiceViewModel,
    closeRequested: Boolean,
    launchApp: (AppInfo) -> Unit,
    finishClose: () -> Unit,
) {
    val context = LocalContext.current
    val sharedPrefs = remember {
        context.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
    }
    val appearance = rememberSidebarAppearance(sharedPrefs)
    val side = rememberSidebarSide(sharedPrefs)
    val apps by viewModel.sidebarAppsFlow.collectAsState()
    val runningWindows by viewModel.runningWindowsFlow.collectAsState()

    val transitionState = remember { MutableTransitionState(false) }
    var isClosing by remember { mutableStateOf(false) }

    val startAnimatedClose: () -> Unit = remember {
        {
            if (!isClosing) {
                isClosing = true
                transitionState.targetState = false
            }
        }
    }

    LaunchedEffect(Unit) {
        transitionState.targetState = true
    }

    LaunchedEffect(closeRequested) {
        if (closeRequested) {
            startAnimatedClose()
        }
    }

    LaunchedEffect(isClosing) {
        if (!isClosing) return@LaunchedEffect
        snapshotFlow { transitionState.isIdle && !transitionState.currentState }
            .filter { it }
            .first()
        finishClose()
    }

    LaunchedEffect(isClosing) {
        if (isClosing) return@LaunchedEffect
        viewModel.setPollingInterval(1_500L)
        while (isActive) {
            viewModel.refreshRunningWindows()
            delay(viewModel.pollingIntervalMs)
        }
    }

    val openTargets = remember(runningWindows) {
        runningWindows.mapTo(HashSet()) { windowKey(it.appInfo) }
    }

    SidebarPanelOverlay(
        transitionState = transitionState,
        apps = apps,
        runningWindows = runningWindows,
        openTargets = openTargets,
        allAppInfo = viewModel.allAppActivity,
        appearance = appearance,
        side = side,
        onLaunchApp = launchApp,
        onPinApp = viewModel::pinApp,
        onUnpinApp = viewModel::unpinApp,
        onAppInfo = viewModel::openAppInfo,
        onBringWindowToFront = { window ->
            viewModel.bringRunningWindowToFront(window)
            startAnimatedClose()
        },
        onMinimizeWindow = viewModel::minimizeRunningWindow,
        onCloseWindow = viewModel::closeRunningWindow,
        onCloseAllWindows = viewModel::closeAllRunningWindows,
        onOpenAllApps = { launchApp(viewModel.allAppActivity) },
        onOpenSettings = {
            viewModel.openSidebarSettings()
            startAnimatedClose()
        },
    )
}

@Composable
internal fun SidebarPanelOverlay(
    transitionState: MutableTransitionState<Boolean>,
    apps: SidebarApps,
    runningWindows: List<RunningWindow>,
    openTargets: Set<String>,
    allAppInfo: AppInfo,
    appearance: SidebarAppearance,
    side: Int,
    onLaunchApp: (AppInfo) -> Unit,
    onPinApp: (AppInfo) -> Unit,
    onUnpinApp: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    onBringWindowToFront: (RunningWindow) -> Unit,
    onMinimizeWindow: (RunningWindow) -> Unit,
    onCloseWindow: (RunningWindow) -> Unit,
    onCloseAllWindows: () -> Unit,
    onOpenAllApps: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val config = LocalConfiguration.current
    val cellWidth = maxOf(appearance.iconSize + appearance.iconPadding * 2, 68)
    val gridWidth = (cellWidth * appearance.columnCount +
        appearance.columnSpacing * (appearance.columnCount - 1) + 24).dp
    // Icons-only strip; widen only so running-window actions fit without labels.
    val panelWidth = if (runningWindows.isNotEmpty()) {
        gridWidth.coerceAtLeast(168.dp)
    } else {
        gridWidth
    }
    // Shorter panels for 1-2 columns (the list gets very long); 3 columns unchanged.
    // The panel stays centered vertically (Alignment.CenterStart/CenterEnd below).
    val maxPanelHeight = (config.screenHeightDp * when (appearance.columnCount) {
        1 -> 0.52f
        2 -> 0.62f
        else -> 0.72f
    }).dp

    Box {
        AnimatedVisibility(
            visibleState = transitionState,
            modifier = Modifier.align(if (side >= 0) Alignment.CenterEnd else Alignment.CenterStart),
            enter = slideInHorizontally(
                animationSpec = tween(240, easing = FastOutSlowInEasing),
                initialOffsetX = { fullWidth -> if (side >= 0) fullWidth else -fullWidth },
            ) + fadeIn(tween(180)),
            exit = slideOutHorizontally(
                animationSpec = tween(200, easing = FastOutSlowInEasing),
                targetOffsetX = { fullWidth -> if (side >= 0) fullWidth else -fullWidth },
            ) + fadeOut(tween(160)),
        ) {
            val panelShape = RoundedCornerShape(appearance.cornerRadius.dp)
            // Avoid shadow bleed through translucent surfaces by only elevating near-opaque panels.
            val effectiveElevation =
                if (appearance.backgroundTransparency >= 0.85f) 8.dp else 0.dp

            Surface(
                shape = panelShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                    alpha = appearance.backgroundTransparency.coerceIn(0.1f, 1f),
                ),
                tonalElevation = 4.dp,
                shadowElevation = effectiveElevation,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(
                        alpha = 0.55f,
                    ),
                ),
                modifier = Modifier
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .requiredWidth(panelWidth)
                    .heightIn(max = maxPanelHeight)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.padding(vertical = 10.dp)) {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        if (runningWindows.isNotEmpty()) {
                            RunningWindowsSection(
                                windows = runningWindows,
                                compactHeader = panelWidth < 210.dp,
                                onBringToFront = onBringWindowToFront,
                                onMinimize = onMinimizeWindow,
                                onClose = onCloseWindow,
                                onCloseAll = onCloseAllWindows,
                            )
                            PanelDivider()
                        }

                        if (apps.pinned.isNotEmpty()) {
                            AppGrid(
                                apps = apps.pinned,
                                pinned = true,
                                openTargets = openTargets,
                                appearance = appearance,
                                onLaunch = onLaunchApp,
                                onPin = onPinApp,
                                onUnpin = onUnpinApp,
                                onAppInfo = onAppInfo,
                            )
                        }

                        if (apps.suggested.isNotEmpty()) {
                            PanelDivider()
                            AppGrid(
                                apps = apps.suggested,
                                pinned = false,
                                openTargets = openTargets,
                                appearance = appearance,
                                onLaunch = onLaunchApp,
                                onPin = onPinApp,
                                onUnpin = onUnpinApp,
                                onAppInfo = onAppInfo,
                            )
                        }
                    }

                    PanelDivider()

                    SidebarFooter(
                        allAppInfo = allAppInfo,
                        onOpenAllApps = onOpenAllApps,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

@Composable
private fun RunningWindowsSection(
    windows: List<RunningWindow>,
    compactHeader: Boolean,
    onBringToFront: (RunningWindow) -> Unit,
    onMinimize: (RunningWindow) -> Unit,
    onClose: (RunningWindow) -> Unit,
    onCloseAll: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 6.dp, bottom = 4.dp),
    ) {
        Text(
            text = stringResource(R.string.sidebar_section_open_windows_count, windows.size),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!compactHeader && windows.size > 1) {
            TextButton(
                onClick = onCloseAll,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.height(28.dp),
            ) {
                Text(
                    text = stringResource(R.string.sidebar_close_all_windows),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
    }

    windows.forEach { window ->
        RunningWindowRow(
            window = window,
            onBringToFront = { onBringToFront(window) },
            onMinimize = { onMinimize(window) },
            onClose = { onClose(window) },
        )
    }
}

@Composable
private fun SidebarFooter(
    allAppInfo: AppInfo,
    onOpenAllApps: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val tileShape = RoundedCornerShape(14.dp)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
    ) {
        Surface(
            shape = tileShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(tileShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.sidebar_all_apps),
                    onClick = onOpenAllApps,
                ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                val icon = allAppInfo.icon
                if (icon != null) {
                    Image(
                        painter = rememberDrawablePainter(icon),
                        contentDescription = stringResource(R.string.sidebar_all_apps),
                        modifier = Modifier.size(22.dp),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_all),
                        contentDescription = stringResource(R.string.sidebar_all_apps),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        Surface(
            shape = tileShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(tileShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.sidebar_open_settings),
                    onClick = onOpenSettings,
                ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = stringResource(R.string.sidebar_open_settings),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun RunningWindowRow(
    window: RunningWindow,
    onBringToFront: () -> Unit,
    onMinimize: () -> Unit,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(shape)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f),
                shape = shape,
            )
            .clickable(onClick = onBringToFront)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        window.appInfo.icon?.let { icon ->
            Image(
                painter = rememberDrawablePainter(icon),
                contentDescription = window.appInfo.label,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        IconButton(
            onClick = if (window.isMinimized) onBringToFront else onMinimize,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (window.isMinimized) R.drawable.ic_restore_window
                    else R.drawable.ic_minimize_window
                ),
                contentDescription = stringResource(
                    if (window.isMinimized) R.string.sidebar_restore_window
                    else R.string.sidebar_minimize_window
                ),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.sidebar_close_window),
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AppGrid(
    apps: List<AppInfo>,
    pinned: Boolean,
    openTargets: Set<String>,
    appearance: SidebarAppearance,
    onLaunch: (AppInfo) -> Unit,
    onPin: (AppInfo) -> Unit,
    onUnpin: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = 6.dp)) {
        apps.chunked(appearance.columnCount).forEach { rowApps ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(appearance.columnSpacing.dp),
            ) {
                rowApps.forEach { app ->
                    AppEntry(
                        app = app,
                        pinned = pinned,
                        isRunning = windowKey(app) in openTargets,
                        iconSize = appearance.iconSize,
                        iconPadding = appearance.iconPadding,
                        onLaunch = onLaunch,
                        onPin = onPin,
                        onUnpin = onUnpin,
                        onAppInfo = onAppInfo,
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(appearance.columnCount - rowApps.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppEntry(
    app: AppInfo,
    pinned: Boolean,
    isRunning: Boolean,
    iconSize: Int,
    iconPadding: Int,
    onLaunch: (AppInfo) -> Unit,
    onPin: (AppInfo) -> Unit,
    onUnpin: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val itemShape = RoundedCornerShape(14.dp)

    // Icons only: the app label is kept as content description for accessibility.
    val loadedIcon = rememberAppIcon(app.packageName, app.userId)
    val icon = app.icon ?: loadedIcon

    Box(modifier = modifier) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clip(itemShape)
                .combinedClickable(
                    onClick = { onLaunch(app) },
                    onLongClick = { menuExpanded = true },
                )
                .padding(horizontal = 4.dp, vertical = iconPadding.dp),
        ) {
            Box {
                icon?.let { drawable ->
                    Image(
                        painter = rememberDrawablePainter(drawable),
                        contentDescription = app.label,
                        modifier = Modifier.size(iconSize.dp),
                    )
                }
                if (isRunning) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (pinned) R.string.sidebar_menu_unpin else R.string.sidebar_menu_pin
                        )
                    )
                },
                onClick = {
                    menuExpanded = false
                    if (pinned) onUnpin(app) else onPin(app)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sidebar_menu_app_info)) },
                onClick = {
                    menuExpanded = false
                    onAppInfo(app)
                },
            )
        }
    }
}

private fun windowKey(app: AppInfo): String =
    "${app.packageName}/${app.activityName}/${app.userId}"

internal data class SidebarAppearance(
    val columnCount: Int,
    val iconSize: Int,
    val iconPadding: Int,
    val columnSpacing: Int,
    val cornerRadius: Float,
    val backgroundTransparency: Float,
)

private val APPEARANCE_KEYS = setOf(
    SidebarService.SIDEBAR_COLUMNS,
    SidebarService.SIDEBAR_ICON_SIZE,
    SidebarService.SIDEBAR_ICON_PADDING,
    SidebarService.SIDEBAR_COLUMN_SPACING,
    SidebarService.SIDEBAR_CORNER_RADIUS,
    SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY,
)

private fun readAppearance(prefs: SharedPreferences) = SidebarAppearance(
    columnCount = prefs.getInt(SidebarService.SIDEBAR_COLUMNS, 1).coerceIn(1, 3),
    iconSize = prefs.getInt(SidebarService.SIDEBAR_ICON_SIZE, 40),
    iconPadding = prefs.getInt(SidebarService.SIDEBAR_ICON_PADDING, 7),
    columnSpacing = prefs.getInt(SidebarService.SIDEBAR_COLUMN_SPACING, 4),
    cornerRadius = prefs.getFloat(SidebarService.SIDEBAR_CORNER_RADIUS, 24f),
    backgroundTransparency = prefs.getFloat(SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY, 0.8f),
)

@Composable
private fun rememberSidebarAppearance(prefs: SharedPreferences): SidebarAppearance {
    var appearance by remember { mutableStateOf(readAppearance(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key in APPEARANCE_KEYS) appearance = readAppearance(prefs)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return appearance
}

@Composable
private fun rememberSidebarSide(prefs: SharedPreferences): Int {
    var side by remember { mutableIntStateOf(prefs.getInt(SidebarService.SIDELINE_POSITION_X, 1)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SidebarService.SIDELINE_POSITION_X) {
                side = prefs.getInt(SidebarService.SIDELINE_POSITION_X, 1)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return side
}
