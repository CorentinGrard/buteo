// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.xcsoar.mobile.R
import org.xcsoar.mobile.ui.PageLayout
import org.xcsoar.mobile.ui.ScreenHeader
import org.xcsoar.mobile.ui.theme.ThemeChoice

/**
 * What the flight screen shows, that is not set in the air (the menu
 * has map up and the vario sound): the tiles it shows, how many rows of
 * them, the best field's card, and the theme.
 *
 * @param tileLayout the pilot's choice of tiles: null follows the
 * flight mode, else circling (true) or cruise (false) until the next
 * mode change
 * @param tileRows how many rows of tiles ([TILE_ROWS])
 */
@Composable
fun DisplayScreen(
    fieldCard: FieldCardStyle,
    onFieldCard: (FieldCardStyle) -> Unit,
    tileLayout: Boolean?,
    onTileLayout: (circling: Boolean?) -> Unit,
    tileRows: Int,
    onTileRows: (Int) -> Unit,
    theme: ThemeChoice,
    onTheme: (ThemeChoice) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    PageLayout {
        ScreenHeader(stringResource(R.string.menu_display), onBack)
        LabelledSegmented(stringResource(R.string.menu_tiles),
                          listOf(stringResource(R.string.auto),
                                 stringResource(R.string.cruise),
                                 stringResource(R.string.circling)),
                          selected = when (tileLayout) {
                              null -> 0
                              false -> 1
                              true -> 2
                          },
                          onSelect = { onTileLayout(if (it == 0) null else it == 2) })
        LabelledSegmented(stringResource(R.string.menu_rows),
                          TILE_ROWS.map { it.toString() },
                          selected = tileRows - TILE_ROWS.first,
                          onSelect = { onTileRows(TILE_ROWS.first + it) })
        LabelledSegmented(stringResource(R.string.field_card),
                          FieldCardStyle.entries.map { stringResource(it.label) },
                          selected = fieldCard.ordinal,
                          onSelect = { onFieldCard(FieldCardStyle.entries[it]) })
        LabelledSegmented(stringResource(R.string.menu_theme),
                          ThemeChoice.entries.map { stringResource(it.label) },
                          selected = theme.ordinal,
                          onSelect = { onTheme(ThemeChoice.entries[it]) })
    }
}
