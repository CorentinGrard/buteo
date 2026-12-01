// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.analysis

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.xcsoar.mobile.R
import org.xcsoar.mobile.core.Analysis
import org.xcsoar.mobile.core.ContestInfo
import org.xcsoar.mobile.core.UnitGroup
import org.xcsoar.mobile.ui.Format
import org.xcsoar.mobile.ui.ScreenHeader
import org.xcsoar.mobile.ui.flight.Caption
import org.xcsoar.mobile.ui.setup.ValueRow
import org.xcsoar.mobile.ui.theme.XcsTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The pages of XCSoar's analysis dialog this app has; [core] is the
 * name `xcs_tiles_click` gives them.
 */
enum class AnalysisPage(@StringRes val label: Int, val core: String) {
    BAROGRAPH(R.string.ana_barograph, "barograph"),
    CLIMB(R.string.ana_climb, "climb"),
    THERMAL_BAND(R.string.ana_thermal_band, "thermal_band"),
    VARIO_HISTOGRAM(R.string.sound_tone_vario, "vario_histogram"),
    TASK_SPEED(R.string.wind_speed, "task_speed"),
    WIND(R.string.wind, "wind"),
    POLAR(R.string.plane_polar, "polar"),
    MAC_CREADY(R.string.mac_cready, "maccready"),
    TEMPERATURE(R.string.units_temperature, "temptrace"),
    TASK(R.string.menu_task, "task"),
    CONTEST(R.string.summary_contest, "contest"),
    AIRSPACE(R.string.airspace, "airspace");

    companion object {
        /** The page a tapped tile asks for; null if the app has none. */
        fun fromCore(name: String): AnalysisPage? = entries.firstOrNull { it.core == name }
    }
}

@Composable
fun AnalysisScreen(viewModel: AnalysisViewModel, onBack: () -> Unit) {
    val analysis by viewModel.analysis.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.refreshWhileShown() }
    BackHandler(onBack = onBack)
    AnalysisContent(analysis, page, viewModel::show, onBack)
}

/** XCSoar's analysis pages: a chart and the numbers upstream shows beside it. */
@Composable
fun AnalysisContent(
    analysis: Analysis?,
    page: AnalysisPage,
    onPage: (AnalysisPage) -> Unit,
    onBack: () -> Unit,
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
        ScreenHeader(stringResource(R.string.menu_analysis), onBack)

        PageTabs(page, onPage)

        val a = analysis ?: Analysis()
        when (page) {
            AnalysisPage.BAROGRAPH -> BarographPage(a)
            AnalysisPage.CLIMB -> ClimbPage(a)
            AnalysisPage.THERMAL_BAND -> ThermalBandPage(a)
            AnalysisPage.VARIO_HISTOGRAM -> VarioHistogramPage(a)
            AnalysisPage.TASK_SPEED -> TaskSpeedPage(a)
            AnalysisPage.WIND -> WindPage(a)
            AnalysisPage.POLAR -> PolarPage(a)
            AnalysisPage.MAC_CREADY -> MacCreadyPage(a)
            AnalysisPage.TEMPERATURE -> TemperaturePage(a)
            AnalysisPage.TASK -> TaskPage(a)
            AnalysisPage.CONTEST -> ContestPage(a.contest)
            AnalysisPage.AIRSPACE -> AirspacePage(a.airspace)
        }
    }
}

/** The chart's time span: the flight so far, at least 15 minutes. */
private fun timeSpan(a: Analysis, lastT: Double?) =
    max(max(a.flightTime ?: 0.0, lastT ?: 0.0), 0.25)

/**
 * The pages, one tab each, in upstream's order; the row scrolls and
 * keeps the page shown in view.
 */
