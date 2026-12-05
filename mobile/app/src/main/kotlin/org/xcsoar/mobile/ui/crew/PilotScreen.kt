// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.crew

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.xcsoar.mobile.R
import org.xcsoar.mobile.core.WeGlideSettings
import org.xcsoar.mobile.core.WeGlideSignIn
import org.xcsoar.mobile.core.WeGlideSignInState
import org.xcsoar.mobile.core.XcsoarCore
import org.xcsoar.mobile.ui.ActionButton
import org.xcsoar.mobile.ui.InputField
import org.xcsoar.mobile.ui.PageLayout
import org.xcsoar.mobile.ui.ScreenHeader
import org.xcsoar.mobile.ui.UiText
import org.xcsoar.mobile.ui.flight.Caption
import org.xcsoar.mobile.ui.text
import org.xcsoar.mobile.ui.theme.XcsTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** The pilot's name (IGC file) and WeGlide account, as edited. */
data class PilotState(
    val loaded: Boolean = false,
    val pilot: String = "",
    val weGlideEnabled: Boolean = false,
    /** Digits only; empty if not set. */
    val pilotId: String = "",
    /** "YYYY-MM-DD", or empty. */
    val birthdate: String = "",
    /** Signed in to WeGlide: no pilot ID or date of birth needed. */
    val signedIn: Boolean = false,
    /** Asking WeGlide for a sign-in code. */
    val signInStarting: Boolean = false,
    /** The code to enter on weglide.com while the sign-in waits for it. */
    val signIn: WeGlideSignIn? = null,
    val saved: Boolean = false,
    val error: UiText? = null,
)

class PilotViewModel(private val core: XcsoarCore) : ViewModel() {
    private val stateFlow = MutableStateFlow(PilotState())
    val state: StateFlow<PilotState> = stateFlow.asStateFlow()

    fun load() {
        viewModelScope.launch {
            val crew = core.crew()
            val weGlide = core.weGlideSettings() ?: WeGlideSettings()
            stateFlow.value = PilotState(
                loaded = true, pilot = crew?.pilot.orEmpty(), weGlideEnabled = weGlide.enabled,
                pilotId = weGlide.pilotId.takeIf { it > 0 }?.toString().orEmpty(),
                birthdate = weGlide.birthdate, signedIn = weGlide.signedIn,
                signIn = stateFlow.value.signIn, signInStarting = stateFlow.value.signInStarting)
        }
    }

    private var signInJob: Job? = null

    /** Ask WeGlide for a code, then wait for the pilot to enter it. */
    fun startSignIn() {
        if (signInJob?.isActive == true) return
        stateFlow.update { it.copy(signInStarting = true, error = null) }
        signInJob = viewModelScope.launch {
            val code = try {
                core.startWeGlideSignIn()
            } catch (_: Exception) {
                stateFlow.update {
                    it.copy(signInStarting = false, error = text(R.string.pilot_signin_failed))
                }
                return@launch
            }
            stateFlow.update { it.copy(signInStarting = false, signIn = code) }
            var wait = code.interval
            while (true) {
                delay(wait.coerceAtLeast(1) * 1000L)
                val poll = try {
                    core.pollWeGlideSignIn()
                } catch (_: Exception) {
                    // the network again at the next poll; the core ends it when the code expires
                    continue
                }
                when (poll.state) {
                    WeGlideSignInState.PENDING -> wait = poll.waitSeconds.takeIf { it > 0 } ?: code.interval
                    WeGlideSignInState.SIGNED_IN -> {
                        // signing in is asking for the uploads; the core forgot the ID and date of birth
                        try {
                            core.setWeGlideSettings(WeGlideSettings(enabled = true))
                        } catch (_: Exception) {
                        }
                        stateFlow.update {
                            it.copy(signIn = null, signedIn = true, weGlideEnabled = true,
                                    pilotId = "", birthdate = "")
                        }
                        return@launch
                    }
                    WeGlideSignInState.DENIED, WeGlideSignInState.EXPIRED -> {
                        stateFlow.update {
                            it.copy(signIn = null, error = text(
                                if (poll.state == WeGlideSignInState.DENIED) R.string.pilot_signin_denied
                                else R.string.pilot_signin_expired))
                        }
                        return@launch
                    }
                    WeGlideSignInState.NONE -> {
                        stateFlow.update { it.copy(signIn = null) }
                        return@launch
                    }
                }
            }
        }
    }

    fun cancelSignIn() {
        if (signInJob?.isActive != true) return
        signInJob?.cancel()
        core.cancelWeGlideSignIn()
        stateFlow.update { it.copy(signIn = null, signInStarting = false) }
    }

    fun signOut() {
        viewModelScope.launch {
            try {
                core.signOutOfWeGlide()
                stateFlow.update { it.copy(signedIn = false, error = null) }
            } catch (_: Exception) {
                stateFlow.update { it.copy(error = text(R.string.crew_could_not_save)) }
            }
        }
    }

    override fun onCleared() = cancelSignIn()

    fun setPilot(value: String) = stateFlow.update { it.copy(pilot = value, saved = false) }

    fun setWeGlideEnabled(value: Boolean) =
        stateFlow.update { it.copy(weGlideEnabled = value, saved = false) }

    fun setPilotId(value: String) =
        stateFlow.update { it.copy(pilotId = value.filter(Char::isDigit).take(9), saved = false) }

    fun setBirthdate(value: String) = stateFlow.update { it.copy(birthdate = value, saved = false) }

