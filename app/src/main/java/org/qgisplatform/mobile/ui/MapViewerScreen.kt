package org.qgisplatform.mobile.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.launch
import android.content.ComponentCallbacks
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.map.*

@Composable
fun MapViewerRoute(platform: String, projectName: String, projectTitle: String, token: MapTokenProvider,
    onUnauthorized: () -> Unit, onBack: () -> Unit, autoLocate: Boolean = true) {
    val model: MapViewerViewModel = viewModel()
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)
    DisposableEffect(platform, projectName) { onDispose { model.clear() } }
    LaunchedEffect(platform, projectName) { model.load(platform, projectName, token, onUnauthorized) }
    MapViewerScreen(state, projectTitle, platform, onBack, model::retry, model::render, model::rendererFailed,
        projectName, token, model::tileUnauthorized, model::tilesLoading, model::tilesReady, model::selectBasemap, model::identify, model::dismissIdentify, model::retryIdentify, autoLocate)
}

@Composable
internal fun MapViewerScreen(state: MapViewerState, title: String, platform: String, onBack: () -> Unit,
    onRetry: () -> Unit, onViewport: (MapViewport) -> Unit, onRendererFailed: () -> Unit,
    project: String, token: MapTokenProvider, onUnauthorized: () -> Unit, onTilesLoading: () -> Unit,
    onTilesReady: () -> Unit, onBasemap: (String) -> Unit, onIdentify: (IdentifyPoint) -> Unit,
    onDismissIdentify: () -> Unit, onRetryIdentify: () -> Unit, autoLocate: Boolean) {
    val dlsRequests = remember(platform, project) { mutableStateMapOf<Any, Unit>() }
    Scaffold { insets ->
        Column(Modifier.fillMaxSize().padding(insets)) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().height(64.dp).padding(end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back_to_projects), tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(state.metadata?.title?.ifBlank { title } ?: title, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = onRetry, enabled = !state.loading) {
                        Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh_map), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            // Reserve the slot so loading feedback never resizes the map and triggers another render.
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (state.loading || state.rendering || state.identify?.loading == true || dlsRequests.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val metadata = state.metadata
            if (metadata == null) {
                Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (state.error == null) {
                            Text(stringResource(R.string.loading_map))
                        } else {
                            Text(stringResource(state.error.messageResource()), color = MaterialTheme.colorScheme.error)
                            Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                        }
                    }
                }
            } else {
                IdentifySheet(state.identify, onDismissIdentify, onRetryIdentify, platform, token,
                    { onDismissIdentify(); onUnauthorized() }, Modifier.fillMaxWidth().weight(1f),
                    onDlsLoadingChange = { key, loading ->
                        if (loading) dlsRequests[key] = Unit else dlsRequests.remove(key)
                    }) {
                    NativeMapCanvas(state, metadata, onViewport, onRendererFailed, onRetry, Modifier.fillMaxSize(),
                        platform, project, token, onUnauthorized, onTilesLoading, onTilesReady, onBasemap, onIdentify, autoLocate)
                }
            }
        }
    }
}

