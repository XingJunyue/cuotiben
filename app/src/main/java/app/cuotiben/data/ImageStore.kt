package app.cuotiben.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import app.cuotiben.ui.theme.Size
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.math.max

/**
 * 图片：原图（压缩到 2048px / JPEG 85）只在待上传期间暂存于 files/pending，上传 Drive 后即删；
 * 本地长期只留缩略图（≤1280px / JPEG 70）于 cache/thumbs，LRU 上限 50 MB。
 */
class ImageStore(private val ctx: Context) {
    companion object { const val CAP_BYTES = 50L * 1024 * 1024 }
    private val thumbs = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
    private val pending = File(ctx.filesDir, "pending").apply { mkdirs() }
    val captureDir = File(ctx.cacheDir, "capture").apply { mkdirs() }

    fun thumbFile(id: String) = File(thumbs, "$id.jpg")
    fun pendingFile(id: String) = File(pending, "$id.jpg")

    fun thumb(id: String): File? = thumbFile(id).takeIf { it.exists() }?.also { it.setLastModified(System.currentTimeMillis()) }

    /** 从相机/相册导入：写缩略图 + 待上传原图。返回是否成功。 */
    fun import(uri: Uri, id: String): Boolean = runCatching {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        importBytes(bytes, id, keepPending = true)
    }.getOrDefault(false)

    fun importBytes(bytes: ByteArray, id: String, keepPending: Boolean): Boolean {
        val rot = runCatching { ExifInterface(ByteArrayInputStream(bytes)).rotationDegrees }.getOrDefault(0)
        val big = decode(bytes, Size.uploadPx, rot) ?: return false
        if (keepPending) pendingFile(id).outputStream().use { big.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        val small = scale(big, Size.thumbPx)
        thumbFile(id).outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }
        if (small !== big) small.recycle()
        big.recycle()
        trim()
        return true
    }

    /** Drive 下载回来的原图 → 只存缩略图。 */
    fun saveThumbFromRemote(id: String, bytes: ByteArray) = importBytes(bytes, id, keepPending = false)

    /** 原图字节（待上传文件优先，否则缩略图），供笔记本上传 / 导出 / 讲解使用。 */
    fun bestLocalBytes(id: String): ByteArray? = (pendingFile(id).takeIf { it.exists() } ?: thumb(id))?.readBytes()

    private fun decode(bytes: ByteArray, maxPx: Int, rot: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val s = scale(b, maxPx)
        if (s !== b) b.recycle()
        if (rot == 0) return s
        val r = Bitmap.createBitmap(s, 0, 0, s.width, s.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
        if (r !== s) s.recycle()
        return r
    }

    private fun scale(b: Bitmap, maxPx: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= maxPx) return b
        val f = maxPx.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
    }

    fun cacheBytes(): Long = (thumbs.listFiles() ?: emptyArray()).sumOf { it.length() } +
        (captureDir.listFiles() ?: emptyArray()).sumOf { it.length() }

    fun pendingBytes(): Long = (pending.listFiles() ?: emptyArray()).sumOf { it.length() }

    fun trim() {
        val files = (thumbs.listFiles() ?: return).sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (f in files) { if (total <= CAP_BYTES) break; total -= f.length(); f.delete() }
    }

    /** 清除缓存：缩略图与拍照临时文件；待上传原图不动（否则会丢图）。 */
    fun clearCache() {
        thumbs.listFiles()?.forEach { it.delete() }
        captureDir.listFiles()?.forEach { it.delete() }
    }

    fun deletePending(id: String) { pendingFile(id).delete() }
    fun deleteAll(id: String) { pendingFile(id).delete(); thumbFile(id).delete() }

    /** 读一张图（按 EXIF 摆正，长边 ≤[maxPx]），给裁剪页用。 */
    fun decodeUri(uri: Uri, maxPx: Int = Size.uploadPx): Bitmap? = runCatching {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val rot = runCatching { ExifInterface(ByteArrayInputStream(bytes)).rotationDegrees }.getOrDefault(0)
        decode(bytes, maxPx, rot)
    }.getOrNull()

    /** 裁剪结果存成临时 JPEG（拍照临时目录，清缓存时一起清）。 */
    fun saveCapture(b: Bitmap): File = File(captureDir, "crop_${System.currentTimeMillis()}_${(0..9999).random()}.jpg").also { f ->
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    }

    /** 新图的文件名主体：题目 id + 随机后缀（旧版单图的主体就是题目 id）。 */
    fun newKey(questionId: String): String = questionId + "_" + java.util.UUID.randomUUID().toString().take(8)

    /** AI 读图用：本地最清楚的那份（待上传原图，没有就缩略图）压成长边 ≤[maxPx] 的 JPEG。 */
    fun readJpeg(key: String, maxPx: Int = 1600): ByteArray? = runCatching {
        val bytes = bestLocalBytes(key) ?: return null
        val b = decode(bytes, maxPx, 0) ?: return null
        val out = java.io.ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 85, out)
        b.recycle()
        out.toByteArray()
    }.getOrNull()

    /** 缩略图（≤1280px）压成 ≤[maxPx] 的 JPEG，给 AI 看图用。 */
    fun smallJpeg(key: String, maxPx: Int = 1024): ByteArray? = runCatching {
        val f = thumb(key) ?: return null
        val b = BitmapFactory.decodeFile(f.path) ?: return null
        val s = scale(b, maxPx)
        val out = java.io.ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.JPEG, 82, out)
        if (s !== b) s.recycle()
        b.recycle()
        out.toByteArray()
    }.getOrNull()
}
