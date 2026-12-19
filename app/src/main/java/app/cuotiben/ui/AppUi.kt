package app.cuotiben.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextAlign
import app.cuotiben.data.Dim
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*

val LocalRepo = staticCompositionLocalOf<Repo> { error("no repo") }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }

sealed interface ReviewMode {
    data object Due : ReviewMode
    data object Exam : ReviewMode
    /** 只复习这一场考试（按它的科目）的今日计划。 */
    data class ExamOf(val id: String) : ReviewMode
    data class Filter(val dim: Dim, val key: String) : ReviewMode
    /** 一本错题本里现在要复习的题（[key] = 书架上的本子，见 [app.cuotiben.data.Shelf]）。 */
    data class Book(val key: String) : ReviewMode
    data class Single(val id: String) : ReviewMode
    /** 助手挑好的一组题（按科目 / 知识点 / 弱点）。 */
    data class Ids(val ids: List<String>, val title: String) : ReviewMode
}

sealed interface Route {
    /**
     * [shared] = 分享进来的图片文件路径，打开就进裁剪；[camera] = 打开就拍照（首页「拍错题」）；
     * [subject] = 新题默认科目（从某本错题本里拍题时就是那一本）。
     */
    data class Edit(val id: String?, val shared: List<String> = emptyList(), val camera: Boolean = false, val subject: String? = null) : Route
    /** [chat] = 打开时直接拉起助手对话。 */
    data class Detail(val id: String, val chat: Boolean = false, val autoAsk: Boolean = false) : Route
    data class Review(val mode: ReviewMode) : Route
    data class Export(val ids: List<String>?) : Route
    data object Exam : Route
    data object Subjects : Route
    /** 「我的」里的二级设置页：[section] = ai / notebook / data / sync / sync-gdrive / sync-webdav / sync-baidu。 */
    data class Settings(val section: String) : Route
    /** 讲题助手的一个渠道（编辑页）。 */
    data class Channel(val id: String) : Route
}

/** 「助手」栏拍好还没问的题：[image] 裁好的照片，[text] 自己补的题目文字（可不填）。 */
data class AssistDraft(val image: android.net.Uri?, val text: String = "")

/** 底栏：错题 / 助手 / 复习 / 统计 / 我的。 */
object Tabs { const val QUESTIONS = 0; const val ASSISTANT = 1; const val REVIEW = 2; const val STATS = 3; const val ME = 4 }

