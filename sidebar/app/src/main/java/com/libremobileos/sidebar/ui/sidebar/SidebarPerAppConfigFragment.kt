/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-FileCopyrightText: 2026 kenway214
 * SPDX-License-Identifier: Apache-2.0
 */

package com.libremobileos.sidebar.ui.sidebar

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.framework.compose.LocalNavController
import com.android.settingslib.spa.framework.compose.NavControllerWrapper
import com.android.settingslib.spa.framework.compose.rememberDrawablePainter
import com.android.settingslib.spa.widget.scaffold.SettingsScaffold
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.app.SidebarApplication
import com.libremobileos.sidebar.utils.rememberAppIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

object SidebarPerAppConfigFragment {
    const val PREF_AUTO_APPS = "sidebar_auto_apps"
}

@Composable
fun SidebarPerAppConfigContent(onBack: () -> Unit = {}) {
    SidebarPerAppConfigScreen(onBack = onBack)
}

@Composable
fun SidebarPerAppConfigScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val sharedPrefs = remember {
        context.getSharedPreferences(SidebarApplication.CONFIG, Context.MODE_PRIVATE)
    }

    var apps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedPackages by remember {
        mutableStateOf(
            sharedPrefs.getStringSet(SidebarPerAppConfigFragment.PREF_AUTO_APPS, emptySet())
                ?.toSet()
                ?: emptySet()
        )
    }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            loadLaunchableApps(context)
        }
    }

    val filteredApps = remember(apps, searchQuery) {
        if (searchQuery.isBlank()) {
            apps
        } else {
            apps.filter { app ->
                app.label.contains(searchQuery, ignoreCase = true) ||
                    app.packageName.contains(searchQuery, ignoreCase = true)
            }
        }
    }

    CompositionLocalProvider(LocalNavController provides remember {
        object : NavControllerWrapper {
            override fun navigate(route: String, popUpCurrent: Boolean) {}
            override fun navigateBack() {
                onBack()
            }
        }
    }) {
        SettingsScaffold(
            title = stringResource(R.string.sidebar_per_app_config),
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
            ) {
                Text(
                    text = stringResource(R.string.sidebar_auto_enable_selected_apps_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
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
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    singleLine = true,
                )

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    if (filteredApps.isEmpty() && apps.isNotEmpty()) {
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
                            key = { it.packageName },
                        ) { appInfo ->
                            val isChecked = appInfo.packageName in selectedPackages
                            SidebarPerAppListItem(
                                appInfo = appInfo,
                                isChecked = isChecked,
                                onCheckedChange = { checked ->
                                    val updated = if (checked) {
                                        selectedPackages + appInfo.packageName
                                    } else {
                                        selectedPackages - appInfo.packageName
                                    }
                                    selectedPackages = updated
                                    sharedPrefs.edit()
                                        .putStringSet(SidebarPerAppConfigFragment.PREF_AUTO_APPS, updated)
                                        .apply()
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
fun SidebarPerAppListItem(
    appInfo: InstalledAppInfo,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val icon = rememberAppIcon(appInfo.packageName, UserHandle.myUserId())

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = isChecked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = rememberDrawablePainter(icon),
            contentDescription = appInfo.label,
            modifier = Modifier.size(44.dp),
        )

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = appInfo.label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = appInfo.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Switch(
            checked = isChecked,
            onCheckedChange = null,
        )
    }
}

data class InstalledAppInfo(
    val label: String,
    val packageName: String,
)

private suspend fun loadLaunchableApps(context: Context): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
    val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    val activities = launcherApps.getActivityList(null, Process.myUserHandle())
    val collator = Collator.getInstance()
    val seen = HashSet<String>()

    activities.asSequence()
        .map { it.applicationInfo }
        .filter { app -> app.packageName != context.packageName && seen.add(app.packageName) }
        .map { app ->
            InstalledAppInfo(
                label = app.loadLabel(context.packageManager).toString(),
                packageName = app.packageName,
            )
        }
        .sortedWith { a, b -> collator.compare(a.label, b.label) }
        .toList()
}
