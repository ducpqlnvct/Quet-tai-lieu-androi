package vn.quettailieu

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.*
import org.opencv.android.OpenCVLoader
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() { super.onCreate(); check(OpenCVLoader.initLocal()) { "OpenCV" } }
}

sealed interface Screen {
    data object Home : Screen
    data class Camera(val doc: String) : Screen
    data class DocView(val doc: String) : Screen
    data class PageView(val doc: String, val page: String) : Screen
    data class Crop(val doc: String, val page: String) : Screen
}

class Vm(app: Application) : AndroidViewModel(app) {
    val store = Store(app)
    val engine = Engine(app, store)
    /** Một luồng duy nhất cho ảnh lớn để không tràn bộ nhớ. */
    private val work = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val disk = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    var docs by mutableStateOf<List<Doc>>(emptyList()); private set
    var stack by mutableStateOf<List<Screen>>(listOf(Screen.Home)); private set
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            val l = withContext(Dispatchers.IO) { store.load() }
            docs = (docs + l.filter { x -> docs.none { it.id == x.id } })
            // làm tiếp các trang dở dang của lần trước
            l.forEach { d -> d.pages.filter { it.ver == 0 }.forEach { p -> render(d.id, p.id, p.corners.size != 8) } }
        }
    }

    fun go(s: Screen) { stack = stack + s }
    fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
    fun replace(s: Screen) { stack = stack.dropLast(1) + s }

    fun doc(id: String) = docs.firstOrNull { it.id == id }
    fun page(doc: String, id: String) = doc(doc)?.pages?.firstOrNull { it.id == id }
    fun newId() = UUID.randomUUID().toString().take(12)

    fun newDoc(): String {
        val d = Doc(newId(), "Tài liệu " + SimpleDateFormat("dd-MM-yyyy HH.mm", Locale.US).format(Date()), System.currentTimeMillis())
        docs = listOf(d) + docs
        save(d)
        return d.id
    }

    private fun save(d: Doc) { viewModelScope.launch(disk) { store.save(d) } }

    fun update(id: String, touch: Boolean = true, f: (Doc) -> Doc) {
        val d = doc(id) ?: return
        val n = f(d).let { if (touch) it.copy(updated = System.currentTimeMillis()) else it }
        docs = docs.map { if (it.id == id) n else it }
        save(n)
    }

    private fun updatePage(doc: String, id: String, f: (Page) -> Page) =
        update(doc, false) { d -> d.copy(pages = d.pages.map { if (it.id == id) f(it) else it }) }

    fun deleteDoc(id: String) {
        docs = docs.filter { it.id != id }
        viewModelScope.launch(disk) { store.delete(id) }
    }

    /** Rời màn hình chụp mà chưa có trang nào thì bỏ hồ sơ rỗng. */
    fun dropIfEmpty(id: String) { if (doc(id)?.pages?.isEmpty() == true) deleteDoc(id) }

    fun addShot(doc: String, id: String) {
        update(doc) { it.copy(pages = it.pages + Page(id)) }
        render(doc, id, true)
    }

    fun importFiles(doc: String, uris: List<Uri>, onDone: () -> Unit = {}) {
        if (uris.isEmpty()) return
        busy = "Đang nhập…"
        viewModelScope.launch {
            for (u in uris) runCatching {
                withContext(work) { engine.importFiles(doc, u, ::newId) }
            }.onSuccess { l ->
                l.forEach { (id, pdf) ->
                    update(doc) { it.copy(pages = it.pages + Page(id, mode = if (pdf) Mode.ORIGINAL else Mode.COLOR)) }
                    render(doc, id, !pdf)
                }
            }.onFailure { Log.e("QTL", "import", it); message = "Không đọc được một tệp (có thể tệp có mật khẩu hoặc bị hỏng)" }
            busy = null
            onDone()
        }
    }

    fun render(doc: String, id: String, auto: Boolean) {
        viewModelScope.launch {
            val p = page(doc, id) ?: return@launch
            runCatching { withContext(work) { engine.process(doc, p, auto) } }
                .onSuccess { r -> updatePage(doc, id) { r.copy(ver = it.ver + 1) } }
                .onFailure { e -> Log.e("QTL", "render", e); updatePage(doc, id) { it.copy(error = true, ver = it.ver + 1) } }
        }
    }

    private var pending: Job? = null
    private var pendingId = ""
    /** Đổi kiểu/độ đậm: chờ ngừng kéo rồi mới dựng lại. */
    fun edit(doc: String, id: String, f: (Page) -> Page) {
        val old = page(doc, id) ?: return
        if (pendingId == id) pending?.cancel()
        pendingId = id
        pending = viewModelScope.launch {
            busy = "Đang xử lý…"
            try {
                val r = withContext(work) { engine.process(doc, f(old), false) }
                updatePage(doc, id) { r.copy(ver = it.ver + 1) }
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { Log.e("QTL", "edit", e); message = "Không xử lý được trang này" }
            finally { busy = null }
        }
    }

    fun applyToAll(doc: String, mode: Mode, strength: Int) {
        val d = doc(doc) ?: return
        viewModelScope.launch {
            try {
                d.pages.filter { it.ver > 0 && (it.mode != mode || it.strength != strength) }.forEachIndexed { i, p ->
                    busy = "Đang xử lý trang ${i + 1}…"
                    val r = withContext(work) { engine.process(doc, p.copy(mode = mode, strength = strength), false) }
                    updatePage(doc, p.id) { r.copy(ver = it.ver + 1) }
                }
                message = "Đã áp dụng cho mọi trang"
            } catch (e: Throwable) { Log.e("QTL", "all", e); message = "Có trang không xử lý được" }
            finally { busy = null }
        }
    }

    fun deletePage(doc: String, id: String) {
        update(doc) { d -> d.copy(pages = d.pages.filter { it.id != id }) }
        viewModelScope.launch(disk) { store.deletePage(doc, id) }
    }

    fun movePage(doc: String, id: String, by: Int) = update(doc) { d ->
        val l = d.pages.toMutableList()
        val i = l.indexOfFirst { it.id == id }
        val j = i + by
        if (i >= 0 && j in l.indices) { val t = l[i]; l[i] = l[j]; l[j] = t }
        d.copy(pages = l)
    }

    suspend fun findCorners(doc: String, id: String): List<Double>? =
        withContext(work) { runCatching { engine.detect(doc, id) }.getOrNull() }

    /** Đọc chữ những trang chưa đọc. */
    private suspend fun ensureText(doc: String, ids: List<String>) {
        ids.forEachIndexed { i, id ->
            val p = page(doc, id) ?: return@forEachIndexed
            if (p.words != null || p.error) return@forEachIndexed
            busy = "Đang nhận dạng chữ ${i + 1}/${ids.size}…"
            runCatching { withContext(work) { engine.read(doc, p) } }
                .onSuccess { r -> updatePage(doc, id) { if (it.ver == p.ver) it.copy(words = r.words, text = r.text) else it } }
                .onFailure { Log.e("QTL", "ocr", it) }
        }
    }

    fun extractText(doc: String, done: (String) -> Unit) {
        viewModelScope.launch {
            try { ensureText(doc, doc(doc)?.pages.orEmpty().map { it.id }) } finally { busy = null }
            done(doc(doc)?.pages.orEmpty().joinToString("\n\n") { it.text }.trim())
        }
    }

    fun export(doc: String, ids: List<String>, name: String, compact: Boolean, done: (File) -> Unit) {
        viewModelScope.launch {
            try {
                busy = "Đang chuẩn bị…"
                while (doc(doc)?.pages.orEmpty().any { it.id in ids && it.ver == 0 }) delay(150)
                ensureText(doc, ids)
                val d = doc(doc) ?: return@launch
                val ps = d.pages.filter { it.id in ids && !it.error }
                require(ps.isNotEmpty())
                val f = withContext(work) { engine.pdf(d, ps, name, compact) { n -> viewModelScope.launch { if (busy != null) busy = "Đang tạo PDF $n/${ps.size}…" } } }
                done(f)
            } catch (e: Throwable) { Log.e("QTL", "export", e); message = "Không tạo được PDF" }
            finally { busy = null }
        }
    }
}

