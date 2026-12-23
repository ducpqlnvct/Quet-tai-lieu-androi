package vn.quettailieu

import android.Manifest
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
class FlowTest {
    @get:Rule(order = 0) val perm: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val out by lazy { File(ins.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() } }

    private fun pump(ms: Long) { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { ui.waitForIdle(); Thread.sleep(50) } }

    private fun shot(n: String) {
        pump(3000)
        ins.uiAutomation.takeScreenshot()?.let { b -> FileOutputStream(File(out, "$n.png")).use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
    }

    private fun photo(f: File) {
        val page = Bitmap.createBitmap(1654, 2339, Bitmap.Config.ARGB_8888)
        Canvas(page).apply {
            drawColor(Color.rgb(232, 226, 205))
            val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30); textSize = 46f; typeface = Typeface.SERIF }
            drawText("BÁO CÁO MẪU THỬ NGHIỆM", 480f, 220f, Paint(t).apply { textSize = 60f; isFakeBoldText = true })
            for (i in 0 until 22) drawText("Dòng ${i + 1}: mực nước và dung tích hồ chứa đang vận hành", 150f, 380f + i * 70, t)
            drawCircle(1150f, 2090f, 130f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 30, 40); style = Paint.Style.STROKE; strokeWidth = 9f })
        }
        val b = Bitmap.createBitmap(2400, 3200, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            drawColor(Color.rgb(96, 70, 48))
            val m = Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, 1654f, 0f, 1654f, 2339f, 0f, 2339f), 0, floatArrayOf(380f, 420f, 2040f, 350f, 2180f, 2860f, 230f, 2900f), 0, 4) }
            drawBitmap(page, m, Paint(Paint.FILTER_BITMAP_FLAG))
            drawRect(0f, 0f, 2400f, 3200f, Paint().apply { shader = LinearGradient(0f, 0f, 2400f, 3200f, Color.TRANSPARENT, Color.argb(130, 0, 0, 0), Shader.TileMode.CLAMP) })
        }
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.JPEG, 94, it) }
    }

    @Test fun flow() {
        lateinit var vm: Vm
        ui.activityRule.scenario.onActivity { vm = ViewModelProvider(it)[Vm::class.java] }
        shot("1_trang_chu_trong")
        lateinit var doc: String
        val id = vm.newId()
        ui.runOnUiThread { doc = vm.newDoc() }
        photo(vm.store.orig(doc, id))
        val id2 = vm.newId()
        photo(vm.store.orig(doc, id2))
        ui.runOnUiThread { vm.addShot(doc, id); vm.addShot(doc, id2) }
        ui.waitUntil(90000) { vm.doc(doc)!!.pages.all { it.ver > 0 } }
        val p = vm.page(doc, id)!!
        assertFalse(p.error); assertTrue("phai thay giay", p.found)
        listOf(380.0, 420.0, 2040.0, 350.0, 2180.0, 2860.0, 230.0, 2900.0).zip(p.corners).forEach { (a, b) -> assertEquals(a, b, 6.0) }
        shot("2_trang_chu")
        ui.runOnUiThread { vm.go(Screen.DocView(doc)) }; shot("3_tai_lieu")
        ui.runOnUiThread { vm.go(Screen.PageView(doc, id)) }; shot("4_trang")
        ui.onNodeWithText("Đen trắng").performClick()
        ui.waitUntil(60000) { vm.page(doc, id)!!.mode == Mode.BW }; shot("5_den_trang")
        ui.onNodeWithText("Sửa góc").performClick()
        ui.waitUntil(20000) { ui.onAllNodesWithText("Áp dụng").fetchSemanticsNodes().isNotEmpty() }; shot("6_sua_goc")
        ui.onNodeWithText("Tự bắt góc").performClick(); ui.waitUntil(30000) { vm.busy == null }
        ui.onNodeWithText("Áp dụng").performClick()
        Thread.sleep(500); ui.waitUntil(60000) { vm.busy == null }
        ui.runOnUiThread { vm.back() }
        ui.onNodeWithText("Xuất PDF").performClick(); shot("7_xuat")
        ui.onNodeWithText("Lưu vào máy").performClick()
        ui.waitUntil(120000) { vm.message?.startsWith("Đã lưu") == true }
        shot("8_da_luu")
        val pdf = File(ins.targetContext.cacheDir, "xuat").listFiles()!!.single()
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { assertEquals(2, it.pageCount) }
        pdf.copyTo(File(out, "mau.pdf"), true)
        val text = vm.page(doc, id)!!.text
        File(out, "ocr.txt").writeText(text)
        assertTrue("OCR: $text", text.contains("dung", true))
        // chụp bằng máy ảnh ảo
        val n = vm.doc(doc)!!.pages.size
        ui.runOnUiThread { vm.go(Screen.Camera(doc)) }
        ui.waitUntil(60000) { ui.onAllNodesWithText("Đang mở máy ảnh…").fetchSemanticsNodes().isEmpty() }
        for (i in 1..4) shot("9_may_anh_$i")
        // có thể đã tự chụp nếu máy ảnh ảo thấy giấy; nếu chưa thì bấm chụp
        File(out, "tu_chup.txt").writeText("so trang truoc $n, sau ${vm.doc(doc)!!.pages.size}")
        if (vm.doc(doc)!!.pages.size == n) ui.onNodeWithContentDescription("Chụp").performClick()
        ui.waitUntil(60000) { vm.doc(doc)!!.pages.size > n }
        ui.waitUntil(60000) { vm.doc(doc)!!.pages.all { it.ver > 0 } }
        val last = vm.doc(doc)!!.pages.last()
        vm.store.orig(doc, last.id).copyTo(File(out, "chup_goc.jpg"), true)
        File(out, "goc_giay.txt").writeText("thay=${last.found} net=${last.sharp} goc=${last.corners}")
        assertFalse(last.error)
        ui.runOnUiThread { vm.replace(Screen.PageView(doc, last.id)) }
        shot("10_sau_chup")
    }
}
