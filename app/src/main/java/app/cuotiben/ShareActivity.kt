package app.cuotiben

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 分享入口：
 * - 图片（单张/多张，如截图）→ 复制到本应用的临时目录，打开录题流程（裁剪 + 识字）；
 * - 文字（如笔记本网页里复制出的回答）→ 挂到最近一次「问助手」的题目上，然后打开那道题。
 */
class ShareActivity : ComponentActivity() {
    companion object { const val MAX_IMAGES = 9 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = (application as CuotiApp).repo
        val uris = sharedImages(intent)
        lifecycleScope.launch {
            if (uris.isNotEmpty()) {
                val paths = withContext(Dispatchers.IO) { uris.take(MAX_IMAGES).mapNotNull { copyIn(it, repo.images.captureDir) } }
                if (paths.isEmpty()) Toast.makeText(this@ShareActivity, "图片读不出来", Toast.LENGTH_LONG).show()
                else startActivity(Intent(this@ShareActivity, MainActivity::class.java)
                    .putStringArrayListExtra(MainActivity.EXTRA_SHARED_IMAGES, ArrayList(paths))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish(); return@launch
            }
            val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
            val id = text?.let { repo.attachShared(it) }
            if (id == null) {
                Toast.makeText(this@ShareActivity, if (text == null) "没有收到文字或图片" else "先在一道错题里点「问助手」，再把回答分享过来", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@ShareActivity, "已挂到错题", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this@ShareActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedImages(i: Intent?): List<Uri> {
        if (i == null) return emptyList()
        val type = i.type ?: ""
        if (!type.startsWith("image/")) return emptyList()
        return when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()
            else -> emptyList()
        }
    }

    /** 分享来的读权限只在这个页面有效：先复制一份到自己的目录。 */
    private fun copyIn(u: Uri, dir: File): String? = runCatching {
        val f = File(dir, "share_${System.currentTimeMillis()}_${(0..99999).random()}.jpg")
        contentResolver.openInputStream(u)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
        if (f.length() == 0L) { f.delete(); null } else f.path
    }.getOrNull()
}
