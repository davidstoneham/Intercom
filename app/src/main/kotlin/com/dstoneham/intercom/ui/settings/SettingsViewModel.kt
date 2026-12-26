package com.dstoneham.intercom.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dstoneham.intercom.core.IntercomController
import com.dstoneham.intercom.core.PairRepository
import com.dstoneham.intercom.core.SettingsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val preferWifi: Boolean = false,
    val debugOverlay: Boolean = false,
    val loopback: Boolean = false,
    val intercomOn: Boolean = false,
    val pairedName: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsStore,
    private val controller: IntercomController,
    private val pairRepository: PairRepository,
) : ViewModel() {

    val state: StateFlow<SettingsUiState> = combine(
        settings.preferWifi,
        settings.debugOverlay,
        controller.state,
        pairRepository.peerName,
    ) { wifi, debug, intercom, name ->
        SettingsUiState(
            preferWifi = wifi,
            debugOverlay = debug,
            loopback = intercom.loopback,
            intercomOn = intercom.on,
            pairedName = name,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setPreferWifi(value: Boolean) = settings.setPreferWifi(value)

    fun setDebugOverlay(value: Boolean) = settings.setDebugOverlay(value)

    fun setLoopback(value: Boolean) {
        viewModelScope.launch { controller.setLoopback(value) }
    }

    fun forgetPairedDevice() {
        viewModelScope.launch {
            controller.turnOff()
            pairRepository.forget()
        }
    }

    override fun onCleared() {
        // Never leave the one-phone test running when leaving the screen.
        controller.requestStopLoopback()
        super.onCleared()
    }
}
