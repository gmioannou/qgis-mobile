package org.qgisplatform.mobile.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.platform.testTag
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.auth.AuthViewModel
import org.qgisplatform.mobile.projects.*
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

@Composable
fun ProjectsRoute(platform: String, auth: AuthViewModel, authBusy: Boolean, publicAccess: Boolean = false, autoLocate: Boolean = true, onLogin: (PlatformBranding) -> Unit = {}, onPlatformBack: () -> Unit = {}) {
    val model: ProjectsViewModel = viewModel()
    val loaded by model.state.collectAsStateWithLifecycle()
    val state = if (loaded.platform == platform && loaded.publicAccess == publicAccess) loaded else
        ProjectsState(platform = platform, publicAccess = publicAccess,
            branding = PlatformBranding(org.qgisplatform.mobile.connection.PlatformOrigin.parse(platform).url.host))
    var selected by rememberSaveable(platform, publicAccess) { mutableStateOf<String?>(null) }
    var profile by remember(platform, publicAccess) { mutableStateOf<org.qgisplatform.mobile.auth.UserProfile?>(null) }
    var profileLoading by remember { mutableStateOf(false) }
    var profileFailed by remember { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var profileRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(platform, publicAccess, profileRevision) {
        if (!publicAccess) {
            profileLoading = true
            profileFailed = false
            try { profile = auth.userProfile(platform) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { profileFailed = true }
            finally { profileLoading = false }
        }
    }
    val listState = rememberLazyListState()
    val refresh = {
        model.load(platform, token = { if (publicAccess) null else auth.freshAccessToken(platform) },
            onUnauthorized = { if (!publicAccess) auth.rejectSession(platform) }, publicAccess = publicAccess)
    }
    DisposableEffect(platform, publicAccess) { onDispose { model.clear() } }
    LaunchedEffect(platform, publicAccess) { refresh() }
    BackHandler(enabled = selected == null && !showProfile) { onPlatformBack() }
    val selection = selected
    if (showProfile && !publicAccess) {
        ProfileScreen(state.branding, profile, profileLoading, profileFailed, authBusy,
            onBack = { showProfile = false }, onRetry = { profileRevision++ },
            onSignOut = { showProfile = false; auth.logoutToPublic() })
    } else if (selection != null) {
        MapViewerRoute(platform, selection, state.projects.firstOrNull { it.projectName == selection }?.name ?: selection,
            token = { if (publicAccess) null else auth.freshAccessToken(platform) }, onUnauthorized = {
                if (publicAccess) { selected = null; refresh() } else auth.rejectSession(platform)
            },
            onBack = { selected = null }, autoLocate = autoLocate)
    } else {
        ProjectsScreen(state, authBusy, model::search, refresh, onPlatformBack,
            onOpen = { selected = it.projectName }, listState = listState,
            publicAccess = publicAccess, profile = profile,
            onAccount = { showProfile = true }, onLogin = { onLogin(state.branding) }, onThumbnail = { project ->
                model.loadThumbnail(project, token = { if (publicAccess) null else auth.freshAccessToken(platform) },
                    onUnauthorized = { if (!publicAccess) auth.rejectSession(platform) })
            })
    }
}

@Composable
private fun ProfileScreen(
    branding: PlatformBranding,
    profile: org.qgisplatform.mobile.auth.UserProfile?,
    loading: Boolean,
    failed: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        AppHeader(enabled = true, onLogin = {}, showLogin = false, branding = branding) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.primary)
            }
        }
    }) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text(stringResource(R.string.platform_account), style = MaterialTheme.typography.titleLarge)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                profile?.let { user ->
                    AccountAvatar(user, Modifier.size(64.dp))
                    if (user.name.isNotBlank()) Text(user.name, style = MaterialTheme.typography.titleMedium)
                    if (user.username.isNotBlank()) Text("${stringResource(R.string.username)}: ${user.username}")
                    if (user.email.isNotBlank()) Text("${stringResource(R.string.email)}: ${user.email}")
                }
                if (failed) {
                    Text(stringResource(R.string.profile_load_error), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetry, enabled = !loading) { Text(stringResource(R.string.retry)) }
                }
                OutlinedButton(onClick = onSignOut, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Icon(painterResource(R.drawable.ic_disconnect), contentDescription = null,
                        modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sign_out))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectsScreen(
    state: ProjectsState,
    authBusy: Boolean,
    onSearch: (String) -> Unit,
    onRefresh: () -> Unit,
    onDisconnect: () -> Unit,
    onOpen: (Project) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    publicAccess: Boolean = false,
    profile: org.qgisplatform.mobile.auth.UserProfile? = null,
    onAccount: () -> Unit = {},
    onLogin: () -> Unit = {},
    onThumbnail: (Project) -> Unit = {},
) {
    val focus = LocalFocusManager.current
    Scaffold(topBar = {
        AppHeader(enabled = !authBusy, onLogin = onLogin, showLogin = publicAccess, branding = state.branding, onBrandClick = onDisconnect) {
            IconButton(onClick = onRefresh, enabled = !state.loading && !authBusy) {
                Icon(painterResource(R.drawable.ic_refresh), contentDescription = stringResource(R.string.refresh_projects),
                    tint = MaterialTheme.colorScheme.primary)
            }
            if (!publicAccess) IconButton(onClick = onAccount, enabled = !authBusy) {
                AccountAvatar(profile, Modifier.size(28.dp))
            }

        }
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(if (publicAccess) R.string.public_projects_title else R.string.projects_title),
                        style = MaterialTheme.typography.titleMedium)
                    if (!state.loading) Text(pluralStringResource(R.plurals.project_count, state.projects.size, state.projects.size),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val searchInteraction = remember { MutableInteractionSource() }
                BasicTextField(state.query, onSearch,
                    modifier = Modifier.fillMaxWidth().height(48.dp), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    interactionSource = searchInteraction,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    decorationBox = { innerTextField ->
                        OutlinedTextFieldDefaults.DecorationBox(
                            value = state.query, innerTextField = innerTextField, enabled = true,
                            singleLine = true, visualTransformation = VisualTransformation.None,
                            interactionSource = searchInteraction,
                            placeholder = { Text(stringResource(R.string.search_projects), style = MaterialTheme.typography.bodyMedium) },
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp))
                    })

                if (state.error != null) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(when (state.error) {
                                ProjectsError.ACCESS_DENIED -> R.string.projects_access_denied
                                ProjectsError.INVALID_RESPONSE -> R.string.projects_invalid_response
                                ProjectsError.NETWORK -> R.string.projects_load_error
                                ProjectsError.SIGN_IN_REQUIRED -> R.string.public_project_sign_in_required
                            }), color = MaterialTheme.colorScheme.onErrorContainer)
                            TextButton(onClick = onRefresh, enabled = !state.loading && !authBusy) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                    }
                }
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val visible = state.visibleProjects
            when {
                state.loading && state.projects.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.loading_projects), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                visible.isEmpty() && state.error == null -> Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                    contentAlignment = Alignment.Center) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(if (state.query.isBlank()) R.string.no_projects else R.string.no_matching_projects),
                            style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(if (state.query.isNotBlank()) R.string.no_matching_projects_hint
                            else if (publicAccess) R.string.no_public_projects_hint else R.string.no_projects_hint),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                else -> LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(visible, key = { it.projectName }) { project ->
                        LaunchedEffect(state.platform, state.publicAccess, state.thumbnailRevision, project.projectName, project.available) { onThumbnail(project) }
                        ProjectRow(project, state.thumbnails[project.projectName], !authBusy && project.available) { onOpen(project) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectRow(project: Project, thumbnail: Bitmap?, enabled: Boolean, onOpen: () -> Unit) {
    Card(onClick = onOpen, enabled = enabled, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.width(96.dp).aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center) {
                if (thumbnail != null) Image(thumbnail.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().testTag("project_thumbnail_${project.projectName}"))
                else Image(painterResource(R.drawable.ic_platform_brand), contentDescription = null, modifier = Modifier.size(36.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(project.name, style = MaterialTheme.typography.titleSmall)
                if (project.description.isNotBlank()) Text(project.description, style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (project.isPrivate) R.string.private_project else R.string.public_project),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (!project.available) Text(stringResource(R.string.project_unavailable),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
            if (project.available) Icon(painterResource(R.drawable.ic_chevron_right),
                contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun PlatformLogo(branding: PlatformBranding, modifier: Modifier = Modifier.size(28.dp)) {
    val bitmap = remember(branding.logo) {
        branding.logo?.let { bytes ->
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) null else {
                    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
                    while (bounds.outWidth / options.inSampleSize > 512 || bounds.outHeight / options.inSampleSize > 512) {
                        options.inSampleSize *= 2
                    }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    if (bitmap == null) {
        Image(painterResource(R.drawable.ic_platform_brand), contentDescription = null,
            modifier = if (branding.wideLogo) modifier else modifier.clip(RoundedCornerShape(12.dp)))
    } else {
        Image(bitmap, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = if (branding.wideLogo) modifier else modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface))
    }
}

@Preview(showBackground = true)
@Composable
private fun ProjectsPreview() {
    QgisMobileTheme {
        ProjectsScreen(ProjectsState(platform = "https://geografica.online", branding = PlatformBranding("Geografica Online"),
            loading = false, projects = listOf(
                Project("akamas", "Akamas", "Planning zones, parcels, and protected areas.", true, true),
                Project("cadastre", "Cadastre", "Cadastral maps and property boundaries.", true, false),
            )), false, {}, {}, {})
    }
}

@Composable
private fun AccountAvatar(profile: org.qgisplatform.mobile.auth.UserProfile?, modifier: Modifier) {
    val accountLabel = stringResource(R.string.platform_account)
    if (profile?.picture != null) {
        Box(modifier.clip(androidx.compose.foundation.shape.CircleShape)
            .semantics { contentDescription = accountLabel }) {
            PlatformLogo(PlatformBranding(profile.name, profile.picture), Modifier.fillMaxSize())
        }
    } else {
        Icon(painterResource(R.drawable.ic_account), contentDescription = stringResource(R.string.platform_account),
            modifier = modifier, tint = MaterialTheme.colorScheme.primary)
    }
}
