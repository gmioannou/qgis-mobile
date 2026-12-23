package org.qgisplatform.mobile.connection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ConnectionState(
    val input: String = "",
    val savedOrigin: String? = null,
    val verifiedOrigin: String? = null,
    val busy: Boolean = false,
    val error: ConnectionError? = null,
)

class ConnectionViewModel(
    private val checker: PlatformChecker,
    private val store: ConnectionStore,
) : ViewModel() {
    private val saved = store.load()?.value
    private val mutableState = MutableStateFlow(ConnectionState(input = saved.orEmpty(), savedOrigin = saved))
    val state = mutableState.asStateFlow()

    fun edit(input: String) {
        if (state.value.busy) return
        mutableState.value = state.value.copy(input = input, verifiedOrigin = null, error = null)
    }

    fun connect() {
        if (state.value.busy) return
        val origin = try {
            PlatformOrigin.parse(state.value.input)
        } catch (_: IllegalArgumentException) {
            mutableState.value = state.value.copy(error = ConnectionError.INVALID_URL, verifiedOrigin = null)
            return
        }
        mutableState.value = state.value.copy(busy = true, error = null, verifiedOrigin = null)
        viewModelScope.launch {
            try {
                checker.check(origin)
                store.save(origin)
                mutableState.value = state.value.copy(
                    input = origin.value, savedOrigin = origin.value,
                    verifiedOrigin = origin.value, busy = false,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = state.value.copy(
                    busy = false,
                    error = (failure as? ConnectionFailure)?.reason ?: ConnectionError.UNREACHABLE,
                )
            }
        }
    }

    fun forget() {
        if (state.value.busy) return
        mutableState.value = state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                store.clear()
                mutableState.value = ConnectionState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = state.value.copy(busy = false, error = ConnectionError.SAVE_FAILED)
            }
        }
    }
}
