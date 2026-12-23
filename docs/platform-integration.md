# Platform integration for v1.0

Source review: 2026-12-10, qgis-platform checkout at `82c63ff` (working-tree
files inspected). This records implementation behavior, not live deployment
verification. No platform configuration or source was changed.

## Scope

Connect to a deployment, sign in, list accessible projects, open a map, control
layers, show device location, and identify features. Offline downloads, editing,
sync, attachments, and track recording are outside v1.0.

## Existing interfaces

All paths below are relative to the user-selected HTTPS platform origin.
Encode project and layer names as URL parameter values.

| Purpose | Interface | Client behavior |
| --- | --- | --- |
| Connection check | `GET /health` | JSON contains `status`, `database`, `checkedAt`; database failure returns 503. Distinguish unhealthy service from an invalid address. |
| API description | `GET /api/openapi.json` | Available without authentication. |
| Project catalog | `GET /api/v1/projects` | Send bearer token; response is an array. Anonymous users get public projects, ordinary users get accessible projects based on groups, administrators get all projects. |
| Layer metadata | `GET /ows?MAP={projectName}&SERVICE=WMS&REQUEST=GetProjectSettings` | Parse XML for project/layer information. |
| Additional project metadata | `GET /ows?MAP={projectName}&SERVICE=PROJECTINFO&VERSION=1.0.0` | Custom QGIS server service; existing UI consumes JSON tree, initial extent, bookmarks, and renderer information. Treat as deployment-specific capability. |
| Map rendering | `GET /ows?MAP={projectName}&SERVICE=WMS&REQUEST=GetMap&...` | Request server-rendered images with selected layers, extent, CRS, image dimensions, and format. |
| Legend | WMS `GetLegendGraphic` | Existing UI requests image legends and JSON rule details. |
| Identify | WMS `GetFeatureInfo` | Query visible, queryable layers and request `INFO_FORMAT=application/json`. |
| Optional bookmarks | `/api/v1/projects/{projectName}/bookmarks` | Existing authenticated API; defer mobile bookmark management until the core workflow works. |

Use the stable `projectName` for `MAP`, not the numeric `id`, display name, file,
or storage path. Catalog fields useful to mobile are `id`, `projectName`, `name`,
`description`, `status`, and `visibility`. Status values include `ready` and
`unavailable`; display unavailable projects with a clear state.

## Authentication and map requests

The API accepts `Authorization: Bearer <access-token>`. The nginx OGC gateway
passes this header to its authorization subrequest, then strips credentials
before forwarding to QGIS Server. Public reads can be anonymous; private reads
require project access. Mobile can use bearer headers directly, including on
map image requests, provided the selected map library supports request headers.

The browser UI also uses `/api/v1/qgis-session` for cookie-backed OGC requests.
The native client should use bearer authorization consistently rather than
depend on browser cookies. Tokens must never appear in map URLs or logs.

The inspected platform realm contains web, desktop, and API clients, but no mobile client.
Before authenticated device testing, provision a dedicated public client,
ID `qgis-platform-mobile`, with authorization-code flow, PKCE S256,
the app's registered callback URI, and access-token audience
`qgis-platform-api`. The Android login callback is now
`org.qgisplatform.mobile:/oauth2redirect`, with logout callback
`org.qgisplatform.mobile:/logout`. See the
[client import and setup](android-authentication.md). The app uses the system
browser and Android Keystore-backed session storage.

No deployment discovery endpoint was found in the reviewed HTTP registration.
For the first implementation, explicitly configure the issuer and mobile
client ID alongside the origin. The documented default issuer path is
`/auth/realms/qgis-platform`; do not assume every deployment uses that realm.
A public configuration endpoint is a possible later platform improvement.

## Map and identify contract

Preserve QGIS cartography through WMS. Layer metadata supplies the names needed
for requests; the custom PROJECTINFO service supplies additional project tree
and initial extent information used by the current web UI. Verify both against
a running deployment before fixing the mobile parsing contract.

The current MapLibre adapter uses WMS 1.1.1, `SRS=EPSG:3857`, a bounding box,
image width/height, and pixel `X`/`Y` for identification. It supplies both
`LAYERS` and `QUERY_LAYERS`. The viewer requests JSON, point tolerance, and
optional geometry, then reads `features[].id` and `features[].properties`.
Use a bounded feature count for mobile and indicate when results are capped.
If geometry highlighting is added, honor the returned CRS.

Handle OGC exception bodies as well as HTTP errors; a successful HTTP status
alone does not establish a successful map or identify response. Ignore stale
responses after switching projects or making a newer identify request.

Device location needs only the OS location service and runtime permission;
no platform API is required. Support denied permission and unavailable fixes.

## Remaining work before implementation

- Android-only, Kotlin/Compose, and MapLibre Native are selected; see
  [Android architecture](android-architecture.md). Confirm bearer headers on
  every image/tile request and refresh during authenticated device testing.
- Register the mobile Keycloak client and callback after application ID is set.
- Validate project settings, PROJECTINFO, map images, legend, and identify JSON
  on representative public and private projects in a running deployment.
- Validate signed-in catalog filtering, forbidden access, token expiry, and
  unavailable-project responses. Do not rely on the catalog operation's
  description saying all authenticated users receive the full catalog: its
  implementation filters ordinary users by groups.

## Source references in qgis-platform

- `api/internal/platform/http/handler.go`: health and project catalog handlers.
- `api/internal/projects/domain/project.go`: catalog JSON fields.
- `api/internal/platform/http/authentication.go`: bearer and optional auth.
- `api/internal/platform/http/qgis_authorization.go`: project authorization.
- `docker/nginx/templates/default.conf.template`: OGC gateway and headers.
- `docker/keycloak/import/qgis-platform-realm.json`: bundled clients.
- `ui/src/stores/mapStore.js`: service URLs.
- `ui/src/services/qgisProjectMetadataService.js`: custom metadata and legends.
- `ui/src/adapters/mapLibreLayerAdapter.js`: identify request construction.
- `ui/src/components/MapLibreViewer.vue`: identify JSON consumption.
