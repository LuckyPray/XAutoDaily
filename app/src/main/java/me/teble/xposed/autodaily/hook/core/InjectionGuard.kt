package me.teble.xposed.autodaily.hook.core

internal object InjectionGuard {
    private const val KEY = "xautodaily.injection.mode"

    const val MODE_ZYGISK = "zygisk"
    const val MODE_XPOSED = "xposed"

    fun tryAcquire(mode: String): Boolean {
        synchronized(KEY.intern()) {
            val current = System.getProperty(KEY)
            if (current == null) {
                System.setProperty(KEY, mode)
                return true
            }
            return current == mode
        }
    }

    fun isActive(mode: String): Boolean = System.getProperty(KEY) == mode

    fun activeMode(): String? = System.getProperty(KEY)
}
