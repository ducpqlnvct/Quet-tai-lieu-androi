@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package vn.quettailieu

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max
import kotlin.math.min

@Composable
fun Frame(vm: Vm, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        content()
        vm.busy?.let {
            Row(Modifier.align(Alignment.Center).clip(RoundedCornerShape(12.dp)).background(Color(0xE61A2027)).padding(20.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), Color.White, 2.dp)
                Spacer(Modifier.width(12.dp)); Text(it, color = Color.White)
            }
        }
        val host = remember { SnackbarHostState() }
        LaunchedEffect(vm.message) { vm.message?.let { host.showSnackbar(it); vm.message = null } }
        SnackbarHost(host, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (vm.stack.last() is Screen.Camera) 132.dp else 72.dp))
    }
}

/** Ảnh từ tệp, thu nhỏ khi giải mã; giữ ảnh cũ trong lúc nạp ảnh mới. */
@Composable
fun FileImage(f: File, key: Any, maxPx: Int, modifier: Modifier, scale: ContentScale, exif: Boolean = false) {
    var bmp by remember(f.nameWithoutExtension) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(f.path, key) { withContext(Dispatchers.IO) { decode(f, maxPx, exif) }?.let { bmp = it } }
    Box(modifier, Alignment.Center) { bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = scale) } }
}

fun decode(f: File, maxPx: Int, exif: Boolean): Bitmap? = runCatching {
    if (exif) ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, i, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val m = max(i.size.width, i.size.height)
        if (m > maxPx) d.setTargetSize(max(1, i.size.width * maxPx / m), max(1, i.size.height * maxPx / m))
    } else {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= maxPx) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }
}.getOrNull()

