// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** L3: the JSON of the plane, crew and WeGlide functions. */
class PlanesTest {
    private fun list(active: String, lastFlown: String) = PlaneList.parse("""
        {"active":"$active","last_flown":"$lastFlown","planes":[
          {"path":"/d/planes/D-1234.xcp","registration":"D-1234","competition_id":"XY",
           "type":"LS 4","polar_name":"LS-4","weglide_type":160,"double_seater":false},
          {"path":"/d/planes/D-5678.xcp","registration":"D-5678","competition_id":"",
           "type":"Duo Discus","polar_name":"Duo Discus","weglide_type":61,
           "double_seater":true}]}""")

    @Test
    fun parsesPlanes() {
        val l = list("/d/planes/D-1234.xcp", "")
        assertEquals(2, l.planes.size)
        assertEquals(PlaneInfo("/d/planes/D-5678.xcp", "D-5678", "", "Duo Discus",
                               "Duo Discus", 61, true), l.planes[1])
    }

    @Test
    fun suggestsTheLastPlaneFlown() {
        assertEquals("D-5678", list("/d/planes/D-1234.xcp", "/d/planes/D-5678.xcp")
            .suggested?.registration)
        // never flown: the active plane
        assertEquals("D-1234", list("/d/planes/D-1234.xcp", "").suggested?.registration)
        // neither: nothing preselected among several
        assertNull(list("", "").suggested)
        // a single plane is the obvious choice
        assertEquals("D-1", PlaneList.parse(
            """{"planes":[{"path":"/p","registration":"D-1"}]}""").suggested?.registration)
    }

    @Test
    fun parsesCrew() {
        val c = Crew.parse("""{"pilot":"Jane Doe","copilot":"","copilots":["John Roe"]}""")
        assertEquals(Crew("Jane Doe", "", listOf("John Roe")), c)
    }

    @Test
    fun weGlideSettings() {
        assertTrue(WeGlideSettings.parse(
            """{"enabled":true,"pilot_id":1234,"birthdate":"1980-05-31"}""").isConfigured)
        assertFalse(WeGlideSettings(true, 1234, "").isConfigured)
        assertFalse(WeGlideSettings(false, 1234, "1980-05-31").isConfigured)
        // signed in: no ID or date of birth needed
        assertTrue(WeGlideSettings.parse(
            """{"enabled":true,"pilot_id":0,"birthdate":"","signed_in":true,"user_id":5678}""")
                       .isConfigured)
        assertFalse(WeGlideSettings(false, signedIn = true).isConfigured)
    }

    @Test
    fun weGlideSignIn() {
        val code = WeGlideSignIn.parse(
            """{"user_code":"WDJB-MJHT","verification_uri":"https://www.weglide.org/device",""" +
            """"verification_uri_complete":"https://www.weglide.org/device?code=WDJB-MJHT",""" +
            """"expires_in":1800,"interval":5}""")
        assertEquals("WDJB-MJHT", code.userCode)
        assertEquals("https://www.weglide.org/device?code=WDJB-MJHT", code.link)
        assertEquals(5, code.interval)
        assertEquals("https://www.weglide.org/device",
                     WeGlideSignIn("A", "https://www.weglide.org/device").link)
        assertThrows(WeGlideException::class.java) {
            WeGlideSignIn.parse("""{"error":"WeGlide answered 503"}""")
        }

        assertEquals(WeGlideSignInPoll(WeGlideSignInState.PENDING, 10),
                     WeGlideSignInPoll.parse("""{"state":"pending","wait":10}"""))
        assertEquals(WeGlideSignInState.SIGNED_IN,
                     WeGlideSignInPoll.parse("""{"state":"signed_in","wait":0}""").state)
        assertEquals(WeGlideSignInState.DENIED,
                     WeGlideSignInPoll.parse("""{"state":"denied","wait":0}""").state)
        assertEquals(WeGlideSignInState.EXPIRED,
                     WeGlideSignInPoll.parse("""{"state":"expired","wait":0}""").state)
        assertEquals(WeGlideSignInState.NONE,
                     WeGlideSignInPoll.parse("""{"state":"none","wait":0}""").state)
    }

