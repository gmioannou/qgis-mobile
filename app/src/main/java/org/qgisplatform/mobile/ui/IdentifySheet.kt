package org.qgisplatform.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.map.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IdentifySheet(state: IdentifyState?, onDismiss: () -> Unit, onRetry: () -> Unit,
    platform: String, token: MapTokenProvider, onUnauthorized: () -> Unit,
    modifier: Modifier = Modifier, onDlsLoadingChange: (Any, Boolean) -> Unit = { _, _ -> },
    content: @Composable () -> Unit) {
    val sheetState = rememberStandardBottomSheetState(initialValue = SheetValue.Hidden, skipHiddenState = false)
    val scope = rememberCoroutineScope()
    LaunchedEffect(state?.point) {
        if (state != null) sheetState.expand() else sheetState.hide()
    }
    var hasOpened by remember { mutableStateOf(false) }
    LaunchedEffect(sheetState.currentValue, sheetState.targetValue) {
        if (sheetState.currentValue != SheetValue.Hidden) hasOpened = true
        else if (hasOpened && sheetState.targetValue == SheetValue.Hidden) {
            hasOpened = false
            if (state != null) onDismiss()
        }
    }
    BackHandler(state != null) {
        if (sheetState.currentValue == SheetValue.Expanded) scope.launch { sheetState.partialExpand() }
        else onDismiss()
    }
    BoxWithConstraints(modifier) {
    BottomSheetScaffold(modifier = Modifier.fillMaxSize(),
        scaffoldState = rememberBottomSheetScaffoldState(bottomSheetState = sheetState),
        sheetPeekHeight = maxHeight / 2, sheetMaxWidth = androidx.compose.ui.unit.Dp.Unspecified,
        sheetContainerColor = MaterialTheme.colorScheme.surface, sheetShape = RectangleShape,
        sheetDragHandle = {
            Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.Center) {
                Surface(Modifier.size(width = 32.dp, height = 4.dp),
                    shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    {}
            }
        },
        sheetContent = {
        if (state != null) {
        Column(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 12.dp, end = 12.dp, top = 0.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.identify_title), style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                    modifier = Modifier.weight(1f).align(Alignment.Top).padding(top = 4.dp))
                Box(Modifier.size(48.dp).clickable(onClick = onDismiss), contentAlignment = Alignment.TopEnd) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_identify),
                        modifier = Modifier.padding(top = 7.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            when {
                state.loading -> Text(stringResource(R.string.identify_loading), style = MaterialTheme.typography.bodyMedium)
                state.error != null -> {
                    Text(stringResource(when (state.error) {
                        MapError.NO_LAYERS -> R.string.identify_no_layers
                        MapError.ACCESS_DENIED -> R.string.map_access_denied
                        else -> R.string.identify_error
                    }), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.error != MapError.NO_LAYERS) TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                }
                state.features.isEmpty() -> Text(stringResource(R.string.identify_empty), style = MaterialTheme.typography.bodyMedium)
                else -> {
                    Text(stringResource(R.string.identify_count, state.features.size), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(state.features) { index, feature ->
                            var expanded by remember(state.point, feature, index) { mutableStateOf(index == 0) }
                            OutlinedCard(shape = RectangleShape, border = BorderStroke(1.dp, Color(0xFFE0E0E0)), colors = CardDefaults.outlinedCardColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface)) {
                                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()
                                    .background(if (expanded) Color(0xFFF7F7F7) else Color.Transparent), shape = RectangleShape,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(feature.layerTitle.ifBlank { stringResource(R.string.identify_feature) },
                                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth())
                                    }
                                    Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null,
                                        modifier = Modifier.size(20.dp).rotate(if (expanded) 90f else 0f))
                                }
                                if (expanded) SelectionContainer {
                                    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (feature.form != null) {
                                            QgisAttributeForm(feature.form, feature.attributes)
                                        } else {
                                            val items = feature.formItems ?: feature.attributes.map { IdentifyFormItem(it.first, it.second) }
                                            if (items.isEmpty()) Text(stringResource(R.string.identify_no_attributes))
                                            items.forEach { item ->
                                                if (item.value == null) {
                                                    if (item.label.isNotBlank()) Text(item.label, style = MaterialTheme.typography.titleSmall,
                                                        color = MaterialTheme.colorScheme.primary)
                                                } else AttributeValue(item.label, item.value,
                                                    Modifier.padding(start = (item.depth * 8).dp))
                                                if (item.value != null) HorizontalDivider(color = Color(0xFFEEEEEE))
                                            }
                                        }
                                        DlsParcelInfo.parcelId(feature)?.let { parcelId ->
                                            key(state.point, feature.id, parcelId) {
                                                val requestKey = remember { Any() }
                                                DlsParcelDetails(platform, parcelId, token, onUnauthorized) { loading ->
                                                    onDlsLoadingChange(requestKey, loading)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }) { content() }
    }
}

@Composable
private fun QgisAttributeForm(form: QgisForm, attributes: List<Pair<String, String>>) {
    val nodes = form.elements ?: form.fields.mapIndexed { index, field ->
        QgisFormElement("field", field.name, index, true, emptyList())
    }
    if (form.display(attributes).isEmpty()) Text(stringResource(R.string.identify_no_attributes))
    else QgisFormNodes(form, nodes, attributes)
}

@Composable
private fun QgisFormNodes(form: QgisForm, nodes: List<QgisFormElement>, attributes: List<Pair<String, String>>) {
    nodes.forEach { node ->
        when (node.type) {
            "field" -> {
                val field = form.fields.firstOrNull { it.name == node.name } ?: form.fields.getOrNull(node.index)
                val item = field?.let { form.fieldItem(it, attributes, node.showLabel) }
                if (item != null) {
                    AttributeValue(item.label, item.value.orEmpty())
                }
            }
            "container" -> {
                if (QgisForm(form.fields, node.children).display(attributes).isNotEmpty()) {
                    OutlinedCard(Modifier.fillMaxWidth(), shape = RectangleShape,
                        border = BorderStroke(1.dp, Color(0xFFEEEEEE)),
                        colors = CardDefaults.outlinedCardColors(containerColor = Color.Transparent, contentColor = LocalContentColor.current)) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (node.showLabel && node.name.isNotBlank()) Text(node.name,
                                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            BoxWithConstraints {
                                val columns = if (maxWidth < 480.dp) 1 else node.columns
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    node.children.chunked(columns).forEach { row ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            row.forEach { child ->
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    QgisFormNodes(form, listOf(child), attributes)
                                                }
                                            }
                                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AttributeValue(label: String, value: String, modifier: Modifier = Modifier) {
    Text(buildAnnotatedString {
        if (label.isNotBlank()) {
            withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = Color(0xFF5D6368))) {
                append(label)
                append(": ")
            }
        }
        append(value)
    }, modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium)
}
