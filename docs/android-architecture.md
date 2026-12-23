# Android foundation

Decision date: 2026-12-11.

## Selected stack

- Android only for v1.0; Kotlin and Jetpack Compose with Material 3.
- Single activity, with feature screens added as their functionality is built.
- Minimum API 26 (Android 8); compile and target API 36.
- MapLibre Native 13.8.0, hosted in Compose using AndroidView when the map
  screen is implemented. No commercial map SDK account is required.
- OkHttp 4.12.0 for platform requests and MapLibre's configurable HTTP client.
- Application ID: `org.qgisplatform.mobile` (provisional until release).
- Pinned Gradle 8.13, AGP 8.13.2, Kotlin/Compose compiler 2.2.21, and Compose
  BOM 2025.11.01. Gradle distribution SHA-256 verification is enabled.

## Map library capability review

| Requirement | Mechanism | Validation |
| --- | --- | --- |
| QGIS cartography | RasterSource/RasterLayer with WMS GetMap tile URLs using `{bbox-epsg-3857}` | Implemented with project-defined native raster sources and scoped WMS tile transport. |
| Private map requests | `HttpRequestUtil.setOkHttpClient(Call.Factory)` | Official Android API supports a custom OkHttp client. Device validation remains. |
| Layer visibility | One or more raster style layers with visibility properties | Implement once project metadata parsing is available. |
| Identify features | Map tap coordinate plus WMS GetFeatureInfo over OkHttp | Separate server query; do not rely on querying raster map pixels as vector features. |
| Device location | Android location service and map location display | Add runtime permission when the location feature is implemented. |

A future bearer interceptor must restrict credentials to the selected HTTPS
platform origin and applicable paths. External basemaps and cross-origin
redirects must not receive platform tokens. Token refresh and retries must be
coordinated across API and tile requests. The configurable MapLibre client is
process-wide, so clear or replace it when switching platform or signing out.

References:

