package app.cuotiben.export

import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.data.Subjects
import app.cuotiben.data.ImageStore
import app.cuotiben.ui.theme.LightHatch
import androidx.compose.ui.graphics.toArgb
import java.io.OutputStream

/** 可打印的 A4 PDF：白底墨字，每题一块，可选是否附答案。 */
object PdfExporter {
    private const val W = 595; private const val H = 842; private const val M = 48f

    /**
     * @param onePerPage 每题单独一页（笔记本批量来源用）
     * @param revisedIds 这些题标「修订」
     * @param imagesOf 题目各张图（分组名, 字节），默认取本地原图/缩略图
     */
    fun write(
        out: OutputStream, qs: List<Question>, includeAnswers: Boolean, images: ImageStore, title: String,
        onePerPage: Boolean = false, revisedIds: Set<String> = emptySet(),
        imagesOf: (Question) -> List<Pair<String, ByteArray>> = { q -> q.imageList.mapNotNull { img -> images.bestLocalBytes(img.key)?.let { app.cuotiben.data.QImage.label(img.group) to it } } },
    ) {
        val doc = PdfDocument()
        val ink = LightHatch.ink.toArgb(); val sec = LightHatch.secondary.toArgb(); val hair = LightHatch.hairline.toArgb()
        val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 20f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) }
        val headP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 13f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) }
        val bodyP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 11f; typeface = Typeface.SERIF }
        val capsP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = sec; textSize = 8.5f; letterSpacing = 0.08f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        val line = Paint().apply { color = hair; strokeWidth = 0.8f }
        val cw = (W - 2 * M).toInt()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            y = M
            page!!.canvas.drawText("错题本 · $title", M, H - 24f, capsP)
            val pn = "$pageNo"; page!!.canvas.drawText(pn, W - M - capsP.measureText(pn), H - 24f, capsP)
        }
        fun layout(t: String, p: TextPaint) = StaticLayout.Builder.obtain(t, 0, t.length, p, cw).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(2f, 1f).build()
        fun ensure(h: Float) { if (y + h > H - M) newPage() }
        fun block(t: String, p: TextPaint) {
            if (t.isBlank()) return
            val l = layout(t, p)
            // 长段落逐行分页
            var i = 0
            while (i < l.lineCount) {
                val lh = (l.getLineBottom(i) - l.getLineTop(i)).toFloat()
                ensure(lh)
                val s = l.getLineStart(i); val e = l.getLineEnd(i)
                page!!.canvas.drawText(t, s, e, M, y + (l.getLineBaseline(i) - l.getLineTop(i)), p)
                y += lh; i++
            }
            y += 4f
        }
        fun labeled(label: String, v: String) {
            if (v.isBlank()) return
            ensure(28f); page!!.canvas.drawText(label, M, y + 9f, capsP); y += 14f
            block(v, bodyP)
        }

        newPage()
        page!!.canvas.drawText(title, M, y + 18f, titleP); y += 30f
        page!!.canvas.drawText("共 ${qs.size} 题 · 导出于 ${Repo.day(System.currentTimeMillis())}" + if (includeAnswers) " · 含答案" else " · 不含答案", M, y + 8f, capsP); y += 22f

        for ((qi, q) in qs.withIndex()) {
            if (onePerPage && qi > 0) newPage()
            ensure(60f)
            page!!.canvas.drawLine(M, y, W - M, y, line); y += 14f
            val revised = q.id in revisedIds
            page!!.canvas.drawText("No. ${q.serial}  ${q.subject}" + if (revised) "  （修订 ${Repo.day(q.updatedAt)}）" else "", M, y + 11f, headP)
            // 笔记本 PDF（一题一页）每页带题目 id 前 8 位：编号改过也能对上
            val meta = Repo.day(q.createdAt) + (if (q.knowledgeList.isNotEmpty()) " · " + q.knowledgeList.joinToString("、") else "") + if (onePerPage) " · id ${q.id.take(8)}" else ""
            page!!.canvas.drawText(meta, W - M - capsP.measureText(meta), y + 10f, capsP)
            y += 20f
            block(q.text, bodyP)
            // 不附答案时只印题干图
            val pics = (if (q.imageList.isNotEmpty()) imagesOf(q) else emptyList())
                .filter { includeAnswers || it.first == app.cuotiben.data.QImage.label(app.cuotiben.data.QImage.Q) }
            val multi = pics.map { it.first }.distinct().size > 1
            for ((label, b) in pics) {
                if (multi) { ensure(28f); page!!.canvas.drawText(label, M, y + 9f, capsP); y += 14f }
                BitmapFactory.decodeByteArray(b, 0, b.size)?.let { bmp ->
                    val maxH = (if (onePerPage) 420f else 300f) / (if (pics.size > 1) 1.4f else 1f)
                    val scale = minOf(cw / bmp.width.toFloat(), maxH / bmp.height)
                    val iw = bmp.width * scale; val ih = bmp.height * scale
                    ensure(ih + 8f)
                    page!!.canvas.drawBitmap(bmp, null, RectF(M, y, M + iw, y + ih), Paint(Paint.FILTER_BITMAP_FLAG))
                    y += ih + 8f
                    bmp.recycle()
                }
            }
            if (includeAnswers) {
                if (onePerPage) labeled("标签", q.tagList.joinToString("、"))
                if (q.causeList.isNotEmpty()) labeled("错因", q.causeList.joinToString("、"))
                labeled("我的错解", q.wrongAnswer)
                labeled(if (q.aiAnswer) "正确答案（AI 参考答案）" else "正确答案", q.correctAnswer)
                labeled("笔记", q.note)
            } else {
                ensure(90f); page!!.canvas.drawText("作答区", M, y + 9f, capsP); y += 90f
            }
            y += 6f
        }
        page?.let { doc.finishPage(it) }
        doc.writeTo(out)
        doc.close()
    }
}
