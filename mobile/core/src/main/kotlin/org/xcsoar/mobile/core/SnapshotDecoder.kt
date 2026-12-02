// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes the bytes of `xcs_flight_snapshot` (core/api/xcsoar_core.h).
 *
 * The offsets below are part of the C ABI.  They are locked on the C++
 * side by static_asserts in core/api/XcsoarCore.cpp; change both together.
 */
object SnapshotDecoder {
    const val API_VERSION = 1
    const val SIZE = 624

    // xcs_flight_snapshot field offsets
    private const val STRUCT_SIZE = 0
    private const val API_VERSION_OFFSET = 4
    private const val SEQUENCE = 8
    private const val VALID = 16
    private const val FLAGS = 20
    private const val TIME_UTC = 24
    private const val FLIGHT_TIME = 32
    private const val LATITUDE = 40
    private const val LONGITUDE = 48
    private const val TRACK = 56
    private const val GROUND_SPEED = 64
    private const val TRUE_AIRSPEED = 72
    private const val INDICATED_AIRSPEED = 80
    private const val GPS_ALTITUDE = 88
    private const val BARO_ALTITUDE = 96
    private const val NAV_ALTITUDE = 104
    private const val TERRAIN_ALTITUDE = 112
    private const val ALTITUDE_AGL = 120
    private const val VARIO = 128
    private const val AVERAGE_VARIO = 136
    private const val NETTO_VARIO = 144
    private const val WIND_SPEED = 152
    private const val WIND_BEARING = 160
    private const val MAC_CREADY = 168
    private const val NEXT_DISTANCE = 176
    private const val NEXT_BEARING = 184
    private const val NEXT_ALTITUDE_DIFFERENCE = 192
    private const val TASK_REMAINING_DISTANCE = 200
    private const val FINAL_GLIDE_ALTITUDE_DIFFERENCE = 208
    private const val NEXT_NAME = 216
    private const val NEXT_NAME_SIZE = 64
    private const val SPEED_TO_FLY = 280
    private const val LD = 288
    private const val LD_REQUIRED = 296
    private const val NEXT_TIME_REMAINING = 304
    private const val TASK_SPEED = 312
    private const val CURRENT_THERMAL_LIFT = 320
    private const val CURRENT_THERMAL_GAIN = 328
    private const val CURRENT_THERMAL_DURATION = 336
    private const val LAST_THERMAL_LIFT = 344
    private const val LAST_THERMAL_GAIN = 352
    private const val LAST_THERMAL_DURATION = 360
    private const val BALLAST = 368
    private const val MAX_BALLAST = 376
    private const val BUGS = 384
    private const val WING_LOADING = 392
    private const val QNH = 400
    private const val STATIC_PRESSURE = 408
    private const val THERMAL_LATITUDE = 416
    private const val THERMAL_LONGITUDE = 424
    private const val ALTERNATE_DISTANCE = 432
    private const val ALTERNATE_BEARING = 440
    private const val ALTERNATE_ALTITUDE_DIFFERENCE = 448
    private const val ALTERNATE_ID = 456
    private const val ALTERNATE_NAME = 464
    private const val ALTERNATE_NAME_SIZE = 64
    private const val HOME_DISTANCE = 528
    private const val HOME_BEARING = 536
    private const val HOME_ALTITUDE_DIFFERENCE = 544
    private const val HOME_ID = 552
    private const val HOME_NAME = 560
    private const val HOME_NAME_SIZE = 64

