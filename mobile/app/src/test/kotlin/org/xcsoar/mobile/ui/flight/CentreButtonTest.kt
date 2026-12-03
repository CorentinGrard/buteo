// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xcsoar.mobile.core.FakeXcsoarCore
import org.xcsoar.mobile.ui.theme.XcsTheme

/** The centre button shows only when there is something to centre on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
class CentreButtonTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(canCentre: Boolean) = compose.setContent {
        XcsTheme(dark = false) {
            FlightContent(FakeXcsoarCore.syntheticState(120), null, circling = false, {},
                          map = MapSlot(content = { Box(it) },
                                        onAircraftPosition = { _, _ -> }, onZoom = {},
                                        follows = false, canCentre = canCentre))
        }
    }

    private fun buttons() = compose.onAllNodesWithContentDescription("Centre on aircraft")

    @Test
    fun pannedBeforeAFixThereIsNothingToCentreOn() {
        val state = VectorMapState()
        state.gestureBegan(pan = true)
        assertFalse(state.follows)
        assertFalse(state.canCentre)
    }

    @Test
    fun taskModeCentresWithoutAFix() {
        val state = VectorMapState()
        state.setTaskMode(TaskMapMode.Edit)
        assertTrue(state.canCentre)
        state.setTaskMode(null)
        assertFalse(state.canCentre)
    }

    @Test
    fun shownWhenItCanCentre() {
        show(canCentre = true)
        buttons().assertCountEquals(1)
    }

    @Test
    fun hiddenWhenItCannot() {
        show(canCentre = false)
        buttons().assertCountEquals(0)
    }
}