/** 极简导航：底部五栏 + 一摞全屏页面。 */
class Nav {
    var tab by mutableIntStateOf(0)
    /** 错题页当前打开的那本错题本（null = 书架）。 */
    var book by mutableStateOf<String?>(null)
    /** 助手页当前打开的独立对话（null = 助手首页）。 */
    var thread by mutableStateOf<String?>(null)
    /** 助手页拍好、还没开问的那道题（照片 + 识别出的文字）。 */
    var assistDraft by mutableStateOf<AssistDraft?>(null)
    /** 列表的滚动位置（书架、每本错题本各一份）：离开时记下，回来接着看。 */
    val scroll = mutableMapOf<String, Pair<Int, Int>>()
    val stack = mutableStateListOf<Route>()
    var flash by mutableStateOf<String?>(null)
    var flashSeq by mutableIntStateOf(0)
    /** 当前提示上的「撤销」（没有就是 null）。 */
    var flashUndo by mutableStateOf<(() -> Unit)?>(null)
    var flashActionLabel by mutableStateOf("撤销")
    fun push(r: Route) { stack.add(r) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    fun replace(r: Route) { pop(); push(r) }
    fun say(msg: String) { flash = msg; flashUndo = null; flashSeq++ }
    /** 带「撤销」的提示（删除等操作不再弹确认框，做完给 5 秒撤销）。 */
    fun sayUndo(msg: String, undo: () -> Unit) { flash = msg; flashUndo = undo; flashActionLabel = "撤销"; flashSeq++ }
    /** 带一个动作的提示（例如存完题「问助手」）。 */
    fun sayAction(msg: String, label: String, action: () -> Unit) { flash = msg; flashUndo = action; flashActionLabel = label; flashSeq++ }
    // 由 MainActivity 注入的系统动作
    var signIn: () -> Unit = {}
    var signOut: () -> Unit = {}
    var authorizeNotebook: () -> Unit = {}
    var openUrl: (String) -> Unit = {}
    var copy: (String) -> Unit = {}
}

@Composable
fun rememberThumb(q: Question?): ImageBitmap? {
    val repo = LocalRepo.current
    val v by produceState<ImageBitmap?>(null, q?.id, q?.updatedAt, q?.imageDriveId) {
        value = if (q == null || !q.hasImage) null else repo.loadThumb(q)
    }
    return v
}

private val zhDate = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
fun todayCaps(): String = zhDate.format(Date())
fun shortDate(t: Long): String = SimpleDateFormat("M月d日", Locale.CHINA).format(Date(t))

fun relDue(due: Long, now: Long = System.currentTimeMillis()): String {
    val d0 = app.cuotiben.data.Analysis.startOfDay(now)
    val days = ((app.cuotiben.data.Analysis.startOfDay(due) - d0) / app.cuotiben.fsrs.Fsrs.DAY).toInt()
    return when {
        due <= now -> "现在到期"
        days <= 0 -> "今天到期"
        days == 1 -> "明天到期"
        days == 2 -> "后天到期"
        days < 30 -> "${days} 天后"
        else -> shortDate(due)
    }
}

@Composable
fun ScreenHeader(caps: String, title: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val c = LocalHatch.current
    Row(
        modifier.fillMaxWidth().statusBarsPadding().padding(start = Space.margin, end = Space.margin - Space.xs, top = Space.s7, bottom = Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar()
        Spacer(Modifier.width(Space.s12))
        Column(Modifier.weight(1f)) {
            HText(caps, Type.caps, color = c.secondary, maxLines = 1)
            HText(title, Type.screenTitle, maxLines = 1)
        }
        trailing()
    }
}

@Composable
fun DetailHeader(caps: String, onBack: () -> Unit, backGlyph: Glyph = Glyph.Back, trailing: @Composable () -> Unit = { Spacer(Modifier.size(Size.touch)) }) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.margin - Space.xs, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundKey(backGlyph, if (backGlyph == Glyph.Close) "关闭" else "返回", onClick = onBack)
        HText(caps, Type.caps.copy(fontSize = Type.capsZh.fontSize), modifier = Modifier.weight(1f), align = TextAlign.Center, maxLines = 1)
        trailing()
    }
}

/** 撤销窗口（毫秒）：删除在这之后才真正执行。 */
const val UNDO_MS = 5000L

/** 底部轻提示：一张小贴纸，2.5 秒后自己走；带「撤销」的停 5 秒。 */
@Composable
fun FlashHost(nav: Nav, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(nav.flashSeq) {
        if (nav.flash != null) { visible = true; delay(if (nav.flashUndo != null) UNDO_MS else 2600); visible = false; nav.flashUndo = null }
    }
    val reduce = LocalReduceMotion.current
    AnimatedVisibility(
        visible, modifier,
        enter = if (reduce) fadeIn() else slideInVertically { it } + fadeIn(),
        exit = if (reduce) fadeOut() else slideOutVertically { it } + fadeOut(),
    ) {
        Sticker(Modifier.padding(horizontal = Space.margin), tilt = -1.5f, radius = Size.rNote, pad = Space.s14) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HText(nav.flash ?: "", Type.rowTitle.copy(fontSize = Type.tab.fontSize), modifier = Modifier.weight(1f, fill = false))
                val undo = nav.flashUndo
                if (undo != null) {
                    Spacer(Modifier.width(Space.s16))
                    TextLink(nav.flashActionLabel) { undo(); nav.flashUndo = null; visible = false }
                }
            }
        }
    }
}
