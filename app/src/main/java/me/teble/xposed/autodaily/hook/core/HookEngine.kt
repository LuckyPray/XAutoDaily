package me.teble.xposed.autodaily.hook.core

import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

fun interface Unhook {
    fun unhook()

    companion object {
        val NOOP: Unhook = Unhook {}
    }
}

interface HookParam {
    val method: Member

    /** Null for static methods; a constructor receives its allocated instance. */
    val thisObject: Any?

    var args: Array<Any?>
    var result: Any?
    var throwable: Throwable?
}

interface HookChain : HookParam {
    fun proceed(args: Array<Any?> = this.args): Any?
}

interface IHookEngine {
    val frameworkName: String

    fun onApplicationCreate() {}

    fun hookBefore(method: Member, priority: Int = 50, callback: (HookParam) -> Unit): Unhook

    fun hookAfter(method: Member, priority: Int = 50, callback: (HookParam) -> Unit): Unhook

    fun hookReplace(method: Member, priority: Int = 50, callback: (HookChain) -> Any?): Unhook

    fun invokeOriginal(method: Member, thisObject: Any?, args: Array<Any?>): Any?

    fun log(priority: Int, tag: String?, msg: String, t: Throwable? = null)
}

object HookFramework {
    const val XPOSED: String = "Xposed"
    const val ZYGISK: String = "Zygisk"
}

object HookEngineManager {
    lateinit var engine: IHookEngine

    val isInitialized: Boolean
        get() = ::engine.isInitialized
}

/** Shared outcome state for interceptor and generated-bridge adapters. */
open class HookCallState(
    override val method: Member,
    override val thisObject: Any?,
    override var args: Array<Any?>,
) : HookParam {
    private var value: Any? = null
    private var failure: Throwable? = null
    var isReturnEarly = false
        private set

    override var result: Any?
        get() = value
        set(result) {
            value = HookContract.result(method, result)
            failure = null
            isReturnEarly = true
        }

    override var throwable: Throwable?
        get() = failure
        set(error) {
            failure = error
            value = if (error == null) HookContract.result(method, null) else null
            isReturnEarly = true
        }

    data class Outcome(val result: Any?, val throwable: Throwable?, val early: Boolean)

    fun snapshot() = Outcome(value, failure, isReturnEarly)

    fun restore(state: Outcome) {
        value = state.result
        failure = state.throwable
        isReturnEarly = state.early
    }

    fun finish(): Any? {
        failure?.let { throw it }
        return value
    }
}

object HookContract {
    fun parameterTypesOf(member: Member): Array<Class<*>> = when (member) {
        is Method -> member.parameterTypes
        is Constructor<*> -> member.parameterTypes
        else -> throw IllegalArgumentException("Unsupported member: $member")
    }

    fun arguments(member: Member, values: Array<Any?>) {
        arguments(member, parameterTypesOf(member), values)
    }

    fun arguments(member: Member, types: Array<Class<*>>, values: Array<Any?>) {
        require(values.size == types.size) { "Wrong Hook argument count for $member" }
        types.forEachIndexed { index, type ->
            val value = values[index]
            if (type.isPrimitive) {
                require(value != null && resultType(type, value)) {
                    "Invalid primitive Hook argument $index for $member"
                }
            } else {
                require(value == null || type.isInstance(value)) {
                    "Invalid Hook argument $index for $member"
                }
            }
        }
    }

    private fun resultType(type: Class<*>, value: Any): Boolean = when (type) {
        java.lang.Boolean.TYPE -> value is Boolean
        java.lang.Byte.TYPE -> value is Byte
        java.lang.Short.TYPE -> value is Short
        java.lang.Character.TYPE -> value is Char
        java.lang.Integer.TYPE -> value is Int
        java.lang.Long.TYPE -> value is Long
        java.lang.Float.TYPE -> value is Float
        java.lang.Double.TYPE -> value is Double
        else -> false
    }

    fun result(member: Member, value: Any?): Any? {
        val type = (member as? Method)?.returnType ?: Void.TYPE
        if (type == Void.TYPE) return null
        if (value == null || value === Unit) {
            return if (!type.isPrimitive) null else when (type) {
                java.lang.Boolean.TYPE -> false
                java.lang.Byte.TYPE -> 0.toByte()
                java.lang.Short.TYPE -> 0.toShort()
                java.lang.Character.TYPE -> '\u0000'
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> error("Unsupported return type")
            }
        }
        val boxed = when (type) {
            java.lang.Boolean.TYPE -> Boolean::class.javaObjectType
            java.lang.Byte.TYPE -> Byte::class.javaObjectType
            java.lang.Short.TYPE -> Short::class.javaObjectType
            java.lang.Character.TYPE -> Char::class.javaObjectType
            java.lang.Integer.TYPE -> Int::class.javaObjectType
            java.lang.Long.TYPE -> Long::class.javaObjectType
            java.lang.Float.TYPE -> Float::class.javaObjectType
            java.lang.Double.TYPE -> Double::class.javaObjectType
            else -> type
        }
        if (!boxed.isInstance(value)) {
            throw ClassCastException("Invalid Hook result for $member: ${value.javaClass.name}")
        }
        return value
    }

    inline fun <T> original(call: () -> T): T = try {
        call()
    } catch (error: InvocationTargetException) {
        throw error.targetException ?: error
    }
}

/** Coherent publication, immutable callback snapshots, and idempotent removal. */
class HookLifecycle<K : Any, C : Any, V : Any>(
    private val prepare: (K) -> V,
    private val install: (Slot<K, C, V>) -> Boolean,
    private val uninstall: (Slot<K, C, V>) -> Boolean,
    private val order: Comparator<C>,
) {
    class Slot<K, C, V>(val id: Long, val key: K, val value: V, callbacks: List<C>) {
        @Volatile
        var callbacks: List<C> = callbacks
            internal set
    }

    private val active = HashMap<K, Slot<K, C, V>>()
    private val published = ConcurrentHashMap<Long, Slot<K, C, V>>()
    private var nextId = 1L

    @Synchronized
    fun register(key: K, callback: C): Unhook? {
        val current = active[key]
        val slot = if (current != null) {
            current.callbacks = (current.callbacks + callback).sortedWith(order)
            current
        } else {
            val created = Slot(nextId++, key, prepare(key), listOf(callback))
            // Native redirection can be reached before install() returns. Both
            // the backup and first callback must already be visible to dispatch.
            active[key] = created
            published[created.id] = created
            val installed = try {
                install(created)
            } catch (error: Throwable) {
                active.remove(key)
                published.remove(created.id)
                throw error
            }
            if (!installed) {
                active.remove(key)
                published.remove(created.id)
                return null
            }
            created
        }
        return Unhook { remove(slot, callback) }
    }

    @Synchronized
    private fun remove(slot: Slot<K, C, V>, callback: C) {
        if (active[slot.key] !== slot || slot.callbacks.none { it === callback }) return
        slot.callbacks = slot.callbacks.filterNot { it === callback }
        if (slot.callbacks.isEmpty() && uninstall(slot)) {
            active.remove(slot.key)
        }
    }

    fun forId(id: Long): Slot<K, C, V>? = published[id]

    @Synchronized
    fun forKey(key: K): Slot<K, C, V>? = active[key]
}
