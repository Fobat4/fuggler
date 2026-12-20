@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.fuggler.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
private fun noteText(n: Note): String = when (n) {
    Note.NoData -> stringResource(R.string.note_no_data)
    Note.NoMatch -> stringResource(R.string.note_no_match)
    Note.SeriesOnly -> stringResource(R.string.note_series_only)
    Note.Ambiguous -> stringResource(R.string.note_ambiguous)
    is Note.FewData -> stringResource(R.string.note_few, n.packs)
    is Note.Split -> stringResource(R.string.note_split, n.code, n.toys.joinToString(", "))
}

@Composable
private fun evText(e: Ev): String = when (e.type) {
    "full" -> stringResource(R.string.ev_full, e.kind, e.value, e.total, e.forToy)
    "pre" -> stringResource(R.string.ev_pre, e.kind, e.n, e.value, e.total, e.forToy)
    "suf" -> stringResource(R.string.ev_suf, e.kind, e.n, e.value, e.total, e.forToy)
    else -> stringResource(R.string.ev_bsuf, e.kind, e.n, e.value, e.total, e.forToy)
}

// ---------------- Result ----------------
@Composable
fun ResultScreen(vm: AppVM, id: Long, nav: NavHostController) {
    val packCount by vm.packCount.collectAsState()
    val toysAll by vm.toys.collectAsState()
    var data by remember { mutableStateOf<Pair<ScanEntity, Analysis>?>(null) }
    LaunchedEffect(id, packCount, toysAll.size) { data = vm.loadResult(id) }
    val scans by vm.scans.collectAsState()

    Scaffold(topBar = { BackBar(stringResource(R.string.likely), nav) }) { pad ->
        val d = data
        if (d == null) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val scan = scans.firstOrNull { it.id == id } ?: d.first
        val an = d.second
        val codes = decodeCodes(scan.codes)
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (scan.photo != null) item {
                ToyImage(scan.photo, Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(20.dp)))
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.codes_found), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.toggleFavorite(scan) }) {
                        Icon(if (scan.favorite) Icons.Default.Star else Icons.Default.StarBorder, null, tint = MaterialTheme.colorScheme.tertiary)
                    }
                }
                if (codes.isEmpty()) Text(stringResource(R.string.no_codes), color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    codes.forEach { AssistChip(onClick = {}, label = { Text("${it.kind}: ${it.value}") }) }
                }
            }
            items(an.notes) { n ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(Modifier.padding(12.dp)) {
                        Icon(Icons.Default.Info, null); Spacer(Modifier.width(8.dp)); Text(noteText(n))
                    }
                }
            }
            if (an.level == Level.SERIES && an.seriesName != null) item {
                Text(stringResource(R.string.series_label, an.seriesName), style = MaterialTheme.typography.titleMedium)
            }
            items(an.candidates.withIndex().toList()) { (i, c) -> CandidateCard(i + 1, c) }
            if (an.candidates.isNotEmpty()) item {
                Text(stringResource(R.string.prob_disclaimer), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Button(onClick = { nav.navigate("learn/$id") }, Modifier.fillMaxWidth().height(52.dp), enabled = codes.isNotEmpty()) {
                    Icon(Icons.Default.Check, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.confirm_pack))
                }
            }
        }
    }
}

