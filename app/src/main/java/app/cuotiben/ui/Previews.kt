package app.cuotiben.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import app.cuotiben.data.Analysis
import app.cuotiben.data.Question
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*

// 仅用于 Android Studio 预览的示例数据
private val t0 = 1_765_900_000_000L
private val samples = listOf(
    Question("p1", 27, "数学", text = "已知二次函数 y=x²-4x+m 的图像与 x 轴只有一个交点，求 m。", wrongAnswer = "m = -4", correctAnswer = "m = 4", note = "判别式 Δ=0，别把符号带错", knowledge = "二次函数,判别式", createdAt = t0, updatedAt = t0, reps = 2, lapses = 1, difficulty = 6.4),
    Question("p2", 26, "物理", text = "一物体从 20 m 高处自由下落，落地速度是多少？（g 取 10 m/s²）", correctAnswer = "20 m/s", createdAt = t0, updatedAt = t0),
    Question("p3", 25, "英语", text = "He suggested that we ___ (go) to the museum.", wrongAnswer = "went", correctAnswer = "(should) go", createdAt = t0, updatedAt = t0),
)

@Preview(widthDp = 393, heightDp = 300)
@Composable
private fun PlatesPreview() = HatchTheme {
    Row(Modifier.background(LocalHatch.current.paper).padding(Space.margin), horizontalArrangement = Arrangement.spacedBy(Space.s16)) {
        samples.forEach { q -> Plate(q.subject, q.serial, Modifier.width(Size.gridPlateW).aspectRatio(Size.plateAspect)) }
    }
}

@Preview(widthDp = 393, heightDp = 220)
@Composable
private fun HeroPreview() = HatchTheme {
    Box(Modifier.background(LocalHatch.current.paper).padding(Space.margin)) {
        Sticker(Modifier.fillMaxWidth()) {
            LiveLabel("今日到期 · 还有 6 题")
            HText(samples[0].title, Type.screenTitle, maxLines = 1)
            HText("数学 · 忘过 1 次", Type.aside, color = LocalHatch.current.secondary)
            Spacer(Modifier.height(Space.s14))
            ThinBar(0.4f, "今日 4 / 10 题")
        }
    }
}

@Preview(widthDp = 393, heightDp = 200)
@Composable
private fun BarsPreview() = HatchTheme {
    Box(Modifier.background(LocalHatch.current.paper).padding(Space.margin)) {
        PenBars(listOf(1f, 0.82f, 0.6f, 0.44f, 0.3f, 0f), listOf("判别式", "受力分析", "虚拟语气", "电离平衡", "文言虚词", "遗传"), highlight = 0)
    }
}
