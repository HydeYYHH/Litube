package com.hhst.youtubelite.data.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object LibraryChanges {
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()
    fun changed() { _revision.update { it + 1 } }
}
