package com.dstoneham.intercom.core

import com.dstoneham.intercom.link.PairStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Observable view of the single paired peer's name (null when unpaired). */
class PairRepository(private val pairStore: PairStore) {
    private val _peerName = MutableStateFlow<String?>(null)
    val peerName: StateFlow<String?> = _peerName.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        _peerName.value = pairStore.load()?.name
    }

    fun forget() {
        pairStore.clear()
        refresh()
    }
}
