// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.xcsoar.mobile.R
import org.xcsoar.mobile.core.Home
import org.xcsoar.mobile.core.NextWaypoint
import org.xcsoar.mobile.ui.Chevron
import org.xcsoar.mobile.ui.Format
import org.xcsoar.mobile.ui.theme.XcsTheme
import org.xcsoar.mobile.ui.upperStringResource

/**
 * The top of the flight screen (D40): the route's next point, when a
 * route is flown (the pilot's circuit), over the local field, XCSoar's
 * home, with the height left on getting there on the safety glide ratio.
 *
 * @param flying in the air: with no local field chosen the row asks for
 *        one; on the ground it is left out (the take-off chooses the field
 *        the glider took off from, D42)
 * @param onNext the next point's card: the route's page (switch, stop)
 * @param onHome the local field's page
 * @param onChangeHome choose another local field
 */
@Composable
fun TopCards(
    next: NextWaypoint?,
    home: Home?,
    flying: Boolean,
    timeRemaining: Double?,
    onNext: () -> Unit,
    onHome: (id: Int) -> Unit,
    onChangeHome: () -> Unit,
    modifier: Modifier = Modifier,
    elevated: Boolean = true,
) {
    // No field chosen, on the ground: nothing asks for one, the take-off
    // makes the field it was from the local field (D42).
    val field = home != null || flying
    if (next == null && !field) return
    FloatingCard(modifier, elevated = elevated) {
        Column(Modifier.weight(1f)) {
            // no route, no row: the local field alone
            if (next != null) {
                NextRow(next, timeRemaining, Modifier.fillMaxWidth().rowButton(
                    stringResource(R.string.flight_open_route), nextSpoken(next), onNext))
                if (field)
                    HorizontalDivider(color = XcsTheme.colors.panelBorder,
                                      modifier = Modifier.padding(horizontal = 12.dp))
            }
            if (field)
                LocalFieldRow(home, onHome, onChangeHome, Modifier.fillMaxWidth())
        }
    }
}

/**
 * The local field: an arrow to it on the colour of its margin, LOCAL,
 * bearing, name, distance and the margin above the arrival height; a
 * tap opens its page, the button at the end chooses another.  None
 * chosen: the row asks for one.
 */
@Composable
private fun LocalFieldRow(home: Home?, onHome: (Int) -> Unit, onChange: () -> Unit,
                          modifier: Modifier = Modifier) {
    val colors = XcsTheme.colors
    if (home == null) {
        val choose = stringResource(R.string.home_choose)
        Row(modifier
                .rowButton(choose, choose, onChange)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChangeIcon(colors.textSecondary)
            Text(choose, color = colors.text, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                 maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Chevron()
        }
        return
    }

    val distance = Format.distance(home.distance)
    val bearing = Format.bearing(home.bearing)
    val margin = Format.altitudeDifference(home.altitudeDifference)
    val color = marginColor(home)
    val spoken = if (home.distance == null) home.name
        else stringResource(R.string.home_spoken, home.name,
                            "${distance.text} ${distance.unit}", bearing.text,
                            "${margin.text} ${margin.unit}")
    val change = stringResource(R.string.home_change)
    Row(modifier.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier
                .weight(1f)
                .rowButton(home.name, spoken) { onHome(home.id) }
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // where it is needs a GPS fix
            home.bearing?.let { b ->
                Box(Modifier.size(32.dp).background(color, CircleShape),
                    contentAlignment = Alignment.Center) {
                    DirectionArrow(b, colors.onSelected, Modifier.size(18.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(upperStringResource(R.string.home_tag), color = colors.onSelected,
                         fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em,
                         modifier = Modifier
                             .background(colors.selected, RoundedCornerShape(5.dp))
                             .padding(horizontal = 6.dp, vertical = 1.dp))
                    Text("${bearing.text}${bearing.unit}", color = colors.textSecondary,
                         fontSize = 13.sp)
                }
                Text(home.name, color = colors.text, fontSize = 17.sp,
                     fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End,
                   verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(valueWithUnit(distance, 19.sp, colors.text, colors.textSecondary),
                     style = XcsTheme.numberStyle, maxLines = 1)
                Text(valueWithUnit(margin, 15.sp, color, colors.textSecondary),
                     style = XcsTheme.numberStyle, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        VerticalDivider(color = colors.panelBorder, modifier = Modifier.padding(vertical = 8.dp))
        Box(Modifier
                .fillMaxHeight()
                .width(56.dp)
                .rowButton(change, change, onChange),
            contentAlignment = Alignment.Center) {
            ChangeIcon(colors.textSecondary)
        }
    }
}

/** Two arrows the other way each: choose another. */
@Composable
private fun ChangeIcon(tint: Color) =
    Image(painterResource(R.drawable.ic_field_change), contentDescription = null,
          colorFilter = ColorFilter.tint(tint), modifier = Modifier.size(22.dp))

/** A row that is a button, spoken as [description]. */
private fun Modifier.rowButton(label: String, description: String, onClick: () -> Unit): Modifier =
    clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
        // last: it clears the semantics of what is inside
        .clearAndSetSemantics { contentDescription = description }

@Composable
private fun nextSpoken(next: NextWaypoint): String {
    val name = next.name.ifEmpty { Format.INVALID }
    if (next.distance == null)
        return stringResource(R.string.flight_next_no_fix, name)
    val distance = Format.distance(next.distance)
    val bearing = Format.bearing(next.bearing)
    val arrival = Format.altitudeDifference(next.altitudeDifference)
    return stringResource(R.string.flight_next_spoken, name,
                          "${distance.text} ${distance.unit}", bearing.text,
                          "${arrival.text} ${arrival.unit}")
}

/** In the cone (safe) or not (caution); grey until it is counted. */
@Composable
private fun marginColor(home: Home): Color {
    val margin = home.altitudeDifference
    return when {
        margin == null -> XcsTheme.colors.textSecondary
        margin >= 0 -> XcsTheme.colors.safe
        else -> XcsTheme.colors.caution
    }
}