    // XCS_VALID_* bits
    const val VALID_TIME = 1 shl 0
    const val VALID_LOCATION = 1 shl 1
    const val VALID_TRACK = 1 shl 2
    const val VALID_GROUND_SPEED = 1 shl 3
    const val VALID_AIRSPEED = 1 shl 4
    const val VALID_GPS_ALTITUDE = 1 shl 5
    const val VALID_BARO_ALTITUDE = 1 shl 6
    const val VALID_NAV_ALTITUDE = 1 shl 7
    const val VALID_TERRAIN = 1 shl 8
    const val VALID_VARIO = 1 shl 9
    const val VALID_NETTO_VARIO = 1 shl 10
    const val VALID_WIND = 1 shl 11
    const val VALID_TASK = 1 shl 12
    const val VALID_NEXT_WAYPOINT = 1 shl 13
    const val VALID_FINAL_GLIDE = 1 shl 14
    const val VALID_SPEED_TO_FLY = 1 shl 15
    const val VALID_LD = 1 shl 16
    const val VALID_LD_REQUIRED = 1 shl 17
    const val VALID_NEXT_TIME = 1 shl 18
    const val VALID_TASK_SPEED = 1 shl 19
    const val VALID_CURRENT_THERMAL = 1 shl 20
    const val VALID_LAST_THERMAL = 1 shl 21
    const val VALID_QNH = 1 shl 22
    const val VALID_STATIC_PRESSURE = 1 shl 23
    const val VALID_NEXT_NAME = 1 shl 24
    const val VALID_NEXT_ARRIVAL = 1 shl 25
    const val VALID_THERMAL = 1 shl 26
    const val VALID_ALTERNATE = 1 shl 27
    const val VALID_HOME = 1 shl 28

    // XCS_FLAG_* bits
    const val FLAG_GPS_REAL = 1 shl 0
    const val FLAG_FLYING = 1 shl 1
    const val FLAG_CIRCLING = 1 shl 2
    const val FLAG_FINAL_GLIDE = 1 shl 3
    const val FLAG_REPLAY = 1 shl 4
    const val FLAG_AUTO_MC = 1 shl 5
    const val FLAG_NO_POLAR = 1 shl 6
    const val FLAG_OVER_MTOW = 1 shl 7