@Composable
fun PageImage(vm: Vm, doc: String, p: Page, px: Int, modifier: Modifier, scale: ContentScale = ContentScale.Fit) {
    if (p.ver == 0) Box(modifier, Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
    else if (p.error) Box(modifier, Alignment.Center) { Icon(Icons.Default.BrokenImage, "Lỗi ảnh") }
    else FileImage(vm.store.out(doc, p), p.ver, px, modifier, scale)
}

private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").replace('đ', 'd')

@Composable
fun HomeScreen(vm: Vm) {
    var query by remember { mutableStateOf("") }
    var del by remember { mutableStateOf<Doc?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l ->
        if (l.isNotEmpty()) { val id = vm.newDoc(); vm.importFiles(id, l) { if (vm.doc(id)?.pages?.isEmpty() == true) vm.dropIfEmpty(id) else vm.go(Screen.DocView(id)) } }
    }
    val key = plain(query.trim())
    val list = remember(vm.docs, key) { vm.docs.filter { d -> key.isEmpty() || plain(d.name).contains(key) || d.pages.any { plain(it.text).contains(key) } }.sortedByDescending { it.updated } }
    Scaffold(
        topBar = { TopAppBar({ Text("Quét Tài Liệu", fontWeight = FontWeight.SemiBold) }) },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).navigationBarsPadding().padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
                OutlinedButton({ pick.launch(arrayOf("image/*", "application/pdf")) }, Modifier.weight(1f).height(52.dp)) {
                    Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text("Nhập tệp")
                }
                Button({ vm.go(Screen.Camera(vm.newDoc())) }, Modifier.weight(1.4f).height(52.dp)) {
                    Icon(Icons.Default.DocumentScanner, null); Spacer(Modifier.width(8.dp)); Text("Quét")
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (vm.docs.isNotEmpty()) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(16.dp, 4.dp), singleLine = true,
                placeholder = { Text("Tìm theo tên hoặc nội dung") }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(12.dp))
            if (list.isEmpty()) Box(Modifier.fillMaxSize().padding(40.dp), Alignment.Center) {
                Text(if (key.isEmpty()) "Chưa có tài liệu nào.\nBấm Quét để chụp trang đầu tiên." else "Không tìm thấy tài liệu phù hợp.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, key = { it.id }) { d ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).clickable { vm.go(Screen.DocView(d.id)) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val m = Modifier.size(48.dp, 66.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
                        d.pages.firstOrNull()?.let { PageImage(vm, d.id, it, 300, m, ContentScale.Crop) } ?: Box(m)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(d.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                            Text("${d.pages.size} trang, " + SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(d.updated)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton({ del = d }) { Icon(Icons.Default.DeleteOutline, "Xóa ${d.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
    del?.let { d -> Confirm("Xóa “${d.name}”?", "Tài liệu trong ứng dụng sẽ mất hẳn. Bản PDF đã gửi đi nơi khác vẫn còn.", { del = null }) { vm.deleteDoc(d.id); del = null } }
}

@Composable
fun Confirm(title: String, body: String, close: () -> Unit, yes: () -> Unit) = AlertDialog(close,
    { TextButton(yes) { Text("Xóa", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton(close) { Text("Giữ lại") } }, title = { Text(title) }, text = { Text(body) })

@Composable
fun DocScreen(vm: Vm, id: String) {
    val d = vm.doc(id) ?: return
    var rename by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importFiles(id, it) }
    Scaffold(
        topBar = {
            TopAppBar({ Text(d.name, Modifier.clickable { rename = true }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = { IconButton(vm::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") } },
                actions = {
                    IconButton({ rename = true }) { Icon(Icons.Default.Edit, "Đổi tên") }
                    IconButton({ vm.extractText(id) { t -> if (t.isBlank()) vm.message = "Không đọc được chữ nào" else text = t } }, enabled = d.pages.isNotEmpty()) { Icon(Icons.Default.TextFields, "Trích chữ") }
                })
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).navigationBarsPadding().padding(12.dp), Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.go(Screen.Camera(id)) }, Modifier.weight(1f).height(52.dp), contentPadding = PaddingValues(4.dp)) { Icon(Icons.Default.AddAPhoto, null); Spacer(Modifier.width(6.dp)); Text("Chụp thêm") }
                OutlinedButton({ pick.launch(arrayOf("image/*", "application/pdf")) }, Modifier.height(52.dp), contentPadding = PaddingValues(12.dp)) { Icon(Icons.Default.FileOpen, "Nhập tệp") }
                Button({ export = true }, Modifier.weight(1.1f).height(52.dp), enabled = d.pages.isNotEmpty()) { Icon(Icons.Default.PictureAsPdf, null); Spacer(Modifier.width(6.dp)); Text("Xuất PDF") }
            }
        }
    ) { pad ->
        LazyVerticalGrid(GridCells.Fixed(2), Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(d.pages, key = { _, p -> p.id }) { i, p ->
                Column(Modifier.clickable(enabled = p.ver > 0) { vm.go(Screen.PageView(id, p.id)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    PageImage(vm, id, p, 700, Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White, RoundedCornerShape(4.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)).padding(1.dp))
                    Text(when { p.ver == 0 -> "Đang xử lý…"; p.error -> "Trang ${i + 1}: lỗi ảnh"; blurry(p) -> "Trang ${i + 1}: có thể bị mờ"; else -> "Trang ${i + 1}" },
                        Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = if (p.error || p.ver > 0 && blurry(p)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (rename) {
        var n by remember { mutableStateOf(d.name) }
        AlertDialog({ rename = false }, { TextButton({ vm.update(id) { it.copy(name = safeName(n)) }; rename = false }) { Text("Lưu") } }, dismissButton = { TextButton({ rename = false }) { Text("Bỏ qua") } },
            title = { Text("Đổi tên tài liệu") }, text = { OutlinedTextField(n, { n = it }, Modifier.fillMaxWidth()) })
    }
    text?.let { t ->
        AlertDialog({ text = null }, {
            TextButton({ (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(d.name, t)); vm.message = "Đã sao chép"; text = null }) { Text("Sao chép") }
        }, dismissButton = { TextButton({ text = null }) { Text("Đóng") } }, title = { Text("Chữ nhận dạng được") },
            text = { SelectionContainer(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(t) } })
    }
    if (export) ExportSheet(vm, d) { export = false }
}

fun blurry(p: Page) = p.sharp < vn.quettailieu.core.Enhancer.BLUR_LIMIT && p.mode != Mode.ORIGINAL

@Composable
fun ExportSheet(vm: Vm, d: Doc, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("cai_dat", 0) }
    var name by remember { mutableStateOf(d.name) }
    var compact by remember { mutableStateOf(prefs.getBoolean("gon", false)) }
    var off by remember { mutableStateOf(setOf<String>()) }
    var ready by remember { mutableStateOf(true) }
    // nơi dùng gần nhất đứng đầu
    val dests = remember { val l = prefs.getString("dich", null); Dest.entries.sortedBy { if (it.name == l) 0 else 1 } }
    fun send(to: Dest) {
        ready = false
        val n = safeName(name)
        prefs.edit().putString("dich", to.name).putBoolean("gon", compact).apply()
        if (n != d.name) vm.update(d.id) { it.copy(name = n) }
        vm.export(d.id, d.pages.map { it.id }.filter { it !in off }, n, compact) { f ->
            scope.launch {
                val msg = if (to == Dest.DEVICE) withContext(Dispatchers.IO) { runCatching { deliver(ctx, f, to) }.getOrElse { "Không lưu được vào máy" } } else deliver(ctx, f, to)
                vm.message = msg ?: vm.message
                close()
            }
        }
    }
    LaunchedEffect(vm.busy) { if (vm.busy == null) ready = true }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text("Xuất PDF", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Tên tệp") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!compact, { compact = false }, { Text("Nét cao nhất") })
                FilterChip(compact, { compact = true }, { Text("Gọn, dễ gửi") })
            }
            if (d.pages.size > 1) {
                Text("Trang xuất: ${d.pages.size - off.size}/${d.pages.size}", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    d.pages.forEachIndexed { i, p -> FilterChip(p.id !in off, { off = if (p.id in off) off - p.id else off + p.id }, { Text("${i + 1}") }) }
                }
            }
            HorizontalDivider()
            val can = ready && vm.busy == null && off.size < d.pages.size
            dests.forEach { t ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable(can) { send(t) }.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when (t) { Dest.DRIVE -> Icons.Default.AddToDrive; Dest.ONEDRIVE -> Icons.Default.Cloud; Dest.ZALO -> Icons.AutoMirrored.Filled.Chat; Dest.DEVICE -> Icons.Default.Download; Dest.OTHER -> Icons.Default.Share }, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp)); Text(t.label, color = if (can) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

@Composable
fun PageScreen(vm: Vm, doc: String, id: String) {
    val d = vm.doc(doc) ?: return
    val i = d.pages.indexOfFirst { it.id == id }
    if (i < 0) return
    val p = d.pages[i]
    var del by remember { mutableStateOf(false) }
    var str by remember(id, p.strength) { mutableFloatStateOf(p.strength.toFloat()) }
    var zoom by remember(id) { mutableFloatStateOf(1f) }
    var pan by remember(id) { mutableStateOf(Offset.Zero) }
    Scaffold(topBar = {
        TopAppBar({ Text("Trang ${i + 1}/${d.pages.size}", style = MaterialTheme.typography.titleMedium) },
            navigationIcon = { IconButton(vm::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") } },
            actions = {
                IconButton({ vm.replace(Screen.PageView(doc, d.pages[i - 1].id)) }, enabled = i > 0) { Icon(Icons.Default.ChevronLeft, "Trang trước") }
                IconButton({ vm.replace(Screen.PageView(doc, d.pages[i + 1].id)) }, enabled = i < d.pages.size - 1) { Icon(Icons.Default.ChevronRight, "Trang sau") }
                IconButton({ del = true }) { Icon(Icons.Default.DeleteOutline, "Xóa trang") }
            })
    }, bottomBar = {
        Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).navigationBarsPadding().padding(vertical = 8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                Mode.entries.forEach { m -> FilterChip(p.mode == m, { if (p.mode != m) vm.edit(doc, id) { it.copy(mode = m) } }, { Text(m.label) }) }
            }
            if (p.mode != Mode.ORIGINAL) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Độ sáng, đậm", style = MaterialTheme.typography.bodySmall)
                Slider(str, { str = it }, Modifier.weight(1f).padding(horizontal = 12.dp), valueRange = 0f..100f, onValueChangeFinished = { vm.edit(doc, id) { it.copy(strength = str.toInt()) } })
                Text("${str.toInt()}", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                Tool(Icons.Default.Crop, "Sửa góc") { vm.go(Screen.Crop(doc, id)) }
                Tool(Icons.AutoMirrored.Filled.RotateRight, "Xoay") { vm.edit(doc, id) { it.copy(rot = (it.rot + 1) % 4) } }
                Tool(Icons.Default.DoneAll, "Áp cả tập") { vm.applyToAll(doc, p.mode, p.strength) }
                Tool(Icons.Default.ArrowUpward, "Lên trước", i > 0) { vm.movePage(doc, id, -1) }
                Tool(Icons.Default.ArrowDownward, "Xuống sau", i < d.pages.size - 1) { vm.movePage(doc, id, 1) }
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (blurry(p)) Text("Trang này có thể bị mờ. Nên chụp lại, giữ yên máy và bật đèn nếu thiếu sáng.", Modifier.fillMaxWidth().background(Color(0xFFFCE8E9)).padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Box(Modifier.fillMaxSize().clipToBounds().background(Color(0xFFDDE2E8))
                .pointerInput(id) { detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f }) }
                .pointerInput(id) { detectTransformGestures { _, dp, dz, _ -> zoom = (zoom * dz).coerceIn(1f, 6f); pan = if (zoom == 1f) Offset.Zero else { val mx = size.width * (zoom - 1) / 2; val my = size.height * (zoom - 1) / 2; Offset((pan.x + dp.x).coerceIn(-mx, mx), (pan.y + dp.y).coerceIn(-my, my)) } } }) {
                PageImage(vm, doc, p, 1800, Modifier.fillMaxSize().padding(12.dp).graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y })
            }
        }
    }
    if (del) Confirm("Xóa trang ${i + 1}?", "Không khôi phục lại được.", { del = false }) { del = false; vm.back(); vm.deletePage(doc, id) }
}

@Composable
private fun Tool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, click: () -> Unit) {
    val c = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled, onClick = click).padding(6.dp, 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = c); Text(label, color = c, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun CropScreen(vm: Vm, doc: String, id: String) {
    val p = vm.page(doc, id) ?: return
    val scope = rememberCoroutineScope()
    val f = remember { vm.store.orig(doc, id) }
    var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
    var dim by remember { mutableStateOf(IntSize.Zero) }
    // góc theo tỷ lệ 0..1 của ảnh gốc
    var q by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var drag by remember { mutableIntStateOf(-1) }
    LaunchedEffect(Unit) {
        val (b, s) = withContext(Dispatchers.IO) {
            var sz = IntSize.Zero
            runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, i, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                sz = IntSize(i.size.width, i.size.height)
                val m = max(sz.width, sz.height)
                if (m > 2000) d.setTargetSize(sz.width * 2000 / m, sz.height * 2000 / m)
            } }.getOrNull() to sz
        }
        if (b == null) { vm.message = "Không mở được ảnh gốc"; vm.back(); return@LaunchedEffect }
        dim = s; bmp = b.asImageBitmap()
        q = List(4) { Offset((p.corners[it * 2] / (s.width - 1)).toFloat(), (p.corners[it * 2 + 1] / (s.height - 1)).toFloat()) }
    }
    val fullQ = listOf(Offset(0f, 0f), Offset(1f, 0f), Offset(1f, 1f), Offset(0f, 1f))
    Column(Modifier.fillMaxSize().background(Color(0xFF0E1216)).systemBarsPadding()) {
        Text("Kéo 4 góc cho khớp mép giấy", Modifier.padding(16.dp), color = Color.White, style = MaterialTheme.typography.titleMedium)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(20.dp)) {
            val img = bmp
            if (img != null && q.size == 4) {
                val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
                val k = min(w / img.width, h / img.height)
                val iw = img.width * k; val ih = img.height * k
                val o = Offset((w - iw) / 2, (h - ih) / 2)
                Canvas(Modifier.fillMaxSize().pointerInput(img, w, h) {
                    val reach = 56.dp.toPx()
                    detectDragGestures(
                        onDragStart = { s ->
                            val n = q.indices.minByOrNull { (Offset(o.x + q[it].x * iw, o.y + q[it].y * ih) - s).getDistance() }!!
                            drag = if ((Offset(o.x + q[n].x * iw, o.y + q[n].y * ih) - s).getDistance() < reach) n else -1
                        },
                        onDragEnd = { drag = -1 }, onDragCancel = { drag = -1 }
                    ) { c, d ->
                        c.consume()
                        if (drag >= 0) q = q.toMutableList().also { it[drag] = Offset((it[drag].x + d.x / iw).coerceIn(0f, 1f), (it[drag].y + d.y / ih).coerceIn(0f, 1f)) }
                    }
                }) {
                    drawImage(img, dstOffset = IntOffset(o.x.toInt(), o.y.toInt()), dstSize = IntSize(iw.toInt(), ih.toInt()))
                    val pt = q.map { Offset(o.x + it.x * iw, o.y + it.y * ih) }
                    val path = Path().apply { moveTo(pt[0].x, pt[0].y); pt.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                    clipPath(path, ClipOp.Difference) { drawRect(Color.Black.copy(alpha = .5f), o, Size(iw, ih)) }
                    val c = Color(0xFF3DDC84)
                    drawPath(path, c, style = Stroke(2.dp.toPx()))
                    pt.forEachIndexed { n, it -> drawCircle(c.copy(alpha = .3f), 18.dp.toPx(), it); drawCircle(if (n == drag) Color.White else c, 5.dp.toPx(), it) }
                    if (drag >= 0) {
                        // kính lúp ở góc đối diện ngón tay
                        val r = 62.dp.toPx(); val z = 2.6f
                        val mc = Offset(if (pt[drag].x > w / 2) r else w - r, r)
                        clipPath(Path().apply { addOval(Rect(mc, r)) }) {
                            drawRect(Color.Black)
                            translate(mc.x - pt[drag].x * z, mc.y - pt[drag].y * z) {
                                drawImage(img, dstOffset = IntOffset((o.x * z).toInt(), (o.y * z).toInt()), dstSize = IntSize((iw * z).toInt(), (ih * z).toInt()), filterQuality = FilterQuality.High)
                                drawPath(Path().apply { moveTo(pt[0].x * z, pt[0].y * z); pt.drop(1).forEach { lineTo(it.x * z, it.y * z) }; close() }, c, style = Stroke(1.5.dp.toPx()))
                            }
                        }
                        drawCircle(Color.White, r, mc, style = Stroke(2.dp.toPx()))
                    }
                }
            } else CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ scope.launch { vm.busy = "Đang tìm góc…"; val r = vm.findCorners(doc, id); vm.busy = null
                if (r == null) vm.message = "Không thấy rõ mép giấy, hãy kéo tay" else q = List(4) { Offset((r[it * 2] / (dim.width - 1)).toFloat(), (r[it * 2 + 1] / (dim.height - 1)).toFloat()) } } }, Modifier.weight(1f)) { Text("Tự bắt góc", color = Color.White) }
            OutlinedButton({ q = fullQ }, Modifier.weight(1f)) { Text("Toàn ảnh", color = Color.White) }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
            TextButton(vm::back, Modifier.weight(1f).height(50.dp)) { Text("Hủy", color = Color.White) }
            Button({
                val c = if (q == fullQ) vm.engine.full(dim.width, dim.height) else q.flatMap { listOf(it.x.toDouble() * (dim.width - 1), it.y.toDouble() * (dim.height - 1)) }
                if (!convex(q)) vm.message = "Các góc đang chéo nhau, hãy kéo lại" else { vm.edit(doc, id) { it.copy(corners = c, found = true) }; vm.back() }
            }, Modifier.weight(1f).height(50.dp), enabled = q.size == 4) { Text("Áp dụng") }
        }
    }
}

private fun convex(q: List<Offset>) = q.indices.all { i ->
    val a = q[i]; val b = q[(i + 1) % 4]; val c = q[(i + 2) % 4]
    (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) > 0.0005f
}
