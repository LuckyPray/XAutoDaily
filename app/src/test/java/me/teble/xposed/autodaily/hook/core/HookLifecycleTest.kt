package me.teble.xposed.autodaily.hook.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HookLifecycleTest {

    private data class Callback(val priority: Int, val name: String)

    @Test
    fun callbacksAreOrderedByDescendingPriorityAndUninstalledWhenEmpty() {
        var installCount = 0
        var uninstallCount = 0
        val lifecycle = HookLifecycle<String, Callback, String>(
            prepare = { "prepared-$it" },
            install = {
                installCount++
                true
            },
            uninstall = {
                uninstallCount++
                true
            },
            order = compareByDescending { it.priority },
        )

        val u1 = lifecycle.register("k", Callback(10, "low"))
        val u2 = lifecycle.register("k", Callback(90, "high"))
        assertNotNull(u1)
        assertNotNull(u2)
        assertEquals(1, installCount)

        val slot = lifecycle.forKey("k")!!
        assertEquals(listOf("high", "low"), slot.callbacks.map { it.name })

        u1!!.unhook()
        u1.unhook() // idempotent
        assertEquals(0, uninstallCount)
        assertEquals(listOf("high"), slot.callbacks.map { it.name })

        u2!!.unhook()
        assertEquals(1, uninstallCount)
        assertNull(lifecycle.forKey("k"))
    }
}
