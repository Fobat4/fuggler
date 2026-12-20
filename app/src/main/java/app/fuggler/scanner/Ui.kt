@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package app.fuggler.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil.compose.AsyncImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------- Theme ----------------
private val Light = lightColorScheme(
    primary = Color(0xFF5B5BD6), onPrimary = Color.White, secondary = Color(0xFF00A896),
    tertiary = Color(0xFFE05297), background = Color(0xFFF8F7FF), surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9E8F7)
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA5A5FF), onPrimary = Color(0xFF1B1B5C), secondary = Color(0xFF5FE0CF),
    tertiary = Color(0xFFFF8FC4), background = Color(0xFF121218), surface = Color(0xFF1C1C26),
    surfaceVariant = Color(0xFF2A2A38)
)
private val Typo = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.ExtraBold, fontSize = 28.sp, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
)

@Composable
fun AppTheme(mode: Int, content: @Composable () -> Unit) {
    val dark = when (mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Typo, content = content)
}

// ---------------- Helpers ----------------
fun photoModel(s: String?): Any? = when {
    s.isNullOrBlank() -> null
    s.startsWith("http") -> s
    else -> File(s)
}

@Composable
fun ToyImage(photo: String?, modifier: Modifier = Modifier) {
    val m = photoModel(photo)
    if (m == null) Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    } else AsyncImage(model = m, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
}

@Composable
fun BackBar(title: String, nav: NavHostController, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
        actions = actions
    )
}

fun fmtDate(ms: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
fun ScanRow(
    s: ScanEntity, toyName: String?, onClick: () -> Unit,
    onFav: (() -> Unit)? = null, onDelete: (() -> Unit)? = null
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick).animateContentSize()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ToyImage(s.photo, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(toyName ?: decodeCodes(s.codes).firstOrNull()?.value ?: "—", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${decodeCodes(s.codes).size} • ${fmtDate(s.createdAt)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onFav != null) IconButton(onClick = onFav) {
                Icon(if (s.favorite) Icons.Default.Star else Icons.Default.StarBorder, null, tint = MaterialTheme.colorScheme.tertiary)
            }
            if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, null) }
        }
    }
}

// ---------------- App / Navigation ----------------
@Composable
fun App(vm: AppVM) {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    val msg by vm.msg.collectAsState()
    val busy by vm.busy.collectAsState()

    LaunchedEffect(msg) {
        msg?.let {
            val text = if (it.arg != null) ctx.getString(it.res, it.arg) else ctx.getString(it.res)
            vm.msg.value = null
            snack.showSnackbar(text)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            contentWindowInsets = WindowInsets(0, 0, 0, 0)
        ) { pad ->
            NavHost(
                navController = nav, startDestination = "home", modifier = Modifier.padding(pad),
                enterTransition = { fadeIn(tween(240)) + slideInHorizontally(tween(240)) { it / 8 } },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(240)) },
                popExitTransition = { fadeOut(tween(160)) + slideOutHorizontally(tween(240)) { it / 8 } }
            ) {
                composable("home") { HomeScreen(vm, nav) }
                composable("camera") { CameraScreen(vm, nav) }
                composable("manual") { ManualScreen(vm, nav) }
                composable("history") { HistoryScreen(vm, nav) }
                composable("toys") { ToysScreen(vm, nav, false) }
                composable("collection") { ToysScreen(vm, nav, true) }
                composable("compare") { CompareScreen(vm, nav) }
                composable("settings") { SettingsScreen(vm, nav) }
                composable("result/{id}", listOf(navArgument("id") { type = NavType.LongType })) {
                    ResultScreen(vm, it.arguments!!.getLong("id"), nav)
                }
                composable("learn/{id}", listOf(navArgument("id") { type = NavType.LongType })) {
                    LearnScreen(vm, it.arguments!!.getLong("id"), nav)
                }
            }
        }
        AnimatedVisibility(busy, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color(0xAA000000)).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = Color.White)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.analyzing), color = Color.White)
                }
            }
        }
    }
}

