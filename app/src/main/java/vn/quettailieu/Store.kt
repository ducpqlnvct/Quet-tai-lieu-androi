package vn.quettailieu

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Phông "không nét" của Tesseract (Apache 2.0), chỉ dùng cho lớp chữ ẩn trong PDF. */
internal const val GLYPHLESS = "AAEAAAAKAIAAAwAgT1MvMlbeyJQAAAEoAAAAYGNtYXAACgA0AAABkAAAAB5nbHlmFSJBJAAAAbgAAAAYaGVhZAt48WUAAACsAAAANmhoZWEMAgQCAAAA5AAAACRobXR4BAAAAAAAAYgAAAAIbG9jYQAMAAAAAAGwAAAABm1heHAABAAFAAABCAAAACBuYW1l8usW2gAAAdAAAABLcG9zdAABAAEAAAIcAAAAIAABAAAAAQAAsJRxEF8PPPUEBwgAAAAAAM+a/G4AAAAA1MOn8gAAAAAEAAgAAAAAEAACAAAAAAAAAAEAAAgA//8AAAQAAAAAAAQAAAEAAAAAAAAAAAAAAAAAAAACAAEAAAACAAQAAQAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAwAAAZAABQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUAAQABAAAAAAAAAAAAAAAAAAAAAAAAAAAAR09PRwBAAAAAAAAB//8AAAABAAGAAAAAAAAAAAAAAAAAAAABAAAAAAAABAAAAAAAAAIAAQAAAAAAFAADAAAAAAAUAAYACgAAAAAAAAAAAAAAAAAMAAAAAQAAAAAEAAgAAAMAADEhESEEAPwACAAAAAADACoAAAADAAAABQAWAAAAAQAAAAAABQALABYAAwABBAkABQAWAAAAVgBlAHIAcwBpAG8AbgAgADEALgAwVmVyc2lvbiAxLjAAAAEAAAAAAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAA="

enum class Mode(val code: Int, val label: String) {
    COLOR(1, "Màu rõ nét"), GRAY(2, "Xám"), BW(3, "Đen trắng"), ORIGINAL(0, "Ảnh gốc");
    companion object { fun of(c: Int) = entries.first { it.code == c } }
}

data class W(val t: String, val x: Float, val y: Float, val w: Float, val h: Float, val a: Float)

data class Page(
    val id: String,
    /** x0,y0..x3,y3 trên ảnh gốc: trên-trái, trên-phải, dưới-phải, dưới-trái */
    val corners: List<Double> = emptyList(),
    val found: Boolean = false,
    val mode: Mode = Mode.COLOR,
    val strength: Int = 50,
    val rot: Int = 0,
    val sharp: Double = 1.0,
    /** tăng sau mỗi lần dựng lại ảnh; 0 = đang xử lý */
    val ver: Int = 0,
    val words: List<W>? = null,
    val text: String = "",
    val error: Boolean = false,
)

data class Doc(val id: String, val name: String, val updated: Long, val pages: List<Page> = emptyList())

class Store(ctx: Context) {
    val root = File(ctx.filesDir, "hoso").apply { mkdirs() }
    fun dir(doc: String) = File(root, doc).apply { mkdirs() }
    fun orig(doc: String, page: String) = File(dir(doc), "$page.goc.jpg")
    fun out(doc: String, p: Page) = File(dir(doc), p.id + if (p.mode == Mode.BW) ".png" else ".jpg")

    fun load(): List<Doc> = (root.listFiles() ?: emptyArray()).mapNotNull { d ->
        runCatching { read(JSONObject(File(d, "doc.json").readText())) }.getOrNull()
    }.sortedByDescending { it.updated }

    @Synchronized fun save(d: Doc) {
        val dir = File(root, d.id)
        if (!dir.exists()) dir.mkdirs()
        val t = File(dir, "doc.json.tmp")
        t.writeText(write(d).toString())
        t.renameTo(File(dir, "doc.json"))
    }

    @Synchronized fun delete(id: String) { File(root, id).deleteRecursively() }

    fun deletePage(doc: String, page: String) {
        dir(doc).listFiles()?.filter { it.name.startsWith("$page.") }?.forEach { it.delete() }
    }

    private fun write(d: Doc) = JSONObject().put("id", d.id).put("name", d.name).put("updated", d.updated)
        .put("pages", JSONArray(d.pages.map { p ->
            JSONObject().put("id", p.id).put("c", JSONArray(p.corners)).put("found", p.found).put("mode", p.mode.code)
                .put("str", p.strength).put("rot", p.rot).put("sharp", p.sharp).put("ver", p.ver).put("text", p.text).put("err", p.error)
                .apply { p.words?.let { ws -> put("w", JSONArray(ws.map { JSONArray(listOf(it.t, it.x, it.y, it.w, it.h, it.a)) })) } }
        }))

    private fun read(o: JSONObject): Doc {
        val a = o.getJSONArray("pages")
        return Doc(o.getString("id"), o.getString("name"), o.getLong("updated"), List(a.length()) { i ->
            val p = a.getJSONObject(i)
            val c = p.getJSONArray("c")
            val w = p.optJSONArray("w")
            Page(p.getString("id"), List(c.length()) { c.getDouble(it) }, p.optBoolean("found"), Mode.of(p.getInt("mode")),
                p.getInt("str"), p.getInt("rot"), p.getDouble("sharp"), p.getInt("ver"),
                w?.let { List(it.length()) { j -> it.getJSONArray(j).let { q -> W(q.getString(0), f(q, 1), f(q, 2), f(q, 3), f(q, 4), f(q, 5)) } } },
                p.optString("text"), p.optBoolean("err"))
        })
    }
    private fun f(a: JSONArray, i: Int) = a.getDouble(i).toFloat()
}
