// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HoleFillTest {
    private val here = GeoPosition(45.0, 6.0)
    private val minute = 60_000L
    private fun phone(now: Long, online: Boolean = true, battery: Int? = 80, saver: Boolean = false) =
        HoleFill.Phone(now, online, battery, saver)

    @Test
    fun aheadOnTheTrack() {
        val fill = HoleFill()
        val (from, to) = fill.next(true, here, 90.0, phone(0))!!.single()
        assertEquals(here, from)
        assertEquals(HoleFill.AHEAD, here.metresTo(to), 100.0)
        assertEquals(45.0, to.latitude, 1e-6)
        // no track: around
        assertEquals(listOf(listOf(here)), fill.next(true, here, null, phone(0)))
        // once filled, not before the glider has gone on
        fill.filled(here)
        assertNull(fill.next(true, GeoPosition(45.05, 6.0), 90.0, phone(minute)))
        assertNotNull(fill.next(true, GeoPosition(45.1, 6.0), 90.0, phone(minute)))
    }

    @Test
    fun notAtTheBatterysCost() {
        val fill = HoleFill()
        assertNull(fill.next(false, here, 90.0, phone(0)))
        assertNull(fill.next(true, null, 90.0, phone(0)))
        assertNull(fill.next(true, here, 90.0, phone(0, online = false)))
        assertNull(fill.next(true, here, 90.0, phone(0, battery = 19)))
        assertNull(fill.next(true, here, 90.0, phone(0, saver = true)))
        assertNotNull(fill.next(true, here, 90.0, phone(0, battery = 20)))
        assertNotNull(fill.next(true, here, 90.0, phone(0, battery = null)))
    }

    @Test
    fun backsOff() {
        val fill = HoleFill()
        var now = 0L
        for (wait in listOf(2, 5, 15, 15)) {
            fill.failed(now)
            assertNull(fill.next(true, here, 90.0, phone(now + wait * minute - 1)))
            now += wait * minute
            assertNotNull(fill.next(true, here, 90.0, phone(now)))
        }
        // once it worked, from the start again
        fill.filled(GeoPosition(0.0, 0.0))
        fill.failed(now)
        assertNotNull(fill.next(true, here, 90.0, phone(now + 2 * minute)))
    }

    @Test
    fun aFlightsBytes() {
        val fill = HoleFill()
        fill.count(HoleFill.MAX_BYTES - 1)
        assertEquals(1L, fill.left)
        assertNotNull(fill.next(true, here, 90.0, phone(0)))
        fill.exhausted()
        assertNull(fill.next(true, here, 90.0, phone(minute)))
        // a moment on the ground is the same flight; minutes are not
        assertNull(fill.next(false, here, 90.0, phone(2 * minute)))
        assertNull(fill.next(true, here, 90.0, phone(3 * minute)))
        assertNull(fill.next(false, here, 90.0, phone(4 * minute)))
        assertNull(fill.next(false, here, 90.0, phone(9 * minute)))
        assertNotNull(fill.next(true, here, 90.0, phone(10 * minute)))
        assertEquals(0L, fill.used)
    }
}