    @Test
    fun weGlideAnswers() {
        val flight = WeGlideFlight.parse("""{"flight_id":123456,
            "url":"https://www.weglide.org/flight/123456","date":"2026-10-02",
            "pilot":"Jane Doe","aircraft":"LS 4","registration":"D-1234",
            "competition_id":"XY"}""")
        assertEquals(123456L, flight.flightId)
        assertEquals("https://www.weglide.org/flight/123456", flight.url)

        val a = WeGlideAircraft.parse(
            """{"id":61,"name":"Duo Discus","double_seater":true,"kind":"GL","sc_class":"DO"}""")
        assertTrue(a.doubleSeater)
        assertEquals(listOf(WeGlideAircraft(160, "LS 4")),
                     WeGlideAircraft.parseList("""[{"id":160,"name":"LS 4"}]"""))
    }

    @Test(expected = WeGlideException::class)
    fun weGlideErrorsThrow() {
        WeGlideFlight.parse("""{"error":"422: already uploaded"}""")
    }

    @Test
    fun weGlideErrorKeepsTheMessage() {
        try {
            WeGlideAircraft.parse("""{"error":"No network"}""")
        } catch (e: WeGlideException) {
            assertEquals("No network", e.message)
        }
    }

    @Test
    fun weGlideFlightRoundTrip() {
        val flight = WeGlideFlight(123456, "https://www.weglide.org/flight/123456",
                                   date = "2026-10-02", registration = "F-CGXB")
        assertEquals(flight, WeGlideFlight.parse(flight.encode()))
    }

    @Test
    fun parsesPolarPoints() {
        // as xcs_planes_list writes them, m/s
        val plane = PlaneList.parse("""{"planes":[{"path":"/p/D-1.xcp","registration":"D-1",
            "points":[[27.8,-0.69],[33.3,-0.87],[41.7,-1.44]]}]}""").planes.single()
        assertEquals(PolarPoint(33.3, -0.87), plane.polar[1])
        // anything but three points: none
        assertEquals(emptyList<PolarPoint>(), PlaneList.parse(
            """{"planes":[{"path":"p","registration":"D","points":[[1,2]]}]}""")
            .planes.single().polar)
    }

    @Test
    fun parsesImportedPolar() {
        // xcs_polar_parse of an LS-3 .plr
        val polar = ImportedPolar.parse("""{"reference_mass":4.03E2,"max_ballast":1.01E2,
            "wing_area":0E0,"max_speed":0E0,"points":[[31.95,-0.86],[48.34,-1.76],[59.09,-3.4]]}""")
        assertEquals(403.0, polar.referenceMass, 0.0)
        assertEquals(3, polar.polar.size)
        assertEquals(-3.4, polar.polar[2].sink, 0.0)
    }

    @Test
    fun parsesWeGlideTasks() {
        // as xcs_weglide_tasks writes them
        val tasks = WeGlideTask.parseList("""[{"id":123456789012,"name":"Cevennes 300",
            "user_name":"Jane Doe","distance":3.012E5,"kind":"triangle","ruleset":"D",
            "scoring_date":"2026-10-20","turnpoints":["Grenoble","Mens","Grenoble"],
            "scores":[{"user":"John Roe","points":812.5,"speed":2.5E1}]}]""")
        assertEquals(123456789012L, tasks.single().id)
        assertEquals(3, tasks.single().turnpoints.size)
        assertEquals(WeGlideScore("John Roe", 812.5, 25.0), tasks.single().scores.single())
    }

    @Test(expected = WeGlideException::class)
    fun weGlideTaskErrors() {
        WeGlideTask.parseList("""{"error":"Set your WeGlide pilot ID first"}""")
    }
}
