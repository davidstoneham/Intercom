package com.dstoneham.intercom.ui.pairing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dstoneham.intercom.core.IntercomController
import com.dstoneham.intercom.core.PairRepository
import com.dstoneham.intercom.link.PairingManager
import com.dstoneham.intercom.link.PairingState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface PairingUi {
    data object Searching : PairingUi
    data class Confirm(val code: String, val waitingForPeer: Boolean) : PairingUi
    data class Done(val peerName: String) : PairingUi
    data class Failed(val reason: String) : PairingUi
}

fun PairingState.toUi(confirmedLocally: Boolean): PairingUi = when (this) {
    is PairingState.Searching -> PairingUi.Searching
    is PairingState.ConfirmCode -> PairingUi.Confirm(code, confirmedLocally)
    is PairingState.Done -> PairingUi.Done(peer.name)
    is PairingState.Failed -> PairingUi.Failed(reason)
}

@HiltViewModel
class PairingViewModel @Inject constructor(
    private val controller: IntercomController,
    private val pairingManager: PairingManager,
    private val pairRepository: PairRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow<PairingUi>(PairingUi.Searching)
    val ui: StateFlow<PairingUi> = _ui.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var confirmedLocally = false

    init {
        begin()
    }

    /** Starts (or restarts) pairing. The intercom is switched off first: it uses the same radios. */
    fun begin() {
        job?.cancel()
        confirmedLocally = false
        _ui.value = PairingUi.Searching
        job = viewModelScope.launch(Dispatchers.IO) {
            controller.turnOff()
            pairingManager.start().collect { s ->
                _ui.value = s.toUi(confirmedLocally)
                if (s is PairingState.Done) pairRepository.refresh()
            }
        }
    }

    fun confirm() {
        confirmedLocally = true
        val current = _ui.value
        if (current is PairingUi.Confirm) _ui.value = current.copy(waitingForPeer = true)
        pairingManager.confirm()
    }

    fun cancel() {
        pairingManager.cancel()
    }

    override fun onCleared() {
        pairingManager.cancel()
        super.onCleared()
    }
}