@Composable
private fun PageTabs(page: AnalysisPage, onPage: (AnalysisPage) -> Unit) {
    val colors = XcsTheme.colors
    val scroll = rememberScrollState()
    Row(Modifier
            .fillMaxWidth()
            .background(colors.panel, RoundedCornerShape(12.dp))
            .horizontalScroll(scroll)
            .selectableGroup()
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (p in AnalysisPage.entries) {
            val selected = p == page
            Box(Modifier
                    .height(56.dp)
                    .background(if (selected) colors.selected else Color.Transparent,
                                RoundedCornerShape(9.dp))
                    .selectable(selected, role = Role.Tab) { onPage(p) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center) {
                Text(stringResource(p.label), color = if (selected) colors.onSelected else colors.text,
                     fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
    // a tile may open a page further along the row
    LaunchedEffect(page) {
        scroll.animateScrollTo(scroll.maxValue * page.ordinal / (AnalysisPage.entries.size - 1))
    }
}

@Composable
internal fun Hint(text: String) {
    Text(text, color = XcsTheme.colors.textSecondary, fontSize = 15.sp,
         modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
private fun BarographPage(a: Analysis) {
    val colors = XcsTheme.colors
    val b = a.barograph
    val altitude = b.altitude
    val terrain = b.terrain
    val all = altitude + terrain + b.ceiling + b.base
    val yMin = min(0.0, all.minOfOrNull { it.y } ?: 0.0)
    val yMax = max(all.maxOfOrNull { it.y } ?: 0.0, yMin + 100) * 1.05

    TimeChart(stringResource(R.string.ana_barograph_title), hasData = altitude.size >= 2,
              xMax = timeSpan(a, altitude.lastOrNull()?.t), yMin = yMin, yMax = yMax,
              unit = Format.unit(UnitGroup.ALTITUDE), legs = a.legs) { m ->
        area(m, terrain, colors.textSecondary.copy(alpha = 0.25f))
        if (b.base.isNotEmpty()) line(m, b.base, colors.textSecondary, 2f, dashed = true)
        b.baseTrend?.let { trend(m, it, colors.textSecondary) }
        if (b.ceiling.isNotEmpty()) line(m, b.ceiling, colors.updraft, 2f, dashed = true)
        b.ceilingTrend?.let { trend(m, it, colors.updraft) }
        line(m, altitude, colors.text)
    }
    if (altitude.size >= 2)
        Hint(stringResource(if (terrain.isNotEmpty()) R.string.ana_barograph_hint_terrain
                            else R.string.ana_barograph_hint))

    b.workingBand?.let { (low, high) ->
        val unit = Format.altitude(low).unit
        ValueRow(stringResource(R.string.ana_working_band),
                 Format.Value("${Format.altitude(low).text}–${Format.altitude(high).text}", unit))
    }
    b.ceilingGradient?.let {
        val v = Format.altitudeDifference(it)
        ValueRow(stringResource(R.string.ana_ceiling_trend), Format.Value(v.text, "${v.unit}/h"))
    }
}

@Composable
private fun ClimbPage(a: Analysis) {
    val colors = XcsTheme.colors
    val c = a.climb
    val thermals = c.thermals
    val yMin = min(0.0, thermals.minOfOrNull { it.lift } ?: 0.0)
    val yMax = max(thermals.maxOfOrNull { it.lift } ?: 0.0, c.macCready + 0.5) * 1.05
    val mc = Format.macCready(c.macCready)

    TimeChart(stringResource(R.string.ana_climb_title), hasData = thermals.isNotEmpty(),
              xMax = timeSpan(a, thermals.maxOfOrNull { it.t + it.duration }),
              yMin = yMin, yMax = yMax, unit = Format.unit(UnitGroup.VERTICAL_SPEED),
              legs = a.legs, labels = listOf("MC" to c.macCready)) { m ->
        for (bar in thermals) {
            val left = m.x(bar.t)
            val right = max(m.x(bar.t + bar.duration), left + 3f)
            val top = min(m.y(bar.lift), m.y(0.0))
            drawRect(colors.updraft, Offset(left, top),
                     Size(right - left, kotlin.math.abs(m.y(bar.lift) - m.y(0.0))))
        }
        c.trend?.let { trend(m, it, colors.textSecondary) }
        level(m, c.macCready, colors.text)
    }
    if (thermals.isNotEmpty())
        Hint(stringResource(R.string.ana_climb_hint, "${mc.text} ${mc.unit}"))

    c.average?.let { ValueRow(stringResource(R.string.summary_average_climb), Format.macCready(it)) }
    c.gradient?.let {
        val v = Format.vario(it)
        ValueRow(stringResource(R.string.ana_climb_trend), Format.Value(v.text, "${v.unit}/h"))
    }
}

@Composable
private fun TaskSpeedPage(a: Analysis) {
    val colors = XcsTheme.colors
    val s = a.taskSpeed
    val speeds = s?.speeds.orEmpty()
    val yMax = max(speeds.maxOfOrNull { it.y } ?: 0.0, s?.estimated ?: 0.0) * 1.1 + 1

    TimeChart(stringResource(R.string.ana_speed_title), hasData = s != null && speeds.size >= 2,
              xMax = timeSpan(a, speeds.lastOrNull()?.t), yMin = 0.0, yMax = yMax,
              unit = Format.unit(UnitGroup.TASK_SPEED), legs = a.legs,
              labels = s?.let { listOf("Vest" to it.estimated) }.orEmpty()) { m ->
        s ?: return@TimeChart
        level(m, s.estimated, colors.textSecondary)
        s.trend?.let { trend(m, it, colors.updraft) }
        line(m, speeds, colors.text)
    }
    if (s == null) {
        Hint(stringResource(R.string.ana_speed_needs_task))
    } else {
Hint(stringResource(R.string.ana_speed_hint))
        ValueRow(stringResource(R.string.ana_avg_task_speed), Format.taskSpeed(s.average))
        ValueRow(stringResource(R.string.ana_estimated), Format.taskSpeed(s.estimated))
    }
}

@Composable
private fun ContestPage(contest: ContestInfo) {
    if (contest.name.isNotEmpty())
        Caption(contest.name, Modifier.padding(start = 4.dp))

    ContestMap(contest)

    val results = contest.results.filter { it.isDefined }
    if (results.isEmpty()) {
        Hint(stringResource(R.string.ana_no_contest))
        return
    }
    for (r in results) {
        if (r.label.isNotEmpty())
            Caption(r.label, Modifier.padding(start = 4.dp))
        ValueRow(stringResource(R.string.units_distance), Format.distance(r.distance))
        ValueRow(stringResource(R.string.summary_score), Format.Value(String.format(Locale.ROOT, "%.1f", r.score), "pts"))
        ValueRow(stringResource(R.string.summary_time), Format.duration(r.time))
        ValueRow(stringResource(R.string.wind_speed), Format.taskSpeed(r.speed))
    }
}

/** The flight and the best contest path, north up, on a flat projection. */
@Composable
internal fun ContestMap(contest: ContestInfo, modifier: Modifier = Modifier.aspectRatio(1.2f)) {
    val colors = XcsTheme.colors
    val trace = contest.trace
    val best = contest.results.filter { it.isDefined }.maxByOrNull { it.score }?.points.orEmpty()
    val all = trace + best
    val description = stringResource(R.string.ana_contest_description)
    val onMap = LocalMapBackdrop.current != null

    var size by remember { mutableStateOf(IntSize.Zero) }
    val inset = with(LocalDensity.current) { 16.dp.toPx() }
    Box(modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.panel)
            .onSizeChanged { size = it }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center) {
        if (all.size < 2) {
            Text(stringResource(R.string.no_data_yet), color = colors.textSecondary, fontSize = 15.sp)
            return@Box
        }
        val map = if (size == IntSize.Zero) null
                  else FlatMap(all, size.width.toFloat(), size.height.toFloat(), inset)
        TerrainBehind(map, size.width, size.height)
        Canvas(Modifier.matchParentSize()) {
            val at = (map ?: FlatMap(all, this.size.width, this.size.height, inset))::at
            // the vector map is light in both themes: the flown path is dark on it
            if (trace.size >= 2)
                drawPath(path(trace, at), if (onMap) MAP_TRACE else colors.textSecondary,
                         style = Stroke(if (onMap) 3f else 2f))
            if (best.size >= 2) {
                drawPath(path(best, at), colors.route, style = Stroke(5f))
                for (p in best)
                    drawCircle(colors.route, radius = 7f, center = at(p))
            }
        }
    }
}

/** The flown path on the vector map behind it (light in both themes). */
private val MAP_TRACE = Color(0xFF2B3440)