@Composable
private fun CandidateCard(rank: Int, c: Candidate) {
    var open by remember { mutableStateOf(rank == 1) }
    val p by animateFloatAsState(c.probability.toFloat(), tween(700), label = "p")
    Card(Modifier.fillMaxWidth().clickable { open = !open }.animateContentSize()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToyImage(c.toy.photo, Modifier.size(84.dp).clip(RoundedCornerShape(16.dp)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("$rank. ${c.toy.name}", style = MaterialTheme.typography.titleMedium)
                    Text(
                        c.series?.let { stringResource(R.string.series_label, it.name) } ?: stringResource(R.string.no_series),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { p }, Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                }
                Spacer(Modifier.width(10.dp))
                Text("${(c.probability * 100).roundToInt()}%", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            }
            if (open) {
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.why), fontWeight = FontWeight.SemiBold)
                c.evidence.forEach { Text("• " + evText(it), style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

// ---------------- Learn ----------------
@Composable
fun LearnScreen(vm: AppVM, id: Long, nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val toys by vm.toys.collectAsState()
    val series by vm.series.collectAsState()
    var scan by remember { mutableStateOf<ScanEntity?>(null) }
    LaunchedEffect(id) { scan = vm.repo.dao.scan(id) }
    val codes = remember(scan) { scan?.let { decodeCodes(it.codes) } ?: emptyList() }
    val selected = remember(codes) { mutableStateListOf<Boolean>().apply { addAll(codes.map { true }) } }

    var q by remember { mutableStateOf("") }
    var toyId by remember { mutableStateOf<Long?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var seriesId by remember { mutableStateOf<Long?>(null) }
    var newSeries by remember { mutableStateOf("") }
    var toyPhoto by remember { mutableStateOf<String?>(null) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { toyPhoto = vm.repo.importUri(uri).path }
    }
    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp: Bitmap? ->
        if (bmp != null) toyPhoto = vm.repo.saveBitmap(bmp)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) camLauncher.launch(null) }

    Scaffold(topBar = { BackBar(stringResource(R.string.learn_title), nav) }) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item { Text(stringResource(R.string.learn_hint)) }
            item { Text(stringResource(R.string.select_codes), style = MaterialTheme.typography.titleMedium) }
            items(codes.size) { i ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = selected.getOrElse(i) { true }, onCheckedChange = { if (i < selected.size) selected[i] = it })
                    Text("${codes[i].kind}: ${codes[i].value}")
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.new_toy), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(checked = isNew, onCheckedChange = { isNew = it; if (it) toyId = null })
                }
            }
            if (!isNew) {
                item {
                    OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.search_toy)) }, singleLine = true)
                }
                val list = toys.filter { q.isBlank() || it.name.contains(q, ignoreCase = true) }.take(8)
                items(list, key = { it.id }) { t ->
                    Row(Modifier.fillMaxWidth().clickable { toyId = t.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = toyId == t.id, onClick = { toyId = t.id })
                        ToyImage(t.photo, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)))
                        Spacer(Modifier.width(8.dp))
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                item {
                    OutlinedTextField(newName, { newName = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.toy_name)) }, singleLine = true)
                }
                item { Text(stringResource(R.string.series_pick), style = MaterialTheme.typography.titleMedium) }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(series, key = { it.id }) { s ->
                            FilterChip(selected = seriesId == s.id, onClick = { seriesId = if (seriesId == s.id) null else s.id }, label = { Text(s.name) })
                        }
                    }
                }
                item {
                    OutlinedTextField(newSeries, { newSeries = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.new_series)) }, singleLine = true)
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Icon(Icons.Default.PhotoLibrary, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.photo_gallery))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camLauncher.launch(null)
                        else permLauncher.launch(Manifest.permission.CAMERA)
                    }) { Icon(Icons.Default.CameraAlt, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.photo_camera)) }
                    if (toyPhoto != null) ToyImage(toyPhoto, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
                }
            }
            item {
                Button(
                    onClick = {
                        val chosen = codes.filterIndexed { i, _ -> selected.getOrElse(i) { true } }
                        vm.learn(chosen, if (isNew) null else toyId, newName, seriesId, newSeries, toyPhoto, scan?.photo) { nav.popBackStack() }
                    },
                    Modifier.fillMaxWidth().height(52.dp)
                ) { Icon(Icons.Default.Check, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.save)) }
            }
        }
    }
}

