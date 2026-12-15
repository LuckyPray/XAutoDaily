package me.teble.xposed.autodaily.hook

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QQSettingSettingActivityHookTest {

    @Suppress("unused")
    class ObfuscatedProcessor(
        val ctx: Context?,
        val id: Int,
        val title: CharSequence,
        val icon: Int,
        val extra: String,
    ) {
        init {
            // 模块测试编译开启了 -Xno-param-assertions，这里显式模拟旧版 QQ 的非空参数校验。
            java.util.Objects.requireNonNull(extra, "extra")
        }
        var clicked = false
        fun a(cb: () -> Unit) {
            cb()
        }
        fun b(cb: () -> Unit) {}
        fun c(cb: () -> Unit) {}
    }

    @Suppress("unused")
    abstract class FakeBaseProcessor(
        val ctx: Context?,
        val id: Int,
    )

    // 模拟 QQ 9.5.0 (17388) 的 com.tencent.mobileqq.setting.processor.i：
    // 第 5 个参数 redPointPath 允许为 null，仅当为 null 时走标准右箭头（而非红点分支）。
    @Suppress("unused")
    class QQ950SimpleItemProcessor(
        ctx: Context?,
        id: Int,
        val leftText: CharSequence,
        val leftIconRes: Int = 0,
        val redPointPath: String? = null,
    ) : FakeBaseProcessor(ctx, id) {
        var onClick: (() -> Unit)? = null
        fun B(cb: () -> Unit) {
            onClick = cb
        }
        fun C(cb: (Any) -> Unit) {}
        fun D(visible: Boolean) {}
    }

    // 模拟 QQ 9.5.0 (17388) 的 com.tencent.mobileqq.setting.processor.b：
    // 非空 topTitle / bottomTitle 带默认参数 ""。
    @Suppress("unused")
    class QQ950SettingGroup(
        val items: List<Any>,
        val topTitle: CharSequence = "",
        val bottomTitle: CharSequence = "",
    )

    @Suppress("unused")
    private abstract class FakeSettingConfigProvider {
        abstract fun f(context: Context): List<Any>
    }

    @Suppress("unused")
    private class QQ950MainSettingConfigProvider : FakeSettingConfigProvider() {
        override fun f(context: Context): List<Any> = mutableListOf()
    }

    @Suppress("unused")
    private class ObfuscatedProvider {
        private fun helper(context: Context): List<Any> = emptyList()
        fun a(context: Context): ArrayList<Any> = arrayListOf()
    }

    @Suppress("unused")
    private class FakeMainSettingFragment {
        val flag: Boolean = false
        val provider: ObfuscatedProvider? = null
    }

    @Suppress("unused")
    private class QQ950MainSettingFragment {
        val E: QQ950MainSettingConfigProvider? = null
        val F: Boolean = false
        val G: Boolean = false
    }

    @Test
    fun infersObfuscatedProviderFromMainSettingFragmentFields() {
        val inferred = QQSettingSettingActivityHook.inferSettingProvidersFromFragment(
            FakeMainSettingFragment::class.java,
        )
        assertEquals(listOf(ObfuscatedProvider::class.java), inferred)
    }

    @Test
    fun infersQQ950ProviderAndSkipsAbstractBaseBuildMethod() {
        val inferred = QQSettingSettingActivityHook.inferSettingProvidersFromFragment(
            QQ950MainSettingFragment::class.java,
        )
        assertEquals(listOf(QQ950MainSettingConfigProvider::class.java), inferred)

        assertNull(
            QQSettingSettingActivityHook.findSettingBuildMethod(FakeSettingConfigProvider::class.java),
        )
        val buildMethod = QQSettingSettingActivityHook.findSettingBuildMethod(
            QQ950MainSettingConfigProvider::class.java,
        )
        assertNotNull(buildMethod)
        assertEquals("f", buildMethod!!.name)
        assertEquals(QQ950MainSettingConfigProvider::class.java, buildMethod.declaringClass)
    }

    @Test
    fun findsPublicBuildMethodReturningListSubtype() {
        val method = QQSettingSettingActivityHook.findSettingBuildMethod(
            ObfuscatedProvider::class.java,
        )
        assertNotNull(method)
        assertEquals("a", method!!.name)
    }

    @Test
    fun resolvesObfuscatedProcessorFromBuildResultAndFallsBackToEmptyStringWhenNonNull() {
        val processor = ObfuscatedProcessor(null, 1, "item", 0, "")
        val result = listOf(QQ950SettingGroup(listOf(processor)))

        val info = QQSettingSettingActivityHook.resolveProcessorInfoFromResult(result)
        assertNotNull(info)
        assertEquals(ObfuscatedProcessor::class.java, info!!.clazz)
        assertEquals(5, info.constructor.parameterTypes.size)
        assertEquals("a", info.onClickMethod.name)

        // ObfuscatedProcessor.extra 为非空 String，首次传 null 触发 NPE 后应自动回退到 ""。
        val created = QQSettingSettingActivityHook.createSettingProcessorItem(
            processor = info,
            context = null,
            itemId = 42,
            title = "XAutoDaily",
            iconResId = 100,
        ) as ObfuscatedProcessor
        assertEquals("", created.extra)
        assertEquals("XAutoDaily", created.title)

        var invoked = false
        info.onClickMethod.invoke(processor, { invoked = true })
        assertTrue(invoked)
    }

    @Test
    fun createsQQ950ProcessorWithNullRedPointPathAndGroupWithEmptyTitles() {
        val existing = QQ950SimpleItemProcessor(null, 7, "通用", 123, "140134.140135")
        val result = listOf(QQ950SettingGroup(listOf(existing), "功能"))

        val info = QQSettingSettingActivityHook.resolveProcessorInfoFromResult(result)
        assertNotNull(info)
        assertEquals(QQ950SimpleItemProcessor::class.java, info!!.clazz)
        assertEquals("B", info.onClickMethod.name)

        val created = QQSettingSettingActivityHook.createSettingProcessorItem(
            processor = info,
            context = null,
            itemId = 999,
            title = "XAutoDaily",
            iconResId = 0x7f084581,
        ) as QQ950SimpleItemProcessor
        assertNull(created.redPointPath)
        assertEquals("XAutoDaily", created.leftText)
        assertEquals(0x7f084581, created.leftIconRes)

        var clicked = false
        info.onClickMethod.invoke(created, { clicked = true })
        created.onClick?.invoke()
        assertTrue(clicked)

        val group = QQSettingSettingActivityHook.createSettingGroup(
            QQ950SettingGroup::class.java,
            listOf(created),
        ) as QQ950SettingGroup
        assertEquals(listOf(created), group.items)
        assertEquals("", group.topTitle)
        assertEquals("", group.bottomTitle)
    }
}
