package app.cuotiben.ocr

import android.graphics.Bitmap
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 本地中文识字（ML Kit，模型打包在 APK 里，离线、免费、无需 Play 服务）。失败返回 null，从不抛。 */
object Ocr {
    /** 单元测试环境（Robolectric）没有 ML Kit 的原生库：直接跳过。 */
    val available: Boolean get() = Build.FINGERPRINT != "robolectric"

    suspend fun recognize(bmp: Bitmap): String? {
        if (!available) return null
        return runCatching {
            val rec = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            try {
                suspendCancellableCoroutine<String> { cont ->
                    rec.process(InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener { cont.resume(it.text) }
                        .addOnFailureListener { cont.resumeWithException(it) }
                }
            } finally { runCatching { rec.close() } }
        }.onFailure { android.util.Log.w("Ocr", "recognize failed: ${it.javaClass.simpleName}") }
            .getOrNull()?.let { clean(it) }?.takeIf { it.isNotBlank() }
    }

    /** 逐行去掉首尾空白，连续空行压成一个。 */
    fun clean(raw: String): String = raw.lines().map { it.trim() }.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
}