    /**
     * Decode one snapshot.  Reads [SIZE] bytes starting at the buffer's
     * position, without changing it.
     *
     * @throws IllegalArgumentException if the data is not a compatible
     * snapshot
     */
    fun decode(buffer: ByteBuffer): FlightState {
        val b = buffer.duplicate().order(ByteOrder.nativeOrder())
        val base = b.position()
        require(b.remaining() >= SIZE) { "snapshot too short: ${b.remaining()} bytes" }

        val structSize = b.getInt(base + STRUCT_SIZE)
        require(structSize >= SIZE) { "snapshot struct_size $structSize < $SIZE" }
        val apiVersion = b.getInt(base + API_VERSION_OFFSET)
        require(apiVersion == API_VERSION) { "snapshot api_version $apiVersion" }

        val valid = b.getInt(base + VALID)
        val flags = b.getInt(base + FLAGS)

        fun d(offset: Int) = b.getDouble(base + offset)
        fun ifValid(bit: Int, offset: Int) = if (valid and bit != 0) d(offset) else null

        return FlightState(
            sequence = b.getLong(base + SEQUENCE),
            timeUtc = ifValid(VALID_TIME, TIME_UTC),
            flightTime = d(FLIGHT_TIME),
            position = if (valid and VALID_LOCATION != 0)
                GeoPosition(d(LATITUDE), d(LONGITUDE)) else null,
            track = ifValid(VALID_TRACK, TRACK),
            groundSpeed = ifValid(VALID_GROUND_SPEED, GROUND_SPEED),
            trueAirspeed = ifValid(VALID_AIRSPEED, TRUE_AIRSPEED),
            indicatedAirspeed = ifValid(VALID_AIRSPEED, INDICATED_AIRSPEED),
            gpsAltitude = ifValid(VALID_GPS_ALTITUDE, GPS_ALTITUDE),
            baroAltitude = ifValid(VALID_BARO_ALTITUDE, BARO_ALTITUDE),
            navAltitude = ifValid(VALID_NAV_ALTITUDE, NAV_ALTITUDE),
            terrainAltitude = ifValid(VALID_TERRAIN, TERRAIN_ALTITUDE),
            altitudeAgl = ifValid(VALID_TERRAIN, ALTITUDE_AGL),
            vario = ifValid(VALID_VARIO, VARIO),
            averageVario = ifValid(VALID_VARIO, AVERAGE_VARIO),
            nettoVario = ifValid(VALID_NETTO_VARIO, NETTO_VARIO),
            wind = if (valid and VALID_WIND != 0)
                Wind(d(WIND_SPEED), d(WIND_BEARING)) else null,
            macCready = d(MAC_CREADY),
            // the point chosen at once; where it is once there is a fix
            next = if (valid and (VALID_NEXT_NAME or VALID_NEXT_WAYPOINT) != 0)
                NextWaypoint(
                    name = readCString(b, base + NEXT_NAME, NEXT_NAME_SIZE),
                    distance = ifValid(VALID_NEXT_WAYPOINT, NEXT_DISTANCE),
                    bearing = ifValid(VALID_NEXT_WAYPOINT, NEXT_BEARING),
                    altitudeDifference = ifValid(VALID_NEXT_ARRIVAL, NEXT_ALTITUDE_DIFFERENCE),
                ) else null,
            finalGlide = if (valid and VALID_FINAL_GLIDE != 0)
                FinalGlide(d(TASK_REMAINING_DISTANCE), d(FINAL_GLIDE_ALTITUDE_DIFFERENCE))
            else null,
            speedToFly = ifValid(VALID_SPEED_TO_FLY, SPEED_TO_FLY),
            ld = ifValid(VALID_LD, LD),
            ldRequired = ifValid(VALID_LD_REQUIRED, LD_REQUIRED),
            nextTimeRemaining = ifValid(VALID_NEXT_TIME, NEXT_TIME_REMAINING),
            taskSpeed = ifValid(VALID_TASK_SPEED, TASK_SPEED),
            currentThermal = if (valid and VALID_CURRENT_THERMAL != 0)
                Thermal(d(CURRENT_THERMAL_LIFT), d(CURRENT_THERMAL_GAIN),
                        d(CURRENT_THERMAL_DURATION)) else null,
            lastThermal = if (valid and VALID_LAST_THERMAL != 0)
                Thermal(d(LAST_THERMAL_LIFT), d(LAST_THERMAL_GAIN),
                        d(LAST_THERMAL_DURATION)) else null,
            ballast = d(BALLAST),
            maxBallast = d(MAX_BALLAST),
            bugs = d(BUGS),
            wingLoading = d(WING_LOADING).takeIf { it > 0 },
            qnh = ifValid(VALID_QNH, QNH),
            staticPressure = ifValid(VALID_STATIC_PRESSURE, STATIC_PRESSURE),
            thermal = if (valid and VALID_THERMAL != 0)
                GeoPosition(d(THERMAL_LATITUDE), d(THERMAL_LONGITUDE)) else null,
            alternate = if (valid and VALID_ALTERNATE != 0)
                Alternate(b.getInt(base + ALTERNATE_ID),
                          readCString(b, base + ALTERNATE_NAME, ALTERNATE_NAME_SIZE),
                          d(ALTERNATE_DISTANCE), d(ALTERNATE_BEARING),
                          d(ALTERNATE_ALTITUDE_DIFFERENCE)) else null,
            // chosen: the name at once; where it is once there is a fix
            home = readCString(b, base + HOME_NAME, HOME_NAME_SIZE)
                .takeIf { it.isNotEmpty() }
                ?.let {
                    Home(b.getInt(base + HOME_ID), it,
                         ifValid(VALID_HOME, HOME_DISTANCE),
                         ifValid(VALID_HOME, HOME_BEARING),
                         ifValid(VALID_HOME, HOME_ALTITUDE_DIFFERENCE))
                },
            gpsReal = flags and FLAG_GPS_REAL != 0,
            flying = flags and FLAG_FLYING != 0,
            circling = flags and FLAG_CIRCLING != 0,
            aboveFinalGlide = flags and FLAG_FINAL_GLIDE != 0,
            replay = flags and FLAG_REPLAY != 0,
            autoMacCready = flags and FLAG_AUTO_MC != 0,
            noPolar = flags and FLAG_NO_POLAR != 0,
            overMaxTakeoffMass = flags and FLAG_OVER_MTOW != 0,
        )
    }

    /** A zero-terminated UTF-8 string in a fixed-size field. */
    private fun readCString(b: ByteBuffer, offset: Int, size: Int): String {
        var length = 0
        while (length < size && b.get(offset + length) != 0.toByte())
            length++
        val bytes = ByteArray(length)
        for (i in 0 until length)
            bytes[i] = b.get(offset + i)
        return bytes.toString(Charsets.UTF_8)
    }
}
