package me.teble.xposed.autodaily.hook.function.impl

import cn.hutool.core.util.ReflectUtil
import com.tencent.mobileqq.qroute.QRoute
import com.tencent.qqnt.kernel.nativeinterface.IOperateCallback
import com.tencent.qqnt.kernel.nativeinterface.MsgAttributeInfo
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.base.loadAs
import me.teble.xposed.autodaily.hook.function.BaseSendMessage
import me.teble.xposed.autodaily.hook.function.base.FunctionInitException
import me.teble.xposed.autodaily.hook.utils.NtUidUtil
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskRunControl
import me.teble.xposed.autodaily.utils.invoke
import me.teble.xposed.autodaily.utils.new
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal fun collectServiceMethods(type: Class<*>): List<Method> {
    val result = ArrayList<Method>()
    val seen = HashSet<Pair<String, List<Class<*>>>>()
    fun addMethod(method: Method) {
        if (seen.add(method.name to method.parameterTypes.toList())) {
            result.add(method)
        }
    }
    type.methods.forEach(::addMethod)
    runCatching {
        ReflectUtil.getMethodsDirectly(type, true, true).forEach(::addMethod)
    }
    return result
}

private fun isLongReturn(method: Method): Boolean =
    method.returnType == Long::class.javaObjectType || method.returnType == Long::class.javaPrimitiveType

private fun isIntParam(paramType: Class<*>): Boolean =
    paramType == Int::class.javaPrimitiveType || paramType == Int::class.javaObjectType

private fun isLongParam(paramType: Class<*>): Boolean =
    paramType == Long::class.javaPrimitiveType || paramType == Long::class.javaObjectType

internal fun findMsgUniqueIdMethod(type: Class<*>): Method? {
    val methods = collectServiceMethods(type)
    val match = methods.firstOrNull {
        it.name == "generateMsgUniqueId" &&
            it.parameterTypes.size == 1 &&
            isIntParam(it.parameterTypes[0]) &&
            isLongReturn(it)
    } ?: methods.firstOrNull {
        it.name == "getMsgUniqueId" &&
            it.parameterTypes.isEmpty() &&
            isLongReturn(it)
    } ?: methods.firstOrNull {
        it.returnType == Long::class.javaObjectType &&
            it.parameterTypes.size == 1 &&
            isIntParam(it.parameterTypes[0])
    } ?: methods.firstOrNull {
        isLongReturn(it) &&
            it.parameterTypes.size == 1 &&
            isIntParam(it.parameterTypes[0])
    } ?: methods.firstOrNull {
        it.returnType == Long::class.javaObjectType && it.parameterTypes.isEmpty()
    } ?: methods.firstOrNull {
        isLongReturn(it) && it.parameterTypes.isEmpty()
    }
    return match?.apply { runCatching { isAccessible = true } }
}

internal fun findSendMsgMethod(
    type: Class<*>,
    contactClass: Class<*>,
    callbackClass: Class<*>,
): Method? {
    val candidates = collectServiceMethods(type).filter {
        it.name == "sendMsg" && it.parameterTypes.size == 5
    }
    val match = candidates.firstOrNull { m ->
        val p = m.parameterTypes
        isLongParam(p[0]) &&
            p[1].isAssignableFrom(contactClass) &&
            p[2].isAssignableFrom(ArrayList::class.java) &&
            p[3].isAssignableFrom(HashMap::class.java) &&
            p[4].isAssignableFrom(callbackClass)
    } ?: candidates.firstOrNull()
    return match?.apply { runCatching { isAccessible = true } }
}

open class NtSendMessageManager : BaseSendMessage(
    TAG = "NtSendMessageManager"
) {
    private lateinit var contactClass: Class<*>
    private val idMethods = ConcurrentHashMap<Class<*>, Method>()
    private val sendMsgMethods = ConcurrentHashMap<Class<*>, Method>()

    override fun init() {
        contactClass = load("com.tencent.qqnt.kernelpublic.nativeinterface.Contact")
            ?: load("com.tencent.qqnt.kernel.nativeinterface.Contact")!!
    }

    override fun sendTextMessage(uin: String, msg: String, isGroup: Boolean) {
        val account = QApplicationUtil.requireAccount()
        val kernelService = account.runtime.getRuntimeService(loadAs("com.tencent.qqnt.kernel.api.IKernelService"), "all")
        val msgService = kernelService?.invoke("getMsgService")
            ?: throw FunctionInitException("当前账号的消息服务尚未就绪")
        val msgUtilApi = QRoute.api(loadAs("com.tencent.qqnt.msg.api.IMsgUtilApi"))
        val chatType = if (isGroup) 2 else 1
        val peerUid = if (isGroup) {
            uin
        } else {
            NtUidUtil.getUidFromUin(uin)
        }
        val guildId = ""
        val contact = contactClass.new(chatType, peerUid, guildId)

        val textElement = TextElement()
        textElement.content = msg
        val msgElement = msgUtilApi.invoke("createTextElement", textElement)!!
        val msgElements = arrayListOf(msgElement)

        val msgUniqueId = getMsgUniqueId(msgService, chatType)
        val sendMsgMethod = getSendMsgMethod(msgService)

        LogUtil.d("msgId: $msgUniqueId, contact: $contact, msgElements: $msgElements")

        val completion = CompletableFuture<Int>()
        val listener = account.onInvalidated { completion.cancel(false) }
        val result = try {
            TaskRunControl.withCancelHandler({ completion.cancel(false) }) {
                account.checkCurrent()
                sendMsgMethod.invoke(
                    msgService,
                    msgUniqueId,
                    contact,
                    msgElements,
                    HashMap<Int, MsgAttributeInfo>(),
                    object : IOperateCallback {
                        override fun onResult(result: Int, msg: String) {
                            completion.complete(result)
                        }
                    }
                )
                try {
                    completion.get(10, TimeUnit.SECONDS)
                } catch (_: TimeoutException) {
                    throw TaskTimeoutException("发送消息超时")
                }
            }
        } finally {
            listener.dispose()
        }
        account.checkCurrent()
        check(result == 0) { "发送消息失败（错误码 $result）" }
    }

    private fun getMsgUniqueId(service: Any, chatType: Int): Long {
        val method = idMethods.computeIfAbsent(service.javaClass) { type ->
            findMsgUniqueIdMethod(type) ?: run {
                LogUtil.w("未找到生成 msgUniqueId 的方法 (${type.name})，候选方法如下：")
                collectServiceMethods(type).forEach { LogUtil.w("  -> $it") }
                throw IllegalStateException("未找到生成 msgUniqueId 的方法 (${type.name})")
            }
        }
        val ret = if (method.parameterTypes.isEmpty()) {
            method.invoke(service)
        } else {
            method.invoke(service, chatType)
        }
        return (ret as Number).toLong()
    }

    private fun getSendMsgMethod(service: Any): Method {
        return sendMsgMethods.computeIfAbsent(service.javaClass) { type ->
            findSendMsgMethod(type, contactClass, IOperateCallback::class.java) ?: run {
                LogUtil.w("未找到 sendMsg 方法 (${type.name})，候选方法如下：")
                collectServiceMethods(type).forEach { LogUtil.w("  -> $it") }
                throw IllegalStateException("未找到 sendMsg 方法 (${type.name})")
            }
        }
    }
}
