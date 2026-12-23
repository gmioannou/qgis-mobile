package org.qgisplatform.mobile.map

import android.content.Context
import android.view.View
import android.widget.ImageView
import kotlin.math.ln
import kotlin.math.max
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.android.style.layers.PropertyFactory.rasterFadeDuration
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.layers.PropertyFactory.rasterOpacity
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.Property

/** Project-defined raster tiles, with platform WMS tiles for non-native layers. */
class NativeMapController(context: Context, initialExtent: MapBounds,
    private val onViewport: (MapViewport) -> Unit, private val onFailure: () -> Unit,
    metadata: MapMetadata, platform: String, project: String, token: MapTokenProvider,
    onUnauthorized: () -> Unit, private val onTilesLoading: () -> Unit, private val onTilesReady: () -> Unit, private val onIdentify: (IdentifyPoint) -> Unit) {
    val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private val initial = initialExtent
    private var currentMetadata = metadata
    private var identifiedPoint: IdentifyPoint? = null
    private var deviceLocation: Point? = null
    private var logoWidth = 0
    private var fitted = false
    private var destroyed = false
    private val session = MapTileTransport.open(platform, project, token, onUnauthorized, onFailure)
    private val idle = MapLibreMap.OnCameraIdleListener { emitViewport() }
    private val moving = MapLibreMap.OnCameraMoveStartedListener { if (!destroyed) onTilesLoading() }
    private val click = MapLibreMap.OnMapClickListener { coordinate ->
        val map = map
        if (!destroyed && fitted && map != null && view.width > 0) {
            val bounds = map.projection.visibleRegion.latLngBounds
            val span = (bounds.longitudeEast - bounds.longitudeWest).let { if (it < 0) it + 360 else it }
            val resolution = span * 20037508.342789244 / 180 / (view.width / view.resources.displayMetrics.density)
            if (resolution > 0) onIdentify(IdentifyPoint(coordinate.longitude,
                coordinate.latitude.coerceIn(-MERCATOR_LIMIT, MERCATOR_LIMIT), resolution))
        }
        true
    }
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (fitted) emitViewport() else fitFirstTime()
    }

    init {
        MapLibre.getInstance(context.applicationContext)
        MapTileTransport.install()
        view = object : MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true)) {
            override fun initialiseAttributionView(): ImageView = super.initialiseAttributionView().apply {
                val image = drawable
                if (image != null) {
                    val insetX = (image.intrinsicWidth * 0.15f).toInt()
                    val insetY = (image.intrinsicHeight * 0.15f).toInt()
                    setImageDrawable(android.graphics.drawable.InsetDrawable(image, insetX, insetY, insetX, insetY))
                    layoutParams = layoutParams.apply {
                        width = image.intrinsicWidth
                        height = image.intrinsicHeight
                    }
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
            }
            override fun initialiseLogoView(): ImageView = super.initialiseLogoView().apply {
                val image = drawable
                if (image != null) {
                    layoutParams = layoutParams.apply {
                        width = (image.intrinsicWidth * 0.7f).toInt()
                        height = (image.intrinsicHeight * 0.7f).toInt()
                        logoWidth = width
                    }
                }
            }
        }
        view.onCreate(null)
        view.addOnWillStartLoadingMapListener { if (!destroyed) onTilesLoading() }
        view.addOnDidFinishRenderingFrameListener { fully, _, _ -> if (!destroyed && fitted && fully) onTilesReady() }

        view.addOnLayoutChangeListener(layout)
        view.addOnDidFailLoadingMapListener { if (!destroyed) onFailure() }
        view.getMapAsync { ready ->
            if (!destroyed) {
                map = ready
                val density = view.resources.displayMetrics.density
                ready.uiSettings.setLogoMargins((6 * density).toInt(), 0, 0, (8 * density).toInt())
                ready.uiSettings.setAttributionMargins(logoWidth + (8 * density).toInt(), 0, 0, (4 * density).toInt())
                ready.uiSettings.isZoomGesturesEnabled = true
                ready.uiSettings.isDoubleTapGesturesEnabled = true
                ready.uiSettings.isQuickZoomGesturesEnabled = true
                ready.uiSettings.isScrollGesturesEnabled = true
                ready.uiSettings.isRotateGesturesEnabled = false
                ready.uiSettings.isTiltGesturesEnabled = false
                ready.setMaxZoomPreference(22.0)
                ready.addOnCameraIdleListener(idle)
                ready.addOnMapClickListener(click)
                ready.addOnCameraMoveStartedListener(moving)
                ready.setStyle(Style.Builder().fromJson(EMPTY_STYLE)) { loaded ->
                    if (!destroyed) {
                        style = loaded
                        currentMetadata.layers.forEachIndexed { index, layer ->
                            val native = MapTileSources.nativeFor(layer, platform)
                            val tiles = TileSet("2.2.0", native?.template ?: MapTileSources.platformTemplate(platform, project, layer.name, session)).apply {
                                minZoom = (native?.minZoom ?: 0).toFloat()
                                maxZoom = (native?.maxZoom ?: 22).toFloat()
                            }
                            val source = "project-source-$index"
                            loaded.addSource(RasterSource(source, tiles, native?.tileSize ?: 512).apply {
                                if (native == null) {
                                    // WMS text/symbols must not be previewed using enlarged parent tiles.
                                    setPrefetchZoomDelta(0)
                                    setMaxOverscaleFactorForParentTiles(0)
                                    setVolatile(true)
                                }
                            })
                            loaded.addLayer(RasterLayer("project-layer-$index", source).withProperties(
                                rasterFadeDuration(if (native == null) 0f else 150f), rasterOpacity(if (native != null) layer.opacity else 1f),
                                visibility(if (layer.visible) Property.VISIBLE else Property.NONE)))
                        }
                        loaded.addSource(GeoJsonSource("identify-point", FeatureCollection.fromFeatures(emptyArray())))
                        loaded.addLayer(CircleLayer("identify-point", "identify-point").withProperties(
                            circleRadius(7f), circleColor("#1976B9"), circleStrokeWidth(2f), circleStrokeColor("#FFFFFF")))
                        loaded.addSource(GeoJsonSource("device-location", FeatureCollection.fromFeatures(emptyArray())))
                        loaded.addLayer(CircleLayer("device-location-halo", "device-location").withProperties(
                            circleRadius(13f), circleColor("#1976B9"), circleOpacity(0.18f)))
                        loaded.addLayer(CircleLayer("device-location-dot", "device-location").withProperties(
                            circleRadius(6f), circleColor("#1976B9"), circleStrokeWidth(2.5f), circleStrokeColor("#FFFFFF")))
                        setIdentifyPoint(identifiedPoint)
                        updateDeviceLocation()
                        fitFirstTime()
                    }
                }
            }
        }
    }

    private fun fitFirstTime() {
        val map = map ?: return
        if (destroyed || fitted || style == null || view.width == 0 || view.height == 0) return
        fitted = true
        val widthDp = view.width / view.resources.displayMetrics.density
        map.setMinZoomPreference(max(0.0, ln(widthDp / 512.0) / ln(2.0)))
        fit(initial)
    }

    fun fit(bounds: MapBounds = initial) {
        val map = map ?: return
        if (view.width <= 0 || view.height <= 0) return
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(
            LatLngBounds.from(bounds.north, bounds.east.coerceAtMost(180.0), bounds.south, bounds.west.coerceAtLeast(-180.0)),
            (24 * view.resources.displayMetrics.density).toInt()))
        view.post { if (!destroyed) emitViewport() }
    }

    fun locate(latitude: Double, longitude: Double) {
        setDeviceLocation(latitude, longitude)
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(latitude, longitude), 16.0))
    }

    fun zoom(delta: Double) { map?.animateCamera(CameraUpdateFactory.zoomBy(delta)) }

    private fun emitViewport() {
        val map = map ?: return
        if (destroyed || !fitted || view.width <= 0 || view.height <= 0) return
        val bounds = map.projection.visibleRegion.latLngBounds
        val west = bounds.longitudeWest
        val east = if (bounds.longitudeEast < west) bounds.longitudeEast + 360 else bounds.longitudeEast
        runCatching { MapViewport.fit(MapBounds.geographic(west, bounds.latitudeSouth, east, bounds.latitudeNorth),
            view.width, view.height, view.resources.displayMetrics.density) }.getOrNull()?.let(onViewport)
    }

    fun setVisibility(metadata: MapMetadata) {
        currentMetadata = metadata
        val style = style ?: return
        metadata.layers.forEachIndexed { index, layer ->
            style.getLayer("project-layer-$index")?.setProperties(visibility(if (layer.visible) Property.VISIBLE else Property.NONE))
        }
    }

    fun setDeviceLocation(latitude: Double?, longitude: Double?) {
        deviceLocation = if (latitude != null && longitude != null) Point.fromLngLat(longitude, latitude) else null
        updateDeviceLocation()
    }

    private fun updateDeviceLocation() {
        val source = style?.getSourceAs<GeoJsonSource>("device-location") ?: return
        val point = deviceLocation
        if (point == null) source.setGeoJson(FeatureCollection.fromFeatures(emptyArray())) else source.setGeoJson(point)
    }

    fun setIdentifyPoint(point: IdentifyPoint?) {
        identifiedPoint = point
        val source = style?.getSourceAs<GeoJsonSource>("identify-point") ?: return
        if (point == null) source.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        else source.setGeoJson(Point.fromLngLat(point.longitude, point.latitude))
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        MapTileTransport.close(session)
        map?.removeOnCameraIdleListener(idle)
        map?.removeOnMapClickListener(click)
        map?.removeOnCameraMoveStartedListener(moving)
        view.removeOnLayoutChangeListener(layout)
        view.onDestroy()
        map = null
        style = null
    }

    companion object {
        private const val EMPTY_STYLE = """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#f6f9fc"}}]}"""
    }
}
