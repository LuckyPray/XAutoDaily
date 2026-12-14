package me.teble.xposed.autodaily.hook.core

import me.teble.xposed.autodaily.hook.base.hostClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Constructor
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier

val Method.paramCount: Int
    inline get() = parameterTypes.size

val Method.emptyParam: Boolean
    inline get() = parameterTypes.isEmpty()

val Member.isPublic: Boolean
    inline get() = Modifier.isPublic(modifiers)

val Constructor<*>.paramCount: Int
    inline get() = parameterTypes.size

val Constructor<*>.emptyParam: Boolean
    inline get() = parameterTypes.isEmpty()

fun loadClass(className: String, classLoader: ClassLoader = hostClassLoader): Class<*> =
    classLoader.loadClass(className)

fun findMethod(
    clz: Class<*>,
    findSuper: Boolean = false,
    condition: Method.() -> Boolean,
): Method {
    var current: Class<*>? = clz
    while (current != null && current != Any::class.java) {
        current.declaredMethods.firstOrNull(condition)?.let {
            it.isAccessible = true
            return it
        }
        if (!findSuper) break
        current = current.superclass
    }
    throw NoSuchMethodException("No method found in ${clz.name}")
}

fun findMethod(
    clzName: String,
    findSuper: Boolean = false,
    condition: Method.() -> Boolean,
): Method = findMethod(loadClass(clzName), findSuper, condition)

fun findAllMethods(
    clz: Class<*>,
    findSuper: Boolean = false,
    condition: Method.() -> Boolean,
): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = clz
    while (current != null && current != Any::class.java) {
        current.declaredMethods.filterTo(result) { method ->
            if (condition(method)) {
                method.isAccessible = true
                true
            } else {
                false
            }
        }
        if (!findSuper) break
        current = current.superclass
    }
    return result
}

fun findAllMethods(
    clzName: String,
    findSuper: Boolean = false,
    condition: Method.() -> Boolean,
): List<Method> = findAllMethods(loadClass(clzName), findSuper, condition)

fun argTypes(vararg classes: Class<*>): Array<Class<*>> = arrayOf(*classes)

fun Any.method(
    name: String,
    returnType: Class<*>? = null,
    findSuper: Boolean = false,
    argTypes: Array<Class<*>> = emptyArray(),
): Method {
    val clz = if (this is Class<*>) this else javaClass
    return findMethod(clz, findSuper) {
        this.name == name &&
            (returnType == null || this.returnType == returnType) &&
            this.parameterTypes.contentEquals(argTypes)
    }
}

inline fun buildJSONObject(block: JSONObject.() -> Unit): JSONObject = JSONObject().apply(block)

inline fun buildJSONArray(block: JSONArray.() -> Unit): JSONArray = JSONArray().apply(block)
