package com.dextral.fileshare.ui

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Navigation requested from outside the composition (notifications); replayed once if the UI isn't up yet. */
object NavRequests {
    private val _flow = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 1)
    val flow: SharedFlow<String> = _flow

    fun request(route: String) {
        _flow.tryEmit(route)
    }
}
