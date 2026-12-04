package com.wanx.cam

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WanxApp() }
    }
}

enum class Mode(val label: String) { PHOTO("Foto"), VIDEO("Video"), LIVE("Live") }
data class Media(val uri: Uri, val video: Boolean, val live: Uri? = null)

private val PERMS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
private fun has(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

// ---------- Liquid glass ----------
fun Modifier.glass(shape: Shape = RoundedCornerShape(28.dp)) = this
    .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(Brush.linearGradient(listOf(Color.White.copy(.30f), Color.White.copy(.07f), Color.White.copy(.16f))))
    .border(1.2.dp, Brush.linearGradient(listOf(Color.White.copy(.9f), Color.White.copy(.08f), Color.White.copy(.5f))), shape)

@Composable
fun WanxApp() {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(has(ctx, PERMS[0])) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = has(ctx, PERMS[0]) }
    LaunchedEffect(Unit) { if (!ok) launcher.launch(PERMS) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (ok) CameraScreen() else Text("Izinkan akses kamera", color = Color.White, modifier = Modifier.align(Alignment.Center))
    }
}

@Composable
fun CameraScreen() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val exec = remember { ContextCompat.getMainExecutor(ctx) }
    var mode by remember { mutableStateOf(Mode.PHOTO) }
    var back by remember { mutableStateOf(true) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var busy by remember { mutableStateOf(false) }
    var last by remember { mutableStateOf<Uri?>(null) }
    var viewer by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf(emptyList<Media>()) }

    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setJpegQuality(100)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build())
            .build()
    }
    val recorder = remember {
        Recorder.Builder().setQualitySelector(
            QualitySelector.fromOrderedList(listOf(Quality.UHD, Quality.FHD, Quality.HD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
        ).build()
    }
    // Stabilizer video (dipakai otomatis jika didukung perangkat)
    val videoCapture = remember { VideoCapture.Builder(recorder).setVideoStabilizationEnabled(true).build() }

    LaunchedEffect(Unit) { last = withContext(Dispatchers.IO) { loadMedia(ctx).firstOrNull()?.uri } }

    DisposableEffect(mode, back) {
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            val p = f.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            val sel = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            val cases = when (mode) {
                Mode.PHOTO -> arrayOf<UseCase>(preview, imageCapture)
                Mode.VIDEO -> arrayOf<UseCase>(preview, videoCapture)
                Mode.LIVE -> arrayOf<UseCase>(preview, imageCapture, videoCapture)
            }
            p.unbindAll()
            try { p.bindToLifecycle(owner, sel, *cases) }
            catch (e: Exception) { p.unbindAll(); p.bindToLifecycle(owner, sel, preview, imageCapture) }
        }, exec)
        onDispose { }
    }

    fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun takePhoto(name: String) {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/wanxCam")
        }
        val o = ImageCapture.OutputFileOptions.Builder(ctx.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v).build()
        imageCapture.takePicture(o, exec, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { last = r.savedUri }
            override fun onError(e: ImageCaptureException) {}
        })
    }

    fun startVideo(name: String, onDone: (Uri) -> Unit): Recording {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/wanxCam")
        }
        val o = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(v).build()
        var p = videoCapture.output.prepareRecording(ctx, o)
        if (has(ctx, Manifest.permission.RECORD_AUDIO)) p = p.withAudioEnabled()
        return p.start(exec) { e -> if (e is VideoRecordEvent.Finalize && !e.hasError()) onDone(e.outputResults.outputUri) }
    }

    fun shutter() {
        when (mode) {
            Mode.PHOTO -> takePhoto("IMG_${stamp()}")
            Mode.VIDEO -> {
                val r = recording
                if (r != null) { r.stop(); recording = null }
                else recording = startVideo("VID_${stamp()}") { last = it; recording = null }
            }
            Mode.LIVE -> if (!busy) {
                busy = true
                val n = "LIVE_${stamp()}"
                val r = startVideo(n) { busy = false }
                takePhoto(n)
                Handler(Looper.getMainLooper()).postDelayed({ r.stop() }, 2500)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ previewView }, Modifier.fillMaxSize())

        // Mode selector (kaca)
        Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 130.dp).glass(CircleShape).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Mode.values().forEach { m ->
                val sel = m == mode
                Text(
                    m.label, color = Color.White, fontSize = 14.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.clip(CircleShape)
                        .background(if (sel) Color.White.copy(.3f) else Color.Transparent)
                        .clickable(enabled = recording == null) { mode = m }
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }

        // Bar bawah: thumbnail | shutter | flip
        Row(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp).fillMaxWidth().padding(horizontal = 36.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
        ) {
            val thumb by produceState<Bitmap?>(null, last) {
                value = last?.let { u -> withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.loadThumbnail(u, Size(256, 256), null) }.getOrNull() } }
            }
            Box(
                Modifier.size(58.dp).glass(RoundedCornerShape(18.dp)).clickable { viewer = true },
                contentAlignment = Alignment.Center
            ) { thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }

            Box(Modifier.size(84.dp).glass(CircleShape).clickable { shutter() }, contentAlignment = Alignment.Center) {
                val rec = recording != null || busy
                Box(
                    Modifier.size(if (rec) 34.dp else 62.dp)
                        .clip(if (rec) RoundedCornerShape(8.dp) else CircleShape)
                        .background(if (mode == Mode.VIDEO || rec) Color(0xFFFF3B30) else Color.White)
                )
            }

            Text("⟲", color = Color.White, fontSize = 26.sp, modifier = Modifier.size(58.dp).glass(CircleShape).clickable(enabled = recording == null) { back = !back }.wrapContentSize())
        }

        // Viewer langsung di dalam app
        if (viewer) {
            LaunchedEffect(Unit) { items = withContext(Dispatchers.IO) { loadMedia(ctx) } }
            BackHandler { viewer = false }
            Viewer(items) { viewer = false }
        }
    }
}

