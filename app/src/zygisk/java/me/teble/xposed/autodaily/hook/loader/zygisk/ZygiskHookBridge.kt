package me.teble.xposed.autodaily.hook.loader.zygisk

import android.util.Log
import androidx.annotation.Keep
import com.android.dx.DexMaker
import com.android.dx.FieldId
import com.android.dx.MethodId
import com.android.dx.TypeId
import dalvik.system.InMemoryDexClassLoader
import me.teble.xposed.autodaily.hook.core.HookCallState
import me.teble.xposed.autodaily.hook.core.HookChain
import me.teble.xposed.autodaily.hook.core.HookContract
import me.teble.xposed.autodaily.hook.core.HookLifecycle
import me.teble.xposed.autodaily.hook.core.HookParam
import me.teble.xposed.autodaily.hook.core.Unhook
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

@Keep
internal object ZygiskHookBridge {

    private const val TAG = "ZygiskHookBridge"

    @JvmStatic
    private external fun nativeGetArtMethod(member: Member): Long

    @JvmStatic
    private external fun nativeGetMethodId(member: Member): Long

    @JvmStatic
    private external fun nativeHookMethod(targetArt: Long, backupArt: Long, bridgeArt: Long): Int

    @JvmStatic
    private external fun nativeUnhookMethod(targetArt: Long, backupArt: Long): Int

    @JvmStatic
    private external fun nativeInvokeBackup(
        backupId: Long,
        targetClass: Class<*>,
        isStatic: Boolean,
        returnTypeCode: Char,
        paramTypeCodes: String,
        thisObject: Any?,
        args: Array<Any?>,
    ): Any?

    private enum class Mode { BEFORE, AFTER, REPLACE }

    private class Registration(val priority: Int, val mode: Mode, val callback: Any)

    private class HookEntry(
        val member: Member,
        val pair: BridgePair,
        val targetArt: Long,
        val backupArt: Long,
        val bridgeArt: Long,
        val isStatic: Boolean,
        val parameterTypes: Array<Class<*>>,
        val returnTypeCode: Char,
        val paramTypeCodes: String,
    ) {
        val backupMethod: Method get() = pair.backupMethod
    }

    private fun typeCodeOf(c: Class<*>): Char = when (c) {
        Void.TYPE -> 'V'
        java.lang.Boolean.TYPE -> 'Z'
        java.lang.Byte.TYPE -> 'B'
        java.lang.Character.TYPE -> 'C'
        java.lang.Short.TYPE -> 'S'
        java.lang.Integer.TYPE -> 'I'
        java.lang.Long.TYPE -> 'J'
        java.lang.Float.TYPE -> 'F'
        java.lang.Double.TYPE -> 'D'
        else -> 'L'
    }

    private class HookUnavailable : RuntimeException()

    private val lifecycle = HookLifecycle<Member, Registration, HookEntry>(
        prepare = { member ->
            val targetArt = nativeGetArtMethod(member)
            if (targetArt == 0L) throw HookUnavailable()
            val parameterTypes = HookContract.parameterTypesOf(member)
            val isStatic = member is Method && Modifier.isStatic(member.modifiers)
            val returnType = (member as? Method)?.returnType ?: Void.TYPE
            val returnTypeCode = typeCodeOf(returnType)
            val paramTypeCodes = String(CharArray(parameterTypes.size) { i -> typeCodeOf(parameterTypes[i]) })
            val pair = generateBridgePair(parameterTypes, returnType, isStatic)
            val backupArt = nativeGetArtMethod(pair.backupMethod)
            val bridgeArt = nativeGetArtMethod(pair.bridgeMethod)
            if (backupArt == 0L || bridgeArt == 0L) throw HookUnavailable()
            HookEntry(
                member = member,
                pair = pair,
                targetArt = targetArt,
                backupArt = backupArt,
                bridgeArt = bridgeArt,
                isStatic = isStatic,
                parameterTypes = parameterTypes,
                returnTypeCode = returnTypeCode,
                paramTypeCodes = paramTypeCodes,
            )
        },
        install = { slot ->
            val entry = slot.value
            entry.pair.setHookId(slot.id)
            val rc = nativeHookMethod(entry.targetArt, entry.backupArt, entry.bridgeArt)
            if (rc != 0) {
                ZygiskEntry.log(Log.ERROR, TAG, "native hook failed ($rc): ${slot.key}")
            } else {
                ZygiskEntry.log(
                    Log.DEBUG,
                    TAG,
                    "native hook installed target=${entry.targetArt.toString(16)}: ${slot.key}",
                )
            }
            rc == 0
        },
        uninstall = { slot ->
            val rc = nativeUnhookMethod(slot.value.targetArt, slot.value.backupArt)
            if (rc < 0) {
                ZygiskEntry.log(Log.ERROR, TAG, "native unhook failed ($rc): ${slot.key}")
            }
            rc == 0
        },
        order = compareByDescending { it.priority },
    )

