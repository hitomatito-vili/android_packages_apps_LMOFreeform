package com.libremobileos.sidebar.ui.sidebar

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.android.settingslib.spa.framework.compose.localNavController
import com.android.settingslib.spa.framework.compose.rememberDrawablePainter
import com.android.settingslib.spa.framework.theme.SettingsDimension
import com.android.settingslib.spa.widget.preference.MainSwitchPreference
import com.android.settingslib.spa.widget.preference.Preference
import com.android.settingslib.spa.widget.preference.PreferenceModel
import com.android.settingslib.spa.widget.preference.SwitchPreference
import com.android.settingslib.spa.widget.preference.SwitchPreferenceModel
import com.android.settingslib.spa.widget.scaffold.SettingsScaffold
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.bean.SidebarAppInfo
import com.libremobileos.sidebar.service.SidebarMonitorService
import com.libremobileos.sidebar.service.SidebarService
import com.libremobileos.sidebar.ui.sidebar.SidebarSettingsViewModel.Companion.FREEFORM_BUTTON_MODE
import com.libremobileos.sidebar.ui.sidebar.SidebarSettingsViewModel.Companion.FREEFORM_GESTURE_MODE
import com.libremobileos.sidebar.utils.rememberAppIcon

@Composable
fun SidebarSettingsPage(viewModel: SidebarSettingsViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val mainChecked = rememberSaveable { mutableStateOf(viewModel.getSidebarEnabled()) }
    val autoEnableChecked = rememberSaveable { mutableStateOf(viewModel.getAutoEnableSelectedAppsEnabled()) }
    val predictedChecked = rememberSaveable { mutableStateOf(viewModel.getPredictedAppsEnabled()) }
    var freeformMode by rememberSaveable { mutableStateOf(viewModel.getFreeformControlMode()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val sidebarApps by viewModel.appListFlow.collectAsState()
    val filteredApps = remember(sidebarApps, searchQuery) {
        if (searchQuery.isBlank()) {
            sidebarApps
        } else {
            sidebarApps.filter {
                it.label.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
            }
        }
    }

    val syncServices = { sidebarOn: Boolean, autoOn: Boolean ->
        val sidebarIntent = Intent(context, SidebarService::class.java)
        val monitorIntent = Intent(context, SidebarMonitorService::class.java)
        if (sidebarOn || autoOn) {
            context.startService(sidebarIntent)
            context.startService(monitorIntent)
        } else {
            context.stopService(monitorIntent)
        }
    }

    val autoEnableSummary = stringResource(R.string.sidebar_auto_enable_selected_apps_summary)
    val perAppConfigSummary = stringResource(R.string.sidebar_per_app_config_summary)
    val predictedSummary = stringResource(R.string.sidebar_predicted_apps_summary)

    androidx.compose.runtime.CompositionLocalProvider(navController.localNavController()) {
        SettingsScaffold(
            title = stringResource(R.string.sidebar_label),
            isFirstLayerPageWhenEmbedded = true,
            actions = {
                IconButton(onClick = {
                    context.startActivity(Intent(context, SidebarCustomizationActivity::class.java))
                }) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = stringResource(R.string.sidebar_customization_title),
                    )
                }
            },
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
            ) {
                item(key = "main_switch") {
                    MainSwitchPreference(object : SwitchPreferenceModel {
                        override val title = stringResource(R.string.enable_sideline)
                        override val checked = { mainChecked.value }
                        override val changeable = { viewModel.isEnabled }
                        override val onCheckedChange: (Boolean) -> Unit = { enabled ->
                            mainChecked.value = enabled
                            viewModel.setSidebarEnabled(enabled)
                            syncServices(enabled, autoEnableChecked.value)
                        }
                    })
                }

                item(key = "auto_enable") {
                    SwitchPreference(
                        model = object : SwitchPreferenceModel {
                            override val title = stringResource(R.string.sidebar_auto_enable_selected_apps)
                            override val summary = { autoEnableSummary }
                            override val checked = { autoEnableChecked.value }
                            override val changeable = { viewModel.isEnabled }
                            override val onCheckedChange: (Boolean) -> Unit = { enabled ->
                                autoEnableChecked.value = enabled
                                viewModel.setAutoEnableSelectedAppsEnabled(enabled)
                                syncServices(mainChecked.value, enabled)
                            }
                        }
                    )
                }

                item(key = "control_mode") {
                    FreeformControlModePreference(
                        mode = freeformMode,
                        onModeChange = { mode ->
                            freeformMode = mode
                            viewModel.setFreeformControlMode(mode)
                        },
                    )
                }

                if (autoEnableChecked.value) {
                    item(key = "per_app_config") {
                        Preference(
                            model = object : PreferenceModel {
                                override val title = stringResource(R.string.sidebar_per_app_config)
                                override val summary = { perAppConfigSummary }
                                override val onClick = {
                                    context.startActivity(
                                        Intent(context, SidebarPerAppConfigActivity::class.java)
                                    )
                                }
                            }
                        )
                    }
                }

                if (mainChecked.value) {
                    item(key = "predicted_apps") {
                        SwitchPreference(model = object : SwitchPreferenceModel {
                            override val title = stringResource(R.string.sidebar_predicted_apps)
                            override val summary = { predictedSummary }
                            override val checked = { predictedChecked.value }
                            override val onCheckedChange: (Boolean) -> Unit = { enabled ->
                                predictedChecked.value = enabled
                                viewModel.setPredictedAppsEnabled(enabled)
                            }
                        })
                    }

                    item(key = "apps_header") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.sidebar_app_setting_label),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 16.dp,
                                    bottom = 8.dp,
                                ),
                            )
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                label = { Text(stringResource(R.string.sidebar_search_apps)) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = stringResource(R.string.sidebar_search_apps),
                                    )
                                },
                                trailingIcon = if (searchQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(
                                                Icons.Default.Clear,
                                                contentDescription = stringResource(R.string.sidebar_clear_search),
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                    }

                    if (filteredApps.isEmpty() && sidebarApps.isNotEmpty()) {
                        item(key = "empty_search") {
                            Text(
                                text = stringResource(R.string.sidebar_empty_search),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                            )
                        }
                    } else {
                        items(
                            items = filteredApps,
                            key = { "${it.packageName}/${it.activityName}/${it.userId}" },
                        ) { appInfo ->
                            SidebarAppListItem(
                                appInfo = appInfo,
                                onCheckedChange = { isChecked ->
                                    if (isChecked) viewModel.addSidebarApp(appInfo)
                                    else viewModel.deleteSidebarApp(appInfo)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SidebarAppListItem(appInfo: SidebarAppInfo, onCheckedChange: (Boolean) -> Unit) {
    val icon = rememberAppIcon(appInfo.packageName, appInfo.userId)
    SwitchPreference(model = object : SwitchPreferenceModel {
        override val title = appInfo.label
        override val icon = @Composable {
            Image(
                painter = rememberDrawablePainter(icon),
                contentDescription = appInfo.label,
                modifier = Modifier.size(SettingsDimension.appIconItemSize),
            )
        }
        override val checked = { appInfo.isSidebarApp }
        override val onCheckedChange = onCheckedChange
    })
}

@Composable
fun FreeformControlModePreference(
    mode: String,
    onModeChange: (String) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    val title = stringResource(R.string.sidebar_freeform_control_mode)
    val gestureLabel = stringResource(R.string.sidebar_freeform_control_gesture)
    val buttonLabel = stringResource(R.string.sidebar_freeform_control_button)
    val options = listOf(
        FREEFORM_GESTURE_MODE to gestureLabel,
        FREEFORM_BUTTON_MODE to buttonLabel,
    )

    Preference(object : PreferenceModel {
        override val title = title
        override val summary = { options.firstOrNull { it.first == mode }?.second.orEmpty() }
        override val onClick = { showDialog = true }
    })

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(text = stringResource(android.R.string.ok))
                }
            },
            title = { Text(text = title) },
            text = {
                Column {
                    options.forEach { (value, label) ->
                        androidx.compose.foundation.layout.Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onModeChange(value)
                                    showDialog = false
                                }
                                .padding(vertical = 8.dp),
                        ) {
                            RadioButton(
                                selected = mode == value,
                                onClick = {
                                    onModeChange(value)
                                    showDialog = false
                                },
                            )
                            Text(
                                text = label,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            },
        )
    }
}
