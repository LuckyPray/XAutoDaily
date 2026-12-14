package me.teble.xposed.autodaily.hook.utils

import android.text.TextUtils
import java.util.concurrent.ConcurrentHashMap

private val injectedFlags = ConcurrentHashMap.newKeySet<String>()

fun isInjector(flag: String): Boolean {
    if (TextUtils.isEmpty(flag)) return false
    return !injectedFlags.add(flag)
}