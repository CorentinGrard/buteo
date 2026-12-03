// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xcsoar.mobile.core.WaypointInfo

/** The landables near the glider on the map: where, with their runways' direction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReachJsonTest {
    private val landables = parseLandables("""{"type":"FeatureCollection","features":[
        {"type":"Feature","geometry":{"type":"Point","coordinates":[4.74,44.58]},
         "properties":{"id":1,"label":"Montelimar","landable":true,"airport":true,"runway":20,"surface":"paved"}},
        {"type":"Feature","geometry":{"type":"Point","coordinates":[5.2,46.1]},
         "properties":{"id":2,"label":"Field","landable":true,"airport":false}},
        {"type":"Feature","geometry":{"type":"Point","coordinates":[5.3,46.1]},
         "properties":{"id":3,"label":"Church","landable":false,"airport":false}}]}""")

    @Test
    fun landablesOnly() {
        assertEquals(setOf(1, 2), landables.keys)
        assertEquals(20, landables[1]?.runway)
        assertNull(landables[2]?.runway)
        assertEquals("paved", landables[1]?.surface)
        assertNull(landables[2]?.surface)
    }

    @Test
    fun runwayOnlyWhereKnown() {
        val features = JSONObject(reachJson(
            listOf(WaypointInfo(id = 1, name = "Montelimar"), WaypointInfo(id = 2, name = "Field")),
            landables)).getJSONArray("features")
        assertEquals(20, features.getJSONObject(0).getJSONObject("properties").getInt("runway"))
        // the bar's layer asks for the key, not for a value
        assertFalse(features.getJSONObject(1).getJSONObject("properties").has("runway"))
        assertEquals("paved", features.getJSONObject(0).getJSONObject("properties")
            .getString("surface"))
        assertFalse(features.getJSONObject(1).getJSONObject("properties").has("surface"))
    }
}
