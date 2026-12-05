// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.welcome

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.xcsoar.mobile.core.PlaneInfo
import org.xcsoar.mobile.core.UnitSettings
import org.xcsoar.mobile.core.XcsoarCore
import org.xcsoar.mobile.ui.Format

/** The first start's steps, in order. */
enum class WelcomeStep { UNITS, CREW }

data class WelcomeState(
    val step: WelcomeStep = WelcomeStep.UNITS,
    /** null until the core answered. */
    val units: UnitSettings? = null,
    /** The preset chosen on the units step; -1 for none. */
    val preset: Int = -1,
    val pilot: String = "",
    /** null while loading. */
    val planes: List<PlaneInfo>? = null,
    /** Path of the chosen plane. */
    val plane: String? = null,
)

/**
 * The first start: units, then the pilot and glider.  The data for
 * where the pilot flies comes by itself (the pre-flight check).
 * Every step can be left for later; the app then never asks again.
 *
 * @param regionHints country codes for where the phone is, best first
 */
class WelcomeViewModel(
    private val core: XcsoarCore,
    private val regionHints: () -> List<String>,
) : ViewModel() {
    private val stateFlow = MutableStateFlow(WelcomeState())
    val state: StateFlow<WelcomeState> = stateFlow.asStateFlow()

    private var started = false

    /** Read what the steps start from; once (the page calls it when shown). */
    fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            val units = retrying { core.units() }
            val crew = retrying { core.crew() }
            stateFlow.update {
                it.copy(units = units, pilot = crew?.pilot.orEmpty(),
                        preset = units?.let { u -> guessPreset(u) } ?: -1)
            }
        }
        loadPlanes()
    }

    /**
     * The phone's country's preset, by XCSoar's preset order
     * (src/Units/UnitsStore.cpp: European, British, American,
     * Australian), rather than the core's guess from the language: an
     * English phone in France flies in metres.
     */
    private fun guessPreset(units: UnitSettings): Int {
        val index = when (regionHints().firstOrNull()?.lowercase()) {
            null -> return units.preset
            "gb" -> 1
            "us" -> 2
            "au", "nz" -> 3
            else -> 0
        }
        return if (index < units.presets.size) index else units.preset
    }

    /** Read the planes again (after one was added); [select] chooses one. */
    fun loadPlanes(select: String? = null) {
        viewModelScope.launch {
            val list = retrying { core.planes() }
            stateFlow.update { s ->
                val planes = list?.planes.orEmpty()
                val keep = (select ?: s.plane)?.takeIf { p -> planes.any { it.path == p } }
                s.copy(planes = planes, plane = keep ?: list?.suggested?.path)
            }
        }
    }

    /** [read] until it answers: at app start, the core may still be starting. */
    private suspend fun <T> retrying(read: suspend () -> T?): T? {
        repeat(STARTUP_RETRIES) {
            try {
                read()?.let { return it }
            } catch (_: Exception) {
                // not started yet
            }
            delay(RETRY_MS)
        }
        return null
    }

    private companion object {
        const val RETRY_MS = 250L
        const val STARTUP_RETRIES = 40
    }

    fun choosePreset(index: Int) = stateFlow.update { it.copy(preset = index) }

    fun setPilot(name: String) = stateFlow.update { it.copy(pilot = name) }

    fun choosePlane(path: String) = stateFlow.update { it.copy(plane = path) }

    fun back() = stateFlow.update { it.copy(step = WelcomeStep.UNITS) }

    /** The units take effect; the crew step opens. */
    fun next() {
        val s = stateFlow.value
        stateFlow.update { it.copy(step = WelcomeStep.CREW) }
        if (s.preset >= 0 && s.preset != s.units?.preset)
            viewModelScope.launch {
                try {
                    core.applyUnitPreset(s.preset)
                    core.units()?.let { u ->
                        Format.units = u
                        stateFlow.update { it.copy(units = u) }
                    }
                } catch (_: Exception) {
                    // the units page can still set them
                }
            }
    }

    /** The pilot and glider take effect; then [onDone]. */
    fun finish(onDone: () -> Unit) {
        val s = stateFlow.value
        viewModelScope.launch {
            try {
                core.setCrew(s.pilot.trim(), null)
                s.plane?.let { core.activatePlane(it) }
            } catch (_: Exception) {
                // Aircraft & crew can still set them
            }
            // after: the next page reads them
            onDone()
        }
    }
}