// ---------------- Manual ----------------
@Composable
fun ManualScreen(vm: AppVM, nav: NavHostController) {
    var text by remember { mutableStateOf("") }
    Scaffold(topBar = { BackBar(stringResource(R.string.manual_input), nav) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.manual_hint))
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp))
            Button(
                onClick = { vm.manual(text) { id -> nav.navigate("result/$id") { popUpTo("manual") { inclusive = true } } } },
                Modifier.fillMaxWidth().height(52.dp)
            ) { Text(stringResource(R.string.analyze)) }
        }
    }
}

// ---------------- History ----------------
@Composable
fun HistoryScreen(vm: AppVM, nav: NavHostController) {
    val scans by vm.scans.collectAsState()
    val toys by vm.toys.collectAsState()
    val toyMap = remember(toys) { toys.associateBy { it.id } }
    var onlyFav by remember { mutableStateOf(false) }
    Scaffold(topBar = {
        BackBar(stringResource(R.string.history), nav) {
            FilterChip(selected = onlyFav, onClick = { onlyFav = !onlyFav }, label = { Text(stringResource(R.string.only_fav)) })
            Spacer(Modifier.width(8.dp))
        }
    }) { pad ->
        val list = scans.filter { !onlyFav || it.favorite }
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (list.isEmpty()) item { Text(stringResource(R.string.empty_history)) }
            items(list, key = { it.id }) { s ->
                ScanRow(s, s.topToyId?.let { toyMap[it]?.name }, onClick = { nav.navigate("result/${s.id}") },
                    onFav = { vm.toggleFavorite(s) }, onDelete = { vm.deleteScan(s) })
            }
        }
    }
}

