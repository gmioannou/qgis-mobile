package org.qgisplatform.mobile.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure

data class MapViewerState(
    val metadata: MapMetadata? = null,
    val loading: Boolean = true,
    val rendering: Boolean = false,
    val viewport: MapViewport? = null,
    val tilesReady: Boolean = false,
    val tileRevision: Int = 0,
    val error: MapError? = null,
    val identify: IdentifyState? = null,
)

class MapViewerViewModel(private val service: MapService = MapRepository()) : ViewModel() {
    private val mutableState = MutableStateFlow(MapViewerState())
    val state = mutableState.asStateFlow()
    private var metadataJob: Job? = null
    private var identifyJob: Job? = null
    private var identifyGeneration = 0
    private var generation = 0
    private var platform = ""
    private var project = ""
    private var token: MapTokenProvider = { null }
    private var unauthorized: () -> Unit = {}

    fun load(platform: String, project: String, token: MapTokenProvider, onUnauthorized: () -> Unit) {
        clear()
        this.platform = platform; this.project = project; this.token = token; unauthorized = onUnauthorized
        val current = generation
        metadataJob = viewModelScope.launch {
            try {
                val metadata = service.metadata(platform, project, token)
                if (current == generation) mutableState.value = state.value.copy(metadata = metadata, loading = false, rendering = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (current == generation) {
                    mutableState.value = state.value.copy(loading = false, error = (e as? MapFailure)?.reason ?: MapError.NETWORK)
                    if (e is AuthFailure && e.reason == AuthError.SESSION_EXPIRED) unauthorized()
                }
            }
        }
    }

    fun render(viewport: MapViewport) { mutableState.value = state.value.copy(viewport = viewport) }
    fun tilesLoading() { if (state.value.error == null) mutableState.value = state.value.copy(rendering = true) }
    fun tilesReady() { mutableState.value = state.value.copy(tilesReady = true, rendering = false) }
    fun rendererFailed() { mutableState.value = state.value.copy(rendering = false, error = MapError.NETWORK) }
    fun tileUnauthorized() { unauthorized() }

    fun selectBasemap(name: String) {
        val metadata = state.value.metadata ?: return
        val selected = metadata.layers.find { it.name == name } ?: return
        val group = selected.exclusiveGroup ?: return
        if (selected.visible) return
        dismissIdentify()
        mutableState.value = state.value.copy(metadata = metadata.copy(layers = metadata.layers.map {
            if (it.exclusiveGroup == group) it.copy(visible = it.name == name) else it
        }), tilesReady = false, rendering = true, error = null)
    }

    fun identify(point: IdentifyPoint) {
        val metadata = state.value.metadata ?: return
        identifyJob?.cancel()
        val request = ++identifyGeneration
        val current = generation
        mutableState.value = state.value.copy(identify = IdentifyState(point,
            loading = metadata.identifyLayers.isNotEmpty(), error = if (metadata.identifyLayers.isEmpty()) MapError.NO_LAYERS else null))
        if (metadata.identifyLayers.isEmpty()) return
        identifyJob = viewModelScope.launch {
            try {
                val features = service.identify(platform, project, metadata, point, token)
                if (current == generation && request == identifyGeneration)
                    mutableState.value = state.value.copy(identify = IdentifyState(point, loading = false, features = features))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (current == generation && request == identifyGeneration) {
                    mutableState.value = state.value.copy(identify = IdentifyState(point, loading = false,
                        error = (e as? MapFailure)?.reason ?: MapError.NETWORK))
                    if (e is AuthFailure && e.reason == AuthError.SESSION_EXPIRED) {
                        dismissIdentify()
                        unauthorized()
                    }
                }
            }
        }
    }

    fun retryIdentify() { state.value.identify?.point?.let(::identify) }
    fun dismissIdentify() {
        identifyGeneration++
        identifyJob?.cancel()
        mutableState.value = state.value.copy(identify = null)
    }

    fun retry() {
        if (state.value.metadata == null) load(platform, project, token, unauthorized)
        else mutableState.value = state.value.copy(tileRevision = state.value.tileRevision + 1, error = null, rendering = true, tilesReady = false)
    }

    fun clear() {
        generation++
        identifyGeneration++
        identifyJob?.cancel()
        metadataJob?.cancel()
        mutableState.value = MapViewerState()
    }
}
