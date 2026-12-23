package org.qgisplatform.mobile.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.qgisplatform.mobile.R
import org.qgisplatform.mobile.map.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BasemapSelector(metadata: MapMetadata, platform: String, project: String,
    token: MapTokenProvider, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val repository = remember { MapRepository() }
    ModalBottomSheet(onDismissRequest = onDismiss, dragHandle = null, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface, shape = RectangleShape) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.map_type), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.project_basemaps), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onDismiss) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_basemaps), tint = MaterialTheme.colorScheme.primary)
                }
            }
            LazyVerticalGrid(columns = GridCells.Adaptive(88.dp), modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
                contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(metadata.layers.filter { it.exclusiveGroup != null }, key = { it.name }) { layer ->
                    var preview by remember(platform, project, layer.name, metadata.extent) { mutableStateOf<Bitmap?>(null) }
                    val latestToken by rememberUpdatedState(token)
                    LaunchedEffect(platform, project, layer.name, metadata.extent) {
                        try { preview = repository.thumbnail(platform, project, layer.name, metadata.extent) { latestToken() } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* A preview failure must not disable the basemap choice. */ }
                    }
                    BasemapChoice(layer, preview, onClick = {
                        if (!layer.visible) onSelect(layer.name)
                        onDismiss()
                    })
                }
            }
        }
    }
}

@Composable
internal fun BasemapChoice(layer: MapLayer, preview: Bitmap?, onClick: () -> Unit) {
    val color = if (layer.visible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.selectable(selected = layer.visible, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = RectangleShape, border = BorderStroke(if (layer.visible) 2.dp else 1.dp, color),
            color = MaterialTheme.colorScheme.surfaceContainerHighest) {
            Box(Modifier.width(80.dp).aspectRatio(1.15f).padding(3.dp)) {
                val bitmap = preview
                if (bitmap != null) Image(bitmap.asImageBitmap(), contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(RectangleShape).testTag("basemap_preview_${layer.name}"))
                else Icon(painterResource(R.drawable.ic_platform_brand), contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp).align(Alignment.Center))
                if (layer.visible) Surface(Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp),
                    shape = RectangleShape, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.padding(4.dp))
                }
            }
        }
        Text(layer.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (layer.visible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}
