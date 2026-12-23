# Android authentication

The landing page is a full-page native form with **Platform address**, **Username**,
**Password**, and one connection button. With empty credentials the button reads
**Browse public projects**; entering credentials changes it to **Connect**.
A successful connection opens the project catalog; leaving the session returns
to the form.

## Keycloak setup

Import [keycloak-mobile-client.json](../config/keycloak-mobile-client.json) into
the deployment's `qgis-platform` realm. For an existing mobile client, enable
**Direct access grants**. The app uses `qgis-platform-mobile` and, for new
connections, `<platform>/auth/realms/qgis-platform` as the issuer.

The client must be public, allow refresh tokens, include `qgis-platform-api`
in the access-token audience, and include full group paths in the `groups`
claim. The supplied import configures these settings. Existing deployments
must be updated explicitly; editing the import file does not update a server.

The import also retains the previously implemented PKCE callback configuration
for compatibility, but the landing form now uses direct username/password login
as requested. Browser login and advanced settings are not shown on this page.
Accounts requiring interactive browser steps need administrator configuration
before they can use direct login.

## Connection behavior

Connect validates the HTTPS platform origin, checks `/health`, retrieves and
validates issuer discovery, and submits the credentials in an HTTPS POST to
Keycloak's token endpoint using `grant_type=password`. Redirects are disabled
and normal certificate verification remains enabled. Invalid credentials and a
client without direct grants produce distinct errors.

The password is masked, held only transiently, and cleared from the field when
Connect is pressed. It is not saved in preferences, instance state, AuthState,
or encrypted session records. The serializable token request is constructed
without the credential parameters; this prevents AppAuth from retaining the
password indirectly alongside its token response.

The app checks the access token against `/api/v1/projects` before reporting a
successful connection. Only then are the platform address and session saved.
Tokens use Android Keystore-backed AES-256-GCM storage with backup exclusions.
Refreshes remain serialized and persist rotated refresh tokens. Disconnect
clears local session material and sends the refresh token to Keycloak's logout
endpoint over HTTPS, without opening a browser.

## Validation

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
```

Tests cover credential transport, omission of username/password from serialized
session data, invalid credentials versus disabled grants, successful native
connection, and local disconnect cleanup. Existing TLS, discovery, refresh,
callback, and encryption tests remain in place. The Android Keystore device
test can be run separately with `connectedDebugAndroidTest`.

The mobile client registration on `geografica.online` has been confirmed.
Live account testing is performed by signing in on the emulator; credentials
are not embedded in automated tests. Native-session refresh also has a regression
test covering expired sessions restored without a browser authorization response.

## Public access

Leave username and password blank to use **Browse public projects**. The app checks
platform health, then loads `/api/v1/projects` and public WMS maps without an
Authorization header or any OIDC exchange. Anonymous catalog results exclude
private projects. Guest mode is held in memory; only the platform address is saved.
**Change platform** returns to the connection form for account access. Partial credentials
cannot be submitted. Authentication failures never silently switch an account to
guest access.
