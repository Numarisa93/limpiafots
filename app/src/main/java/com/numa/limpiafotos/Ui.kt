package com.numa.limpiafotos

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.launch

enum class Cat(val title: String, val grouped: Boolean, val hint: String) {
    DUP("Duplicadas", true, "Copias idénticas. He marcado todas menos la original."),
    SIM("Parecidas", true, "Ráfagas y fotos casi iguales. «MEJOR» es la más nítida."),
    BLUR("Borrosas", false, "Fotos con poca nitidez. Mantén pulsada una para verla en grande."),
    DARK("Oscuras", false, "Fotos casi negras o muy subexpuestas."),
    SHOT("Capturas", false, "Capturas de pantalla, de más pesada a menos."),
}

fun ScanResult.groups(c: Cat): List<Group> = when (c) {
    Cat.DUP -> duplicates
    Cat.SIM -> similar
    else -> emptyList()
}

fun ScanResult.flat(c: Cat): List<Photo> = when (c) {
    Cat.BLUR -> blurry
    Cat.DARK -> dark
    Cat.SHOT -> screenshots
    else -> emptyList()
}

/** En grupos cuenta las que sobran; en listas, todas. */
fun ScanResult.count(c: Cat): Int =
    if (c.grouped) groups(c).sumOf { it.photos.size - 1 } else flat(c).size

fun formatSize(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
    else -> "${b / 1024} KB"
}

fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: MainViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val forever by vm.deleteForever.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Photo?>(null) }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val freed = vm.confirmDeleted()
            val msg = if (vm.deleteForever.value) "Borradas · ${formatSize(freed)} liberados"
            else "En la papelera · ${formatSize(freed)} (se liberan en 30 días)"
            scope.launch { snackbar.showSnackbar(msg) }
        } else {
            vm.cancelDelete()
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { r ->
        if (r.values.any { it }) vm.scan()
        else scope.launch { snackbar.showSnackbar("Sin permiso no puedo ver tus fotos") }
    }

    val perms = remember { mediaPermissions() }
    val startScan: () -> Unit = {
        if (perms.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) vm.scan()
        else permLauncher.launch(perms)
    }

    val doDelete: () -> Unit = {
        val uris = vm.prepareDelete()
        if (uris.isNotEmpty()) {
            val pi = if (vm.deleteForever.value) MediaStore.createDeleteRequest(context.contentResolver, uris)
            else MediaStore.createTrashRequest(context.contentResolver, uris, true)
            deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Limpia Fotos", fontWeight = FontWeight.Bold) },
                actions = {
                    if (state is ScanState.Done) {
                        IconButton(onClick = startScan) { Icon(Icons.Filled.Refresh, "Volver a escanear") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            val s = state
            if (s is ScanState.Done && selected.isNotEmpty()) {
                DeleteBar(
                    count = selected.size,
                    bytes = selected.sumOf { s.result.byId[it]?.size ?: 0L },
                    forever = forever,
                    onForever = { vm.deleteForever.value = it },
                    onDelete = doDelete,
                )
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val s = state) {
                ScanState.Idle -> IdleScreen(startScan)
                is ScanState.Scanning -> ScanningScreen(s)
                is ScanState.Done -> ResultScreen(
                    r = s.result,
                    selected = selected,
                    onToggle = vm::toggle,
                    onSelect = { ids, on -> vm.select(ids, on) },
                    onPreview = { preview = it },
                )
            }
        }
    }

    preview?.let { p -> PreviewDialog(p) { preview = null } }
}

@Composable
fun IdleScreen(onScan: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Libera espacio en tu móvil",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Busco fotos duplicadas, ráfagas casi iguales, fotos borrosas, oscuras y capturas de pantalla. " +
                "Tú revisas y decides: nada se borra sin tu confirmación.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onScan, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Text("Escanear galería", fontSize = 18.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Todo se analiza en el propio móvil. Ninguna foto sale de él.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun ScanningScreen(s: ScanState.Scanning) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(progress = { s.progress }, modifier = Modifier.size(96.dp), strokeWidth = 8.dp)
        Spacer(Modifier.height(20.dp))
        Text("${(s.progress * 100).toInt()} %", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(s.label, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun ResultScreen(
    r: ScanResult,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onSelect: (Collection<Long>, Boolean) -> Unit,
    onPreview: (Photo) -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val cat = Cat.entries[tab]
    val ids: List<Long> =
        if (cat.grouped) r.groups(cat).flatMap { it.photos }.map { it.id } else r.flat(cat).map { it.id }

    Column(Modifier.fillMaxSize()) {
        Text(
            "${r.total} fotos analizadas",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            Cat.entries.forEachIndexed { i, c ->
                Tab(selected = i == tab, onClick = { tab = i }, text = { Text("${c.title} (${r.count(c)})") })
            }
        }
        Text(
            cat.hint,
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (cat.grouped) {
                TextButton(onClick = {
                    onSelect(ids, false)
                    onSelect(r.groups(cat).flatMap { g -> g.photos.filter { it.id != g.keeperId } }.map { it.id }, true)
                }) { Text("Todas menos la mejor") }
            } else {
                TextButton(onClick = { onSelect(ids, true) }) { Text("Seleccionar todas") }
            }
            TextButton(onClick = { onSelect(ids, false) }) { Text("Quitar selección") }
        }

        if (ids.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nada por aquí. ¡Limpio!", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (cat.grouped) {
                    r.groups(cat).forEachIndexed { gi, g ->
                        item(key = "h-${cat.name}-$gi", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "Grupo ${gi + 1} · ${g.photos.size} fotos · ${formatSize(g.photos.sumOf { it.size })}",
                                Modifier.padding(top = 12.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        items(g.photos, key = { "p-${cat.name}-$gi-${it.id}" }) { p ->
                            Thumb(p, p.id in selected, p.id == g.keeperId, { onToggle(p.id) }, { onPreview(p) })
                        }
                    }
                } else {
                    items(r.flat(cat), key = { "p-${cat.name}-${it.id}" }) { p ->
                        Thumb(p, p.id in selected, false, { onToggle(p.id) }, { onPreview(p) })
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Thumb(p: Photo, checked: Boolean, best: Boolean, onToggle: () -> Unit, onPreview: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val ctx = LocalContext.current
    val req = remember(p.uri) { ImageRequest.Builder(ctx).data(p.uri).size(320).crossfade(true).build() }
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .combinedClickable(onClick = onToggle, onLongClick = onPreview)
            .then(if (checked) Modifier.border(3.dp, MaterialTheme.colorScheme.error, shape) else Modifier)
    ) {
        AsyncImage(
            model = req,
            contentDescription = p.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
        )
        if (checked) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (checked) MaterialTheme.colorScheme.error else Color.Black.copy(alpha = 0.3f))
                .border(2.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        if (best) {
            Text(
                "MEJOR",
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            formatSize(p.size),
            Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            color = Color.White,
            fontSize = 10.sp,
        )
    }
}

@Composable
fun PreviewDialog(p: Photo, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AsyncImage(
                model = p.uri,
                contentDescription = p.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).systemBarsPadding().padding(8.dp),
            ) { Icon(Icons.Filled.Close, "Cerrar", tint = Color.White) }
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .navigationBarsPadding()
                    .padding(16.dp)
            ) {
                Text(p.name, color = Color.White, fontWeight = FontWeight.Bold)
                Text(
                    "${formatSize(p.size)} · ${p.width}×${p.height} · nitidez ${p.sharpness.toInt()} · brillo ${p.brightness.toInt()}",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
fun DeleteBar(count: Int, bytes: Long, forever: Boolean, onForever: (Boolean) -> Unit, onDelete: () -> Unit) {
    Surface(tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Borrar para siempre", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (forever) "No se podrán recuperar" else "Van a la papelera 30 días",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = forever, onCheckedChange = onForever)
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Icon(Icons.Filled.Delete, null)
                Spacer(Modifier.width(8.dp))
                val verb = if (forever) "Borrar" else "A la papelera"
                val noun = if (count == 1) "foto" else "fotos"
                Text("$verb $count $noun · ${formatSize(bytes)}")
            }
        }
    }
}