@Composable
private fun NativeMapCanvas(state: MapViewerState, metadata: MapMetadata, onViewport: (MapViewport) -> Unit,
    onRendererFailed: () -> Unit, onRetry: () -> Unit, modifier: Modifier,
    platform: String, project: String, token: MapTokenProvider, onUnauthorized: () -> Unit,
    onTilesLoading: () -> Unit, onTilesReady: () -> Unit, onBasemap: (String) -> Unit, onIdentify: (IdentifyPoint) -> Unit, autoLocate: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val viewportCallback by rememberUpdatedState(onViewport)
    val failureCallback by rememberUpdatedState(onRendererFailed)
    val unauthorizedCallback by rememberUpdatedState(onUnauthorized)
    val loadingCallback by rememberUpdatedState(onTilesLoading)
    val readyCallback by rememberUpdatedState(onTilesReady)
    val tokenCallback by rememberUpdatedState(token)
    val identifyCallback by rememberUpdatedState(onIdentify)
    val controller = remember(context, platform, project, state.tileRevision) {
        NativeMapController(context, state.viewport?.bounds ?: metadata.extent, { viewportCallback(it) }, { failureCallback() },
            metadata, platform, project, { tokenCallback() }, { unauthorizedCallback() }, { loadingCallback() }, { readyCallback() }, { identifyCallback(it) })
    }
    val currentController by rememberUpdatedState(controller)
    val scope = rememberCoroutineScope()
    var locating by remember { mutableStateOf(false) }
    var locationLatitude by rememberSaveable(platform, project) { mutableStateOf<Double?>(null) }
    var locationLongitude by rememberSaveable(platform, project) { mutableStateOf<Double?>(null) }
    var locationMessage by remember { mutableStateOf<Int?>(null) }
    fun locate() {
        if (locating) return
        locating = true
        locationMessage = null
        scope.launch {
            try {
                val location = currentDeviceLocation(context)
                if (location != null) {
                    locationLatitude = location.latitude
                    locationLongitude = location.longitude
                    currentController.locate(location.latitude, location.longitude)
                } else locationMessage = R.string.location_unavailable
            } finally { locating = false }
        }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) locate()
        else locationMessage = R.string.location_permission_denied
    }
    fun requestLocation() {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) locate()
        else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    var autoLocationStarted by rememberSaveable(platform, project) { mutableStateOf(false) }
    LaunchedEffect(platform, project, state.viewport != null, autoLocate) {
        if (autoLocate && state.viewport != null && !autoLocationStarted) {
            autoLocationStarted = true
            requestLocation()
        }
    }
    DisposableEffect(controller, lifecycle) {
        var started = false
        var resumed = false
        fun start() { if (!started) { controller.view.onStart(); started = true } }
        fun resume() { start(); if (!resumed) { controller.view.onResume(); resumed = true } }
        fun pause() { if (resumed) { controller.view.onPause(); resumed = false } }
        fun stop() { pause(); if (started) { controller.view.onStop(); started = false } }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE -> pause()
                Lifecycle.Event.ON_STOP -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { controller.view.onLowMemory() }
        }
        context.applicationContext.registerComponentCallbacks(callbacks)
        onDispose {
            lifecycle.removeObserver(observer)
            context.applicationContext.unregisterComponentCallbacks(callbacks)
            stop()
            controller.destroy()
        }
    }
    LaunchedEffect(controller, metadata) { controller.setVisibility(metadata) }
    LaunchedEffect(controller, locationLatitude, locationLongitude) { controller.setDeviceLocation(locationLatitude, locationLongitude) }
    LaunchedEffect(controller, state.identify?.point) { controller.setIdentifyPoint(state.identify?.point) }
    val ready = stringResource(if (state.tilesReady) R.string.map_ready else R.string.loading_map)
    val description = stringResource(R.string.interactive_map)
    Box(modifier.testTag("map_canvas").semantics { stateDescription = ready }) {
        // Refresh replaces the controller; replace its native view in the composition too.
        key(controller) {
            AndroidView(factory = { controller.view.apply { contentDescription = description } }, modifier = Modifier.fillMaxSize())
        }
        if (metadata.layers.any { it.exclusiveGroup != null }) {
            var showBasemaps by remember(platform, project) { mutableStateOf(false) }
            Surface(Modifier.align(Alignment.TopEnd).padding(16.dp), shape = RectangleShape, shadowElevation = 4.dp) {
                MapControlButton(onClick = { showBasemaps = true }) {
                    Icon(painterResource(R.drawable.ic_layers), modifier = Modifier.size(20.dp), contentDescription = stringResource(R.string.basemap), tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (showBasemaps) BasemapSelector(metadata, platform, project, token, onBasemap, onDismiss = { showBasemaps = false })
        }
        Surface(Modifier.align(Alignment.BottomEnd).padding(16.dp), shape = RectangleShape, shadowElevation = 3.dp) {
            Column {
                MapControlButton(enabled = !locating, onClick = {
                    requestLocation()
                }) {
                    if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(painterResource(R.drawable.ic_location), modifier = Modifier.size(20.dp), contentDescription = stringResource(R.string.current_location), tint = MaterialTheme.colorScheme.primary)
                }
                HorizontalDivider(Modifier.width(40.dp))
                MapControlButton(onClick = { controller.fit(metadata.extent) }) {
                    Icon(painterResource(R.drawable.ic_extent), modifier = Modifier.size(20.dp), contentDescription = stringResource(R.string.project_extent), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 80.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            locationMessage?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RectangleShape) {
                    TextButton(onClick = { locationMessage = null }) { Text(stringResource(message)) }
                }
            }
            if (metadata.attribution.isNotBlank()) Surface(shape = RectangleShape) {
                Text(metadata.attribution, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(6.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            state.error?.let { error ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RectangleShape) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(stringResource(error.messageResource()), color = MaterialTheme.colorScheme.onErrorContainer)
                        TextButton(onClick = onRetry, enabled = !state.rendering) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapControlButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(40.dp), content = content)
    }
}

private fun MapError.messageResource(): Int = when (this) {
    MapError.NETWORK -> R.string.map_network_error
    MapError.ACCESS_DENIED -> R.string.map_access_denied
    MapError.INVALID_RESPONSE, MapError.INVALID_PROJECT -> R.string.map_project_error
    MapError.NO_LAYERS -> R.string.map_no_layers
    MapError.RENDERER -> R.string.map_renderer_error
}
