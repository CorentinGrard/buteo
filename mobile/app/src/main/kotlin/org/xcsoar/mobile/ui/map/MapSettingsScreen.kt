// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.map

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.xcsoar.mobile.DOWNLOAD_DISTANCES
import org.xcsoar.mobile.MapMobileData
import org.xcsoar.mobile.R
import org.xcsoar.mobile.core.MapOption
import org.xcsoar.mobile.ui.Format
import org.xcsoar.mobile.ui.ScreenHeader
import org.xcsoar.mobile.ui.flight.Caption
import org.xcsoar.mobile.ui.LinkRow
import org.xcsoar.mobile.ui.SettingsGroup
import org.xcsoar.mobile.ui.SwitchRow
import org.xcsoar.mobile.ui.theme.XcsTheme

@Composable
fun MapSettingsScreen(viewModel: MapSettingsViewModel, mobileData: MapMobileData,
                      onMobileData: (MapMobileData) -> Unit, distance: Int, sizing: Boolean,
                      onDistance: (Int) -> Unit, fillHoles: Boolean,
                      onFillHoles: (Boolean) -> Unit, onOpenUnits: () -> Unit,
                      onBack: () -> Unit) {
    val options by viewModel.options.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    BackHandler(onBack = onBack)
    MapSettingsContent(options, viewModel::set, onBack, onOpenUnits, mobileData, onMobileData,
                       distance, sizing, onDistance, fillHoles, onFillHoles)
}

/**
 * Terrain, its colours, topography and the trail, saved in the profile;
 * and the units the map and the tiles show.
 */
@Composable
fun MapSettingsContent(
    options: Map<MapOption, Int>,
    onSet: (MapOption, Int) -> Unit,
    onBack: () -> Unit,
    /** null hides the Units row */
    onOpenUnits: (() -> Unit)? = null,
    mobileData: MapMobileData = MapMobileData.ASK,
    onMobileData: (MapMobileData) -> Unit = {},
    distance: Int = DOWNLOAD_DISTANCES[2],
    /** the size of the distance is being worked out */
    sizing: Boolean = false,
    onDistance: (Int) -> Unit = {},
    fillHoles: Boolean = false,
    onFillHoles: (Boolean) -> Unit = {},
) {
    val colors = XcsTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.sheet)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(stringResource(R.string.menu_map_units), onBack)

        SettingsGroup {
            SwitchRow(stringResource(R.string.terrain), stringResource(R.string.map_terrain_detail),
                      options[MapOption.TERRAIN]?.let { it != 0 }) {
                onSet(MapOption.TERRAIN, if (it) 1 else 0)
            }
        }

        Caption(stringResource(R.string.circling), Modifier.padding(start = 4.dp))
        SettingsGroup {
            SwitchRow(stringResource(R.string.map_zoom), stringResource(R.string.map_zoom_detail),
                      options[MapOption.CIRCLING_ZOOM]?.let { it != 0 }) {
                onSet(MapOption.CIRCLING_ZOOM, if (it) 1 else 0)
            }
            SwitchRow(stringResource(R.string.map_thermal_assistant),
                      stringResource(R.string.map_thermal_assistant_detail),
                      options[MapOption.THERMAL_ASSISTANT]?.let { it != 0 }) {
                onSet(MapOption.THERMAL_ASSISTANT, if (it) 1 else 0)
            }
        }


        Caption(stringResource(R.string.map_trail), Modifier.padding(start = 4.dp))
        ChoiceRow(listOf(stringResource(R.string.off) to 0,
                         stringResource(R.string.map_trail_short) to 2,
                         stringResource(R.string.map_trail_long) to 1,
                         stringResource(R.string.map_trail_full) to 3),
                  options[MapOption.TRAIL]) { onSet(MapOption.TRAIL, it) }

        Caption(stringResource(R.string.map_distance, Format.distance(distance.toDouble()).unit),
                Modifier.padding(start = 4.dp))
        ChoiceRow(DOWNLOAD_DISTANCES.map {
                      // "50", not "50.0"
                      Format.distance(it.toDouble()).text.substringBefore('.').substringBefore(',') to it
                  }, distance, onDistance)
        Text(stringResource(if (sizing) R.string.map_distance_sizing else R.string.map_distance_detail),
             Modifier.padding(horizontal = 4.dp), color = colors.textSecondary, fontSize = 15.sp)

        Caption(stringResource(R.string.map_mobile_data), Modifier.padding(start = 4.dp))
        ChoiceRow(listOf(stringResource(R.string.map_mobile_data_ask) to MapMobileData.ASK,
                         stringResource(R.string.map_mobile_data_always) to MapMobileData.ALWAYS,
                         stringResource(R.string.map_mobile_data_never) to MapMobileData.NEVER),
                  mobileData, onMobileData)
        Text(stringResource(when (mobileData) {
                 MapMobileData.ASK -> R.string.map_mobile_data_ask_detail
                 MapMobileData.ALWAYS -> R.string.map_mobile_data_always_detail
                 MapMobileData.NEVER -> R.string.map_mobile_data_never_detail
             }), Modifier.padding(horizontal = 4.dp), color = colors.textSecondary, fontSize = 15.sp)

        SettingsGroup {
            SwitchRow(stringResource(R.string.map_fill_holes),
                      stringResource(R.string.map_fill_holes_detail),
                      fillHoles && mobileData != MapMobileData.NEVER,
                      enabled = mobileData != MapMobileData.NEVER,
                      onChange = onFillHoles)
        }

        if (onOpenUnits != null)
            SettingsGroup(Modifier.padding(top = 8.dp)) {
                LinkRow(stringResource(R.string.menu_units),
                        stringResource(R.string.menu_units_detail), onClick = onOpenUnits)
            }
    }
}

/** One of a few values, side by side. */
@Composable
private fun <T> ChoiceRow(choices: List<Pair<String, T>>, value: T?, onChoose: (T) -> Unit) {
    val colors = XcsTheme.colors
    Row(Modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(colors.panel, RoundedCornerShape(12.dp))
            .selectableGroup()) {
        for ((label, choice) in choices) {
            val selected = value == choice
            Box(Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .selectable(selected, role = Role.RadioButton) { onChoose(choice) }
                    .padding(4.dp)
                    .background(if (selected) colors.selected else Color.Transparent,
                                RoundedCornerShape(9.dp)),
                contentAlignment = Alignment.Center) {
                Text(label, color = if (selected) colors.onSelected else colors.text,
                     fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun MapSettingsPreview() {
    XcsTheme(dark = false) {
        MapSettingsContent(mapOf(MapOption.TERRAIN to 1, MapOption.TRAIL to 2), { _, _ -> }, {})
    }
}
