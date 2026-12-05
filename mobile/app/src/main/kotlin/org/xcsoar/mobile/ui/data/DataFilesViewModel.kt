// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.data

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.xcsoar.mobile.core.DataFile
import org.xcsoar.mobile.core.DataStatus
import org.xcsoar.mobile.core.XcsoarCore
import org.xcsoar.mobile.core.addDataFile
import org.xcsoar.mobile.core.removeDataFile
import org.xcsoar.mobile.ui.UiText
import org.xcsoar.mobile.ui.toText

data class DataFilesState(
    /** null until the core has answered. */
    val status: DataStatus? = null,
    /** The kind being copied and loaded, if any. */
    val busy: DataFile? = null,
    val error: UiText? = null,
)

/**
 * The map, airspace, waypoint and RASP files the core uses.
 *
 * @param importFile copies a picked document (by URI) into XCSoarData
 * and returns the path of the copy; Android code, kept out of here
 */
class DataFilesViewModel(
    private val core: XcsoarCore,
    private val importFile: suspend (uri: String, kind: DataFile) -> String,
) : ViewModel() {
    private val stateFlow = MutableStateFlow(DataFilesState())
    val state: StateFlow<DataFilesState> = stateFlow.asStateFlow()

    init {
        refresh()
    }

    fun refresh() = run(null) { }

    /**
     * Copy the picked files into XCSoarData and load them: beside the
     * files in use for airspace and waypoints, in place of the file
     * otherwise.
     */
    fun choose(kind: DataFile, uris: List<String>) = run(kind) {
        val paths = uris.map { importFile(it, kind) }
        core.addDataFile(kind, *paths.toTypedArray())
    }

    /** Stop using one file; the copy stays in XCSoarData. */
    fun remove(kind: DataFile, path: String) = run(kind) {
        core.removeDataFile(kind, path)
    }

    private fun run(kind: DataFile?, action: suspend () -> Unit) {
        stateFlow.update { it.copy(busy = kind, error = null) }
        viewModelScope.launch {
            val error = try {
                action()
                null
            } catch (e: Exception) {
                e.toText()
            }
            val status = try {
                core.dataStatus()
            } catch (e: Exception) {
                null
            }
            stateFlow.update { DataFilesState(status ?: it.status, busy = null, error = error) }
        }
    }
}
