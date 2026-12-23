package org.qgisplatform.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.qgisplatform.mobile.projects.PlatformBranding
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthViewModel
import org.qgisplatform.mobile.connection.ConnectionError
import org.qgisplatform.mobile.connection.PreferencesConnectionStore
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

@Composable
fun QgisMobileApp(autoLocate: Boolean = true) {
    val auth: AuthViewModel = viewModel()
    val state by auth.state.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val initialPlatform = remember(context) { PreferencesConnectionStore(context).load()?.value.orEmpty() }
    var showLanding by rememberSaveable { mutableStateOf(false) }
    var loginBranding by remember { mutableStateOf<PlatformBranding?>(null) }
    var loginPlatform by rememberSaveable { mutableStateOf<String?>(null) }
    val error = state.connectionError?.let { stringResource(it.messageResource()) }
        ?: state.error?.let { stringResource(it.messageResource()) }
    LaunchedEffect(state.signedIn) { if (state.signedIn) loginPlatform = null }
    val screenState = rememberSaveableStateHolder()
    val platformToLogin = loginPlatform
    if (platformToLogin != null && !state.signedIn) {
        LoginScreen(platformToLogin, state.busy, error, branding = loginBranding,
            onDismiss = { loginPlatform = null },
            onLogin = { username, password -> auth.connectWithPassword(platformToLogin, username, password) })
    } else {
        screenState.SaveableStateProvider("main") {
            if (!showLanding && (state.signedIn || state.isGuest)) {
                key(state.platform, state.isGuest) {
                    ProjectsRoute(state.platform!!, auth, state.busy, publicAccess = state.isGuest,
                        autoLocate = autoLocate, onPlatformBack = { showLanding = true }, onLogin = { branding -> loginBranding = branding; loginPlatform = state.platform })
                }
            } else {
                LandingScreen(state.platform ?: initialPlatform, state.busy, error,
                    onConnect = { address ->
                        val origin = runCatching { org.qgisplatform.mobile.connection.PlatformOrigin.parse(address).value }.getOrNull()
                        if (origin != null && origin == state.platform && (state.signedIn || state.isGuest)) {
                            showLanding = false
                        } else {
                            showLanding = false
                            auth.browsePublic(address)
                        }
                    })
            }
        }
    }
}

@Composable
private fun LandingScreen(
    initialPlatform: String,
    busy: Boolean,
    error: String?,
    onConnect: (String) -> Unit,
) {
    var platform by rememberSaveable { mutableStateOf(initialPlatform) }
    val focus = LocalFocusManager.current
    val canConnect = !busy && platform.isNotBlank()
    val submit = { if (canConnect) { focus.clearFocus(); onConnect(platform) } }
    Scaffold(topBar = {
        AppHeader(enabled = canConnect, onLogin = {}, showLogin = false)
    }) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets).imePadding()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().offset(y = (-40).dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Text(stringResource(R.string.connection_title), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.connection_description),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(platform, { platform = it },
                        label = { Text(stringResource(R.string.platform_url)) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { submit() }, enabled = canConnect,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(stringResource(if (busy) R.string.connecting else R.string.connect))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppHeader(enabled: Boolean, onLogin: () -> Unit, showLogin: Boolean = true, branding: PlatformBranding? = null, onBrandClick: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.weight(1f).then(if (onBrandClick != null)
                Modifier.clickable(enabled = enabled, onClickLabel = stringResource(R.string.back), onClick = onBrandClick)
                else Modifier), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (branding != null) PlatformLogo(branding, Modifier.width(if (branding.wideLogo) 112.dp else 28.dp).height(28.dp))
                else Image(painterResource(R.drawable.ic_mobile_brand), contentDescription = null, modifier = Modifier.size(28.dp))
                if (branding?.wideLogo == true) VerticalDivider(
                    modifier = Modifier.height(24.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f))
                Text(branding?.displayName ?: stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                actions()
                if (showLogin) IconButton(onClick = onLogin, enabled = enabled) {
                    Icon(painterResource(R.drawable.ic_account), contentDescription = stringResource(R.string.login),
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun LoginScreen(platform: String, busy: Boolean, error: String?, branding: PlatformBranding?, onDismiss: () -> Unit,
    onLogin: (String, String) -> Unit) {
    var username by remember { mutableStateOf("") }
    // Passwords remain only in memory and are cleared on submission or dismissal.
    var password by remember { mutableStateOf("") }
    val canLogin = !busy && username.isNotBlank() && password.isNotEmpty()
    val submit = {
        if (canLogin) {
            val submitted = password
            password = ""
            onLogin(username, submitted)
        }
    }
    val focus = LocalFocusManager.current
    BackHandler { if (!busy) onDismiss() }
    Scaffold(modifier = Modifier.fillMaxSize(), topBar = {
        AppHeader(enabled = !busy, onLogin = {}, showLogin = false, branding = branding) {
            IconButton(onClick = onDismiss, enabled = !busy) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.primary)
            }
        }
    }) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets).imePadding()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().offset(y = (-40).dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Text(stringResource(R.string.login_instructions), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(username, { username = it }, label = { Text(stringResource(R.string.username)) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
                    OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.password)) },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); submit() }))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = { focus.clearFocus(); submit() }, enabled = canLogin,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(stringResource(if (busy) R.string.auth_working else R.string.login))
                    }
                }
            }
        }
    }
}

private fun ConnectionError.messageResource(): Int = when (this) {
    ConnectionError.INVALID_URL -> R.string.error_invalid_url
    ConnectionError.UNREACHABLE -> R.string.error_unreachable
    ConnectionError.TIMEOUT -> R.string.error_timeout
    ConnectionError.TLS -> R.string.error_tls
    ConnectionError.UNHEALTHY -> R.string.error_unhealthy
    ConnectionError.ACCESS_DENIED -> R.string.error_access_denied
    ConnectionError.REDIRECT -> R.string.error_redirect
    ConnectionError.INVALID_RESPONSE -> R.string.error_invalid_response
    ConnectionError.SERVER -> R.string.error_server
    ConnectionError.SAVE_FAILED -> R.string.error_save
}

private fun AuthError.messageResource(): Int = when (this) {
    AuthError.CREDENTIALS -> R.string.auth_error_credentials
    AuthError.CREDENTIALS_REQUIRED -> R.string.auth_error_credentials_required
    AuthError.DIRECT_LOGIN_DISABLED -> R.string.auth_error_direct_login
    AuthError.SETTINGS, AuthError.DISCOVERY -> R.string.auth_error_discovery
    AuthError.NETWORK -> R.string.auth_error_network
    AuthError.API_ACCESS -> R.string.auth_error_api
    AuthError.STORAGE -> R.string.auth_error_storage
    AuthError.RESTORE -> R.string.auth_error_restore
    AuthError.SESSION_EXPIRED -> R.string.auth_error_expired
    AuthError.LOGOUT_INCOMPLETE -> R.string.auth_error_logout
    else -> R.string.auth_error_token
}

@Preview(showBackground = true)
@Composable
private fun LandingPreview() {
    QgisMobileTheme { LandingScreen("", false, null, {}) }
}
