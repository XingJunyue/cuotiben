package app.cuotiben

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** 接收分享的文字（例如笔记本网页里复制出的回答），挂到最近一次「问助手」的题目上，然后打开那道题。 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        val repo = (application as CuotiApp).repo
        lifecycleScope.launch {
            val id = text?.let { repo.attachShared(it) }
            if (id == null) {
                Toast.makeText(this@ShareActivity, if (text == null) "没有收到文字" else "先在一道错题里点「问助手」，再把回答分享过来", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@ShareActivity, "已挂到错题", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this@ShareActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            finish()
        }
    }
}
