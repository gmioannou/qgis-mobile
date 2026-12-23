# Android map viewer

Ready projects open a full-screen MapLibre Native map. The header shows the
project title and refresh. A floating layers button opens a
basemap bottom sheet with project thumbnails, selected borders, and checkmarks. Back returns to the catalog.

## Project-defined tiles

The viewer reads leaf layer names, inherited visibility, opacity, attribution,
and bottom-to-top drawing order from WMS `GetProjectSettings`. `PROJECTINFO`
supplies the authored initial extent, native sources, and mutually exclusive
layer groups. Matching uses the published short name or layer name; ambiguous
or missing matches keep the WMS fallback.

Each project layer becomes a separate raster source in its published order:

- HTTPS XYZ sources use their project URL template, 256 px tiles, and zoom limits.
- ArcGIS MapServer sources use 512 px export tiles.
- Other sources, including WMS, HTTP-only sources, unsupported templates, and
  same-origin sources requiring platform authorization, use 512 px transparent
  WMS 1.1.1 PNG tiles through the platform `/ows` gateway (EPSG:3857).

There is no hardcoded provider or shared basemap list. The basemap selector changes
visibility within the project's mutually exclusive groups, retaining overlays
and the camera position. Default visibility is preserved. Native tiles load
progressively and can be reused during navigation. There is no longer a
full-screen GetMap image or camera-idle rendering debounce. WMS sources disable
low-resolution prefetch, overscaled parent previews, and raster fading so labels
and symbols appear at the requested tile resolution. WMS layers can briefly be
absent while those tiles load. Their sources are volatile (no persistent storage).

## Transport and lifecycle

Metadata and platform tiles obtain a fresh token from the shared session manager.
A session-scoped HTTP interceptor attaches it only to the exact selected HTTPS
origin, `/ows` path, project, and GetMap request. An opaque local session marker
is removed before sending the request. External basemap requests receive no
platform Authorization header. Redirects are disabled. Closed sessions reject
queued platform requests, and 401 responses notify the session owner once.
Platform tile responses use `Cache-Control: no-store`; no offline map download
is enabled. Public external tiles use the normal MapLibre resource lifecycle.

The native view is destroyed and transport authorization revoked on leaving the
viewer. Android lifecycle and low-memory events are forwarded. Refresh recreates
tile sources and allows retry. Loading feedback occupies a fixed-height slot.

## Controls

The lower-right stack contains current location and home (project extent), with
platform-blue icons. Zoom buttons are hidden; pinch, double-tap, quick zoom, and
pan remain enabled. On the Mac emulator, hold Command and drag the simulated
fingers apart/together. Rotation and pitch remain disabled.

Each project automatically requests foreground fine/coarse location permission
once when its map opens, then waits up to 20 seconds for a fresh fix and centers
at zoom 16. A platform-blue dot with a white outline and translucent halo marks
the last successful device fix. It stays visible when panning, changing basemaps,
or refreshing, and updates on subsequent location requests. Denied permission or unavailable location keeps the project extent
and shows a dismissible message. Manual current-location requests remain available.
Panning, basemap changes, and refresh do not trigger another automatic recenter.
Subscriptions stop on fix, timeout, or exit. `LiveAutoLocationTest` verifies initial
centering on the emulator's Nicosia GPS fix and restoring the project extent with
Home. Other live rendering tests disable automatic location for deterministic
project views.

## Validation

```sh
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest lintDebug
```

Tests cover metadata visibility/order, initial extent, source types and fallback,
short-name matching, basemap grouping, scoped tile authorization, anonymous
external requests, closed-session rejection, refresh, and metadata cancellation.
`LiveMapViewerTest` uses the public forests project with `liveMapTest=true` and
checks rendering, gestures, basemap switching, project extent, and back. It never
uses a saved account. Run instrumentation directly against installed APKs to
preserve emulator user data. Offline maps and editing remain outside v1.0.

Basemap thumbnails are small on-demand WMS requests for each choice's own layer,
using the project extent and the same protected transport as metadata. They are
held only while the sheet is open. An unavailable thumbnail leaves a generic
map illustration; selection remains available. Dismiss with close, back, or a
swipe, and selecting a card closes the sheet.

## Identify

Tap the map to identify features. A blue point marks the tapped location and a
square bottom sheet shows results grouped into expandable feature cards. Attribute
values are selectable plain text; the first result is expanded. The top linear
indicator covers identify loading, with no map loading circle. Empty results,
non-queryable maps, network errors, retry, and access denial have explicit states.

The viewer reads inherited WMS `queryable` flags and queries only currently
visible, queryable project layers; native XYZ/ArcGIS basemaps are excluded. It
sends WMS 1.1.1 GetFeatureInfo with JSON output through the selected platform's
`/ows` endpoint, using the same anonymous or fresh bearer-header transport as
metadata. A 256px EPSG:3857 query window is centered on the tap, using the camera's
metres per logical screen pixel, with pixel X/Y 128 and FEATURE_COUNT 20.

Responses are bounded to 4 MiB and parsed as GeoJSON FeatureCollections. The UI
shows at most 50 features and 100 attributes per feature, with individual values
bounded to 4096 characters. Returned text is never interpreted as HTML. New taps,
dismissal, basemap changes, and leaving the viewer cancel outstanding identify
queries and reject stale responses. Results are not persisted. A 401 clears the
results and invokes the route's existing session/access handling.

`IdentifyTest` covers queryability, layer filtering, Mercator query resolution,
protected/anonymous requests, invalid responses, cancellation, and expired
sessions. `LiveIdentifyTest` taps a known point in the public forests map, verifies
returned attributes, and checks dismissal without accessing a saved account.

Identify forms consume PROJECTINFO layer `form` metadata. Read-only results follow
QGIS drag-and-drop field order and nested container headings, field aliases,
show-label settings, and Hidden widgets. Nested groups have visible borders; configured
columns are retained on wide layouts and collapse to one column on phones.
Range precision and ValueMap labels are applied to read-only values.
Generated and Qt Designer forms use metadata field order; absent metadata falls
back to returned attributes. Qt UI files, relations, expressions, and specialized
editor widgets are not rendered.

ValueRelation identify fields are resolved through read-only WFS requests using
the feature's raw codes and the QGIS `FilterExpression` parent dependencies
(`"field" = current_value('parent')`, joined with AND). Village and quarter
lookups therefore include district/village scope. Requests use the existing
platform session; repeated lookups within one identify response are reused.
Ambiguous or failed lookups show the raw code (or a missing-value marker), never
the potentially incorrect WMS label. Unsupported expressions are not evaluated.

Parcel features containing a valid `sbpi_id_no` expose **More** below their
attributes. This loads DLS details on demand through the platform's authenticated
`GET /api/v1/dls/parcels/identify?subPropertyId=…` endpoint using the current
session. SBPI IDs stay as strings to preserve all digits. The panel displays
registration, valuations, planning zones, and building/unit attributes in nested
expandable cards. Guests see a sign-in message; failed requests can be retried.
Closing the feature or identify panel cancels its request. DLS data is plain text
and is not persisted; bearer tokens are sent only to the selected platform origin.
