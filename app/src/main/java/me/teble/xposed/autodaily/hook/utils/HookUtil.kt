package me.teble.xposed.autodaily.hook.utils

import android.text.TextUtils
import java.util.concurrent.ConcurrentHashMap

private val injectorFlags: MutableSet<String> = ConcurrentHashMap.newKeySet()

fun isInjector(flag: String): Boolean {
    if (TextUtils.isEmpty(flag)) return false
    return !injectorFlags.add(flag)
}
