// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlin.math.cos
import kotlin.math.sin

/**
 * When, and where, the holes of the vector map are filled in flight
 * (D45): rarely, little, and never at the cost of the battery the
 * flight needs.  The map is the pre-flight's to guarantee.
 */
class HoleFill {
    /** The phone, now. */
    data class Phone(
        /** Milliseconds, on a clock that only goes on. */
        val now: Long,
        val online: Boolean,
        /** Percent; null unknown. */
        val battery: Int?,
        val batterySaver: Boolean,
    )

    /** Bytes of this flight. */
    var used = 0L
        private set
    private var failures = 0
    private var notBefore = Long.MIN_VALUE
    private var filled: GeoPosition? = null
    private var groundSince: Long? = null

    /** The bytes left for this flight. */
    val left get() = (MAX_BYTES - used).coerceAtLeast(0)

    /** The lines to have the map [MARGIN] around, now; null: nothing to do. */
    fun next(flying: Boolean, position: GeoPosition?, track: Double?,
             phone: Phone): List<List<GeoPosition>>? {
        if (!flying) {
            val since = groundSince ?: phone.now.also { groundSince = it }
            // a moment on the ground is the same flight
            if (phone.now - since >= NEW_FLIGHT_MS) {
                used = 0
                failures = 0
                notBefore = Long.MIN_VALUE
                filled = null
            }
            return null
        }
        groundSince = null
        if (position == null || !phone.online || phone.batterySaver || phone.now < notBefore ||
            left == 0L || (phone.battery != null && phone.battery < MIN_BATTERY))
            return null
        filled?.let { if (it.metresTo(position) < STEP) return null }
        val ahead = track?.let { position.towards(it, AHEAD) }
        return listOf(listOfNotNull(position, ahead))
    }

    /** The map is there around [position]. */
    fun filled(position: GeoPosition) {
        failures = 0
        filled = position
    }

    fun count(bytes: Long) {
        used += bytes
    }

    /** More is missing than the flight may take: no more of it. */
    fun exhausted() {
        used = maxOf(used, MAX_BYTES)
    }

    fun failed(now: Long) {
        notBefore = now + BACK_OFF_MS[failures.coerceAtMost(BACK_OFF_MS.size - 1)]
        failures++
    }

    companion object {
        const val MAX_BYTES = 20_000_000L
        const val MIN_BATTERY = 20
        /** Metres around the track, and ahead on it. */
        const val MARGIN = 15_000.0
        const val AHEAD = 40_000.0
        /** Metres between two looks. */
        const val STEP = 10_000.0
        private const val NEW_FLIGHT_MS = 5 * 60_000L
        private val BACK_OFF_MS = longArrayOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L)

        private fun GeoPosition.towards(track: Double, metres: Double): GeoPosition {
            val t = Math.toRadians(track)
            val k = cos(Math.toRadians(latitude)).coerceAtLeast(0.01)
            return GeoPosition(latitude + metres * cos(t) / METRES_PER_DEGREE,
                               longitude + metres * sin(t) / METRES_PER_DEGREE / k)
        }
    }
}