    fun hookBefore(member: Member, priority: Int, callback: (HookParam) -> Unit): Unhook =
        register(member, Registration(priority, Mode.BEFORE, callback))

    fun hookAfter(member: Member, priority: Int, callback: (HookParam) -> Unit): Unhook =
        register(member, Registration(priority, Mode.AFTER, callback))

    fun hookReplace(member: Member, priority: Int, callback: (HookChain) -> Any?): Unhook =
        register(member, Registration(priority, Mode.REPLACE, callback))

    private fun register(member: Member, registration: Registration): Unhook = try {
        lifecycle.register(member, registration) ?: failedHook(member)
    } catch (_: HookUnavailable) {
        failedHook(member)
    }

    private fun failedHook(member: Member): Unhook {
        ZygiskEntry.log(Log.ERROR, TAG, "hook skipped (native hook unavailable): $member")
        return Unhook.NOOP
    }

    fun invokeOriginal(member: Member, thisObject: Any?, args: Array<Any?>): Any? {
        val entry = lifecycle.forKey(member)?.value ?: run {
            return HookContract.original {
                when (member) {
                    is Method -> member.apply { isAccessible = true }.invoke(thisObject, *args)
                    is Constructor<*> -> member.apply { isAccessible = true }.newInstance(*args)
                    else -> throw IllegalArgumentException("Unsupported member: $member")
                }
            }
        }
        return try {
            invokeBackup(entry, thisObject, args)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private fun invokeBackup(entry: HookEntry, thisObject: Any?, args: Array<Any?>): Any? {
        HookContract.arguments(entry.member, entry.parameterTypes, args)
        val self = if (entry.isStatic) null else thisObject
        return nativeInvokeBackup(
            entry.pair.backupId,
            entry.member.declaringClass,
            entry.isStatic,
            entry.returnTypeCode,
            entry.paramTypeCodes,
            self,
            args,
        )
    }

    @JvmStatic
    @Keep
    @Suppress("UNCHECKED_CAST")
    fun dispatch(hookId: Long, thisObject: Any?, args: Array<Any?>): Any? {
        val slot = checkNotNull(lifecycle.forId(hookId)) { "Unpublished Hook: $hookId" }
        val entry = slot.value
        val param = HookCallState(entry.member, thisObject, args)
        val snapshot = slot.callbacks

        var beforeCount = 0
        for (reg in snapshot) {
            if (param.isReturnEarly) break
            val state = param.snapshot()
            try {
                when (reg.mode) {
                    Mode.BEFORE -> (reg.callback as (HookParam) -> Unit).invoke(param)
                    Mode.REPLACE -> {
                        val chain = ZygiskChain(param, entry)
                        param.result = (reg.callback as (HookChain) -> Any?).invoke(chain)
                    }
                    Mode.AFTER -> Unit
                }
            } catch (t: Throwable) {
                ZygiskEntry.log(Log.ERROR, TAG, "before callback failed for ${entry.member}", t)
                param.restore(state)
                if (reg.mode == Mode.REPLACE) param.throwable = t
            }
            beforeCount++
        }

        if (!param.isReturnEarly) {
            try {
                val self = if (entry.isStatic) null else param.thisObject
                param.result = invokeBackup(entry, self, param.args)
            } catch (e: InvocationTargetException) {
                param.throwable = e.targetException ?: e
            } catch (t: Throwable) {
                param.throwable = t
            }
        }

        for (i in beforeCount - 1 downTo 0) {
            val reg = snapshot[i]
            if (reg.mode != Mode.AFTER) continue
            val state = param.snapshot()
            try {
                (reg.callback as (HookParam) -> Unit).invoke(param)
            } catch (t: Throwable) {
                ZygiskEntry.log(Log.ERROR, TAG, "after callback failed for ${entry.member}", t)
                param.restore(state)
            }
        }

        return param.finish()
    }

    private class ZygiskChain(
        private val param: HookCallState,
        private val entry: HookEntry,
    ) : HookChain, HookParam by param {
        override fun proceed(args: Array<Any?>): Any? {
            val self = if (entry.isStatic) null else param.thisObject
            return HookContract.original { invokeBackup(entry, self, args) }
        }
    }

    private data class BridgePair(
        val bridgeMethod: Method,
        val backupMethod: Method,
        val backupId: Long,
        val setHookId: (Long) -> Unit,
    )

    private val bridgeCounter = AtomicLong(0)

    private val OBJ = TypeId.OBJECT as TypeId<Any>

    @Suppress("UNCHECKED_CAST")
    private val OBJ_ARR = TypeId.get<Array<Any?>>("[Ljava/lang/Object;")

    private fun generateBridgePair(
        targetParams: Array<Class<*>>,
        targetReturn: Class<*>,
        isStatic: Boolean,
    ): BridgePair {

        val suffix = java.lang.Long.toHexString(bridgeCounter.incrementAndGet())
        val fqn = "me.teble.xposed.autodaily.hook.loader.zygisk.HkBr$suffix"
        val descriptor = "L${fqn.replace('.', '/')};"

        val dm = DexMaker()
        val classId = TypeId.get<Any>(descriptor)
        dm.declare(classId, fqn, Modifier.PUBLIC, OBJ)

        @Suppress("UNCHECKED_CAST")
        val hookIdFld = classId.getField(TypeId.LONG, "hookId") as FieldId<Any, Long>
        dm.declare(hookIdFld, Modifier.PUBLIC or Modifier.STATIC, 0L)

        val rtFqn = "me/teble/xposed/autodaily/hook/loader/zygisk/ZygiskHookBridge"
        @Suppress("UNCHECKED_CAST")
        val rtType = TypeId.get<Any>("L$rtFqn;")
        @Suppress("UNCHECKED_CAST")
        val dispatchMid = rtType.getMethod(OBJ, "dispatch", TypeId.LONG, OBJ, OBJ_ARR) as MethodId<Any, Any>

        val dexParamClasses = Array(targetParams.size) { i ->
            if (targetParams[i].isPrimitive) targetParams[i] else Any::class.java
        }
        val dexReturnClass: Class<*> = when {
            targetReturn == Void.TYPE || targetReturn.isPrimitive -> targetReturn
            else -> Any::class.java
        }

        @Suppress("UNCHECKED_CAST")
        fun <T> tid(c: Class<T>): TypeId<T> = when (c) {
            Int::class.javaPrimitiveType -> TypeId.INT as TypeId<T>
            Long::class.javaPrimitiveType -> TypeId.LONG as TypeId<T>
            Boolean::class.javaPrimitiveType -> TypeId.BOOLEAN as TypeId<T>
            Byte::class.javaPrimitiveType -> TypeId.BYTE as TypeId<T>
            Char::class.javaPrimitiveType -> TypeId.CHAR as TypeId<T>
            Short::class.javaPrimitiveType -> TypeId.SHORT as TypeId<T>
            Float::class.javaPrimitiveType -> TypeId.FLOAT as TypeId<T>
            Double::class.javaPrimitiveType -> TypeId.DOUBLE as TypeId<T>
            Void.TYPE -> TypeId.VOID as TypeId<T>
            else -> TypeId.get(c)
        }

        val allParamTids: Array<TypeId<*>> = Array(targetParams.size) { i -> tid(dexParamClasses[i]) }
        val retTid = tid(dexReturnClass)

        data class BoxInfo(val wrapperTid: TypeId<*>, val valueOfMid: MethodId<*, *>, val unboxMid: MethodId<*, *>)

        fun boxInfo(prim: Class<*>): BoxInfo? {
            if (!prim.isPrimitive || prim == Void.TYPE) return null
            val wrapperClass: Class<*> = when (prim) {
                Int::class.javaPrimitiveType -> Int::class.javaObjectType
                Long::class.javaPrimitiveType -> Long::class.javaObjectType
                Boolean::class.javaPrimitiveType -> Boolean::class.javaObjectType
                Byte::class.javaPrimitiveType -> Byte::class.javaObjectType
                Char::class.javaPrimitiveType -> Char::class.javaObjectType
                Short::class.javaPrimitiveType -> Short::class.javaObjectType
                Float::class.javaPrimitiveType -> Float::class.javaObjectType
                Double::class.javaPrimitiveType -> Double::class.javaObjectType
                else -> return null
            }
            val unboxName = when (prim) {
                Int::class.javaPrimitiveType -> "intValue"
                Long::class.javaPrimitiveType -> "longValue"
                Boolean::class.javaPrimitiveType -> "booleanValue"
                Byte::class.javaPrimitiveType -> "byteValue"
                Char::class.javaPrimitiveType -> "charValue"
                Short::class.javaPrimitiveType -> "shortValue"
                Float::class.javaPrimitiveType -> "floatValue"
                Double::class.javaPrimitiveType -> "doubleValue"
                else -> return null
            }
            @Suppress("UNCHECKED_CAST")
            val wTid = TypeId.get(wrapperClass as Class<Any>)
            val primTid = tid(prim)
            return BoxInfo(
                wrapperTid = wTid,
                valueOfMid = wTid.getMethod(wTid, "valueOf", primTid),
                unboxMid = wTid.getMethod(primTid, unboxName),
            )
        }

        fun declareBridgeOrBackup(name: String, isBackup: Boolean) {
            @Suppress("UNCHECKED_CAST")
            val mid = classId.getMethod(retTid, name, *allParamTids) as MethodId<Any, Any>
            val modifiers = Modifier.PUBLIC or if (isBackup || isStatic) Modifier.STATIC else 0
            val code = dm.declare(mid, modifiers)

            if (isBackup) {
                @Suppress("UNCHECKED_CAST")
                val usoeTid = TypeId.get<UnsupportedOperationException>(
                    "Ljava/lang/UnsupportedOperationException;",
                )
                val exLocal = code.newLocal(usoeTid)
                val msgLocal = code.newLocal(TypeId.STRING)
                code.loadConstant(msgLocal, "backup not initialized")
                @Suppress("UNCHECKED_CAST")
                val ctorMid = usoeTid.getConstructor(TypeId.STRING) as MethodId<UnsupportedOperationException, Void>
                code.newInstance(exLocal, ctorMid, msgLocal)
                code.throwValue(exLocal)
                return
            }

            val receiver = if (isStatic) null else code.getThis(classId)
            @Suppress("UNCHECKED_CAST")
            val parameterLocals = Array(targetParams.size) { i ->
                code.getParameter(i, allParamTids[i] as TypeId<Any>)
            }
            val parameterBoxInfos = Array(targetParams.size) { i -> boxInfo(targetParams[i]) }
            val hookIdLocal = code.newLocal(TypeId.LONG)
            val selfLocal = code.newLocal(OBJ)
            val sizeLocal = code.newLocal(TypeId.INT)
            val argsLocal = code.newLocal(OBJ_ARR)
            val indexLocals = Array(targetParams.size) { code.newLocal(TypeId.INT) }
            @Suppress("UNCHECKED_CAST")
            val argumentLocals = Array(targetParams.size) { i ->
                val argumentType = parameterBoxInfos[i]?.wrapperTid ?: OBJ
                code.newLocal(argumentType as TypeId<Any>)
            }
            val rawResultLocal = code.newLocal(OBJ)
            val returnBoxInfo = boxInfo(targetReturn)
            @Suppress("UNCHECKED_CAST")
            val returnWrapperLocal = returnBoxInfo?.let { code.newLocal(it.wrapperTid as TypeId<Any>) }
            @Suppress("UNCHECKED_CAST")
            val primitiveResultLocal = returnBoxInfo?.let { code.newLocal(tid(targetReturn) as TypeId<Any>) }

            code.sget(hookIdFld, hookIdLocal)

            if (receiver == null) {
                code.loadConstant(selfLocal, null)
            } else {
                code.cast(selfLocal, receiver)
            }

            code.loadConstant(sizeLocal, targetParams.size)
            code.newArray(argsLocal, sizeLocal)

            for (i in targetParams.indices) {
                val paramLocal = parameterLocals[i]
                val idxLocal = indexLocals[i]
                val argumentLocal = argumentLocals[i]
                code.loadConstant(idxLocal, i)

                val bi = parameterBoxInfos[i]
                if (bi != null) {
                    @Suppress("UNCHECKED_CAST")
                    code.invokeStatic(bi.valueOfMid as MethodId<Any, Any>, argumentLocal, paramLocal)
                } else {
                    code.cast(argumentLocal, paramLocal)
                }
                code.aput(argsLocal, idxLocal, argumentLocal)
            }

            code.invokeStatic(dispatchMid, rawResultLocal, hookIdLocal, selfLocal, argsLocal)

            when {
                targetReturn == Void.TYPE -> code.returnVoid()
                targetReturn.isPrimitive -> {
                    val bi = requireNotNull(returnBoxInfo)
                    val wLocal = requireNotNull(returnWrapperLocal)
                    val primLocal = requireNotNull(primitiveResultLocal)
                    code.cast(wLocal, rawResultLocal)
                    @Suppress("UNCHECKED_CAST")
                    code.invokeVirtual(bi.unboxMid as MethodId<Any, Any>, primLocal, wLocal)
                    code.returnValue(primLocal)
                }
                else -> code.returnValue(rawResultLocal)
            }
        }

        declareBridgeOrBackup("bridge", isBackup = false)
        declareBridgeOrBackup("backup", isBackup = true)

        val dexBytes = dm.generate()
        val parentLoader = ZygiskHookBridge::class.java.classLoader
            ?: ClassLoader.getSystemClassLoader()

        val genClass = InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), parentLoader)
            .loadClass(fqn) as Class<*>

        val bridgeMethod = genClass.getDeclaredMethod("bridge", *dexParamClasses)
        val backupMethod = genClass.getDeclaredMethod("backup", *dexParamClasses)
        bridgeMethod.isAccessible = true
        backupMethod.isAccessible = true
        val hookIdStaticFld = genClass.getDeclaredField("hookId").also { it.isAccessible = true }

        return BridgePair(
            bridgeMethod = bridgeMethod,
            backupMethod = backupMethod,
            backupId = nativeGetMethodId(backupMethod).also { check(it != 0L) },
            setHookId = { id -> hookIdStaticFld.setLong(null, id) },
        )
    }
}
