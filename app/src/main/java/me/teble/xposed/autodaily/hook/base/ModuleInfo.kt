@file:JvmName("ModuleInfo")
package me.teble.xposed.autodaily.hook.base

import me.teble.xposed.autodaily.hook.ModuleEntry

@JvmField
var modulePath: String = ""

val moduleClassLoader: ClassLoader = ModuleEntry::class.java.classLoader!!

@Volatile
var moduleLoadInit = false
