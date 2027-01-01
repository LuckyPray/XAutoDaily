package me.teble.xposed.autodaily.hook.core

import java.lang.reflect.Member

typealias Hooker = (HookParam) -> Unit

fun Member.hookBefore(hooker: Hooker): Unhook =
    hookBefore(50, hooker)

fun Member.hookBefore(priority: Int = 50, hooker: Hooker): Unhook =
    HookEngineManager.engine.hookBefore(this, priority, hooker)

fun Member.hookAfter(hooker: Hooker): Unhook =
    hookAfter(50, hooker)

fun Member.hookAfter(priority: Int = 50, hooker: Hooker): Unhook =
    HookEngineManager.engine.hookAfter(this, priority, hooker)

fun Member.hookReplace(hooker: (HookChain) -> Any?): Unhook =
    hookReplace(50, hooker)

fun Member.hookReplace(priority: Int = 50, hooker: (HookChain) -> Any?): Unhook =
    HookEngineManager.engine.hookReplace(this, priority, hooker)

fun Collection<Member>.hookBefore(hooker: Hooker): List<Unhook> =
    hookBefore(50, hooker)

fun Collection<Member>.hookBefore(priority: Int = 50, hooker: Hooker): List<Unhook> =
    map { it.hookBefore(priority, hooker) }

fun Collection<Member>.hookAfter(hooker: Hooker): List<Unhook> =
    hookAfter(50, hooker)

fun Collection<Member>.hookAfter(priority: Int = 50, hooker: Hooker): List<Unhook> =
    map { it.hookAfter(priority, hooker) }

fun Collection<Member>.hookReplace(hooker: (HookChain) -> Any?): List<Unhook> =
    hookReplace(50, hooker)

fun Collection<Member>.hookReplace(priority: Int = 50, hooker: (HookChain) -> Any?): List<Unhook> =
    map { it.hookReplace(priority, hooker) }

fun Class<*>.hookAllConstructorsAfter(priority: Int = 50, hooker: Hooker): List<Unhook> =
    declaredConstructors.map { it.hookAfter(priority, hooker) }

fun HookParam.invokeOriginal(args: Array<Any?> = this.args): Any? =
    HookEngineManager.engine.invokeOriginal(method, thisObject, args)