// ---------- Viewer ----------
@Composable
fun Viewer(items: List<Media>, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(.93f))) {
        if (items.isEmpty()) Text("Belum ada hasil", color = Color.White, modifier = Modifier.align(Alignment.Center))
        else {
            val st = rememberPagerState { items.size }
            HorizontalPager(st, Modifier.fillMaxSize()) { MediaPage(items[it]) }
            Text(
                "${st.currentPage + 1} / ${items.size}", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp).glass(CircleShape).padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
        Text(
            "✕", color = Color.White, fontSize = 18.sp,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp).size(44.dp).glass(CircleShape).clickable(onClick = onClose).wrapContentSize()
        )
    }
}

@Composable
fun MediaPage(m: Media) {
    var playing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), Alignment.Center) {
        if (m.video) VideoPlayer(m.uri, true)
        else {
            AsyncImage(
                m.uri, null,
                Modifier.fillMaxSize().pointerInput(m) {
                    detectTapGestures(onPress = { if (m.live != null) { playing = true; tryAwaitRelease(); playing = false } })
                },
                contentScale = ContentScale.Fit
            )
            if (playing && m.live != null) VideoPlayer(m.live, false)
            if (m.live != null) Text(
                "◉ LIVE (tahan untuk memutar)", color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(16.dp).glass(CircleShape).padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun VideoPlayer(uri: Uri, controls: Boolean) {
    AndroidView(factory = { c ->
        VideoView(c).apply {
            setVideoURI(uri)
            if (controls) setMediaController(MediaController(c).also { it.setAnchorView(this) })
            setOnPreparedListener { it.isLooping = !controls; start() }
        }
    }, modifier = Modifier.fillMaxSize())
}

// ---------- Ambil hasil dari MediaStore ----------
fun loadMedia(ctx: Context): List<Media> {
    val imgBase = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val vidBase = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DISPLAY_NAME)
    val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
    fun query(base: Uri, path: String): List<Triple<Long, Uri, String>> {
        val out = mutableListOf<Triple<Long, Uri, String>>()
        ctx.contentResolver.query(base, cols, sel, arrayOf("$path%"), null)?.use { c ->
            while (c.moveToNext()) out += Triple(c.getLong(1), android.content.ContentUris.withAppendedId(base, c.getLong(0)), c.getString(2).substringBeforeLast('.'))
        }
        return out
    }
    val vids = query(vidBase, "Movies/wanxCam")
    val clips = vids.filter { it.third.startsWith("LIVE_") }.associate { it.third to it.second }
    val photos = query(imgBase, "Pictures/wanxCam").map { it.first to Media(it.second, false, clips[it.third]) }
    val plain = vids.filter { !it.third.startsWith("LIVE_") }.map { it.first to Media(it.second, true) }
    return (photos + plain).sortedByDescending { it.first }.map { it.second }
}
