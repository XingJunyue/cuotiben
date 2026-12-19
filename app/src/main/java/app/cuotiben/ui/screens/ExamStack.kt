package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.cuotiben.data.Analysis
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*

/**
 * 考前冲刺：每场考试一张贴纸卡。多场时后面的卡错位露边、微倾，左右滑动翻页，下方小圆点；只有一场时就一张卡。
 * 每张卡只算这场考试选的科目。点卡片进这场考试的复习。
 */
@Composable
fun ExamStack(plans: List<Analysis.ExamPlan>) {
    val c = LocalHatch.current
    val multi = plans.size > 1
    val pager = rememberPagerState { plans.size }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise, bottom = if (multi) Size.stackPeek * 2 else Space.xs)) {
            if (multi) {
                val behind = minOf(plans.size - 1, 2)
                for (i in behind downTo 1) {
                    Sticker(
                        Modifier.matchParentSize().padding(horizontal = Size.stackPeek * i).offset(y = Size.stackPeek * i),
                        tilt = if (i == 1) Size.stackTiltA else Size.stackTiltB,
                    ) {}
                }
                HorizontalPager(pager, Modifier.fillMaxWidth().testTag("examPager"), pageSpacing = Space.s16, verticalAlignment = Alignment.Top) { page ->
                    ExamCard(plans[page])
                }
            } else {
                ExamCard(plans.first())
            }
        }
        if (multi) {
            val cur = pager.currentPage
            Row(
                Modifier.fillMaxWidth().padding(top = Space.s7).testTag("examDots")
                    .semantics { contentDescription = "第 ${cur + 1} 场，共 ${plans.size} 场" },
                horizontalArrangement = Arrangement.Center,
            ) {
                plans.indices.forEach { i ->
                    if (i > 0) Spacer(Modifier.width(Space.s7))
                    Box(Modifier.size(Size.pageDot).clip(Radius.full).background(if (i == cur) c.ink else c.hairline))
                }
            }
        }
    }
}

/** 一场考试的贴纸卡。丝带挂在右上角空出来的位置，倒计时徽章放在标题行，不被压住。 */
@Composable
private fun ExamCard(p: Analysis.ExamPlan) {
    val nav = LocalNav.current; val c = LocalHatch.current
    val subs = p.exam.subjects
    val name = p.exam.name.ifBlank { "考试" }
    Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise)) {
        Sticker(
            Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.heroSticker).press(onClick = {
                if (subs.isEmpty()) nav.push(Route.Exam)
                else if (p.pool == 0) nav.push(Route.Edit(null, camera = true, subject = subs.first()))
                else nav.push(Route.Review(ReviewMode.ExamOf(p.exam.id)))
            }).semantics { contentDescription = "考试卡 $name" },
            pad = Space.s16,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveLabel("考前冲刺", Modifier.weight(1f))
                Spacer(Modifier.width(Size.ribbonW + Size.ribbonInset + Space.s7))
            }
            Spacer(Modifier.height(Space.s7))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HText(name, Type.screenTitle, maxLines = 1, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(Space.s10))
                StatusPill(if (p.daysLeft == 0) "今天考试" else "还有 ${p.daysLeft} 天", Glyph.Flag)
            }
            HText(if (subs.isEmpty()) "还没选科目" else subs.joinToString("、"), Type.aside, color = c.secondary, maxLines = 1)
            Spacer(Modifier.height(Space.s14))
            if (subs.isEmpty()) HText("点这里选这场考哪几科 →", Type.aside, color = c.ink, maxLines = 1)
            else if (p.pool == 0) HText("还没题，去拍第一道 →", Type.aside, color = c.ink, maxLines = 1)
            else ThinBar(
                if (p.target == 0) 1f else p.done / p.target.toFloat(),
                "今日 ${p.done}/${p.target} · " + (if (p.unseen == 0) "考前每道都过了一遍" else "考前还剩 ${p.unseen} 题"),
            )
        }
        Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Size.ribbonInset, y = -Size.ribbonRise))
    }
}
