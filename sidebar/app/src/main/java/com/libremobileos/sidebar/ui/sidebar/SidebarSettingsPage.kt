package com.libremobileos.sidebar.ui.sidebar

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.android.settingslib.spa.widget.ui.Category
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.bean.SidebarAppInfo
import com.libremobileos.sidebar.service.SidebarMonitorService
import com.libremobileos.sidebar.ui.sidebar.SidebarSettingsViewModel.Companion.FREEFORM_BUTTON_MODE
import com.libremobileos.sidebar.ui.sidebar.SidebarSettingsViewModel.Companion.FREEFORM_GESTURE_MODE

@Composable
fun SidebarSettingsPage(viewModel: SidebarSettingsViewModel) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val mainChecked = rememberSaveable { mutableStateOf(viewModel.getSidebarEnabled()) }

    androidx.compose.runtime.CompositionLocalProvider(navController.localNavController()) {
        SettingsScaffold(
            title = stringResource(R.string.sidebar_label),
            // This activity is launched as a top-level Settings entry.  On large screens Android
            // 17 embeds it beside the Settings homepage, where the homepage already provides
            // navigation.  Treat it as a first-layer page so SettingsLib does not add a redundant
            // back button.  The customization activity remains a child page and keeps its back
            // affordance.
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
            Column(modifier = Modifier.padding(paddingValues)) {
                MainSwitchPreference(object : SwitchPreferenceModel {
                    override val title = stringResource(R.string.enable_sideline)
                    override val checked = { mainChecked.value }
                    override val changeable = { viewModel.isEnabled }
                    override val onCheckedChange: (Boolean) -> Unit = {
                        mainChecked.value = it
                        viewModel.setSidebarEnabled(it)
                        val sidebarIntent = Intent(context, com.libremobileos.sidebar.service.SidebarService::class.java)
                        val monitorIntent = Intent(context, SidebarMonitorService::class.java)
                        val autoEnableEnabled = viewModel.getAutoEnableSelectedAppsEnabled()
                        if (it || autoEnableEnabled) {
                            context.startService(sidebarIntent)
                        }
                        if (it || autoEnableEnabled) {
                            context.startService(monitorIntent)
                        } else {
                            context.stopService(monitorIntent)
                        }
                    }
                })

                val autoEnableChecked = remember { mutableStateOf(viewModel.getAutoEnableSelectedAppsEnabled()) }
                val autoEnableSummary = stringResource(R.string.sidebar_auto_enable_selected_apps_summary)
                SwitchPreference(
                    model = object : SwitchPreferenceModel {
                        override val title = stringResource(R.string.sidebar_auto_enable_selected_apps)
                        override val summary = { autoEnableSummary }
                        override val checked = { autoEnableChecked.value }
                        override val changeable = { viewModel.isEnabled }
                        override val onCheckedChange: (Boolean) -> Unit = {
                            autoEnableChecked.value = it
                            viewModel.setAutoEnableSelectedAppsEnabled(it)
                            val sidebarIntent = Intent(context, com.libremobileos.sidebar.service.SidebarService::class.java)
                            val monitorIntent = Intent(context, SidebarMonitorService::class.java)
                            if (it || mainChecked.value) {
                                context.startService(sidebarIntent)
                                context.startService(monitorIntent)
                            } else {
                                context.stopService(monitorIntent)
                            }
                        }
                    }
                )

                FreeformControlModePreference(
                    mode = viewModel.getFreeformControlMode(),
                    onModeChange = viewModel::setFreeformControlMode
                )

                if (autoEnableChecked.value) {
                    val perAppConfigSummary = stringResource(R.string.sidebar_per_app_config_summary)
                    Preference(
                        model = object : PreferenceModel {
                            override val title = stringResource(R.string.sidebar_per_app_config)
                            override val summary = { perAppConfigSummary }
                            override val onClick = {
                                val intent = Intent(context, SidebarPerAppConfigActivity::class.java)
                                context.startActivity(intent)
                            }
                        }
                    )
                }

                if (mainChecked.value) {
                    SidebarSettingSwitch(
                        title = stringResource(R.string.sidebar_predicted_apps),
                        summary = stringResource(R.string.sidebar_predicted_apps_summary),
                        isChecked = viewModel.getPredictedAppsEnabled(),
                        onCheckedChange = viewModel::setPredictedAppsEnabled,
                    )
                    SidebarAppList(viewModel)
                }
            }
        }
    }
}

@Composable
fun SidebarAppList(viewModel: SidebarSettingsViewModel) {
    val sidebarApps by viewModel.appListFlow.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    val filteredApps = if (query.isBlank()) {
        sidebarApps
    } else {
        sidebarApps.filter { it.label.contains(query, ignoreCase = true) }
    }
    Category(title = stringResource(R.string.sidebar_app_setting_label)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text(stringResource(R.string.sidebar_search_apps)) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyColumn {
            items(
                items = filteredApps,
                key = { "${it.packageName}/${it.activityName}/${it.userId}" },
            ) { appInfo ->
                SidebarAppListItem(appInfo) { isChecked ->
                    if (isChecked) viewModel.addSidebarApp(appInfo)
                    else viewModel.deleteSidebarApp(appInfo)
                }
            }
        }
    }
}

@Composable
fun SidebarAppListItem(appInfo: SidebarAppInfo, onCheckedChange: (Boolean) -> Unit) {
    val appChecked = rememberSaveable { mutableStateOf(appInfo.isSidebarApp) }
    SwitchPreference(model = object : SwitchPreferenceModel {
        override val title = appInfo.label
        override val icon = @Composable {
            Image(
                painter = rememberDrawablePainter(appInfo.icon),
                contentDescription = appInfo.label,
                modifier = Modifier.size(SettingsDimension.appIconItemSize),
            )
        }
        override val checked = { appChecked.value }
        override val onCheckedChange: (Boolean) -> Unit = {
            appChecked.value = it
            onCheckedChange(it)
        }
    })
}

@Composable
fun SidebarSettingSwitch(
    title: String,
    summary: String?,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val checked = rememberSaveable { mutableStateOf(isChecked) }
    SwitchPreference(model = object : SwitchPreferenceModel {
        override val title = title
        override val summary = { summary.orEmpty() }
        override val checked = { checked.value }
        override val onCheckedChange: (Boolean) -> Unit = {
            checked.value = it
            onCheckedChange(it)
        }
    })
}

@Composable
fun FreeformControlModePreference(
    mode: String,
    onModeChange: (String) -> Unit
) {
    var selectedMode by rememberSaveable { mutableStateOf(mode) }
    var showDialog by remember { mutableStateOf(false) }
    val title = stringResource(R.string.sidebar_freeform_control_mode)
    val gestureLabel = stringResource(R.string.sidebar_freeform_control_gesture)
    val buttonLabel = stringResource(R.string.sidebar_freeform_control_button)
    val options = listOf(
        FREEFORM_GESTURE_MODE to gestureLabel,
        FREEFORM_BUTTON_MODE to buttonLabel
    )

    Preference(object : PreferenceModel {
        override val title = title
        override val summary = { options.firstOrNull { it.first == selectedMode }?.second.orEmpty() }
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
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedMode = value
                                    onModeChange(value)
                                    showDialog = false
                                }
                                .padding(vertical = 8.dp)
                        ) {
                            RadioButton(
                                selected = selectedMode == value,
                                onClick = {
                                    selectedMode = value
                                    onModeChange(value)
                                    showDialog = false
                                }
                            )
                            Text(
                                text = label,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        )
    }
}
