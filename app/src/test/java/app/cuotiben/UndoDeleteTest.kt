package app.cuotiben

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cuotiben.data.Draft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 删除改成「撤销」：窗口内藏起来、能撤回；窗口过了才真正删除。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UndoDeleteTest {
    private val app get() = ApplicationProvider.getApplicationContext<CuotiApp>()

    @Test fun undoKeepsQuestionAndTimeoutDeletes() = runBlocking {
        val repo = app.repo
        val a = repo.save(Draft(subject = "高等数学", text = "留着的题")).id
        val b = repo.save(Draft(subject = "高等数学", text = "删掉的题")).id
        val undo = repo.deleteWithUndo(a, 400)
        assertTrue("撤销窗口里列表应先藏起来", repo.questions.first().none { it.id == a })
        undo()
        Thread.sleep(800)
        assertFalse(repo.dao.get(a)!!.deleted)
        assertTrue(repo.questions.first().any { it.id == a })
        repo.deleteWithUndo(b, 200)
        val t0 = System.currentTimeMillis()
        while (repo.dao.get(b)?.deleted != true && System.currentTimeMillis() - t0 < 5000) Thread.sleep(50)
        assertTrue("窗口过了应真正删除", repo.dao.get(b)!!.deleted)
    }
}
