package app.cuotiben

import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.widget.WidgetContent
import app.cuotiben.widget.WidgetData
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 桌面小组件的界面能组合出来、显示到期数和考试倒计时。
 * 单独一个类（每个测试类一个 JVM）：Glance 的单元测试工具会在主线程留下快照状态，不能和 Compose 界面测试放在同一个 JVM。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class WidgetTest {
    @Test fun widgetComposes() {
        val app = ApplicationProvider.getApplicationContext<CuotiApp>()
        runGlanceAppWidgetUnitTest {
            setContext(app)
            provideComposable { WidgetContent(WidgetData(7, "线代小测", 2)) }
            onNode(hasText("7")).assertExists()
            onNode(hasText("线代小测 · 还有 2 天")).assertExists()
        }
        runGlanceAppWidgetUnitTest {
            setContext(app)
            provideComposable { WidgetContent(WidgetData(0, null, null)) }
            onNode(hasText("今天的复习完成了")).assertExists()
        }
    }
}
