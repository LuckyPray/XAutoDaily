package me.teble.xposed.autodaily.hook.function.impl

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
import me.teble.xposed.autodaily.utils.getMethods
import me.teble.xposed.autodaily.utils.invoke
import me.teble.xposed.autodaily.utils.new
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException


open class NtSendMessageManager : BaseSendMessage(
    TAG = "NtSendMessageManager"
) {
    private lateinit var contactClass: Class<*>
    private val idMethods = ConcurrentHashMap<Class<*>, Method>()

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

        LogUtil.d("msgId: $msgUniqueId, contact: $contact, msgElements: $msgElements")

        val completion = CompletableFuture<Int>()
        val listener = account.onInvalidated { completion.cancel(false) }
        val result = try {
            TaskRunControl.withCancelHandler({ completion.cancel(false) }) {
                account.checkCurrent()
                msgService.invoke(
                    "sendMsg",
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
            val methods = type.getMethods(false).filter { it.returnType == Long::class.javaObjectType }
            methods.firstOrNull { it.parameterTypes.contentEquals(arrayOf(Int::class.java)) }
                ?: methods.first { it.parameterTypes.isEmpty() }
        }
        return (if (method.parameterTypes.isEmpty()) method.invoke(service) else method.invoke(service, chatType)) as Long
    }
}
