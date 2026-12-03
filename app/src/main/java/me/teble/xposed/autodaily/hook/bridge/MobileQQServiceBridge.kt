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
        private val serviceClass by lazy {
            load("com.tencent.mobileqq.service.MobileQQServiceBase")!!
        }

        private val realHandleRequestMethod by lazy {
            serviceClass.getMethods(false).singleOrNull {
                val params = it.parameterTypes
                it.isPublic
                        && it.returnType == Void.TYPE
                        && params.size in 2..3
                        && params.first() == ToServiceMsg::class.java
                        && params.last() == Class::class.java
            }?.also {
                LogUtil.d("realHandleRequestMethod -> $it")
            } ?: throw RuntimeException("初始化失败 -> realHandleRequestMethod")
        }

        private val handleResponseMethod by lazy {
            serviceClass.getMethods(false).singleOrNull {
                val params = it.parameterTypes
                it.isPublic
                        && it.returnType == Void.TYPE
                        && params.size == 4
                        && params[0] == Boolean::class.java
                        && params[1] == ToServiceMsg::class.java
                        && params[2] == FromServiceMsg::class.java
            }?.also {
                LogUtil.d("handleResponseMethod -> $it")
            } ?: throw RuntimeException("初始化失败 -> handleResponseMethod")
        }

        internal fun resolve(account: HostAccountSession = QApplicationUtil.requireAccount()): MobileQQServiceBridge {
            account.checkCurrent()
            val appInterface = account.runtime as? AppInterface ?: throw CancellationException("宿主账号接口尚未就绪")
            val serviceInstance = appInterface.getFields(false)
                .filter { serviceClass.isAssignableFrom(it.type) }
                .firstNotNullOfOrNull {
                    LogUtil.d("mQQService -> $it")
                    it.isAccessible = true
                    it.get(appInterface)
                } ?: appInterface.getMethods(false) // qq >= 9.2.70
                .filter {
                    it.isPublic
                            && it.returnType == serviceClass
                            && it.name == "getMobileQQService"
                            && it.parameterTypes.isEmpty()
                }
                .firstNotNullOfOrNull {
                    LogUtil.d("mQQService -> $it")
                    it.isAccessible = true
                    it.invoke(appInterface)
                }
            ?: throw FunctionInitException("当前账号的消息服务尚未就绪")

            return MobileQQServiceBridge(account, serviceInstance, realHandleRequestMethod, handleResponseMethod)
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