- [MapLibre raster/WMS source specification](https://maplibre.org/maplibre-style-spec/sources/)
- [MapLibre Android custom HTTP client](https://maplibre.org/maplibre-native/android/api/-map-libre%20-native%20-android/org.maplibre.android.module.http/-http-request-util/set-ok-http-client.html)
- [AGP 8.13 compatibility](https://developer.android.com/build/releases/agp-8-13-0-release-notes)
- [Compose compiler setup](https://developer.android.com/develop/ui/compose/setup-compose-dependencies-and-compiler)

## Current implementation

The app launches a full-page, system-inset-aware platform/username/password form with light
and dark themes. Network access is declared; cleartext traffic and app backup
are disabled. Without a saved account it makes no network requests at startup;
saved account sessions are refreshed and checked against the selected platform.
No credentials or deployment URL are embedded in the build. The mobile app owns
the fixed login/logout callback URIs described in the authentication setup.

Connection state is owned by a ViewModel and survives configuration changes.
The screen collects its StateFlow with lifecycle awareness. Only successful
health checks are saved to private preferences, with disk writes off the main
thread. No authentication data is stored there. A failed replacement leaves
the previously saved platform intact. Forgetting removes the saved address.

Addresses may omit the scheme (HTTPS is supplied); explicit HTTP, credentials,
service paths, queries, and fragments are rejected. The health request uses
normal certificate verification, no redirects, a 15-second call timeout, and
a 64 KiB response limit. The response must have healthy status/database fields
and a valid checkedAt timestamp. Connection checks do not authenticate the user.

## Verification

- `./gradlew testDebugUnitTest assembleDebug lintDebug connectedDebugAndroidTest`
  passed on 2026-12-11 using Java 23. The 10 connection tests cover URL normalization/rejection,
  HTTPS health parsing, invalid/oversized responses, unhealthy services,
  blocked redirects, untrusted certificates, timeouts, save failure, and state
  persistence behavior.
- Authentication adds unit/Robolectric tests and one emulator Keystore test;
  see [authentication details](android-authentication.md) for coverage and the
  remaining live-account validation dependency.
- Lint has no errors; advisories cover dependency upgrades and preferences API
  style. Backup is explicitly disabled
  through `allowBackup`, `fullBackupContent`, and extraction exclusions.
- Debug APK installed and launched successfully on the existing Pixel 3a
  Android 14 / API 34 emulator. Cold startup completed in 615 ms; the light
  theme was visually inspected with no clipping or system-bar overlap.
- MapLibre rendering and public map-tap identification are validated live on the
  emulator. Authenticated requests and session rejection are covered by mock HTTPS tests.
- The connection screen was verified on the Android 14 emulator against
  `https://geografica.online`: successful check, canonical URL display, saved
  address after force-stop/relaunch without claiming a fresh verification,
  and rejection of an `/ows` service URL without overwriting the saved platform.

## Project catalog

Successful login now opens the platform's project catalog. Every request to
`/api/v1/projects` uses a fresh bearer token; unauthorized requests never fall
back to anonymous data. Project rows show name, description, visibility, and
availability. Search matches names/descriptions, refresh preserves existing
results on network failure, and empty/error/loading states are explicit.

Branding comes from the platform's public `/manifest.webmanifest` (`name` and
raster icons). Manifest and logo requests carry no bearer token. Only same-origin
HTTPS icon URLs are accepted, redirects are disabled, response sizes are bounded,
and bitmap dimensions are checked before decoding. Missing branding falls back
to the deployment hostname and the app's map icon. No platform-specific branding
is hardcoded and no backend changes were required.

The project route cancels loads and clears its state on logout/account change,
including signing into a different account on the same deployment. Late responses
cannot restore the previous account's catalog. API rejection returns to sign-in.

`testDebugUnitTest`, `assembleDebug`, and `lintDebug` pass with 33 tests. Catalog
coverage includes authenticated transport, permission rejection, optional branding,
unsafe logo URLs, catalog parsing, search, retry, and account-state cleanup.

## Next step

Device location and map-tap identification are implemented. General layer visibility and legend controls remain.
The project list now opens the native viewer; see [map viewer details](android-map-viewer.md).

The project screen also passed an emulator Compose UI check using a test catalog
and the platform's existing icon. Branding, visible rows, availability labels,
and refresh/disconnect callbacks were verified; this preview contains sample
projects, not a live authenticated account catalog. The test was run directly
through instrumentation to preserve app data.

The emulator check exposed an expired direct-login session refresh bug. Refresh
requests are now built from the stored issuer configuration/client ID rather
than AppAuth's browser-only refresh helper. A regression test restores an
expired native session without an AuthorizationResponse and verifies rotation.

The map viewer uses project-defined native XYZ/ArcGIS raster tiles and per-layer
platform WMS tiles. Tile authorization is scoped to the current project and
origin, with no platform credentials on external requests. See
[map viewer](android-map-viewer.md) for current behavior and validation.

### Anonymous project browsing

Guest access is an explicit mode, selected by submitting the platform address with
both credential fields empty. The catalog and map routes receive a null token
provider in this mode. Changing between account and guest routes clears prior
project state immediately. Public catalog requests omit Authorization and filter
out private entries defensively. Change platform exits guest mode to the landing form.
Guest sessions are not persisted across process restarts.

### Project previews

Visible catalog cards request 480 × 270 JPEG previews from `/ows` WMS GetMap,
matching the web workspace. GetProjectSettings and PROJECTINFO supply visible
leaf layers and the initial extent; the extent is expanded to 16:9 without
cropping. Requests use the selected session's header credentials, or no credentials
for guests, with redirects disabled and no-store transport. Two preview jobs run
at once; up to 24 decoded previews are retained in route memory. Refresh, account
changes, and leaving the catalog revoke jobs and clear previews. Failed previews
retain a generic placeholder and do not block opening the project.