// ---------------- Home ----------------
@Composable
fun HomeScreen(vm: AppVM, nav: NavHostController) {
    val scans by vm.scans.collectAsState()
    val toys by vm.toys.collectAsState()
    val toyMap = remember(toys) { toys.associateBy { it.id } }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) vm.processUri(uri) { id -> nav.navigate("result/$id") }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.app_name), fontWeight = FontWeight.ExtraBold) },
            actions = { IconButton(onClick = { nav.navigate("settings") }) { Icon(Icons.Default.Settings, null) } }
        )
    }) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                AnimatedVisibility(shown, enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { it / 4 }) {
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(
                            Brush.linearGradient(listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary))
                        ).padding(20.dp)
                    ) {
                        Text(stringResource(R.string.tagline), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            item {
                AnimatedVisibility(shown, enter = fadeIn(tween(600)) + slideInVertically(tween(600)) { it / 3 }) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { nav.navigate("camera") }, Modifier.fillMaxWidth().height(56.dp)) {
                            Icon(Icons.Default.CameraAlt, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.scan_pack))
                        }
                        FilledTonalButton(
                            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            Modifier.fillMaxWidth().height(52.dp)
                        ) { Icon(Icons.Default.PhotoLibrary, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.pick_photo)) }
                        OutlinedButton(onClick = { nav.navigate("manual") }, Modifier.fillMaxWidth().height(52.dp)) {
                            Icon(Icons.Default.Keyboard, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.manual_input))
                        }
                        OutlinedButton(onClick = { nav.navigate("collection") }, Modifier.fillMaxWidth().height(52.dp)) {
                            Icon(Icons.Default.Collections, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.my_collection))
                        }
                    }
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = { nav.navigate("history") }, label = { Text(stringResource(R.string.history)) }, leadingIcon = { Icon(Icons.Default.History, null) })
                    AssistChip(onClick = { nav.navigate("toys") }, label = { Text(stringResource(R.string.toys)) }, leadingIcon = { Icon(Icons.Default.Category, null) })
                    AssistChip(onClick = { nav.navigate("compare") }, label = { Text(stringResource(R.string.compare)) }, leadingIcon = { Icon(Icons.Default.CompareArrows, null) })
                }
            }
            item { Text(stringResource(R.string.recent_scans), style = MaterialTheme.typography.titleLarge) }
            if (scans.isEmpty()) item { Text(stringResource(R.string.empty_history), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(scans.take(5), key = { it.id }) { s ->
                ScanRow(s, s.topToyId?.let { toyMap[it]?.name }, onClick = { nav.navigate("result/${s.id}") })
            }
        }
    }
}

// ---------------- Camera ----------------
@Composable
fun CameraScreen(vm: AppVM, nav: NavHostController) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(Manifest.permission.CAMERA) }

    val previewView = remember { PreviewView(ctx) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }

    DisposableEffect(granted) {
        if (granted) {
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
            }, ContextCompat.getMainExecutor(ctx))
        }
        onDispose { runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() } }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            Text(
                stringResource(R.string.camera_hint), color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp, start = 24.dp, end = 24.dp)
                    .background(Color(0x88000000), RoundedCornerShape(12.dp)).padding(10.dp)
            )
            Button(
                onClick = {
                    val file = vm.repo.newImageFile()
                    capture.takePicture(
                        ImageCapture.OutputFileOptions.Builder(file).build(),
                        ContextCompat.getMainExecutor(ctx),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(o: ImageCapture.OutputFileResults) {
                                vm.processUri(Uri.fromFile(file)) { id ->
                                    nav.navigate("result/$id") { popUpTo("camera") { inclusive = true } }
                                }
                            }
                            override fun onError(e: ImageCaptureException) {
                                Toast.makeText(ctx, e.message ?: "error", Toast.LENGTH_LONG).show()
                            }
                        }
                    )
                },
                shape = CircleShape, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp).size(76.dp)
            ) { Icon(Icons.Default.CameraAlt, null, Modifier.size(32.dp)) }
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.camera_permission), color = Color.White)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.grant)) }
            }
        }
        IconButton(onClick = { nav.popBackStack() }, Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White)
        }
    }
}
