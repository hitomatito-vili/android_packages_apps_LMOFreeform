package com.libremobileos.sidebar.service

import android.content.SharedPreferences
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.framework.compose.rememberDrawablePainter
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.bean.AppInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen overlay: a tappable scrim plus the sidebar panel aligned to the configured edge.
 */
@Composable
fun SidebarComposeView(
    viewModel: ServiceViewModel,
    launchApp: (AppInfo) -> Unit,
    closeSidebar: () -> Unit,
) {
    val context = LocalContext.current
    val sharedPrefs = remember {
        context.getSharedPreferences(SidebarApplication.CONFIG, android.content.Context.MODE_PRIVATE)
    }
    val appearance = rememberSidebarAppearance(sharedPrefs)
    val side = rememberSidebarSide(sharedPrefs)
    val apps by viewModel.sidebarAppsFlow.collectAsState()
    val runningWindows by viewModel.runningWindowsFlow.collectAsState()

    val cellWidth = maxOf(appearance.iconSize + appearance.iconPadding * 2, 64)
    val collapsedWidth = 72.dp
    val expandedWidth = if (appearance.columnCount == 1) {
        240.dp
    } else {
        (cellWidth * appearance.columnCount +
            appearance.columnSpacing * (appearance.columnCount - 1) + 24).dp
    }
    val maxPanelHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp

    var isExpanded by remember { mutableStateOf(false) }
    var panelVisible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Animate in on mount (HyperOS-style slide from edge).
    LaunchedEffect(Unit) {
        panelVisible = true
    }

    // Refresh open windows only while the expanded panel is visible.
    LaunchedEffect(isExpanded) {
        if (!isExpanded) return@LaunchedEffect
        viewModel.setPollingInterval(2_000L)
        while (true) {
            viewModel.refreshRunningWindows()
            delay(viewModel.pollingIntervalMs)
        }
    }

    val animatedClose: () -> Unit = {
        scope.launch {
            panelVisible = false
            delay(220)
            closeSidebar()
        }
    }

    // Panel deslizante desde el borde (estilo HyperOS). Sin ventana/scrim a pantalla completa.
    AnimatedVisibility(
        visible = panelVisible,
        enter = slideInHorizontally(
            animationSpec = tween(250, easing = FastOutSlowInEasing),
            initialOffsetX = { fullWidth -> if (side > 0) fullWidth else -fullWidth },
        ) + fadeIn(tween(200)),
        exit = slideOutHorizontally(
            animationSpec = tween(220, easing = FastOutSlowInEasing),
            targetOffsetX = { fullWidth -> if (side > 0) fullWidth else -fullWidth },
        ) + fadeOut(tween(180)),
    ) {
            val panelShape = RoundedCornerShape(appearance.cornerRadius.dp)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(
                        alpha = appearance.backgroundTransparency
                    )
                ),
                shape = panelShape,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .requiredWidth(if (isExpanded) expandedWidth else collapsedWidth)
                    .heightIn(max = maxPanelHeight)
                    .animateContentSize(
                        animationSpec = tween(200, easing = FastOutSlowInEasing)
                    )
                    .then(
                        if (appearance.showShadow) {
                            Modifier.shadow(6.dp, panelShape)
                        } else {
                            Modifier
                        }
                    )
                    // Consume taps on the panel itself so they never reach the scrim.
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp)
                ) {
                    // Header: título (expandido) o botón expandir (colapsado) + cerrar.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)
                    ) {
                        if (!isExpanded) {
                            // Colapsado: un solo botón para expandir (el scrim cierra).
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                IconButton(
                                    onClick = {
                                        scope.launch { isExpanded = true }
                                    },
                                ) {
                                    Icon(
                                        imageVector = if (side > 0)
                                            Icons.AutoMirrored.Filled.ArrowBack
                                        else
                                            Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = stringResource(R.string.sidebar_menu_expand),
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.sidebar_label),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    scope.launch { isExpanded = false }
                                },
                            ) {
                                Icon(
                                    imageVector = if (side > 0)
                                        Icons.AutoMirrored.Filled.ArrowForward
                                    else
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.sidebar_menu_collapse),
                                )
                            }
                            IconButton(onClick = animatedClose) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.sidebar_close),
                                )
                            }
                        }
                    }

                    if (isExpanded) {
                        if (runningWindows.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.sidebar_section_open_windows_count,
                                        runningWindows.size
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                if (runningWindows.size > 1) {
                                    Text(
                                        text = stringResource(R.string.sidebar_close_all_windows),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clickable { viewModel.closeAllRunningWindows() }
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            runningWindows.forEach { window ->
                                RunningWindowRow(
                                    window = window,
                                    onBringToFront = {
                                        viewModel.bringRunningWindowToFront(window)
                                        animatedClose()
                                    },
                                    onMinimize = { viewModel.minimizeRunningWindow(window) },
                                    onClose = { viewModel.closeRunningWindow(window) },
                                )
                            }
                        }

                        SectionHeader(stringResource(R.string.sidebar_section_pinned))
                        if (apps.pinned.isEmpty()) {
                            Text(
                                text = stringResource(R.string.sidebar_empty_pinned),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        } else {
                            AppGrid(
                                apps = apps.pinned,
                                pinned = true,
                                appearance = appearance,
                                onLaunch = launchApp,
                                onPin = viewModel::pinApp,
                                onUnpin = viewModel::unpinApp,
                                onAppInfo = viewModel::openAppInfo,
                            )
                        }

                        if (apps.suggested.isNotEmpty()) {
                            SectionHeader(stringResource(R.string.sidebar_section_suggested))
                            AppGrid(
                                apps = apps.suggested,
                                pinned = false,
                                appearance = appearance,
                                onLaunch = launchApp,
                                onPin = viewModel::pinApp,
                                onUnpin = viewModel::unpinApp,
                                onAppInfo = viewModel::openAppInfo,
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        ActionRow(
                            label = stringResource(R.string.sidebar_all_apps),
                            onClick = { launchApp(viewModel.allAppActivity) },
                        ) {
                            Image(
                                painter = rememberDrawablePainter(viewModel.allAppActivity.icon),
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        ActionRow(
                            label = stringResource(R.string.sidebar_open_settings),
                            onClick = {
                                viewModel.openSidebarSettings()
                                animatedClose()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    } else {
                        // Colapsado: solo íconos de las apps fijadas, sin etiquetas.
                        if (apps.pinned.isNotEmpty()) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                apps.pinned.forEach { app ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .combinedClickable(
                                                onClick = { launchApp(app) },
                                                onLongClick = { },
                                            )
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = rememberDrawablePainter(app.icon),
                                            contentDescription = app.label,
                                            modifier = Modifier.size(36.dp),
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { launchApp(viewModel.allAppActivity) }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = rememberDrawablePainter(viewModel.allAppActivity.icon),
                                        contentDescription = stringResource(R.string.sidebar_all_apps),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.openSidebarSettings()
                                            animatedClose()
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = stringResource(R.string.sidebar_open_settings),
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { launchApp(viewModel.allAppActivity) }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = rememberDrawablePainter(viewModel.allAppActivity.icon),
                                        contentDescription = stringResource(R.string.sidebar_all_apps),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = stringResource(R.string.sidebar_open_settings),
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clickable {
                                                viewModel.openSidebarSettings()
                                                animatedClose()
                                            },
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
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
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .clip(shape)
            .background(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f),
                shape = shape,
            )
            .clickable(onClick = onBringToFront)
            .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp)
    ) {
        Image(
            painter = rememberDrawablePainter(window.appInfo.icon),
            contentDescription = window.appInfo.label,
            modifier = Modifier.size(32.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = window.appInfo.label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    if (window.isMinimized) R.string.sidebar_window_minimized
                    else R.string.sidebar_window_floating
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (window.isMinimized)
                    MaterialTheme.colorScheme.onSurfaceVariant
                else
                    MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        // Minimized windows: primary action is restore (bring to front). Floating: minimize.
        IconButton(
            onClick = if (window.isMinimized) onBringToFront else onMinimize,
            modifier = Modifier.size(36.dp),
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
        IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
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
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
    )
}

@Composable
private fun ActionRow(
    label: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        icon()
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AppGrid(
    apps: List<AppInfo>,
    pinned: Boolean,
    appearance: SidebarAppearance,
    onLaunch: (AppInfo) -> Unit,
    onPin: (AppInfo) -> Unit,
    onUnpin: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
) {
    Column {
        apps.chunked(appearance.columnCount).forEach { rowApps ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(appearance.columnSpacing.dp),
            ) {
                rowApps.forEach { app ->
                    AppEntry(
                        app = app,
                        pinned = pinned,
                        compact = appearance.columnCount > 1,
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
    compact: Boolean,
    iconSize: Int,
    iconPadding: Int,
    onLaunch: (AppInfo) -> Unit,
    onPin: (AppInfo) -> Unit,
    onUnpin: (AppInfo) -> Unit,
    onAppInfo: (AppInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        if (compact) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onLaunch(app) },
                        onLongClick = { menuExpanded = true },
                    )
                    .padding(iconPadding.dp)
            ) {
                Image(
                    painter = rememberDrawablePainter(app.icon),
                    contentDescription = app.label,
                    modifier = Modifier.size(iconSize.dp),
                )
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onLaunch(app) },
                        onLongClick = { menuExpanded = true },
                    )
                    .padding(horizontal = 16.dp, vertical = iconPadding.dp)
            ) {
                Image(
                    painter = rememberDrawablePainter(app.icon),
                    contentDescription = app.label,
                    modifier = Modifier.size(iconSize.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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

private data class SidebarAppearance(
    val columnCount: Int,
    val iconSize: Int,
    val iconPadding: Int,
    val columnSpacing: Int,
    val cornerRadius: Float,
    val backgroundTransparency: Float,
    val showShadow: Boolean,
)

private val APPEARANCE_KEYS = setOf(
    SidebarService.SIDEBAR_COLUMNS,
    SidebarService.SIDEBAR_ICON_SIZE,
    SidebarService.SIDEBAR_ICON_PADDING,
    SidebarService.SIDEBAR_COLUMN_SPACING,
    SidebarService.SIDEBAR_CORNER_RADIUS,
    SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY,
    SidebarService.SIDEBAR_SHOW_SHADOW,
)

private fun readAppearance(prefs: SharedPreferences) = SidebarAppearance(
    columnCount = prefs.getInt(SidebarService.SIDEBAR_COLUMNS, 1).coerceIn(1, 3),
    iconSize = prefs.getInt(SidebarService.SIDEBAR_ICON_SIZE, 40),
    iconPadding = prefs.getInt(SidebarService.SIDEBAR_ICON_PADDING, 7),
    columnSpacing = prefs.getInt(SidebarService.SIDEBAR_COLUMN_SPACING, 4),
    cornerRadius = prefs.getFloat(SidebarService.SIDEBAR_CORNER_RADIUS, 24f),
    backgroundTransparency = prefs.getFloat(SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY, 0.8f),
    showShadow = prefs.getBoolean(SidebarService.SIDEBAR_SHOW_SHADOW, true),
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