val Ink = Color(0xFF1D4B7A)
val Stamp = Color(0xFFC62F38)
private val scheme = lightColorScheme(
    primary = Ink, onPrimary = Color.White, primaryContainer = Color(0xFFD9E6F4), onPrimaryContainer = Color(0xFF0C2B4B),
    secondary = Color(0xFF52606E), secondaryContainer = Color(0xFFD9E6F4), onSecondaryContainer = Color(0xFF0C2B4B),
    background = Color(0xFFF6F7F9), surface = Color(0xFFF6F7F9), onSurface = Color(0xFF1A2027), onSurfaceVariant = Color(0xFF4C5762),
    surfaceContainer = Color(0xFFEDF0F4), surfaceContainerLow = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE6EAEF),
    error = Stamp, outlineVariant = Color(0xFFD3D9E0),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = scheme) {
                val vm: Vm = viewModel()
                val top = vm.stack.last()
                BackHandler(vm.stack.size > 1) {
                    if (top is Screen.Camera) leaveCamera(vm, top.doc) else vm.back()
                }
                Frame(vm) {
                    when (top) {
                        Screen.Home -> HomeScreen(vm)
                        is Screen.Camera -> CameraScreen(vm, top.doc)
                        is Screen.DocView -> DocScreen(vm, top.doc)
                        is Screen.PageView -> PageScreen(vm, top.doc, top.page)
                        is Screen.Crop -> CropScreen(vm, top.doc, top.page)
                    }
                }
            }
        }
    }
}

fun leaveCamera(vm: Vm, doc: String) {
    val empty = vm.doc(doc)?.pages?.isEmpty() != false
    val under = vm.stack.getOrNull(vm.stack.size - 2)
    if (empty) { vm.back(); vm.dropIfEmpty(doc) }
    else if (under is Screen.DocView) vm.back()
    else vm.replace(Screen.DocView(doc))
}
