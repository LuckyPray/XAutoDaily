package me.teble.xposed.autodaily.hook.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HookCallStateTest {

    private class SampleTarget {
        fun sum(a: Int, b: Int): Int = a + b
        fun label(name: String): String = name
        fun ping() {}
    }

    @Test
    fun settingResultClearsThrowableAndMarksEarlyReturn() {
        val m = SampleTarget::class.java.getDeclaredMethod("sum", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        val state = HookCallState(m, SampleTarget(), arrayOf(1, 2))

        state.throwable = IllegalStateException("boom")
        assertTrue(state.isReturnEarly)
        assertNull(state.result)

        state.result = 42
        assertTrue(state.isReturnEarly)
        assertNull(state.throwable)
        assertEquals(42, state.finish())
    }

    @Test
    fun snapshotAndRestoreRevertsFailedCallbackMutations() {
        val m = SampleTarget::class.java.getDeclaredMethod("label", String::class.java)
        val state = HookCallState(m, SampleTarget(), arrayOf("init"))
        state.result = "ok"
        val snap = state.snapshot()

        state.throwable = RuntimeException("callback failure")
        state.restore(snap)

        assertEquals("ok", state.result)
        assertNull(state.throwable)
        assertTrue(state.isReturnEarly)
    }

    @Test
    fun primitiveReturnCoercesNullAndUnitToZeroValues() {
        val mInt = SampleTarget::class.java.getDeclaredMethod("sum", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        assertEquals(0, HookContract.result(mInt, null))
        assertEquals(0, HookContract.result(mInt, Unit))

        val mVoid = SampleTarget::class.java.getDeclaredMethod("ping")
        assertNull(HookContract.result(mVoid, Unit))
    }

    @Test(expected = ClassCastException::class)
    fun incompatibleResultThrowsClassCastException() {
        val m = SampleTarget::class.java.getDeclaredMethod("sum", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        HookContract.result(m, "not-an-int")
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidArgumentCountThrows() {
        val m = SampleTarget::class.java.getDeclaredMethod("sum", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        HookContract.arguments(m, arrayOf(1))
    }

    @Test
    fun initialStateIsNotEarlyReturn() {
        val m = SampleTarget::class.java.getDeclaredMethod("ping")
        val state = HookCallState(m, SampleTarget(), emptyArray())
        assertFalse(state.isReturnEarly)
        assertNull(state.finish())
    }
}