    fun save(onSaved: () -> Unit) {
        val s = stateFlow.value
        viewModelScope.launch {
            try {
                core.setCrew(s.pilot.trim(), null)
                core.setWeGlideSettings(WeGlideSettings(
                    s.weGlideEnabled, s.pilotId.toIntOrNull() ?: 0, s.birthdate))
                stateFlow.update { it.copy(saved = true, error = null) }
                onSaved()
            } catch (_: Exception) {
                stateFlow.update { it.copy(error = text(R.string.crew_could_not_save)) }
            }
        }
    }
}

@Composable
fun PilotScreen(viewModel: PilotViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.load() }
    // the view model outlives the page: no sign-in waiting unseen
    DisposableEffect(viewModel) { onDispose(viewModel::cancelSignIn) }
    BackHandler(onBack = onBack)
    val uri = LocalUriHandler.current
    PilotContent(state, viewModel::setPilot, viewModel::setWeGlideEnabled,
                 viewModel::setPilotId, viewModel::setBirthdate,
                 onSignIn = viewModel::startSignIn, onCancelSignIn = viewModel::cancelSignIn,
                 onSignOut = viewModel::signOut,
                 onOpen = { runCatching { uri.openUri(it) } },
                 onSave = { viewModel.save(onBack) }, onBack = onBack)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PilotContent(
    state: PilotState,
    onPilot: (String) -> Unit,
    onWeGlideEnabled: (Boolean) -> Unit,
    onPilotId: (String) -> Unit,
    onBirthdate: (String) -> Unit,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onSignOut: () -> Unit,
    /** Open a web page. */
    onOpen: (String) -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = XcsTheme.colors
    var pickDate by rememberSaveable { mutableStateOf(false) }
    PageLayout(bottom = {
        ActionButton(stringResource(R.string.save), primary = true, enabled = state.loaded,
                     modifier = Modifier.weight(1f), onClick = onSave)
    }) {
        ScreenHeader(stringResource(R.string.pilot_title), onBack)

        Caption(stringResource(R.string.pilot), Modifier.padding(start = 4.dp))
        InputField(state.pilot, onPilot, stringResource(R.string.pilot_igc_name),
                   capitalization = KeyboardCapitalization.Words)

        Caption("WeGlide", Modifier.padding(start = 4.dp))
        Row(Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .background(colors.panel, RoundedCornerShape(12.dp))
                .toggleable(state.weGlideEnabled, role = Role.Switch,
                            onValueChange = onWeGlideEnabled)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.pilot_upload), color = colors.text, fontSize = 17.sp,
                 fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Switch(state.weGlideEnabled, onCheckedChange = null,
                   colors = SwitchDefaults.colors(checkedTrackColor = colors.selected))
        }

        val signIn = state.signIn
        if (state.weGlideEnabled && state.signedIn) {
            Row(Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .background(colors.panel, RoundedCornerShape(12.dp))
                    .padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.pilot_signed_in), color = colors.text,
                     fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                     modifier = Modifier.weight(1f))
                ActionButton(stringResource(R.string.pilot_signout), onClick = onSignOut)
            }
        } else if (state.weGlideEnabled && signIn != null) {
            Column(Modifier
                    .fillMaxWidth()
                    .background(colors.panel, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pilot_signin_code), color = colors.textSecondary,
                     fontSize = 15.sp)
                Text(signIn.userCode, color = colors.text, fontSize = 32.sp,
                     fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text(stringResource(R.string.pilot_signin_waiting), color = colors.textSecondary,
                     fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton(stringResource(R.string.pilot_signin_open), primary = true,
                                 modifier = Modifier.weight(1f)) { onOpen(signIn.link) }
                    ActionButton(stringResource(R.string.cancel), outlined = true,
                                 onClick = onCancelSignIn)
                }
            }
        } else if (state.weGlideEnabled) {
            ActionButton(stringResource(R.string.pilot_signin), outlined = true,
                         enabled = !state.signInStarting,
                         modifier = Modifier.fillMaxWidth(), onClick = onSignIn)
            Text(stringResource(R.string.pilot_signin_hint),
                 color = colors.textSecondary, fontSize = 15.sp,
                 modifier = Modifier.padding(horizontal = 4.dp))

            Caption(stringResource(R.string.pilot_or_id), Modifier.padding(start = 4.dp))
            InputField(state.pilotId, onPilotId, stringResource(R.string.pilot_weglide_id),
                       keyboardType = KeyboardType.Number)
            Text(stringResource(R.string.pilot_id_hint),
                 color = colors.textSecondary, fontSize = 15.sp,
                 modifier = Modifier.padding(horizontal = 4.dp))
            Row(Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .background(colors.panel, RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { pickDate = true }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.pilot_birthdate), color = colors.text, fontSize = 17.sp,
                     fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(state.birthdate.ifEmpty { stringResource(R.string.waypoints_set) }, color = colors.text, fontSize = 17.sp)
            }
            Text(stringResource(R.string.pilot_birthdate_hint),
                 color = colors.textSecondary, fontSize = 15.sp,
                 modifier = Modifier.padding(horizontal = 4.dp))
        }

        state.error?.let { Text(it.text(), color = colors.warning, fontSize = 16.sp) }
    }

    if (pickDate) {
        val initial = runCatching { LocalDate.parse(state.birthdate) }.getOrNull()
            ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let {
                        onBirthdate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC)
                                        .toLocalDate().toString())
                    }
                    pickDate = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(picker) }
    }
}
