package dev.gorp.app

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 黑盒 UI 冒烟：走无障碍节点，不碰 Compose 的 idle 判定，也不需要给 debug 包塞 ui-test-manifest。
 * 断言的是「屏幕上能读到、且不用滚动」——和 UI 约定里非内容页一屏放完是同一件事。
 */
@RunWith(AndroidJUnit4::class)
class UiSmokeTest {
    private lateinit var device: UiDevice

    @Before
    fun launch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        device = UiDevice.getInstance(instrumentation)
        val intent = instrumentation.targetContext.packageManager.getLaunchIntentForPackage(PACKAGE)!!.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        instrumentation.targetContext.startActivity(intent)
        // 底栏四个标签一直都在，拿它当「首帧已经画出来」的信号。
        assertTrue("启动后没看到底栏", waitText("角色卡"))
    }

    @Test
    fun homeTabsAreVisible() {
        listOf("对话", "角色卡", "工作台", "世界书").forEach { label ->
            assertTrue("底栏缺「$label」", waitText(label))
        }
    }

    @Test
    fun generalSettingsFitOneScreenAndPrivacyOpens() {
        assertTrue("没有导航入口", device.wait(Until.hasObject(By.desc("导航")), WAIT))
        device.findObject(By.desc("导航"))!!.click()
        assertTrue("抽屉里没有「通用」", waitText("通用"))
        device.findObject(By.text("通用"))!!.click()

        val height = device.displayHeight
        listOf("备份全部数据", "从备份恢复", "导出日志", "开源许可", "隐私").forEach { label ->
            assertTrue("通用页缺「$label」", waitText(label))
            val bounds = device.findObject(By.text(label))!!.visibleBounds
            assertTrue(
                "「$label」掉出了一屏：top=${bounds.top}, bottom=${bounds.bottom}, 屏高=$height",
                bounds.top >= 0 && bounds.bottom <= height,
            )
        }

        device.findObject(By.text("隐私"))!!.click()
        assertTrue("隐私页没读到正文", device.wait(Until.hasObject(By.textContains("不收集统计数据")), WAIT))
    }

    private fun waitText(text: String): Boolean = device.wait(Until.hasObject(By.text(text)), WAIT)

    private companion object {
        const val PACKAGE = "dev.gorp.app"
        const val WAIT = 15_000L
    }
}
