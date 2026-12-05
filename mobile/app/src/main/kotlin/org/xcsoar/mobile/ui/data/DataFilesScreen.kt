// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.data

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.xcsoar.mobile.R
import org.xcsoar.mobile.core.DataFile
import org.xcsoar.mobile.core.DataStatus
import org.xcsoar.mobile.core.FileStatus
import org.xcsoar.mobile.core.MapStatus
import org.xcsoar.mobile.ui.ScreenHeader
import org.xcsoar.mobile.ui.flight.Caption
import org.xcsoar.mobile.ui.theme.XcsTheme

@Composable
fun DataFilesScreen(
    viewModel: DataFilesViewModel,
    onChoose: (DataFile) -> Unit,
    onDownload: (DataFile) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    BackHandler(onBack = onBack)
    DataFilesContent(state, onChoose, viewModel::remove, onBack, onDownload)
}

/**
 * The files XCSoar loads: one card each for the map, airspace, waypoints
 * and RASP, with what was loaded from them.  Airspace and waypoints take
 * several files, each removed on its own.  The same files as in XCSoar,
 * stored in the same XCSoarData folders.
 */
@Composable
fun DataFilesContent(
    state: DataFilesState,
    onChoose: (DataFile) -> Unit,
    onRemove: (DataFile, path: String) -> Unit,
    onBack: () -> Unit,
    onDownload: ((DataFile) -> Unit)? = null,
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
        ScreenHeader(stringResource(R.string.menu_data_files), onBack)

        val status = state.status
        @Composable
        fun card(kind: DataFile, title: String, formats: String, files: List<String>?,
                 loaded: String?) =
            FileCard(kind, title, formats, files.orEmpty(), loaded, busy = state.busy == kind,
                     onChoose = { onChoose(kind) }, onRemove = { onRemove(kind, it) },
                     onDownload = onDownload?.let { { it(kind) } })

        card(DataFile.MAP, stringResource(R.string.data_map),
             stringResource(R.string.data_map_formats), status?.map?.files,
             status?.map?.let { if (it.terrain) stringResource(R.string.data_terrain_loaded) else null })
        card(DataFile.AIRSPACE, stringResource(R.string.airspace),
             stringResource(R.string.data_airspace_formats), status?.airspace?.files,
             status?.airspace?.let { count(it.count, R.string.data_airspaces_loaded) })
        card(DataFile.WAYPOINTS, stringResource(R.string.data_waypoints),
             stringResource(R.string.data_waypoints_formats), status?.waypoints?.files,
             status?.waypoints?.let { count(it.count, R.string.data_waypoints_loaded) })
        card(DataFile.RASP, stringResource(R.string.data_rasp),
             stringResource(R.string.data_rasp_formats), status?.rasp?.files,
             status?.rasp?.let { count(it.count, R.string.data_rasp_loaded) })

        if (state.error != null)
            Text(state.error.text(), color = colors.warning, fontSize = 16.sp)
        Text(stringResource(R.string.data_footer),
             color = colors.textSecondary, fontSize = 14.sp)
    }
}

@Composable
private fun count(n: Int, @StringRes loaded: Int) =
    if (n == 0) null else stringResource(loaded, n)

/**
 * One kind of file.  Airspace and waypoints ([DataFile.several]) list
 * their files, each with its own Remove, and add more; the map and RASP
 * have one file, replaced.
 */
@Composable
private fun FileCard(
    kind: DataFile,
    title: String,
    formats: String,
    files: List<String>,
    loaded: String?,
    busy: Boolean,
    onChoose: () -> Unit,
    onRemove: (path: String) -> Unit,
    onDownload: (() -> Unit)?,
) {
    val colors = XcsTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.panel, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Caption(title)
        if (files.isEmpty())
            Text(stringResource(R.string.data_no_file), color = colors.textSecondary,
                 fontSize = 20.sp, fontWeight = FontWeight.Bold)
        for (path in files) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(path.substringAfterLast('/'), Modifier.weight(1f), color = colors.text,
                     fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2,
                     overflow = TextOverflow.Ellipsis)
                if (!busy)
                    ActionButton(stringResource(R.string.data_remove), primary = false,
                                 onClick = { onRemove(path) })
            }
        }
        Text(loaded ?: formats, color = if (loaded != null) colors.safe else colors.textSecondary,
             fontSize = 15.sp)
        // the buttons go to a second line on a narrow screen or a long language
        FlowRow(Modifier.padding(top = 4.dp), itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(32.dp), color = colors.text,
                                          strokeWidth = 3.dp)
                Text(stringResource(R.string.loading), color = colors.textSecondary, fontSize = 16.sp)
            } else {
                val choose = when {
                    kind.several -> R.string.data_add_files
                    files.isEmpty() -> R.string.data_choose_file
                    else -> R.string.data_replace
                }
                ActionButton(stringResource(choose), primary = true, onClick = onChoose)
                if (onDownload != null)
                    ActionButton(stringResource(R.string.download), primary = false, onClick = onDownload)
            }
        }
    }
}

@Composable
private fun ActionButton(label: String, primary: Boolean, onClick: () -> Unit) {
    val colors = XcsTheme.colors
    Box(
        Modifier
            .height(56.dp)
            .widthIn(min = 96.dp)
            .background(if (primary) colors.selected else Color.Transparent,
                        RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (primary) colors.onSelected else colors.text,
             fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun DataFilesPreview() {
    XcsTheme(dark = false) {
        DataFilesContent(
            DataFilesState(DataStatus(
                MapStatus(listOf("/x/XCSoarData/maps/alps_hd.xcm"), terrain = true),
                FileStatus(listOf("/x/XCSoarData/airspace/france.txt",
                                  "/x/XCSoarData/airspace/CH-ASP-National-OpenAIP.txt"), 1204),
                FileStatus(emptyList(), 0))),
            {}, { _, _ -> }, {})
    }
}
