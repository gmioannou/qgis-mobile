package org.qgisplatform.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.auth.AuthFailure
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.map.*

@Composable
internal fun DlsParcelDetails(platform: String, parcelId: String, token: MapTokenProvider, onUnauthorized: () -> Unit,
    onLoadingChange: (Boolean) -> Unit) {
    val repository = remember { MapRepository() }
    val scope = rememberCoroutineScope()
    val currentToken by rememberUpdatedState(token)
    val currentUnauthorized by rememberUpdatedState(onUnauthorized)
    var loading by remember { mutableStateOf(false) }
    val loadingCallback by rememberUpdatedState(onLoadingChange)
    val requestLoading = loading
    DisposableEffect(requestLoading) {
        if (requestLoading) loadingCallback(true)
        onDispose { if (requestLoading) loadingCallback(false) }
    }
    var error by remember { mutableStateOf<Int?>(null) }
    var records by remember { mutableStateOf<List<DlsRecord>?>(null) }
    if (records == null && !loading) {
        TextButton(onClick = {
            loading = true
            error = null
            scope.launch {
                try {
                    records = repository.dlsParcel(platform, parcelId, currentToken)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: DlsSignInRequired) { error = R.string.dls_sign_in }
                catch (failure: AuthFailure) {
                    if (failure.reason == AuthError.SESSION_EXPIRED) currentUnauthorized()
                    else error = R.string.dls_error
                }
                catch (failure: Exception) {
                    error = if ((failure as? MapFailure)?.reason == MapError.ACCESS_DENIED) R.string.dls_denied else R.string.dls_error
                } finally { loading = false }
            }
        }) {
            Text(stringResource(if (error == null) R.string.dls_more else R.string.retry), textDecoration = TextDecoration.Underline)
        }
    }
    error?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    records?.let { details ->
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = Color(0xFFEEEEEE))
        Spacer(Modifier.height(8.dp))
        if (details.isEmpty()) Text(stringResource(R.string.dls_empty), style = MaterialTheme.typography.bodyMedium)
        details.forEachIndexed { index, record -> DlsRecordCard(record, initiallyExpanded = index == 0) }
    }
}

@Composable
private fun DlsRecordCard(record: DlsRecord, initiallyExpanded: Boolean = false) {
    var expanded by remember(record) { mutableStateOf(initiallyExpanded) }
    OutlinedCard(Modifier.fillMaxWidth(), shape = RectangleShape,
        border = BorderStroke(1.dp, Color(0xFFEEEEEE)),
        colors = CardDefaults.outlinedCardColors(containerColor = Color.Transparent, contentColor = LocalContentColor.current)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth(), shape = RectangleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            Text(record.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                modifier = Modifier.size(20.dp).rotate(if (expanded) 90f else 0f))
        }
        if (expanded) Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            record.attributes.forEach { (label, value) -> AttributeValue(label, value) }
            record.children.forEach { DlsRecordCard(it) }
        }
    }
}
