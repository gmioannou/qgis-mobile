# qgis-mobile

Mobile client for qgis-platform.

Version 1.0: connect, sign in, browse projects, view maps, locate the device,
and identify features. Offline maps, editing, and synchronization are deferred.

See [platform integration](docs/platform-integration.md) for the first implementation step.

## Android development

Native Kotlin, Jetpack Compose, and Material 3. Android 8.0 (API 26) or newer;
compile and target SDK 36. MapLibre Native is selected for map rendering.

Open this directory in Android Studio. Configure an Android SDK containing
platform 36 and build tools 35.0.0, using `local.properties` (`sdk.dir=...`) or
`ANDROID_HOME`. Use a Gradle-compatible JDK (17 or 21 recommended; Java 23 is
also supported by the pinned Gradle 8.13).

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

Current app: enter a platform address and tap **Connect** to browse public projects.
Use the account icon in the connected projects header to sign in with a username and password.
After signing in, the account button shows the profile picture when available and opens the account’s name, username, and email.
Profile details come from the platform’s Keycloak UserInfo endpoint; pictures use the profile picture claim or the same Gravatar fallback as the web platform.
The public catalog shows platform branding and public maps; **Change platform** returns to the form for private access.
Guest mode lasts until you leave it or restart the app.
Sessions use encrypted Android Keystore storage and support refresh and disconnect.
Register the [mobile Keycloak client](config/keycloak-mobile-client.json), with
Direct access grants enabled, before live sign-in; see
[authentication setup](docs/android-authentication.md). After login, a branded project catalog displays the projects accessible to the account, with search, refresh, visibility, and availability states. Available projects open the map viewer, with project-defined native basemap tiles, separate QGIS overlay tiles, a project basemap menu, pan/zoom, project extent, tap-to-identify attribute results, and back navigation. See [map viewer details](docs/android-map-viewer.md).
See [Android architecture](docs/android-architecture.md) for decisions and
remaining validation.
