package com.dstoneham.intercom.ui.home

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.dstoneham.intercom.core.IntercomController
import com.dstoneham.intercom.core.IntercomUiState
import com.dstoneham.intercom.core.PairRepository
import com.dstoneham.intercom.service.IntercomService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val controller: IntercomController,
    pairRepository: PairRepository,
) : ViewModel() {

    val state: StateFlow<IntercomUiState> = controller.state
    val peerName: StateFlow<String?> = pairRepository.peerName

    fun setIntercomOn(on: Boolean) {
        if (on) {
            ContextCompat.startForegroundService(context, IntercomService.startIntent(context))
        } else {
            controller.requestTurnOff()
        }
    }

    fun setPttMode(enabled: Boolean) = controller.setPttMode(enabled)

    fun setPttHeld(held: Boolean) = controller.setPttHeld(held)

    fun toggleMuted() = controller.toggleMuted()
}
