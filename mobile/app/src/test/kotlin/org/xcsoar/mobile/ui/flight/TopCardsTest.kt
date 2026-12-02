// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xcsoar.mobile.core.Home
import org.xcsoar.mobile.core.NextWaypoint
import org.xcsoar.mobile.ui.theme.XcsTheme

/**
 * D42: with no local field chosen the top card asks for one in the air
 * only; on the ground the take-off chooses it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class TopCardsTest {
    @get:Rule
    val compose = createComposeRule()

    private val choose = "Choose your local field"
    private val route = NextWaypoint("Gap", 12_000.0, 90.0, 100.0)

    private fun show(next: NextWaypoint?, home: Home?, flying: Boolean) =
        compose.setContent {
            XcsTheme(dark = false) {
                TopCards(next, home, flying, null, {}, {}, {})
            }
        }

    @Test
    fun noFieldOnTheGroundAsksNothing() {
        show(next = null, home = null, flying = false)
        compose.onAllNodesWithContentDescription(choose).assertCountEquals(0)
    }

    @Test
    fun noFieldInTheAirAsksForOne() {
        show(next = null, home = null, flying = true)
        compose.onNode(hasContentDescription(choose)).assertExists()
    }

    @Test
    fun routeOnTheGroundWithoutFieldIsAloneOnTheCard() {
        show(next = route, home = null, flying = false)
        compose.onAllNodesWithContentDescription(choose).assertCountEquals(0)
        compose.onNode(hasContentDescription("Gap", substring = true)).assertExists()
    }

    @Test
    fun fieldChosenOnTheGroundStaysShown() {
        show(next = null, home = Home(7, "LF3852 Frontonas"), flying = false)
        compose.onNode(hasContentDescription("LF3852 Frontonas")).assertExists()
    }
}
