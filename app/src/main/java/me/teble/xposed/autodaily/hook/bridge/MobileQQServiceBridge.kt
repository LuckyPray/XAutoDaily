package me.teble.xposed.autodaily.hook.bridge

import cn.hutool.core.lang.reflect.MethodHandleUtil
import com.github.kyuubiran.ezxhelper.utils.isPublic
import com.tencent.common.app.AppInterface
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.function.base.FunctionInitException
import me.teble.xposed.autodaily.hook.inject.BaseServlet
import me.teble.xposed.autodaily.hook.inject.ServletPool
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.getFields
import me.teble.xposed.autodaily.utils.getMethods
import mqq.app.MSFServlet
import java.lang.reflect.Method
import java.util.concurrent.CancellationException

class MobileQQServiceBridge private constructor(
    private val account: HostAccountSession,
    private val service: Any,
    private val requestMethod: Method,
    private val responseMethod: Method,
) {

    companion object {
        @Volatile
        private var cachedServiceClass: Class<*>? = null

        @Volatile
        private var cachedRequestMethod: Method? = null

        @Volatile
        private var cachedResponseMethod: Method? = null

        private fun getServiceClass(): Class<*> = cachedServiceClass ?: synchronized(this) {
            cachedServiceClass ?: load("com.tencent.mobileqq.service.MobileQQServiceBase")!!.also {
                cachedServiceClass = it
            }
        }

        private fun getRealHandleRequestMethod(): Method = cachedRequestMethod ?: synchronized(this) {
            cachedRequestMethod ?: run {
                var matched: Method? = null
                for (method in getServiceClass().getMethods(false)) {
                    val params = method.parameterTypes
                    if (method.isPublic
                        && method.returnType == Void.TYPE
                        && params.size in 2..3
                        && params.first() == ToServiceMsg::class.java
                        && params.last() == Class::class.java
                    ) {
                        if (matched != null) throw RuntimeException("初始化失败 -> realHandleRequestMethod")
                        matched = method
                    }
                }
                (matched ?: throw RuntimeException("初始化失败 -> realHandleRequestMethod")).also {
                    LogUtil.d("realHandleRequestMethod -> $it")
                    cachedRequestMethod = it
                }
            }
        }

        private fun getHandleResponseMethod(): Method = cachedResponseMethod ?: synchronized(this) {
            cachedResponseMethod ?: run {
                var matched: Method? = null
                for (method in getServiceClass().getMethods(false)) {
                    val params = method.parameterTypes
                    if (method.isPublic
                        && method.returnType == Void.TYPE
                        && params.size == 4
                        && params[0] == Boolean::class.java
                        && params[1] == ToServiceMsg::class.java
                        && params[2] == FromServiceMsg::class.java
                    ) {
                        if (matched != null) throw RuntimeException("初始化失败 -> handleResponseMethod")
                        matched = method
                    }
                }
                (matched ?: throw RuntimeException("初始化失败 -> handleResponseMethod")).also {
                    LogUtil.d("handleResponseMethod -> $it")
                    cachedResponseMethod = it
                }
            }
        }

        internal fun resolve(account: HostAccountSession = QApplicationUtil.requireAccount()): MobileQQServiceBridge {
            account.checkCurrent()
            val appInterface = account.runtime as? AppInterface ?: throw CancellationException("账号尚未初始化完成，请稍后重试")
            val serviceClass = getServiceClass()
            var serviceInstance: Any? = null
            for (field in appInterface.getFields(false)) {
                if (serviceClass.isAssignableFrom(field.type)) {
                    LogUtil.d("mQQService -> $field")
                    field.isAccessible = true
                    val value = field.get(appInterface)
                    if (value != null) {
                        serviceInstance = value
                        break
                    }
                }
            }
            if (serviceInstance == null) {
                for (method in appInterface.getMethods(false)) { // qq >= 9.2.70
                    if (method.isPublic
                        && method.returnType == serviceClass
                        && method.name == "getMobileQQService"
                        && method.parameterTypes.isEmpty()
                    ) {
                        LogUtil.d("mQQService -> $method")
                        method.isAccessible = true
                        val value = method.invoke(appInterface)
                        if (value != null) {
                            serviceInstance = value
                            break
                        }
                    }
                }
            }
            if (serviceInstance == null) {
                throw FunctionInitException("当前账号的消息服务尚未就绪")
            }

            return MobileQQServiceBridge(
                account,
                serviceInstance,
                getRealHandleRequestMethod(),
                getHandleResponseMethod(),
            )
        }
    }

    private fun sendRequest(toServiceMsg: ToServiceMsg, servletClass: Class<out MSFServlet>, usePb: Boolean) {
        toServiceMsg.extraData.putBoolean("req_pb_protocol_flag", usePb) // qq <= 8.9.8
        toServiceMsg.attributes["req_pb_protocol_flag"] = usePb // qq >= 8.9.10
        if (requestMethod.parameterTypes.size == 2) {
            MethodHandleUtil.invokeSpecial<Unit>(service, requestMethod, toServiceMsg, servletClass)
        } else {
            MethodHandleUtil.invokeSpecial<Unit>(service, requestMethod, toServiceMsg, null, servletClass)
        }
    }

    private fun handleResponse(toServiceMsg: ToServiceMsg, fromServiceMsg: FromServiceMsg) {
        account.checkCurrent()
        MethodHandleUtil.invokeSpecial<Unit>(service, responseMethod, fromServiceMsg.isSuccess, toServiceMsg, fromServiceMsg, null)
    }

    /** 本次操作固定发送服务及回包接收器，换号后不再使用旧会话的结果。 */
    internal fun syncRequest(
        request: ToServiceMsg, servletClass: Class<out BaseServlet>, timeoutMs: Long = 30_000L, usePb: Boolean = true,
    ): FromServiceMsg? {
        val receiver = ServletPool.getServlet(account, servletClass)
        val response = receiver.replies.await(account, request, timeoutMs) { sequence ->
            request.appSeq = sequence
            request.timeout = timeoutMs
            sendRequest(request, servletClass, usePb)
        }
        if (response == null) {
            LogUtil.w("${servletClass.simpleName} 等待回包超时，序号 ${request.appSeq}，接收器 ${System.identityHashCode(receiver)}")
            return null
        }
        handleResponse(request, response)
        return response
    }
}
