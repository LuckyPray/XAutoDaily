package me.teble.xposed.autodaily.hook.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InjectionGuardTest {

    @Before
    @After
    fun clearProperty() {
        System.clearProperty("xautodaily.injection.mode")
    }

    @Test
    fun tryAcquireEnforcesSingleActiveMode() {
        assertNull(InjectionGuard.activeMode())
        assertTrue(InjectionGuard.tryAcquire(InjectionGuard.MODE_ZYGISK))
        assertTrue(InjectionGuard.isActive(InjectionGuard.MODE_ZYGISK))
        assertTrue(InjectionGuard.tryAcquire(InjectionGuard.MODE_ZYGISK))
        assertFalse(InjectionGuard.tryAcquire(InjectionGuard.MODE_XPOSED))
        assertEquals(InjectionGuard.MODE_ZYGISK, InjectionGuard.activeMode())
    }
}
