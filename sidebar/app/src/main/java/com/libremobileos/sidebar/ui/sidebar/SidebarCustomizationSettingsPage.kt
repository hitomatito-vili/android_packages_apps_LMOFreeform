package com.libremobileos.sidebar.ui.sidebar

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.android.settingslib.spa.framework.compose.LocalNavController
import com.android.settingslib.spa.framework.compose.NavControllerWrapper
import com.android.settingslib.spa.widget.scaffold.SettingsScaffold
import com.libremobileos.sidebar.R
import com.libremobileos.sidebar.service.SidebarService

@Composable
fun SidebarCustomizationSettingsPage(
    sharedPrefs: SharedPreferences,
    onBack: () -> Unit = {},
    onSettingChanged: () -> Unit = {},
) {
    BackHandler(onBack = onBack)
    var transparency by remember {
        mutableFloatStateOf(sharedPrefs.getFloat(SidebarService.SLIDER_TRANSPARENCY, 0.4f).coerceIn(0.1f, 1f))
    }
    var sliderLength by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SLIDER_LENGTH, 200).coerceIn(50, 500))
    }
    var position by remember {
        mutableIntStateOf(if (sharedPrefs.getInt(SidebarService.SIDELINE_POSITION_X, 1) >= 0) 1 else -1)
    }
    var columnCount by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SIDEBAR_COLUMNS, 1).coerceIn(1, 3))
    }
    var sliderWidth by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SLIDER_WIDTH, 20).coerceIn(12, 52))
    }
    var iconSize by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SIDEBAR_ICON_SIZE, 40).coerceIn(30, 80))
    }
    var iconPadding by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SIDEBAR_ICON_PADDING, 7).coerceIn(4, 20))
    }
    var columnSpacing by remember {
        mutableIntStateOf(sharedPrefs.getInt(SidebarService.SIDEBAR_COLUMN_SPACING, 4).coerceIn(1, 12))
    }
    var cornerRadius by remember {
        mutableFloatStateOf(sharedPrefs.getFloat(SidebarService.SIDEBAR_CORNER_RADIUS, 24f).coerceIn(0f, 32f))
    }
    var backgroundTransparency by remember {
        mutableFloatStateOf(
            sharedPrefs.getFloat(SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY, 0.8f).coerceIn(0.1f, 1f)
        )
    }
    var tapToOpen by remember {
        mutableStateOf(sharedPrefs.getBoolean(SidebarService.SIDEBAR_TAP_TO_OPEN, false))
    }
    var swipeToOpen by remember {
        mutableStateOf(sharedPrefs.getBoolean(SidebarService.SIDEBAR_SWIPE_TO_OPEN, true))
    }
    var hideOnGameSpace by remember {
        mutableStateOf(sharedPrefs.getBoolean(SidebarService.SIDEBAR_HIDE_ON_GAMESPACE, false))
    }

    fun update(block: SharedPreferences.Editor.() -> Unit) {
        sharedPrefs.edit().apply(block).apply()
        onSettingChanged()
    }

    CompositionLocalProvider(LocalNavController provides remember {
        object : NavControllerWrapper {
            override fun navigate(route: String, popUpCurrent: Boolean) = Unit
            override fun navigateBack() = onBack()
        }
    }) {
        SettingsScaffold(title = stringResource(R.string.sidebar_customization_title)) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 16.dp),
            ) {
                item(key = "preview") {
                    SidebarCustomizationPreview(
                        position = position,
                        sliderTransparency = transparency,
                        sliderLength = sliderLength,
                        sliderWidth = sliderWidth,
                        columnCount = columnCount,
                        iconSize = iconSize,
                        iconPadding = iconPadding,
                        columnSpacing = columnSpacing,
                        cornerRadius = cornerRadius,
                        backgroundTransparency = backgroundTransparency,
                    )
                }

                item(key = "slider") {
                    CustomizationSection(stringResource(R.string.sidebar_section_slider)) {
                        SliderSetting(
                            title = stringResource(R.string.sidebar_transparency_value, transparency),
                            value = transparency,
                            range = 0.1f..1f,
                            steps = 8,
                            onValueChange = { transparency = it },
                            onValueChangeFinished = {
                                update { putFloat(SidebarService.SLIDER_TRANSPARENCY, transparency) }
                            },
                        )
                        SliderSetting(
                            title = stringResource(R.string.sidebar_length_value, sliderLength),
                            value = sliderLength.toFloat(),
                            range = 50f..500f,
                            steps = 44,
                            onValueChange = { sliderLength = it.toInt() },
                            onValueChangeFinished = {
                                update { putInt(SidebarService.SLIDER_LENGTH, sliderLength) }
                            },
                        )
                        SliderSetting(
                            title = stringResource(R.string.sidebar_width_value, sliderWidth),
                            value = sliderWidth.toFloat(),
                            range = 12f..52f,
                            steps = 19,
                            onValueChange = { sliderWidth = it.toInt() },
                            onValueChangeFinished = {
                                update { putInt(SidebarService.SLIDER_WIDTH, sliderWidth) }
                            },
                        )
                        Text(stringResource(R.string.sidebar_position_label))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = position == -1,
                                onClick = {
                                    position = -1
                                    update { putInt(SidebarService.SIDELINE_POSITION_X, position) }
                                },
                                label = { Text(stringResource(R.string.sidebar_left)) },
                            )
                            FilterChip(
                                selected = position == 1,
                                onClick = {
                                    position = 1
                                    update { putInt(SidebarService.SIDELINE_POSITION_X, position) }
                                },
                                label = { Text(stringResource(R.string.sidebar_right)) },
                            )
                        }
                    }
                }

                item(key = "layout") {
                    CustomizationSection(stringResource(R.string.sidebar_section_layout)) {
                        SliderSetting(
                            title = pluralStringResource(
                                R.plurals.sidebar_columns_value, columnCount, columnCount
                            ),
                            value = columnCount.toFloat(),
                            range = 1f..3f,
                            steps = 1,
                            onValueChange = { columnCount = it.toInt() },
                            onValueChangeFinished = {
                                update { putInt(SidebarService.SIDEBAR_COLUMNS, columnCount) }
                            },
                        )
                        SliderSetting(
                            title = stringResource(R.string.sidebar_icon_size_value, iconSize),
                            value = iconSize.toFloat(),
                            range = 30f..80f,
                            steps = 9,
                            onValueChange = { iconSize = it.toInt() },
                            onValueChangeFinished = {
                                update { putInt(SidebarService.SIDEBAR_ICON_SIZE, iconSize) }
                            },
                        )
                        SliderSetting(
                            title = stringResource(R.string.sidebar_icon_padding_value, iconPadding),
                            value = iconPadding.toFloat(),
                            range = 4f..20f,
                            steps = 15,
                            onValueChange = { iconPadding = it.toInt() },
                            onValueChangeFinished = {
                                update { putInt(SidebarService.SIDEBAR_ICON_PADDING, iconPadding) }
                            },
                        )
                        if (columnCount > 1) {
                            SliderSetting(
                                title = stringResource(
                                    R.string.sidebar_column_spacing_value, columnSpacing
                                ),
                                value = columnSpacing.toFloat(),
                                range = 1f..12f,
                                steps = 10,
                                onValueChange = { columnSpacing = it.toInt() },
                                onValueChangeFinished = {
                                    update {
                                        putInt(SidebarService.SIDEBAR_COLUMN_SPACING, columnSpacing)
                                    }
                                },
                            )
                        }
                        SliderSetting(
                            title = stringResource(
                                R.string.sidebar_corner_radius_value, cornerRadius.toInt()
                            ),
                            value = cornerRadius,
                            range = 0f..32f,
                            steps = 15,
                            onValueChange = { cornerRadius = it },
                            onValueChangeFinished = {
                                update {
                                    putFloat(SidebarService.SIDEBAR_CORNER_RADIUS, cornerRadius)
                                }
                            },
                        )
                        SliderSetting(
                            title = stringResource(
                                R.string.sidebar_bg_transparency_value, backgroundTransparency
                            ),
                            value = backgroundTransparency,
                            range = 0.1f..1f,
                            steps = 8,
                            onValueChange = { backgroundTransparency = it },
                            onValueChangeFinished = {
                                update {
                                    putFloat(
                                        SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY,
                                        backgroundTransparency,
                                    )
                                }
                            },
                        )
                    }
                }

                item(key = "misc") {
                    CustomizationSection(stringResource(R.string.sidebar_section_miscellaneous)) {
                        SwitchSettingRow(
                            title = stringResource(R.string.sidebar_tap_to_open_title),
                            summary = stringResource(R.string.sidebar_tap_to_open_summary),
                            checked = tapToOpen,
                            onCheckedChange = {
                                tapToOpen = it
                                update { putBoolean(SidebarService.SIDEBAR_TAP_TO_OPEN, it) }
                            },
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SwitchSettingRow(
                            title = stringResource(R.string.sidebar_swipe_to_open_title),
                            summary = stringResource(R.string.sidebar_swipe_to_open_summary),
                            checked = swipeToOpen,
                            onCheckedChange = {
                                swipeToOpen = it
                                update { putBoolean(SidebarService.SIDEBAR_SWIPE_TO_OPEN, it) }
                            },
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SwitchSettingRow(
                            title = stringResource(R.string.sidebar_hide_on_gamespace_title),
                            summary = stringResource(R.string.sidebar_hide_on_gamespace_summary),
                            checked = hideOnGameSpace,
                            onCheckedChange = {
                                hideOnGameSpace = it
                                update { putBoolean(SidebarService.SIDEBAR_HIDE_ON_GAMESPACE, it) }
                            },
                        )
                    }
                }

                item(key = "reset") {
                    OutlinedButton(
                        onClick = {
                            transparency = 0.4f
                            sliderLength = 200
                            position = 1
                            columnCount = 1
                            sliderWidth = 20
                            iconSize = 40
                            iconPadding = 7
                            columnSpacing = 4
                            cornerRadius = 24f
                            backgroundTransparency = 0.8f
                            tapToOpen = false
                            swipeToOpen = true
                            hideOnGameSpace = false
                            update {
                                putFloat(SidebarService.SLIDER_TRANSPARENCY, transparency)
                                putInt(SidebarService.SLIDER_LENGTH, sliderLength)
                                putInt(SidebarService.SIDELINE_POSITION_X, position)
                                putInt(SidebarService.SIDEBAR_COLUMNS, columnCount)
                                putInt(SidebarService.SLIDER_WIDTH, sliderWidth)
                                putInt(SidebarService.SIDEBAR_ICON_SIZE, iconSize)
                                putInt(SidebarService.SIDEBAR_ICON_PADDING, iconPadding)
                                putInt(SidebarService.SIDEBAR_COLUMN_SPACING, columnSpacing)
                                putFloat(SidebarService.SIDEBAR_CORNER_RADIUS, cornerRadius)
                                putFloat(
                                    SidebarService.SIDEBAR_BACKGROUND_TRANSPARENCY,
                                    backgroundTransparency,
                                )
                                putBoolean(SidebarService.SIDEBAR_TAP_TO_OPEN, tapToOpen)
                                putBoolean(SidebarService.SIDEBAR_SWIPE_TO_OPEN, swipeToOpen)
                                putBoolean(
                                    SidebarService.SIDEBAR_HIDE_ON_GAMESPACE,
                                    hideOnGameSpace,
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    ) {
                        Text(stringResource(R.string.sidebar_reset_defaults))
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarCustomizationPreview(
    position: Int,
    sliderTransparency: Float,
    sliderLength: Int,
    sliderWidth: Int,
    columnCount: Int,
    iconSize: Int,
    iconPadding: Int,
    columnSpacing: Int,
    cornerRadius: Float,
    backgroundTransparency: Float,
) {
    CustomizationSection(stringResource(R.string.sidebar_preview)) {
        val align = if (position >= 0) Alignment.CenterEnd else Alignment.CenterStart
        val previewHeight = 172.dp
        val handleHeight = (sliderLength * 0.28f).coerceIn(28f, 130f).dp
        val handleWidth = (sliderWidth * 0.25f).coerceIn(4f, 12f).dp
        val scaledIcon = (iconSize * 0.48f).coerceIn(14f, 34f).dp
        val scaledPadding = (iconPadding * 0.45f).coerceIn(2f, 9f).dp
        val scaledSpacing = (columnSpacing * 0.6f).coerceIn(2f, 8f).dp
        val panelShape = RoundedCornerShape((cornerRadius * 0.7f).dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(previewHeight)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .padding(horizontal = 6.dp, vertical = 10.dp),
        ) {
            // Edge slider pill preview
            Box(
                modifier = Modifier
                    .align(align)
                    .width(handleWidth)
                    .height(handleHeight)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = sliderTransparency)),
            )

            // Scaled panel preview next to the handle edge
            Surface(
                shape = panelShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                    alpha = backgroundTransparency,
                ),
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(
                        alpha = 0.6f,
                    ),
                ),
                modifier = Modifier
                    .align(align)
                    .padding(horizontal = 14.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(scaledPadding),
                    modifier = Modifier.padding(10.dp),
                ) {
                    val sampleCount = columnCount * 2
                    (0 until sampleCount).chunked(columnCount).forEach { rowItems ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(scaledSpacing),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            rowItems.forEach { _ ->
                                if (columnCount == 1) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(scaledIcon)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .width(56.dp)
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)),
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(scaledIcon)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    summary: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun CustomizationSection(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SliderSetting(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Text(title)
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        valueRange = range,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
    )
}
