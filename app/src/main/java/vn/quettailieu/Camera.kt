package vn.quettailieu

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import vn.quettailieu.core.DocDetector
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.hypot

@Composable
fun CameraScreen(vm: Vm, doc: String) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok = it }
    LaunchedEffect(Unit) { if (!ok) ask.launch(Manifest.permission.CAMERA) }
    if (ok) CameraBody(vm, doc) else Column(
        Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(32.dp),
        Arrangement.Center, Alignment.CenterHorizontally
    ) {
        Text("Cần quyền dùng máy ảnh để quét", color = Color.White, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(16.dp))
        Button({ ask.launch(Manifest.permission.CAMERA) }) { Text("Cho phép") }
        TextButton({ ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) }) { Text("Mở cài đặt ứng dụng", color = Color.White) }
        TextButton({ leaveCamera(vm, doc) }) { Text("Quay lại", color = Color.White) }
    }
}

@Composable
private fun CameraBody(vm: Vm, doc: String) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("cai_dat", 0) }
    var auto by remember { mutableStateOf(prefs.getBoolean("tu_chup", true)) }
    var torch by remember { mutableStateOf(false) }
    var quad by remember { mutableStateOf<List<Offset>?>(null) }
    var hold by remember { mutableFloatStateOf(0f) }
    var shooting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val exec = remember { Executors.newSingleThreadExecutor() }
    val view = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val capture = remember {
        ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setJpegQuality(97)
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build()).build()
    }
    val pages = vm.doc(doc)?.pages.orEmpty()

    fun shoot() {
        if (shooting || camera == null) return
        shooting = true
        val at = quad
        scope.launch {
            try {
                camera?.let { focus(it, at) }
                val id = vm.newId()
                val f = vm.store.orig(doc, id)
                val done = withTimeoutOrNull(15000) { suspendCancellableCoroutine { c ->
                    capture.takePicture(ImageCapture.OutputFileOptions.Builder(f).build(), ContextCompat.getMainExecutor(ctx),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(r: ImageCapture.OutputFileResults) { if (c.isActive) c.resume(true) }
                            override fun onError(e: ImageCaptureException) { Log.e("QTL", "capture", e); if (c.isActive) c.resume(false) }
                        })
                } } ?: false
                if (done) vm.addShot(doc, id) else vm.message = "Chụp không thành công, hãy thử lại"
            } finally { shooting = false; hold = 0f }
        }
    }
    val shootNow by rememberUpdatedState(::shoot)
    val autoNow by rememberUpdatedState(auto)

    DisposableEffect(owner) {
        val track = Tracker()
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy(Size(800, 600), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()).build()
        analysis.setAnalyzer(exec) { img ->
            val q = runCatching { img.use { find(it) } }.onFailure { Log.w("QTL", "analysis", it) }.getOrNull()
            scope.launch {
                if (shooting) return@launch
                quad = track.smooth(q)
                hold = if (autoNow) track.progress else 0f
                if (autoNow && track.ready()) { track.fired(); shootNow() }
            }
        }
        val fut = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        var gone = false
        fut.addListener({
            if (gone) return@addListener
            runCatching {
                provider = fut.get()
                val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()).build()
                preview.surfaceProvider = view.surfaceProvider
                provider!!.unbindAll()
                camera = provider!!.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
            }.onFailure { Log.e("QTL", "camera", it); failed = true }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose { gone = true; provider?.unbindAll(); analysis.clearAnalyzer(); exec.shutdown() }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF0E1216)).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ leaveCamera(vm, doc) }) { Icon(Icons.Default.Close, "Đóng", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            FilterChip(auto, { auto = !auto; prefs.edit().putBoolean("tu_chup", auto).apply() }, { Text("Tự chụp") },
                colors = FilterChipDefaults.filterChipColors(labelColor = Color.White, selectedContainerColor = Color(0xFFFFD166), selectedLabelColor = Color.Black))
            Spacer(Modifier.width(8.dp))
            IconButton({ torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, if (torch) "Tắt đèn" else "Bật đèn", tint = if (torch) Color(0xFFFFD166) else Color.White)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Box(Modifier.aspectRatio(3f / 4f)) {
                AndroidView({ view }, Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize()) {
                    val q = quad ?: return@Canvas
                    val pt = q.map { Offset(it.x * size.width, it.y * size.height) }
                    val path = Path().apply { moveTo(pt[0].x, pt[0].y); pt.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                    val c = if (hold > 0.35f || shooting) Color(0xFF3DDC84) else Color(0xFFFFD166)
                    drawPath(path, c.copy(alpha = 0.16f))
                    drawPath(path, c, style = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
                    pt.forEach { drawCircle(c, 6.dp.toPx(), it) }
                }
                Text(
                    when {
                        failed -> "Không mở được máy ảnh"
                        camera == null -> "Đang mở máy ảnh…"
                        shooting -> "Đang lấy nét và chụp, giữ yên máy…"
                        quad == null -> "Đưa cả 4 góc giấy vào khung"
                        auto && hold > 0f -> "Giữ yên…"
                        else -> "Đã thấy tờ giấy"
                    },
                    Modifier.align(Alignment.TopCenter).padding(12.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .6f)).padding(12.dp, 6.dp),
                    color = Color.White, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
        Row(Modifier.fillMaxWidth().padding(24.dp, 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Box(Modifier.size(64.dp), Alignment.Center) {
                pages.lastOrNull()?.let { p ->
                    PageImage(vm, doc, p, 300, Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(4.dp)).background(Color.DarkGray), ContentScale.Crop)
                    Badge(Modifier.align(Alignment.TopEnd)) { Text("${pages.size}") }
                }
            }
            Box(Modifier.size(76.dp).semantics { contentDescription = "Chụp" }.clip(CircleShape).clickable(enabled = !shooting && camera != null) { shoot() }, Alignment.Center) {
                CircularProgressIndicator({ if (shooting) 1f else hold }, Modifier.fillMaxSize(), Color(0xFF3DDC84), 4.dp, Color.White.copy(alpha = .35f))
                Box(Modifier.size(60.dp).background(if (shooting) Color.Gray else if (camera == null) Color.DarkGray else Color.White, CircleShape))
            }
            Button({ leaveCamera(vm, doc) }, enabled = pages.isNotEmpty() && !shooting, contentPadding = PaddingValues(12.dp, 0.dp), modifier = Modifier.widthIn(min = 64.dp)) { Text("Xong") }
        }
    }
}

/** Lấy nét và đo sáng ngay giữa tờ giấy trước khi chụp; quá 1,5 giây thì chụp luôn. */
private suspend fun focus(cam: Camera, q: List<Offset>?) {
    val x = q?.map { it.x }?.average()?.toFloat() ?: 0.5f
    val y = q?.map { it.y }?.average()?.toFloat() ?: 0.5f
    withTimeoutOrNull(1500) {
        suspendCancellableCoroutine { c ->
            runCatching {
                val p = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), 0.25f)
                val f = cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(p, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                    .setAutoCancelDuration(4, TimeUnit.SECONDS).build())
                f.addListener({ if (c.isActive) c.resume(Unit) }, { it.run() })
            }.onFailure { if (c.isActive) c.resume(Unit) }
        }
    }
    delay(120)
}

/** Trả 4 góc theo toạ độ 0..1 của khung hình đã xoay đúng chiều. */
private fun find(img: ImageProxy): List<Offset>? {
    val pl = img.planes[0]
    val rgba = Mat(img.height, img.width, CvType.CV_8UC4, pl.buffer, pl.rowStride.toLong())
    val m = Mat()
    Imgproc.cvtColor(rgba, m, Imgproc.COLOR_RGBA2RGB)
    rgba.release()
    when (img.imageInfo.rotationDegrees) {
        90 -> Core.rotate(m, m, Core.ROTATE_90_CLOCKWISE)
        180 -> Core.rotate(m, m, Core.ROTATE_180)
        270 -> Core.rotate(m, m, Core.ROTATE_90_COUNTERCLOCKWISE)
    }
    val r = DocDetector.detect(m, false)
    val w = m.cols().toFloat(); val h = m.rows().toFloat()
    m.release()
    return r?.takeIf { it.score > 0.45 }?.corners?.map { Offset((it.x / w).toFloat(), (it.y / h).toFloat()) }
}

/** Làm mượt khung và quyết định lúc tự chụp: giấy đứng yên ~0,9 giây; phải đổi trang mới chụp tiếp. */
private class Tracker {
    private var cur: List<Offset>? = null
    private var shot: List<Offset>? = null
    private var miss = 0
    private var since = 0L
    private var needMove = false
    var progress = 0f; private set

    fun smooth(q: List<Offset>?): List<Offset>? {
        val now = System.currentTimeMillis()
        val c = cur
        if (q == null) {
            if (++miss > 4) { cur = null; progress = 0f; since = 0; needMove = false }
            return cur
        }
        miss = 0
        if (c == null || dist(c, q) > 0.06f) { cur = q; since = now } else {
            if (dist(c, q) > 0.018f) since = now
            cur = c.zip(q) { a, b -> a * 0.55f + b * 0.45f }
        }
        shot?.let { if (needMove && dist(it, q) > 0.12f) needMove = false }
        progress = if (needMove) 0f else ((now - since) / 900f).coerceIn(0f, 1f)
        return cur
    }
    fun ready() = !needMove && progress >= 1f && cur != null && miss == 0
    fun fired() { shot = cur; needMove = true; progress = 0f; since = System.currentTimeMillis() }
    private fun dist(a: List<Offset>, b: List<Offset>) = a.indices.maxOf { hypot(a[it].x - b[it].x, a[it].y - b[it].y) }
}