// ---------------- Toys / Collection ----------------
@Composable
fun ToysScreen(vm: AppVM, nav: NavHostController, collectionOnly: Boolean) {
    val toys by vm.toys.collectAsState()
    val series by vm.series.collectAsState()
    var q by remember { mutableStateOf("") }
    var sel by remember { mutableStateOf<Long?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    val seriesMap = remember(series) { series.associateBy { it.id } }
    val base = if (collectionOnly) toys.filter { it.owned } else toys
    val list = base.filter { (q.isBlank() || it.name.contains(q, true)) && (sel == null || it.seriesId == sel) }

    Scaffold(
        topBar = { BackBar(stringResource(if (collectionOnly) R.string.my_collection else R.string.toys), nav) },
        floatingActionButton = { FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Default.Add, null) } }
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (collectionOnly) item {
                Text(stringResource(R.string.collected, toys.count { it.owned }, toys.size), style = MaterialTheme.typography.titleLarge)
            }
            item {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.search)) }, leadingIcon = { Icon(Icons.Default.Search, null) })
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(selected = sel == null, onClick = { sel = null }, label = { Text(stringResource(R.string.all_series)) }) }
                    items(series, key = { it.id }) { s ->
                        FilterChip(selected = sel == s.id, onClick = { sel = if (sel == s.id) null else s.id }, label = { Text(s.name) })
                    }
                }
            }
            if (list.isEmpty()) item { Text(stringResource(R.string.no_toys)) }
            items(list, key = { it.id }) { t ->
                Card(Modifier.fillMaxWidth().animateContentSize()) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        ToyImage(t.photo, Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                t.seriesId?.let { seriesMap[it]?.name } ?: stringResource(R.string.no_series),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { vm.toggleOwned(t) }) {
                            Icon(if (t.owned) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, tint = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
        }
    }
    if (showAdd) {
        var n by remember { mutableStateOf("") }
        var s by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(stringResource(R.string.add_toy)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(n, { n = it }, label = { Text(stringResource(R.string.toy_name)) }, singleLine = true)
                    OutlinedTextField(s, { s = it }, label = { Text(stringResource(R.string.new_series)) }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { vm.addToy(n, s); showAdd = false }) { Text(stringResource(R.string.add)) } },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

// ---------------- Compare ----------------
@Composable
fun CompareScreen(vm: AppVM, nav: NavHostController) {
    val scans by vm.scans.collectAsState()
    var a by remember { mutableStateOf<ScanEntity?>(null) }
    var b by remember { mutableStateOf<ScanEntity?>(null) }
    var picking by remember { mutableStateOf<Int?>(null) }

    Scaffold(topBar = { BackBar(stringResource(R.string.compare_title), nav) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (slot in 1..2) {
                        val cur = if (slot == 1) a else b
                        Card(Modifier.weight(1f).clickable { picking = slot }) {
                            Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.pack_n, if (slot == 1) "A" else "B"), style = MaterialTheme.typography.titleMedium)
                                ToyImage(cur?.photo, Modifier.fillMaxWidth().height(90.dp).clip(RoundedCornerShape(12.dp)))
                                Text(cur?.let { fmtDate(it.createdAt) } ?: stringResource(R.string.pick), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
            val x = a; val y = b
            if (x != null && y != null) {
                items(Analyzer.compare(decodeCodes(x.codes), decodeCodes(y.codes))) { d ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(d.kind, fontWeight = FontWeight.Bold)
                            Text("A: ${d.a ?: "—"}"); Text("B: ${d.b ?: "—"}")
                            val st = when {
                                d.a == null || d.b == null -> stringResource(R.string.only_one)
                                d.a == d.b -> stringResource(R.string.same)
                                else -> stringResource(R.string.differs) + " • " +
                                    stringResource(R.string.common_prefix, d.prefix) + " • " + stringResource(R.string.common_suffix, d.suffix)
                            }
                            Text(st, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
    picking?.let { slot ->
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(stringResource(R.string.pack_n, if (slot == 1) "A" else "B")) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(scans, key = { it.id }) { s ->
                        ListItem(
                            headlineContent = { Text(fmtDate(s.createdAt)) },
                            supportingContent = { Text(decodeCodes(s.codes).firstOrNull()?.value ?: "—") },
                            modifier = Modifier.clickable { if (slot == 1) a = s else b = s; picking = null }
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { picking = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

// ---------------- Settings ----------------
@Composable
fun SettingsScreen(vm: AppVM, nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val theme by vm.theme.collectAsState()
    val url by vm.syncUrl.collectAsState()
    val toys by vm.toys.collectAsState()
    val packs by vm.packCount.collectAsState()
    val cur = AppCompatDelegate.getApplicationLocales().toLanguageTags().ifBlank { Locale.getDefault().language }.take(2)

    Scaffold(topBar = { BackBar(stringResource(R.string.settings), nav) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(stringResource(R.string.theme), style = MaterialTheme.typography.titleMedium) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(theme == 0, { vm.setTheme(0) }, { Text(stringResource(R.string.theme_system)) })
                    FilterChip(theme == 1, { vm.setTheme(1) }, { Text(stringResource(R.string.theme_light)) })
                    FilterChip(theme == 2, { vm.setTheme(2) }, { Text(stringResource(R.string.theme_dark)) })
                }
            }
            item { Text(stringResource(R.string.language), style = MaterialTheme.typography.titleMedium) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(cur == "ru", { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ru")) }, { Text("Русский") })
                    FilterChip(cur == "uk", { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("uk")) }, { Text("Українська") })
                }
            }
            item { Text(stringResource(R.string.sync_title), style = MaterialTheme.typography.titleMedium) }
            item {
                OutlinedTextField(url, { vm.setSyncUrl(it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.sync_url)) })
            }
            item {
                Button(onClick = { vm.sync() }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.CloudDownload, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.sync_now))
                }
            }
            item {
                OutlinedButton(onClick = {
                    scope.launch {
                        val json = vm.repo.exportJson()
                        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, json) }
                        ctx.startActivity(Intent.createChooser(send, null))
                    }
                }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Share, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.export))
                }
            }
            item { Text(stringResource(R.string.stats, toys.size, packs), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
