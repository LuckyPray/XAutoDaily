package me.teble.xposed.autodaily.hook

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QQSettingSettingActivityHookTest {

    @Suppress("unused")
    private class ObfuscatedProcessor(
        val ctx: Context?,
        val id: Int,
        val title: CharSequence,
        val icon: Int,
        val extra: String,
    ) {
        var clicked = false
        fun a(cb: () -> Unit) {
            cb()
        }
        fun b(cb: () -> Unit) {}
        fun c(cb: () -> Unit) {}
    }

    @Suppress("unused")
    private class ObfuscatedGroup(
        val items: List<Any>,
        val header: CharSequence? = null,
        val footer: CharSequence? = null,
    )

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

    @Test
    fun infersObfuscatedProviderFromMainSettingFragmentFields() {
        val inferred = QQSettingSettingActivityHook.inferSettingProvidersFromFragment(
            FakeMainSettingFragment::class.java,
        )
        assertEquals(listOf(ObfuscatedProvider::class.java), inferred)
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
    fun resolvesObfuscatedProcessorFromBuildResultEvenWithMoreThanTwoFunction0Methods() {
        val processor = ObfuscatedProcessor(null, 1, "item", 0, "")
        val result = listOf(ObfuscatedGroup(listOf(processor)))

        val info = QQSettingSettingActivityHook.resolveProcessorInfoFromResult(result)
        assertNotNull(info)
        assertEquals(ObfuscatedProcessor::class.java, info!!.clazz)
        assertEquals(5, info.constructor.parameterTypes.size)
        assertEquals("a", info.onClickMethod.name)

        var invoked = false
        info.onClickMethod.invoke(processor, { invoked = true })
        assertTrue(invoked)
    }
}
