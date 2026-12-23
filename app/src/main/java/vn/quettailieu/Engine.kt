package vn.quettailieu

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfInt
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import vn.quettailieu.core.DocDetector
import vn.quettailieu.core.Enhancer
import vn.quettailieu.core.PdfWriter
import java.io.File
import java.io.FileOutputStream
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/** Các bước nặng. Gọi trên luồng nền. */
class Engine(private val ctx: Context, private val store: Store) {
    private val ocr by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private fun readRgb(f: File): Mat {
        val m = Imgcodecs.imread(f.path, Imgcodecs.IMREAD_COLOR)
        require(!m.empty()) { "Không đọc được ảnh" }
        Imgproc.cvtColor(m, m, Imgproc.COLOR_BGR2RGB)
        return m
    }

    fun full(w: Int, h: Int) = listOf(0.0, 0.0, w - 1.0, 0.0, w - 1.0, h - 1.0, 0.0, h - 1.0)

    /** Tìm góc; null nếu không thấy giấy. */
    fun detect(doc: String, page: String): List<Double>? {
        val m = readRgb(store.orig(doc, page))
        try { return DocDetector.detect(m, true)?.corners?.flatMap { listOf(it.x, it.y) } } finally { m.release() }
    }

    fun process(doc: String, p: Page, autoCorners: Boolean): Page {
        val src = readRgb(store.orig(doc, p.id))
        var q = p
        try {
            if (autoCorners) {
                val r = DocDetector.detect(src, true)
                q = q.copy(corners = r?.corners?.flatMap { listOf(it.x, it.y) } ?: full(src.cols(), src.rows()), found = r != null)
            } else if (q.corners.size != 8) q = q.copy(corners = full(src.cols(), src.rows()))
            val c = q.corners
            val isFull = c == full(src.cols(), src.rows())
            val w = if (isFull) shrink(src) else Enhancer.warp(src, Array(4) { Point(c[it * 2], c[it * 2 + 1]) })
            val sharp = Enhancer.sharpness(w)
            var e = Enhancer.enhance(w, q.mode.code, q.strength)
            w.release()
            if (q.rot != 0) {
                val t = Mat()
                Core.rotate(e, t, when (q.rot) { 1 -> Core.ROTATE_90_CLOCKWISE; 2 -> Core.ROTATE_180; else -> Core.ROTATE_90_COUNTERCLOCKWISE })
                e.release(); e = t
            }
            if (e.channels() == 3) Imgproc.cvtColor(e, e, Imgproc.COLOR_RGB2BGR)
            val f = store.out(doc, q)
            File(f.path.replace(Regex("\\.(png|jpg)$"), if (q.mode == Mode.BW) ".jpg" else ".png")).delete()
            val ok = if (q.mode == Mode.BW) Imgcodecs.imwrite(f.path, e, MatOfInt(Imgcodecs.IMWRITE_PNG_BILEVEL, 1))
                     else Imgcodecs.imwrite(f.path, e, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 90))
            e.release()
            require(ok) { "Không ghi được ảnh" }
            return q.copy(sharp = sharp, ver = p.ver + 1, words = null, text = "", error = false)
        } finally { src.release() }
    }

    private fun shrink(m: Mat): Mat {
        val s = Enhancer.MAX_LONG.toDouble() / max(m.cols(), m.rows())
        if (s >= 1) return m.clone()
        return Mat().also { Imgproc.resize(m, it, Size(), s, s, Imgproc.INTER_AREA) }
    }

    fun read(doc: String, p: Page): Page {
        val b = BitmapFactory.decodeFile(store.out(doc, p).path) ?: return p
        val r = Tasks.await(ocr.process(InputImage.fromBitmap(b, 0)))
        val ws = r.textBlocks.flatMap { it.lines }.flatMap { it.elements }.mapNotNull { e ->
            val c = e.cornerPoints ?: return@mapNotNull null
            if (c.size < 4) return@mapNotNull null
            W(e.text, c[3].x.toFloat(), c[3].y.toFloat(),
                hypot((c[2].x - c[3].x).toDouble(), (c[2].y - c[3].y).toDouble()).toFloat(),
                hypot((c[0].x - c[3].x).toDouble(), (c[0].y - c[3].y).toDouble()).toFloat(),
                atan2((c[2].y - c[3].y).toDouble(), (c[2].x - c[3].x).toDouble()).toFloat())
        }
        b.recycle()
        return p.copy(words = ws, text = r.text)
    }

    /** @param compact bản gọn: cạnh dài 2200 điểm, nén mạnh hơn */
    fun pdf(doc: Doc, pages: List<Page>, name: String, compact: Boolean, onPage: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "xuat").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "$name.pdf")
        PdfWriter(FileOutputStream(f), android.util.Base64.decode(GLYPHLESS, 0), name).use { pdf ->
            pages.forEachIndexed { i, p ->
                onPage(i + 1)
                val src = store.out(doc.id, p)
                if (p.mode == Mode.BW) {
                    val m = Imgcodecs.imread(src.path, Imgcodecs.IMREAD_GRAYSCALE)
                    val d = ByteArray(m.total().toInt()); m.get(0, 0, d)
                    pdf.addBw(d, m.cols(), m.rows(), words(p, 1.0)); m.release()
                } else {
                    val gray = p.mode == Mode.GRAY
                    var m = Imgcodecs.imread(src.path, if (gray) Imgcodecs.IMREAD_GRAYSCALE else Imgcodecs.IMREAD_COLOR)
                    val s = 2200.0 / max(m.cols(), m.rows())
                    if (compact) {
                        if (s < 1) { val t = Mat(); Imgproc.resize(m, t, Size(), s, s, Imgproc.INTER_AREA); m.release(); m = t }
                        val j = MatOfByte()
                        Imgcodecs.imencode(".jpg", m, j, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 72))
                        pdf.addJpeg(j.toArray(), m.cols(), m.rows(), gray, words(p, minOf(1.0, s)))
                        j.release()
                    } else pdf.addJpeg(src.readBytes(), m.cols(), m.rows(), gray, words(p, 1.0))
                    m.release()
                }
            }
        }
        return f
    }

    private fun words(p: Page, s: Double) = p.words.orEmpty().map { PdfWriter.Word(it.t, it.x * s, it.y * s, it.w * s, it.h * s, it.a.toDouble()) }

    /** Nhập ảnh hoặc PDF, trả về các tệp ảnh gốc đã ghi (theo mã trang). */
    fun importFiles(doc: String, uri: Uri, newId: () -> String): List<Pair<String, Boolean>> {
        val type = ctx.contentResolver.getType(uri).orEmpty()
        if (type == "application/pdf") {
            val out = mutableListOf<Pair<String, Boolean>>()
            ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { fd ->
                PdfRenderer(fd).use { r ->
                    for (i in 0 until r.pageCount) r.openPage(i).use { pg ->
                        val s = 2800f / max(pg.width, pg.height)
                        val b = Bitmap.createBitmap((pg.width * s).toInt(), (pg.height * s).toInt(), Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        out += newId().also { save(b, store.orig(doc, it)) } to true
                    }
                }
            }
            return out
        }
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val m = max(info.size.width, info.size.height)
            if (m > 4600) d.setTargetSampleSize((m + 4599) / 4600)
        }
        return listOf(newId().also { save(b, store.orig(doc, it)) } to false)
    }

    private fun save(b: Bitmap, f: File) {
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        b.recycle()
    }
}
