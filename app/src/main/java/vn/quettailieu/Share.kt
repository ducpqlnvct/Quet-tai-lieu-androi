package vn.quettailieu

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

enum class Dest(val label: String, val pkg: String?) {
    DRIVE("Google Drive", "com.google.android.apps.docs"),
    ONEDRIVE("OneDrive", "com.microsoft.skydrive"),
    ZALO("Zalo", "com.zing.zalo"),
    DEVICE("Lưu vào máy", null),
    OTHER("Ứng dụng khác", null),
}

fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "-").trim().trim('.').take(120).ifBlank { "Tai lieu" }

/** @return thông báo cho người dùng, null nếu đã mở ứng dụng đích */
fun deliver(ctx: Context, f: File, d: Dest): String? {
    if (d == Dest.DEVICE) {
        val v = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, f.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Quet Tai Lieu")
        }
        val u = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return "Không lưu được vào máy"
        ctx.contentResolver.openOutputStream(u)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        return "Đã lưu vào thư mục Download/Quet Tai Lieu"
    }
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    val i = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, f.nameWithoutExtension).putExtra(Intent.EXTRA_TITLE, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(f.name, uri)
    return try {
        if (d.pkg == null) ctx.startActivity(Intent.createChooser(i, f.name)) else ctx.startActivity(i.setPackage(d.pkg))
        null
    } catch (e: ActivityNotFoundException) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + d.pkg))) }
        "Máy chưa cài ${d.label}"
    }
}
